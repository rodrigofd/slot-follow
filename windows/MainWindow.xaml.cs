using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media.Imaging;

namespace SlotFollow;

/// <summary>Choose where each border leads, and see what happened.</summary>
public partial class MainWindow : Window
{
  private const int LogLines = 30;
  private const int ReportLines = 1000;
  private const string SourceUrl = "https://github.com/rodrigofd/slot-follow";
  private const string AuthorUrl = "https://github.com/rodrigofd";

  private static readonly string[] Brags =
  [
    "Yes, all of it. Please hold your applause.",
    "Your mouse's favourite developer.",
    "Saving wrists from upside-down mice since 2026.",
    "Logitech had one job.",
    "Click here to admire them some more.",
  ];

  private readonly App app;

  public MainWindow(App app)
  {
    this.app = app;
    InitializeComponent();
    BitmapDecoder icon = BitmapDecoder.Create(new Uri("pack://application:,,,/icon/on.ico"),
      BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
    Logo.Source = icon.Frames.MaxBy(frame => frame.PixelWidth);
    Author.Content = Brags[Random.Shared.Next(Brags.Length)];
    VersionText.Text = $"Version {App.ProductVersion}";

    foreach ((Edge edge, ComboBox box) in new[] { (Edge.Top, TopEdge), (Edge.Bottom, BottomEdge),
      (Edge.Left, LeftEdge), (Edge.Right, RightEdge) })
    {
      FillEdge(edge, box);
    }
    StartWithWindows.IsChecked = Settings.StartsWithWindows;
    StartWithWindows.Click += (_, _) => Settings.StartsWithWindows = StartWithWindows.IsChecked == true;

    app.Hub.DevicesChanged += OnDevicesChanged;
    ActivityLog.Changed += OnLogChanged;
    Closed += (_, _) =>
    {
      app.Hub.DevicesChanged -= OnDevicesChanged;
      ActivityLog.Changed -= OnLogChanged;
    };
    ShowDevices();
    ShowLog();
  }

  private void FillEdge(Edge edge, ComboBox box)
  {
    box.ItemsSource = new[] { "Nothing", "Slot 1", "Slot 2", "Slot 3" };
    box.SelectedIndex = app.Settings.Edges.GetValueOrDefault(edge);
    box.SelectionChanged += (_, _) =>
    {
      if (box.SelectedIndex > 0)
      {
        app.Settings.Edges[edge] = box.SelectedIndex;
      }
      else
      {
        app.Settings.Edges.Remove(edge);
      }
      app.Settings.Save();
      ActivityLog.Add($"{edge} border set to {box.SelectedItem}");
    };
  }

  private void OnDevicesChanged() => Dispatcher.BeginInvoke(ShowDevices);

  private void OnLogChanged() => Dispatcher.BeginInvoke(ShowLog);

  private void ShowDevices()
  {
    DeviceList.Children.Clear();
    IReadOnlyList<PairedDevice> devices = app.Hub.Devices;
    NoDevices.Visibility = devices.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    foreach (PairedDevice device in devices)
    {
      CheckBox choice = new()
      {
        Content = $"{device.Name}  ({(device.IsHere ? $"here, slot {device.CurrentSlot}" : "on another slot, or asleep")})",
        IsChecked = !app.Settings.StayBehind.Contains(device.Name),
      };
      choice.Click += (_, _) =>
      {
        if (choice.IsChecked == true)
        {
          app.Settings.StayBehind.Remove(device.Name);
        }
        else
        {
          app.Settings.StayBehind.Add(device.Name);
        }
        app.Settings.Save();
      };
      DeviceList.Children.Add(choice);
    }
  }

  private void ShowLog() => Log.Text = string.Join('\n', ActivityLog.Tail(LogLines).Reverse());

  private void OnCopyReport(object sender, RoutedEventArgs e)
  {
    StringBuilder report = new();
    report.AppendLine($"App: Slot Follow {App.ProductVersion} for Windows");
    report.AppendLine($"Windows: {Environment.OSVersion.Version}, {Environment.Version}");
    report.AppendLine($"Display: {SystemParameters.PrimaryScreenWidth} x {SystemParameters.PrimaryScreenHeight} units");
    report.AppendLine($"Borders: {string.Join(", ", app.Settings.Edges.Select(pair => $"{pair.Key} = slot {pair.Value}"))}");
    report.AppendLine($"Paused: {app.Settings.Paused}");
    report.AppendLine("Devices:");
    foreach (PairedDevice device in app.Hub.Devices)
    {
      report.AppendLine($"  {device.Kind} {device.Name}, index {device.Index}, feature {device.HostFeature}, "
        + $"slot {device.CurrentSlot}, here {device.IsHere}, switches {!app.Settings.StayBehind.Contains(device.Name)}");
    }
    report.AppendLine().AppendLine("Log:").AppendJoin('\n', ActivityLog.Tail(ReportLines));
    try
    {
      System.Windows.Clipboard.SetText(report.ToString());
      CopyReport.Content = "Copied";
    }
    catch (System.Runtime.InteropServices.COMException)
    {
      CopyReport.Content = "Clipboard busy, try again";
    }
  }

  private void OnOpenSource(object sender, RoutedEventArgs e) => Open(SourceUrl);

  private void OnOpenAuthor(object sender, RoutedEventArgs e) => Open(AuthorUrl);

  private static void Open(string url) => Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
}
