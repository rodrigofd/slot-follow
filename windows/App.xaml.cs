using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Threading;
using Forms = System.Windows.Forms;

namespace SlotFollow;

/// <summary>Lives in the tray, and sends the devices to another slot when a border is pushed.</summary>
public partial class App : Application
{
  /// <summary>Command line option to start without showing the window.</summary>
  internal const string BackgroundOption = "--background";
  private const string InstanceName = @"Local\SlotFollow";

  private readonly DispatcherTimer refreshSoon = new() { Interval = TimeSpan.FromSeconds(1) };
  private readonly Icon onIcon = LoadIcon("on");
  private readonly Icon offIcon = LoadIcon("off");
  private EventWaitHandle? showRequest;
  private Forms.NotifyIcon? tray;
  private EdgeWatcher? watcher;
  private MainWindow? window;

  internal Hub Hub { get; } = new();

  internal Settings Settings { get; } = Settings.Load();

  internal static string ProductVersion => typeof(App).Assembly.GetName().Version!.ToString(3);

  protected override void OnStartup(StartupEventArgs e)
  {
    base.OnStartup(e);
    showRequest = new EventWaitHandle(false, EventResetMode.AutoReset, InstanceName, out bool isFirst);
    if (!isFirst)
    {
      // Already running: ask that one to show its window.
      showRequest.Set();
      Shutdown();
      return;
    }
    ThreadPool.RegisterWaitForSingleObject(showRequest, (_, _) => Dispatcher.BeginInvoke(ShowWindow), null, -1, false);
    AppDomain.CurrentDomain.UnhandledException += (_, args) => ActivityLog.Add($"CRASH {args.ExceptionObject}");
    ActivityLog.Add($"Started, version {ProductVersion}");

    tray = new Forms.NotifyIcon { ContextMenuStrip = new Forms.ContextMenuStrip() };
    tray.ContextMenuStrip.Items.Add("Open", null, (_, _) => ShowWindow());
    tray.ContextMenuStrip.Items.Add("Pause", null, (_, _) => SetPaused(!Settings.Paused));
    tray.ContextMenuStrip.Items.Add("Exit", null, (_, _) => Shutdown());
    tray.MouseClick += (_, args) =>
    {
      if (args.Button == Forms.MouseButtons.Left)
      {
        ShowWindow();
      }
    };
    ShowPaused();
    tray.Visible = true;

    watcher = new EdgeWatcher();
    watcher.Pushed += OnPushed;
    // Plugging in one device makes a burst of these.
    watcher.HardwareChanged += () =>
    {
      refreshSoon.Stop();
      refreshSoon.Start();
    };
    refreshSoon.Tick += (_, _) =>
    {
      refreshSoon.Stop();
      Refresh();
    };
    Refresh();

    if (!e.Args.Contains(BackgroundOption))
    {
      ShowWindow();
    }
  }

  protected override void OnExit(ExitEventArgs e)
  {
    watcher?.Dispose();
    Hub.Dispose();
    tray?.Dispose();
    showRequest?.Dispose();
    base.OnExit(e);
  }

  internal void SetPaused(bool paused)
  {
    Settings.Paused = paused;
    Settings.Save();
    ActivityLog.Add(paused ? "Paused" : "Resumed");
    ShowPaused();
  }

  private void ShowPaused()
  {
    tray!.Icon = Settings.Paused ? offIcon : onIcon;
    tray.Text = Settings.Paused ? "Slot Follow (paused)" : "Slot Follow";
    ((Forms.ToolStripMenuItem)tray.ContextMenuStrip!.Items[1]).Checked = Settings.Paused;
  }

  private void ShowWindow()
  {
    if (window is null)
    {
      window = new MainWindow(this);
      window.Closed += (_, _) => window = null;
    }
    window.Show();
    window.WindowState = WindowState.Normal;
    window.Activate();
  }

  private void Refresh() => _ = Task.Run(Hub.RefreshAsync);

  private bool OnPushed(Edge edge)
  {
    if (Settings.Paused || !Settings.Edges.TryGetValue(edge, out int slot))
    {
      return false;
    }
    _ = SwitchAsync(edge, slot);
    return true;
  }

  private async Task SwitchAsync(Edge edge, int slot)
  {
    IReadOnlyList<PairedDevice> sent = await Hub.SwitchAsync(slot, device => !Settings.StayBehind.Contains(device.Name));
    ActivityLog.Add($"{edge} border: " + (sent.Count == 0 ? "no device to send"
      : $"{string.Join(" and ", sent.Select(device => device.Name))} sent to slot {slot}"));
    bool hasKeyboard = sent.Any(device => device.Kind == DeviceKind.Keyboard);
    IReadOnlyList<PairedDevice> stayed = await Hub.InsistAsync(slot, sent);
    if (hasKeyboard && !stayed.Any(device => device.Kind == DeviceKind.Keyboard))
    {
      EdgeWatcher.ReleaseControl();
    }
  }

  private static Icon LoadIcon(string name)
  {
    using System.IO.Stream stream = GetResourceStream(new Uri($"icon/{name}.ico", UriKind.Relative)).Stream;
    return new Icon(stream, Forms.SystemInformation.SmallIconSize);
  }
}
