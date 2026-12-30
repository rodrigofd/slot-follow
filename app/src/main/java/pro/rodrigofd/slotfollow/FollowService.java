package pro.rodrigofd.slotfollow;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** When a keyboard leaves this device for another Easy-Switch slot, sends its mouse to the same slot. */
@SuppressLint("MissingPermission")
public class FollowService extends Service implements HidppPeer.Listener
{
  private static final String CHANNEL = "status";
  private static final int NOTIFICATION = 1;

  // Standard Bluetooth class values that Android has no constants for.
  private static final int CLASS_KEYBOARD = 0x540;
  private static final int CLASS_POINTING = 0x580;

  /** How often to check that a device has left. */
  private static final long RETRY_MS = 300;
  /** Also covers a mouse that was asleep: it is sent on if it wakes up here within this time. */
  private static final long MOUSE_PATIENCE_MS = 60_000;
  /** A keyboard is awake, but has been seen to ignore the command. */
  private static final long KEYBOARD_PATIENCE_MS = 10_000;

  private static volatile boolean running;
  private static volatile FollowService instance;
  private static volatile List<DeviceInfo> devices = List.of();

  private final Map<String, HidppPeer> keyboards = new TreeMap<>();
  private final Map<String, HidppPeer> mice = new TreeMap<>();
  private HandlerThread thread;
  private Handler handler;

  /** Devices that should leave but are still here, as far as we know. */
  private final Map<HidppPeer, Departure> departures = new LinkedHashMap<>();
  /** The keyboard whose own switch started the departures, if any. */
  private HidppPeer leader;

  private final Runnable push = this::pushDepartures;

  private static final class Departure
  {
    /** Zero-based slot. */
    final int host;
    final long deadline;
    int attempts;

    Departure(int host, long deadline)
    {
      this.host = host;
      this.deadline = deadline;
    }
  }

  private final BroadcastReceiver bluetoothEvents = new BroadcastReceiver()
  {
    @Override
    public void onReceive(Context context, Intent intent)
    {
      syncPeers();
    }
  };

  static void start(Context context)
  {
    if (Report.hasPermission(context))
    {
      context.startForegroundService(new Intent(context, FollowService.class));
    }
  }

  static boolean isRunning()
  {
    return running;
  }

  static List<DeviceInfo> devices()
  {
    return devices;
  }

  /** Addresses of the mice that can follow a keyboard. */
  static List<String> mice()
  {
    return devices.stream()
      .filter(device -> !device.isKeyboard() && device.state() != DeviceInfo.State.UNSUPPORTED)
      .map(DeviceInfo::address)
      .collect(Collectors.toList());
  }

  static boolean hasMouseHere()
  {
    return devices.stream()
      .anyMatch(device -> !device.isKeyboard() && device.state() == DeviceInfo.State.HERE);
  }

  /**
   * Sends a mouse, and the keyboards it follows, to another slot.
   *
   * @param slot 1 to 3
   * @param mouseName what Android's input system calls the mouse that was pushed against the border
   */
  static void switchFrom(Edge edge, int slot, String mouseName)
  {
    FollowService service = instance;
    if (service != null)
    {
      service.handler.post(() -> service.leaveThrough(edge, slot, mouseName));
    }
  }

  @Override
  public void onCreate()
  {
    super.onCreate();
    ActivityLog.open(this);
    ActivityLog.add("Service started, version " + Report.version(this));
    getSystemService(NotificationManager.class).createNotificationChannel(
      new NotificationChannel(CHANNEL, getString(R.string.channel_status), NotificationManager.IMPORTANCE_MIN));
    startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);

    // The mouse must be told within some 40 ms, so this thread runs at raised priority.
    thread = new HandlerThread("hidpp", Process.THREAD_PRIORITY_URGENT_DISPLAY);
    thread.start();
    handler = new Handler(thread.getLooper());

    IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
    filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
    registerReceiver(bluetoothEvents, filter, null, handler, Context.RECEIVER_EXPORTED);
    handler.post(this::syncPeers);
    running = true;
    instance = this;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId)
  {
    return START_STICKY;
  }

  @Override
  public void onDestroy()
  {
    running = false;
    instance = null;
    unregisterReceiver(bluetoothEvents);
    handler.post(() ->
    {
      closeAll();
      publish();
      thread.quit();
    });
    ActivityLog.add("Service stopped");
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent)
  {
    return null;
  }

  /** adb shell dumpsys activity service pro.rodrigofd.slotfollow */
  @Override
  protected void dump(FileDescriptor fd, PrintWriter writer, String[] args)
  {
    writer.println(Report.create(this));
  }

  /** Matches the open connections to the paired keyboards and mice. */
  private void syncPeers()
  {
    BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
    if (adapter == null || !adapter.isEnabled())
    {
      closeAll();
      publish();
      return;
    }

    Set<String> bonded = new HashSet<>();
    for (BluetoothDevice device : adapter.getBondedDevices())
    {
      BluetoothClass type = device.getBluetoothClass();
      if (type == null || device.getType() == BluetoothDevice.DEVICE_TYPE_CLASSIC)
      {
        continue;
      }
      boolean isKeyboard = type.getDeviceClass() == CLASS_KEYBOARD;
      if (isKeyboard || type.getDeviceClass() == CLASS_POINTING)
      {
        bonded.add(device.getAddress());
        (isKeyboard ? keyboards : mice).computeIfAbsent(device.getAddress(),
          address -> new HidppPeer(this, device, isKeyboard, handler, this));
      }
    }
    closeMissing(keyboards, bonded);
    closeMissing(mice, bonded);
    publish();
  }

  private void closeMissing(Map<String, HidppPeer> group, Set<String> bonded)
  {
    group.entrySet().removeIf(entry ->
    {
      boolean missing = !bonded.contains(entry.getKey());
      if (missing)
      {
        departures.remove(entry.getValue());
        entry.getValue().close();
      }
      return missing;
    });
  }

  private void closeAll()
  {
    closeMissing(keyboards, Set.of());
    closeMissing(mice, Set.of());
  }

  private void leaveThrough(Edge edge, int slot, String mouseName)
  {
    List<HidppPeer> ready = mice.values().stream().filter(HidppPeer::isReady).collect(Collectors.toList());
    // As an input device, "MX Master 4" may be called "Logitech MX Master 4".
    HidppPeer mouse = ready.stream()
      .filter(peer -> mouseName.toLowerCase(Locale.ROOT).endsWith(peer.name.toLowerCase(Locale.ROOT)))
      .findFirst()
      .orElse(ready.size() == 1 ? ready.get(0) : null);
    if (mouse == null)
    {
      ActivityLog.add(edge + " border: " + mouseName + " cannot switch slots, or is not ready yet");
      return;
    }
    cancelDepartures();
    ActivityLog.add(edge + " border: leaving for slot " + slot);
    sendAway(mouse, slot - 1, MOUSE_PATIENCE_MS);
    if (Settings.edgesTakeKeyboard(this))
    {
      keyboards.forEach((address, keyboard) ->
      {
        if (keyboard.isReady() && mouse.device.getAddress().equals(Settings.follower(this, address, mice())))
        {
          sendAway(keyboard, slot - 1, KEYBOARD_PATIENCE_MS);
        }
      });
    }
    pushDepartures();
  }

  @Override
  public void onLeaving(HidppPeer peer, int toHost)
  {
    if (keyboards.containsValue(peer))
    {
      cancelDepartures();
      String address = Settings.follower(this, peer.device.getAddress(), mice());
      HidppPeer mouse = address == null ? null : mice.get(address);
      if (mouse != null)
      {
        leader = peer;
        sendAway(mouse, toHost, MOUSE_PATIENCE_MS);
        pushDepartures();
      }
    }
    ActivityLog.add(peer.name + ": leaves for slot " + (toHost + 1)
      + (departures.isEmpty() ? ", no mouse follows it" : ""));
  }

  @Override
  public void onStateChanged(HidppPeer peer)
  {
    if (peer == leader && peer.isReady())
    {
      // The keyboard is back, so a mouse arriving now is meant to stay.
      cancelDepartures();
    }
    else if (departures.containsKey(peer) && peer.isReady())
    {
      pushDepartures();
    }
    else if (departures.containsKey(peer) && !peer.isConnected())
    {
      Departure done = departures.remove(peer);
      ActivityLog.add(peer.name + ": left for slot " + (done.host + 1) + ", attempts: " + done.attempts);
    }
    publish();
  }

  private void sendAway(HidppPeer peer, int toHost, long patience)
  {
    departures.put(peer, new Departure(toHost, SystemClock.elapsedRealtime() + patience));
  }

  /** Tells every device that should leave to go, and again a little later, until it has left. */
  private void pushDepartures()
  {
    handler.removeCallbacks(push);
    departures.entrySet().removeIf(entry ->
    {
      HidppPeer peer = entry.getKey();
      Departure departure = entry.getValue();
      if (SystemClock.elapsedRealtime() > departure.deadline)
      {
        ActivityLog.add(peer.name + ": gave up sending it to slot " + (departure.host + 1)
          + " after " + departure.attempts + " attempts");
        return true;
      }
      if (peer.switchTo(departure.host) && departure.attempts++ == 0)
      {
        ActivityLog.add(peer.name + ": sent to slot " + (departure.host + 1));
      }
      return false;
    });
    if (!departures.isEmpty())
    {
      handler.postDelayed(push, RETRY_MS);
    }
  }

  private void cancelDepartures()
  {
    leader = null;
    departures.clear();
    handler.removeCallbacks(push);
  }

  /** Makes the current state visible to the screen and the notification. */
  private void publish()
  {
    List<DeviceInfo> now = new ArrayList<>();
    keyboards.forEach((address, peer) -> now.add(new DeviceInfo(address, peer.name, true, peer.state())));
    mice.forEach((address, peer) -> now.add(new DeviceInfo(address, peer.name, false, peer.state())));
    if (!now.equals(devices))
    {
      devices = List.copyOf(now);
      EdgeService.update();
      if (running)
      {
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
      }
    }
  }

  private Notification notification()
  {
    List<String> here = devices.stream()
      .filter(device -> device.state() == DeviceInfo.State.HERE)
      .map(DeviceInfo::name)
      .collect(Collectors.toList());
    PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
      PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_status)
      .setContentTitle(getString(R.string.app_name))
      .setContentText(here.isEmpty() ? getString(R.string.notification_waiting)
        : getString(R.string.notification_here, String.join(", ", here)))
      .setContentIntent(open)
      .setOngoing(true)
      .build();
  }
}
