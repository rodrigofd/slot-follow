package pro.rodrigofd.slotfollow;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import java.util.List;

/** Everything needed to look into a problem from a distance. */
final class Report
{
  private static final int LOG_LINES = 1000;

  private Report()
  {
  }

  static String create(Context context)
  {
    BluetoothAdapter adapter = context.getSystemService(BluetoothManager.class).getAdapter();
    StringBuilder text = new StringBuilder();
    line(text, "App", context.getString(R.string.app_name) + " " + version(context));
    line(text, "Device", Build.MANUFACTURER + " " + Build.MODEL);
    line(text, "Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), patch "
      + Build.VERSION.SECURITY_PATCH);
    line(text, "Build", Build.DISPLAY);
    line(text, "Kernel", System.getProperty("os.version"));
    line(text, "Service", FollowService.isRunning() ? "running" : "not running");
    line(text, "Bluetooth", adapter == null ? "missing" : adapter.isEnabled() ? "on" : "off");
    line(text, "Nearby devices permission", hasPermission(context) ? "granted" : "missing");
    line(text, "Battery optimisation", isExempt(context) ? "off for this app" : "ON for this app");

    line(text, "Border service", EdgeService.isRunning() ? "running"
      : EdgeService.isEnabled(context) ? "allowed, but not running" : "not allowed");
    text.append("Borders:");
    for (Edge edge : Edge.values())
    {
      text.append(' ').append(edge).append('=').append(Settings.slotBehind(context, edge));
    }
    text.append(Settings.edgesTakeKeyboard(context) ? ", with keyboard\n" : ", mouse only\n");

    text.append("\nDevices\n");
    List<DeviceInfo> devices = FollowService.devices();
    List<String> mice = FollowService.mice();
    for (DeviceInfo device : devices)
    {
      text.append("  ").append(device.isKeyboard() ? "Keyboard " : "Mouse ").append(device.name())
        .append(" (").append(device.shortAddress()).append("): ").append(device.state());
      String follower = device.isKeyboard() ? Settings.follower(context, device.address(), mice) : null;
      if (device.isKeyboard())
      {
        text.append(", followed by ").append(devices.stream()
          .filter(other -> other.address().equals(follower))
          .map(other -> other.name() + " (" + other.shortAddress() + ")")
          .findFirst().orElse("none"));
      }
      text.append('\n');
    }
    return text.append("\nLog\n").append(ActivityLog.tail(LOG_LINES)).append('\n').toString();
  }

  static boolean hasPermission(Context context)
  {
    return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
  }

  static boolean isExempt(Context context)
  {
    return context.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(context.getPackageName());
  }

  static String version(Context context)
  {
    try
    {
      return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
    }
    catch (PackageManager.NameNotFoundException error)
    {
      return "?";
    }
  }

  private static void line(StringBuilder text, String label, String value)
  {
    text.append(label).append(": ").append(value).append('\n');
  }
}
