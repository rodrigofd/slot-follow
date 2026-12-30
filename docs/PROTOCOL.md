# How it works

Measured on an MX Keys S and an MX Master 4, with Android 17 on a Lenovo tablet.

- `HidppPeer` talks HID++ 2.0 through Logitech's own GATT service (`00010000-0000-1000-8000-011f2000046d`). Android
  blocks apps from the standard HID service `0x1812`, but not from this one, so no root or Shizuku is needed.
- About 50 ms before the keyboard disconnects, it sends the event `[index of feature 0x1814, 0, from, to]` (zero-based).
- `FollowService` answers with `setCurrentHost(to)` to the mouse. It checks every 300 ms that the mouse has left, and
  keeps trying for 60 s in case the mouse was asleep.
- When a border is used, the keyboard is told to go in the same way, for up to 10 s. A single command is not enough: a
  keyboard has been seen to ignore one. Both apps log how many attempts it took.
- It is a foreground service, started at boot, after updates and when the app is opened. Connections use
  `autoConnect`, so nothing polls or scans.

## The trap: events go to whoever spoke last

The devices send replies and events only to the channel (HID or vendor GATT) that last made a request or subscribed.
The kernel driver `hid-logitech-hidpp` queries each device over the HID channel for about a second after it connects.
If the app asks first, two things go wrong: the kernel loses a reply, stalls for 5 s and starts over, and the "leaving"
event then goes to the kernel. So the app waits 2.5 s, then makes a request, and repeats it at 8, 15 and 30 s. A reply
with a foreign software id means it cut the kernel off, and it claims again 7 s later.

Consequence: leaving within about 3 s of arriving can leave the mouse behind.

Things that did **not** matter: 0x1814 cookies, key reporting through 0x1B04 (accepted, never used), a faster
connection interval.

## Noticing the border

**Android.** `EdgeService` lays a one-pixel strip along each border in use, while a mouse is connected. Hover events there
carry the relative movement, which keeps coming when the cursor cannot go further, and say whether Left Ctrl is held. The
strips are accessibility overlays because the status bar covers ordinary ones.

**Windows.** `EdgeWatcher` reads raw input, which gives the same: movement past the border, and the device it came from.
AltGr arrives as Left Ctrl + Right Alt on many layouts, so Right Alt cancels.

Both need a short push rather than a touch, and then pause for a second.

## Receivers

On Windows, `Receiver` talks to the Bolt or Unifying receiver over its two vendor channels (usage page `0xFF00`): 7-byte
reports with id `0x10` and 20-byte ones with id `0x11`. Paired devices are at index 1 to 6. The mouse is sent first, then
the keyboard. A keyboard that leaves with Left Ctrl down never reports its release, so `EdgeWatcher` releases it.
