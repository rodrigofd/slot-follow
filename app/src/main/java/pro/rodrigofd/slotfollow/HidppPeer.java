package pro.rodrigofd.slotfollow;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.os.Handler;
import java.util.UUID;

/**
 * One Logitech device, spoken to in HID++ 2.0 through Logitech's own GATT service.
 *
 * Android hides the standard HID service (0x1812) from apps, but not this vendor one.
 * Packets are 18 bytes: feature index, (function << 4) | software id, 16 parameters.
 * Software id 0 marks an unsolicited event.
 *
 * The device sends replies and events only to the channel that last made a request. Android's
 * kernel driver (hid-logitech-hidpp) also talks HID++, over the hidden HID service, right after
 * each connection. So this class stays quiet until the kernel is done, then makes a request of its
 * own; otherwise the "leaving" event goes to the kernel and never arrives here.
 *
 * All callbacks run on the handler passed in, so there is no locking here.
 */
@SuppressLint("MissingPermission")
final class HidppPeer
{
  interface Listener
  {
    void onStateChanged(HidppPeer peer);

    /** The device is about to leave for another slot (zero-based). */
    void onLeaving(HidppPeer peer, int toHost);
  }

  private static final UUID SERVICE = UUID.fromString("00010000-0000-1000-8000-011f2000046d");
  private static final UUID CHARACTERISTIC = UUID.fromString("00010001-0000-1000-8000-011f2000046d");
  private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

  private static final int PACKET_LENGTH = 18;
  private static final int SOFTWARE_ID = 0x05;
  private static final int ROOT_INDEX = 0x00;
  private static final int GET_FEATURE = 0;
  private static final int CHANGE_HOST_FEATURE = 0x1814;
  private static final int GET_HOST_INFO = 0;
  private static final int SET_CURRENT_HOST = 1;

  private static final int QUERY_ATTEMPTS = 5;
  private static final long QUERY_RETRY_MS = 1500;
  /** The kernel needs about a second after connecting. The later claims are for when it was slow. */
  private static final long[] CLAIM_DELAYS_MS = {2500, 8000, 15_000, 30_000};
  /** The kernel gives up on a lost reply after 5 s and then starts over, taking about a second. */
  private static final long KERNEL_RETRY_MS = 7000;

  final String name;
  final BluetoothDevice device;

  private final Handler handler;
  private final Listener listener;
  private final boolean wantsEvents;
  private final BluetoothGatt gatt;
  private BluetoothGattCharacteristic characteristic;
  private boolean connected;
  private boolean subscribed;
  private boolean listening;
  private boolean closed;
  private boolean unsupported;
  private int changeHostIndex;
  private int currentHost = -1;
  private int queryAttempts;

  private final Runnable query = this::sendQuery;
  private final Runnable claim = this::startQuery;

  /** @param wantsEvents whether onLeaving matters, so the event channel has to be claimed */
  HidppPeer(Context context, BluetoothDevice device, boolean wantsEvents, Handler handler, Listener listener)
  {
    this.device = device;
    this.handler = handler;
    this.wantsEvents = wantsEvents;
    this.listener = listener;
    this.name = device.getName() == null ? "Logitech device" : device.getName();
    // autoConnect: Android waits for the device in the controller, without polling or scanning here.
    gatt = device.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE,
      BluetoothDevice.PHY_LE_1M_MASK, handler);
  }

  /** Connected, subscribed, and the host-switch feature has been located. */
  boolean isReady()
  {
    return connected && subscribed && changeHostIndex != 0;
  }

  boolean isConnected()
  {
    return connected;
  }

  DeviceInfo.State state()
  {
    return unsupported ? DeviceInfo.State.UNSUPPORTED
      : !connected ? DeviceInfo.State.AWAY
      : isReady() && (listening || !wantsEvents) ? DeviceInfo.State.HERE
      : DeviceInfo.State.CONNECTING;
  }

  boolean switchTo(int host)
  {
    return isReady() && send(changeHostIndex, SET_CURRENT_HOST,
      BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE, host);
  }

  void close()
  {
    closed = true;
    stopRequests();
    if (gatt != null)
    {
      gatt.disconnect();
      gatt.close();
    }
  }

  private void reset()
  {
    connected = false;
    subscribed = false;
    listening = false;
    characteristic = null;
    currentHost = -1;
    stopRequests();
  }

  /** Finds the feature index first, then the current slot. Repeats until answered: a dozing mouse is slow. */
  private void sendQuery()
  {
    if (!connected || characteristic == null || currentHost >= 0 || queryAttempts++ >= QUERY_ATTEMPTS)
    {
      return;
    }
    if (changeHostIndex == 0)
    {
      send(ROOT_INDEX, GET_FEATURE, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
        CHANGE_HOST_FEATURE >> 8, CHANGE_HOST_FEATURE & 0xFF);
    }
    else
    {
      send(changeHostIndex, GET_HOST_INFO, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
    }
    handler.postDelayed(query, QUERY_RETRY_MS);
  }

  private void startQuery()
  {
    handler.removeCallbacks(query);
    currentHost = -1;
    queryAttempts = 0;
    sendQuery();
  }

  private void markUnsupported(String reason)
  {
    unsupported = true;
    ActivityLog.add(name + ": not supported, " + reason);
    close();
    listener.onStateChanged(this);
  }

  private void stopRequests()
  {
    handler.removeCallbacks(query);
    handler.removeCallbacks(claim);
  }

  private boolean send(int featureIndex, int function, int writeType, int... parameters)
  {
    byte[] packet = new byte[PACKET_LENGTH];
    packet[0] = (byte) featureIndex;
    packet[1] = (byte) (function << 4 | SOFTWARE_ID);
    for (int i = 0; i < parameters.length; i++)
    {
      packet[2 + i] = (byte) parameters[i];
    }
    ActivityLog.packet(name, ">", packet);
    int result = gatt.writeCharacteristic(characteristic, packet, writeType);
    if (result != BluetoothStatusCodes.SUCCESS)
    {
      ActivityLog.add(name + ": write refused (" + result + ")");
    }
    return result == BluetoothStatusCodes.SUCCESS;
  }

  private void onPacket(byte[] packet)
  {
    if (packet.length < 5)
    {
      return;
    }
    int featureIndex = packet[0] & 0xFF;
    int function = (packet[1] & 0xF0) >> 4;
    int softwareId = packet[1] & 0x0F;

    if (softwareId != 0 && softwareId != SOFTWARE_ID)
    {
      // A reply meant for the kernel: our request cut into its conversation. Go again after its retry.
      ActivityLog.add(name + ": kernel driver interrupted, claiming events again later");
      handler.postDelayed(claim, KERNEL_RETRY_MS);
    }
    else if (changeHostIndex != 0 && featureIndex == changeHostIndex && function == 0 && softwareId == 0)
    {
      // Event: from slot, to slot. It arrives some 40 ms before the link drops.
      listener.onLeaving(this, packet[3] & 0xFF);
    }
    else if (softwareId == SOFTWARE_ID && featureIndex == ROOT_INDEX && function == GET_FEATURE
      && changeHostIndex == 0)
    {
      changeHostIndex = packet[2] & 0xFF;
      if (changeHostIndex == 0)
      {
        markUnsupported("no host-switch feature");
        return;
      }
      ActivityLog.add(name + ": host-switch feature at index " + changeHostIndex + ", version " + packet[4]);
      listener.onStateChanged(this);
      startQuery();
    }
    else if (softwareId == SOFTWARE_ID && featureIndex == changeHostIndex && function == GET_HOST_INFO)
    {
      currentHost = packet[3] & 0xFF;
      handler.removeCallbacks(query);
      if (wantsEvents && !listening)
      {
        listening = true;
        ActivityLog.add(name + ": listening for slot changes, now on slot " + (currentHost + 1));
        listener.onStateChanged(this);
      }
    }
  }

  private final BluetoothGattCallback callback = new BluetoothGattCallback()
  {
    @Override
    public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState)
    {
      if (closed)
      {
        return;
      }
      if (connected || newState == BluetoothProfile.STATE_CONNECTED)
      {
        ActivityLog.add(name + (newState == BluetoothProfile.STATE_CONNECTED ? ": connected" : ": disconnected")
          + " (status " + status + ")");
      }
      reset();
      connected = newState == BluetoothProfile.STATE_CONNECTED;
      if (connected)
      {
        gatt.discoverServices();
      }
      else
      {
        // Wait for it to come back to this slot.
        gatt.connect();
      }
      listener.onStateChanged(HidppPeer.this);
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt gatt, int status)
    {
      BluetoothGattService service = gatt.getService(SERVICE);
      characteristic = service == null ? null : service.getCharacteristic(CHARACTERISTIC);
      BluetoothGattDescriptor cccd = characteristic == null ? null : characteristic.getDescriptor(CCCD);
      if (cccd == null)
      {
        if (status == BluetoothGatt.GATT_SUCCESS)
        {
          markUnsupported("no Logitech service");
        }
        else
        {
          ActivityLog.add(name + ": reading its services failed (status " + status + ")");
        }
        return;
      }
      gatt.setCharacteristicNotification(characteristic, true);
      gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status)
    {
      if (status != BluetoothGatt.GATT_SUCCESS)
      {
        ActivityLog.add(name + ": subscribing failed (status " + status + ")");
        return;
      }
      subscribed = true;
      if (wantsEvents)
      {
        for (long delay : CLAIM_DELAYS_MS)
        {
          handler.postDelayed(claim, delay);
        }
      }
      else if (changeHostIndex == 0)
      {
        // Once is enough: the feature index does not change, and switching needs nothing else.
        handler.postDelayed(claim, CLAIM_DELAYS_MS[0]);
      }
      listener.onStateChanged(HidppPeer.this);
    }

    @Override
    public void onServiceChanged(BluetoothGatt gatt)
    {
      gatt.discoverServices();
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic source, byte[] value)
    {
      if (!closed)
      {
        onPacket(value);
        ActivityLog.packet(name, "<", value);
      }
    }
  };
}
