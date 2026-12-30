using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Windows.Interop;

namespace SlotFollow;

/// <summary>
/// Reports when a Logitech mouse is pushed against a border of the main display while Left Ctrl is held.
///
/// Raw input is used instead of a mouse hook: it says which device moved, it reports movement even when the
/// cursor cannot go any further, and it cannot slow the cursor down.
/// </summary>
internal sealed class EdgeWatcher : IDisposable
{
  /// <summary>Mouse counts of push needed, about a millimetre or two. Less would react to a brush.</summary>
  private const int PushNeeded = 60;
  private const long PushPauseMs = 250;
  private const long CooldownMs = 1000;

  private const int WmInput = 0x00FF;
  private const int WmDeviceChange = 0x0219;
  private const uint InputData = 0x10000003;
  private const uint DeviceName = 0x20000007;
  private const uint ListenInBackground = 0x100;
  private const ushort MoveAbsolute = 1;
  private const int VkLeftButton = 0x01;
  private const int VkRightButton = 0x02;
  private const int VkMiddleButton = 0x04;
  private const int VkLeftControl = 0xA2;
  private const int VkRightAlt = 0xA5;

  private static readonly int HeaderSize = 8 + 2 * nint.Size;

  private readonly HwndSource window;
  private readonly Dictionary<nint, bool> isLogitech = [];
  private readonly byte[] buffer = new byte[128];
  private Point last;
  private Edge? pushing;
  private int push;
  private long lastPush;
  private long quietUntil;

  public EdgeWatcher()
  {
    // A hidden ordinary window: message-only windows do not hear about devices coming and going.
    window = new HwndSource(new HwndSourceParameters("Slot Follow input") { Width = 0, Height = 0, WindowStyle = 0 });
    window.AddHook(OnMessage);
    RawInputDevice mouse = new() { UsagePage = 1, Usage = 2, Flags = ListenInBackground, Target = window.Handle };
    if (!RegisterRawInputDevices(ref mouse, 1, Marshal.SizeOf<RawInputDevice>()))
    {
      ActivityLog.Add($"Cannot listen to the mouse (error {Marshal.GetLastPInvokeError()})");
    }
  }

  /// <summary>Return true if the border has a slot, so the push has been used.</summary>
  public event Func<Edge, bool>? Pushed;

  public event Action? HardwareChanged;

  public void Dispose() => window.Dispose();

  /// <summary>
  /// Lets go of Left Ctrl for Windows. A keyboard that leaves with the key down cannot report its release.
  /// </summary>
  public static void ReleaseControl()
  {
    if (IsDown(VkLeftControl))
    {
      keybd_event(VkLeftControl, 0x1D, 2, 0);
      ActivityLog.Add("Released Left Ctrl, which the keyboard left held");
    }
  }

  private nint OnMessage(nint handle, int message, nint wParam, nint lParam, ref bool handled)
  {
    if (message == WmInput)
    {
      OnInput(lParam);
    }
    else if (message == WmDeviceChange)
    {
      isLogitech.Clear();
      HardwareChanged?.Invoke();
    }
    return 0;
  }

  private void OnInput(nint input)
  {
    int size = buffer.Length;
    if (GetRawInputData(input, InputData, buffer, ref size, HeaderSize) <= 0)
    {
      return;
    }
    ReadOnlySpan<byte> mouse = buffer.AsSpan(HeaderSize);
    if ((MemoryMarshal.Read<ushort>(mouse) & MoveAbsolute) != 0 || !GetCursorPos(out Point now))
    {
      return;
    }
    Point before = last;
    last = now;

    if (!IsDown(VkLeftControl) || IsDown(VkRightAlt) // AltGr arrives as Left Ctrl + Right Alt.
      || IsDown(VkLeftButton) || IsDown(VkRightButton) || IsDown(VkMiddleButton)
      || Environment.TickCount64 < quietUntil || !IsFromLogitech(MemoryMarshal.Read<nint>(buffer.AsSpan(8))))
    {
      pushing = null;
      return;
    }
    OnMove(before, now, MemoryMarshal.Read<int>(mouse[12..]), MemoryMarshal.Read<int>(mouse[16..]));
  }

  private void OnMove(Point before, Point now, int dx, int dy)
  {
    if (FindEdge(before, now, dx, dy, out bool crossed) is not { } edge)
    {
      return;
    }
    long time = Environment.TickCount64;
    if (edge != pushing || time - lastPush > PushPauseMs)
    {
      push = 0;
    }
    pushing = edge;
    lastPush = time;
    push += Math.Max(Math.Abs(dx), Math.Abs(dy));
    if ((crossed || push >= PushNeeded) && Pushed?.Invoke(edge) == true)
    {
      quietUntil = time + CooldownMs;
      pushing = null;
      if (crossed)
      {
        // The next display took the cursor. Put it back, so it is here when the mouse returns.
        SetCursorPos(before.X, before.Y);
      }
    }
  }

  /// <summary>The border the mouse is being moved into, whether the cursor stops there or another display follows.</summary>
  private static Edge? FindEdge(Point before, Point now, int dx, int dy, out bool crossed)
  {
    // The main display always starts at 0, 0.
    int right = GetSystemMetrics(0) - 1;
    int bottom = GetSystemMetrics(1) - 1;
    bool Inside(Point point) => point.X >= 0 && point.Y >= 0 && point.X <= right && point.Y <= bottom;

    crossed = Inside(before) && !Inside(now);
    if (!crossed && !Inside(now))
    {
      return null;
    }
    bool vertical = Math.Abs(dy) >= Math.Abs(dx);
    return vertical && dy < 0 && now.Y <= 0 ? Edge.Top
      : vertical && dy > 0 && now.Y >= bottom ? Edge.Bottom
      : !vertical && dx < 0 && now.X <= 0 ? Edge.Left
      : !vertical && dx > 0 && now.X >= right ? Edge.Right
      : null;
  }

  private bool IsFromLogitech(nint device)
  {
    if (!isLogitech.TryGetValue(device, out bool result))
    {
      char[] name = new char[512];
      int length = name.Length;
      int copied = GetRawInputDeviceInfoW(device, DeviceName, name, ref length);
      // Bluetooth devices write the vendor as VID&02046D.
      result = copied > 0 && new string(name, 0, copied).ToUpperInvariant() is var path
        && (path.Contains("VID_046D") || path.Contains("VID&02046D"));
      isLogitech[device] = result;
    }
    return result;
  }

  private static bool IsDown(int key) => (GetAsyncKeyState(key) & 0x8000) != 0;

  [StructLayout(LayoutKind.Sequential)]
  private struct Point
  {
    public int X;
    public int Y;
  }

  [StructLayout(LayoutKind.Sequential)]
  private struct RawInputDevice
  {
    public ushort UsagePage;
    public ushort Usage;
    public uint Flags;
    public nint Target;
  }

  [DllImport("user32.dll", SetLastError = true)]
  private static extern bool RegisterRawInputDevices(ref RawInputDevice devices, int count, int size);

  [DllImport("user32.dll")]
  private static extern int GetRawInputData(nint input, uint command, byte[] data, ref int size, int headerSize);

  [DllImport("user32.dll", CharSet = CharSet.Unicode)]
  private static extern int GetRawInputDeviceInfoW(nint device, uint command, [Out] char[] data, ref int size);

  [DllImport("user32.dll")]
  private static extern bool GetCursorPos(out Point point);

  [DllImport("user32.dll")]
  private static extern bool SetCursorPos(int x, int y);

  [DllImport("user32.dll")]
  private static extern int GetSystemMetrics(int index);

  [DllImport("user32.dll")]
  private static extern short GetAsyncKeyState(int key);

  [DllImport("user32.dll")]
  private static extern void keybd_event(byte key, byte scan, uint flags, nuint extra);
}
