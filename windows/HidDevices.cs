using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace SlotFollow;

/// <summary>One HID++ channel of a receiver: reports of a single length.</summary>
internal sealed record HidChannel(string Path, string Receiver, int ReportLength);

/// <summary>Finds and opens the control channels of Logitech receivers.</summary>
internal static class HidDevices
{
  public const int ShortReport = 7;
  public const int LongReport = 20;

  private const ushort Logitech = 0x046D;
  private const ushort VendorPage = 0xFF00;
  private const uint GenericReadWrite = 0xC0000000;
  private const uint ShareReadWrite = 3;
  private const uint OpenExisting = 3;
  private const uint Overlapped = 0x40000000;
  private const int HidpStatusSuccess = 0x00110000;

  public static List<HidChannel> FindReceiverChannels()
  {
    HidD_GetHidGuid(out Guid hid);
    List<HidChannel> found = [];
    if (CM_Get_Device_Interface_List_SizeW(out int length, ref hid, null, 0) != 0)
    {
      return found;
    }
    char[] buffer = new char[length];
    if (CM_Get_Device_Interface_ListW(ref hid, null, buffer, length, 0) != 0)
    {
      return found;
    }
    foreach (string path in new string(buffer).Split('\0', StringSplitOptions.RemoveEmptyEntries))
    {
      if (path.Contains("VID_046D", StringComparison.OrdinalIgnoreCase) && Describe(path) is { } channel)
      {
        found.Add(channel);
      }
    }
    return found;
  }

  public static FileStream Open(HidChannel channel)
  {
    SafeFileHandle handle = CreateFileW(channel.Path, GenericReadWrite, ShareReadWrite, 0, OpenExisting, Overlapped, 0);
    if (handle.IsInvalid)
    {
      throw new IOException($"Cannot open the receiver (error {Marshal.GetLastPInvokeError()})");
    }
    return new FileStream(handle, FileAccess.ReadWrite, 0, true);
  }

  private static HidChannel? Describe(string path)
  {
    // Without access rights this works even for the keyboards and mice Windows keeps to itself.
    using SafeFileHandle handle = CreateFileW(path, 0, ShareReadWrite, 0, OpenExisting, 0, 0);
    if (handle.IsInvalid || !HidD_GetPreparsedData(handle, out nint data))
    {
      return null;
    }
    try
    {
      Attributes attributes = new() { Size = Marshal.SizeOf<Attributes>() };
      bool isChannel = HidD_GetAttributes(handle, ref attributes) && attributes.VendorId == Logitech
        && HidP_GetCaps(data, out Capabilities caps) == HidpStatusSuccess && caps.UsagePage == VendorPage
        && caps.InputLength == caps.OutputLength && caps.InputLength is ShortReport or LongReport;
      HidP_GetCaps(data, out caps);
      return isChannel ? new HidChannel(path, ReceiverOf(path), caps.InputLength) : null;
    }
    finally
    {
      HidD_FreePreparsedData(data);
    }
  }

  /// <summary>
  /// The part of the path both channels of a receiver share:
  /// \\?\hid#vid_046d&amp;pid_c548&amp;mi_02&amp;col01#8&amp;2d3542fa&amp;0&amp;0000#{...}
  /// </summary>
  private static string ReceiverOf(string path)
  {
    string[] parts = path.ToUpperInvariant().Split('#');
    string device = string.Join('&', parts[1].Split('&').Where(part => !part.StartsWith("COL", StringComparison.Ordinal)));
    return $"{device}#{parts[2][..parts[2].LastIndexOf('&')]}";
  }

  [StructLayout(LayoutKind.Sequential)]
  private struct Attributes
  {
    public int Size;
    public ushort VendorId;
    public ushort ProductId;
    public ushort Version;
  }

  [StructLayout(LayoutKind.Sequential)]
  private unsafe struct Capabilities
  {
    public ushort Usage;
    public ushort UsagePage;
    public ushort InputLength;
    public ushort OutputLength;
    public ushort FeatureLength;
    private fixed ushort rest[27];
  }

  [DllImport("hid.dll")]
  private static extern void HidD_GetHidGuid(out Guid guid);

  [DllImport("hid.dll")]
  [return: MarshalAs(UnmanagedType.U1)]
  private static extern bool HidD_GetAttributes(SafeFileHandle device, ref Attributes attributes);

  [DllImport("hid.dll")]
  [return: MarshalAs(UnmanagedType.U1)]
  private static extern bool HidD_GetPreparsedData(SafeFileHandle device, out nint data);

  [DllImport("hid.dll")]
  [return: MarshalAs(UnmanagedType.U1)]
  private static extern bool HidD_FreePreparsedData(nint data);

  [DllImport("hid.dll")]
  private static extern int HidP_GetCaps(nint data, out Capabilities capabilities);

  [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
  private static extern int CM_Get_Device_Interface_List_SizeW(out int length, ref Guid type, string? device, int flags);

  [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
  private static extern int CM_Get_Device_Interface_ListW(ref Guid type, string? device, [Out] char[] buffer, int length,
    int flags);

  [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
  private static extern SafeFileHandle CreateFileW(string path, uint access, uint share, nint security, uint creation,
    uint flags, nint template);
}
