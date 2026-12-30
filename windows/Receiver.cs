using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace SlotFollow;

internal enum DeviceKind
{
  Keyboard,
  Mouse,
  Other,
}

/// <summary>A keyboard or mouse paired with a receiver, that can switch slots.</summary>
internal sealed record PairedDevice(byte Index, string Name, DeviceKind Kind, byte HostFeature, int CurrentSlot)
{
  public bool IsHere { get; set; } = true;
}

/// <summary>
/// A Logi Bolt or Unifying receiver, spoken to in HID++.
///
/// Reports: length id, device index (1 to 6, or 0xFF for the receiver), feature index,
/// (function &lt;&lt; 4) | software id, parameters. Other programs, such as Logi Options+, use the
/// receiver at the same time. The software id tells our replies from theirs.
/// </summary>
internal sealed class Receiver : IDisposable
{
  private const byte SoftwareId = 0x06;
  private const byte ReceiverIndex = 0xFF;
  private const int MaxDevices = 6;
  private const byte Root = 0x00;
  private const ushort NameFeature = 0x0005;
  private const ushort ChangeHostFeature = 0x1814;
  private const byte ErrorV1 = 0x8F;
  private const byte ErrorV2 = 0xFF;
  private const byte ConnectionNotice = 0x41;
  private const byte LinkDown = 0x40;
  private static readonly TimeSpan ReplyTimeout = TimeSpan.FromSeconds(1.5);

  private readonly FileStream shortChannel;
  private readonly FileStream longChannel;
  private readonly SemaphoreSlim oneRequest = new(1, 1);
  private readonly CancellationTokenSource closing = new();
  private readonly ConcurrentDictionary<byte, PairedDevice> devices = new();
  private volatile Pending? pending;

  private sealed record Pending(byte Device, byte Feature, byte Function, TaskCompletionSource<byte[]?> Reply);

  public Receiver(string id, HidChannel shortReports, HidChannel longReports)
  {
    Id = id;
    shortChannel = HidDevices.Open(shortReports);
    try
    {
      longChannel = HidDevices.Open(longReports);
    }
    catch
    {
      shortChannel.Dispose();
      throw;
    }
    _ = ReadAsync(shortChannel, HidDevices.ShortReport);
    _ = ReadAsync(longChannel, HidDevices.LongReport);
  }

  public event Action? DevicesChanged;

  public string Id { get; }

  public IEnumerable<PairedDevice> Devices => devices.Values;

  public async Task DiscoverAsync()
  {
    // Ask the receiver to announce devices that come and go. Options+ does the same.
    await shortChannel.WriteAsync(new byte[] { 0x10, ReceiverIndex, 0x80, 0x00, 0x00, 0x09, 0x00 }, closing.Token);
    for (byte index = 1; index <= MaxDevices; index++)
    {
      await DiscoverAsync(index);
    }
  }

  /// <summary>Tells the device to go. It leaves at once, so there is no reply to wait for.</summary>
  public async Task SwitchAsync(PairedDevice device, int slot)
  {
    await longChannel.WriteAsync(Report(device.Index, device.HostFeature, 1, (byte)(slot - 1)), closing.Token);
  }

  public void Dispose()
  {
    closing.Cancel();
    shortChannel.Dispose();
    longChannel.Dispose();
  }

  private async Task DiscoverAsync(byte index)
  {
    if (await RequestAsync(index, Root, 0, ChangeHostFeature >> 8, ChangeHostFeature & 0xFF) is not [> 0 and var host, ..])
    {
      return;
    }
    byte[]? current = await RequestAsync(index, host, 0);
    byte name = await RequestAsync(index, Root, 0, NameFeature >> 8, NameFeature & 0xFF) is [> 0 and var found, ..]
      ? found : (byte)0;
    byte[]? kind = name == 0 ? null : await RequestAsync(index, name, 2);
    devices[index] = new PairedDevice(index, await ReadNameAsync(index, name), kind?[0] switch
    {
      0 => DeviceKind.Keyboard,
      3 => DeviceKind.Mouse,
      _ => DeviceKind.Other,
    }, host, current is null ? 0 : current[1] + 1);
    ActivityLog.Add($"{devices[index].Name}: found, on slot {devices[index].CurrentSlot} here");
    DevicesChanged?.Invoke();
  }

  private async Task<string> ReadNameAsync(byte index, byte feature)
  {
    int length = feature != 0 && await RequestAsync(index, feature, 0) is { } count ? count[0] : 0;
    StringBuilder name = new();
    while (name.Length < length && await RequestAsync(index, feature, 1, (byte)name.Length) is { } part)
    {
      name.Append(Encoding.ASCII.GetString(part, 0, Math.Min(part.Length, length - name.Length)));
    }
    return name.Length > 0 ? name.ToString().TrimEnd('\0') : $"Device {index}";
  }

  private static byte[] Report(byte device, byte feature, byte function, params byte[] parameters)
  {
    byte[] report = new byte[HidDevices.LongReport];
    report[0] = 0x11;
    report[1] = device;
    report[2] = feature;
    report[3] = (byte)(function << 4 | SoftwareId);
    parameters.CopyTo(report, 4);
    return report;
  }

  /// <returns>The reply's parameters, or null if the device refused or did not answer.</returns>
  private async Task<byte[]?> RequestAsync(byte device, byte feature, byte function, params byte[] parameters)
  {
    await oneRequest.WaitAsync(closing.Token);
    try
    {
      Pending request = new(device, feature, function, new(TaskCreationOptions.RunContinuationsAsynchronously));
      pending = request;
      await longChannel.WriteAsync(Report(device, feature, function, parameters), closing.Token);
      return await request.Reply.Task.WaitAsync(ReplyTimeout, closing.Token);
    }
    catch (TimeoutException)
    {
      return null;
    }
    finally
    {
      pending = null;
      oneRequest.Release();
    }
  }

  private async Task ReadAsync(FileStream channel, int length)
  {
    byte[] report = new byte[length];
    try
    {
      while (!closing.IsCancellationRequested)
      {
        if (await channel.ReadAsync(report, closing.Token) >= HidDevices.ShortReport)
        {
          OnReport(report);
        }
      }
    }
    catch (Exception error) when (error is IOException or OperationCanceledException or ObjectDisposedException)
    {
      // Unplugged or closed. Hub notices the first and drops this receiver.
    }
  }

  private void OnReport(byte[] report)
  {
    byte device = report[1];
    byte call = pending is { } request ? (byte)(request.Function << 4 | SoftwareId) : (byte)0;
    if (pending is { } waiting && device == waiting.Device)
    {
      if (report[2] == waiting.Feature && report[3] == call)
      {
        waiting.Reply.TrySetResult(report[4..]);
        return;
      }
      if (report[2] is ErrorV1 or ErrorV2 && report[3] == waiting.Feature && report[4] == call)
      {
        waiting.Reply.TrySetResult(null);
        return;
      }
    }
    if (report[0] == 0x10 && report[2] == ConnectionNotice)
    {
      OnConnection(device, (report[4] & LinkDown) == 0);
    }
  }

  private void OnConnection(byte index, bool here)
  {
    if (devices.TryGetValue(index, out PairedDevice? known))
    {
      if (known.IsHere != here)
      {
        known.IsHere = here;
        ActivityLog.Add($"{known.Name}: {(here ? "arrived" : "left, or asleep")}");
        DevicesChanged?.Invoke();
      }
    }
    else if (here)
    {
      _ = DiscoverSafelyAsync(index);
    }
  }

  private async Task DiscoverSafelyAsync(byte index)
  {
    try
    {
      await DiscoverAsync(index);
    }
    catch (Exception error) when (error is IOException or OperationCanceledException or ObjectDisposedException)
    {
      // The receiver went away meanwhile.
    }
  }
}

/// <summary>All receivers plugged into this computer.</summary>
internal sealed class Hub : IDisposable
{
  private const int MaxAttempts = 33;
  private static readonly TimeSpan RetryInterval = TimeSpan.FromMilliseconds(300);

  private readonly SemaphoreSlim oneRefresh = new(1, 1);
  private volatile IReadOnlyList<Receiver> receivers = [];

  public event Action? DevicesChanged;

  public IReadOnlyList<PairedDevice> Devices =>
    receivers.SelectMany(receiver => receiver.Devices).OrderBy(device => device.Kind).ThenBy(device => device.Name).ToList();

  /// <summary>Opens receivers that were plugged in and closes those that are gone.</summary>
  public async Task RefreshAsync()
  {
    await oneRefresh.WaitAsync();
    try
    {
      Dictionary<string, List<HidChannel>> present = HidDevices.FindReceiverChannels()
        .GroupBy(channel => channel.Receiver).ToDictionary(group => group.Key, group => group.ToList());
      List<Receiver> now = [];
      List<Receiver> added = [];
      foreach (Receiver receiver in receivers)
      {
        if (present.Remove(receiver.Id))
        {
          now.Add(receiver);
        }
        else
        {
          receiver.Dispose();
          ActivityLog.Add("Receiver unplugged");
        }
      }
      foreach ((string id, List<HidChannel> channels) in present)
      {
        HidChannel? shorts = channels.Find(channel => channel.ReportLength == HidDevices.ShortReport);
        HidChannel? longs = channels.Find(channel => channel.ReportLength == HidDevices.LongReport);
        if (shorts is not null && longs is not null)
        {
          Receiver receiver = new(id, shorts, longs);
          receiver.DevicesChanged += () => DevicesChanged?.Invoke();
          now.Add(receiver);
          added.Add(receiver);
          ActivityLog.Add("Receiver found");
        }
      }
      receivers = now;
      DevicesChanged?.Invoke();
      await Task.WhenAll(added.Select(receiver => receiver.DiscoverAsync()));
    }
    catch (Exception error) when (error is IOException or OperationCanceledException or ObjectDisposedException)
    {
      ActivityLog.Add($"Receiver not usable: {error.Message}");
    }
    finally
    {
      oneRefresh.Release();
    }
  }

  /// <summary>Sends the devices to a slot, mice first: a keyboard leaving makes other tools react.</summary>
  public async Task<IReadOnlyList<PairedDevice>> SwitchAsync(int slot, Func<PairedDevice, bool> included)
  {
    List<PairedDevice> sent = [];
    foreach ((Receiver receiver, PairedDevice device) in receivers
      .SelectMany(receiver => receiver.Devices.Select(device => (receiver, device)))
      .Where(pair => pair.device.CurrentSlot != slot && included(pair.device))
      .OrderBy(pair => pair.device.Kind == DeviceKind.Mouse ? 0 : 1))
    {
      try
      {
        await receiver.SwitchAsync(device, slot);
        sent.Add(device);
      }
      catch (Exception error) when (error is IOException or OperationCanceledException or ObjectDisposedException)
      {
        ActivityLog.Add($"{device.Name}: not sent, {error.Message}");
      }
    }
    return sent;
  }

  /// <summary>
  /// Repeats the command to devices that are still here. A keyboard has been seen to ignore it once.
  /// </summary>
  /// <returns>The devices that never left.</returns>
  public async Task<IReadOnlyList<PairedDevice>> InsistAsync(int slot, IReadOnlyList<PairedDevice> sent)
  {
    List<PairedDevice> remaining = [.. sent];
    for (int attempt = 1; ; attempt++)
    {
      await Task.Delay(RetryInterval);
      // Forget a device as soon as it has left, so it is not sent away again when it comes back.
      foreach (PairedDevice device in remaining.Where(device => !device.IsHere).ToList())
      {
        remaining.Remove(device);
        ActivityLog.Add($"{device.Name}: left for slot {slot}, attempts: {attempt}");
      }
      if (remaining.Count == 0 || attempt == MaxAttempts)
      {
        break;
      }
      await SwitchAsync(slot, remaining.Contains);
    }
    foreach (PairedDevice device in remaining)
    {
      ActivityLog.Add($"{device.Name}: gave up sending it to slot {slot} after {MaxAttempts} attempts");
    }
    return remaining;
  }

  public void Dispose()
  {
    foreach (Receiver receiver in receivers)
    {
      receiver.Dispose();
    }
  }
}
