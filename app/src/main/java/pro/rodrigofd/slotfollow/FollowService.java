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

  /** How often to check that the mouse has left, and how long to keep trying. */
  private static final long RETRY_MS = 300;
  /** Also covers a mouse that was asleep: it is sent on if it wakes up here within this time. */
  private static final long GIVE_UP_MS = 60_000;

  private static volatile boolean running;
  private static volatile FollowService instance;
  private static volatile List<DeviceInfo> devices = List.of();

  private final Map<String, HidppPeer> keyboards = new TreeMap<>();
  private final Map<String, HidppPeer> mice = new TreeMap<>();
  private HandlerThread thread;
  private Handler handler;

  // The switch in progress, if follower is not null.
  private HidppPeer leader;
  private HidppPeer follower;
  private int target;
  private long deadline;

  private final Runnable push = this::pushFollower;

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
        if (entry.getValue() == follower)
        {
          finishSwitch();
        }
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
    finishSwitch();
    ActivityLog.add(edge + " border: leaving for slot " + slot);
    follow(null, mouse, slot - 1);
    if (Settings.edgesTakeKeyboard(this))
    {
      keyboards.forEach((address, keyboard) ->
      {
        boolean isLinked = mouse.device.getAddress().equals(Settings.follower(this, address, mice()));
        if (isLinked && keyboard.switchTo(slot - 1))
        {
          ActivityLog.add(keyboard.name + ": sent to slot " + slot);
        }
      });
    }
  }

  private void follow(HidppPeer newLeader, HidppPeer newFollower, int toHost)
  {
    leader = newLeader;
    follower = newFollower;
    target = toHost;
    deadline = SystemClock.elapsedRealtime() + GIVE_UP_MS;
    pushFollower();
  }

  @Override
  public void onLeaving(HidppPeer peer, int toHost)
  {
    if (keyboards.containsValue(peer))
    {
      finishSwitch();
      String address = Settings.follower(this, peer.device.getAddress(), mice());
      HidppPeer mouse = address == null ? null : mice.get(address);
      if (mouse != null)
      {
        follow(peer, mouse, toHost);
      }
    }
    ActivityLog.add(peer.name + ": leaves for slot " + (toHost + 1)
      + (follower == null ? ", no mouse follows it" : ""));
  }

  @Override
  public void onStateChanged(HidppPeer peer)
  {
    if (peer == leader && peer.isReady())
    {
      // The keyboard is back, so a mouse arriving now is meant to stay.
      finishSwitch();
    }
    else if (peer == follower && peer.isReady())
    {
      pushFollower();
    }
    else if (peer == follower && !peer.isConnected())
    {
      ActivityLog.add(peer.name + ": followed to slot " + (target + 1));
      finishSwitch();
    }
    publish();
  }

  private void pushFollower()
  {
    handler.removeCallbacks(push);
    if (follower == null)
    {
      return;
    }
    if (SystemClock.elapsedRealtime() > deadline)
    {
      ActivityLog.add(follower.name + ": gave up sending it to slot " + (target + 1));
      finishSwitch();
      return;
    }
    if (follower.switchTo(target))
    {
      ActivityLog.add(follower.name + ": sent to slot " + (target + 1));
    }
    handler.postDelayed(push, RETRY_MS);
  }

  private void finishSwitch()
  {
    leader = null;
    follower = null;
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
