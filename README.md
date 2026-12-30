<div align="center">

<img src="docs/icon.png" width="128" alt="">

# Slot Follow

**Press Easy-Switch on your Logitech keyboard, and your mouse comes along. Now on Android too.**

[![MIT license](https://img.shields.io/badge/license-MIT-5B2BE0)](LICENSE)
![Android 13+](https://img.shields.io/badge/Android-13%2B-12B5C9)
![No root](https://img.shields.io/badge/root-not%20needed-FF6A6A)

<img src="docs/screenshot.png" width="600" alt="The app, showing a keyboard and the mouse that follows it">

</div>

## Why

Logi Options+ can make a mouse follow its keyboard between computers, but there is no such thing for Android. Switch
your keyboard away from a tablet or phone and the mouse stays behind, so you have to turn it over and press the button
underneath. Slot Follow sends it along for you.

## Features

- **Choose the pair.** Pick which mouse follows each keyboard, or none.
- **Switch from the border.** Hold Left Ctrl and push the mouse against a border of the display, and both devices jump
  to the slot you chose for that border. Works on Android and, with the [Windows app](#windows-app), on your computers.
- **Fast.** The mouse is told where to go before the keyboard has even disconnected.
- **Quiet.** It waits for Bluetooth events instead of scanning, and starts by itself after a reboot.
- **Private.** No root, no account, no internet permission, and no access to what you type.

## Requirements

- Android 13 or later.
- A Logitech keyboard and mouse with Easy-Switch, both paired with the Android device over **Bluetooth**, not through
  a Logi Bolt or Unifying receiver.
- Each computer on the **same slot number** on both. The app sends the mouse to the slot number the keyboard goes to.

| Tested | Device |
|---|---|
| Keyboard | MX Keys S |
| Mouse | MX Master 4 |
| Android | Lenovo Idea Tab Plus, Android 17 |

Other devices that speak Logitech's HID++ 2.0 over Bluetooth should work. If you try one, please open an issue and say
how it went.

## Install

There are no ready-made downloads yet. To build it you need JDK 17 to 23 and the Android SDK:

```shell
git clone https://github.com/rodrigofd/slot-follow.git
cd slot-follow
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

On Windows, `.\deploy.ps1 <device>` builds it, installs it and grants the permissions in one go.

Then open the app, allow *Nearby devices*, and tap *Keep running* so that Android does not stop it. A mouse that is the
only one paired is chosen for you.

## Switching from the border

Under **Borders**, choose a slot for each border that should lead somewhere. For example, with a tablet standing below
the main display of a computer:

| Device | Border | Slot |
|---|---|---|
| Computer, slot 1 | Bottom | 3 |
| Tablet, slot 3 | Top | 1 |

Then hold **Left Ctrl** and push the mouse against that border.

On Android, the app asks you to turn on *Slot Follow borders* under Accessibility. Only an accessibility service may
notice the mouse at the very edge of the screen, above the status bar. It asks for no other accessibility rights, so it
cannot read your screen or what you type. If you do not use borders, leave it off.

### Windows app

The Windows app does the borders for a computer whose keyboard and mouse are connected through a **Logi Bolt or
Unifying receiver**. It lives in the tray and works next to Logi Options+. It reacts only to Logitech mice, and to the
main display.

To build and install it you need the [.NET SDK](https://dotnet.microsoft.com/download), version 10 or later:

```powershell
.\windows\install.ps1
```

## Limits

- **It does not check who is listening.** If the device behind a border is off, your mouse and keyboard still go there.
  Use their Easy-Switch buttons to come back.
- **On Windows, borders do nothing while a program running as administrator has the focus.** Windows hides the mouse from
  ordinary programs then.
- **On its own, the Android app cannot bring the mouse back.** The computer you are leaving has to send it. Logi Options+
  or the Windows app can.
- **It needs about 3 seconds** after the keyboard connects. Switch away sooner and the mouse may stay behind.

## Reporting a problem

1. Turn on **Detailed log** in the app.
2. Repeat what went wrong.
3. Tap **Share report** and paste the text into an [issue](https://github.com/rodrigofd/slot-follow/issues).

The report contains your device model, Android version, the names of your paired keyboards and mice, and the log.
Bluetooth addresses are shortened.

## How it works

For following, the app listens to the keyboard. Just before it disconnects, the keyboard announces which slot it is going to. The app hears that over Logitech's own
Bluetooth service and tells the mouse to go to the same slot.

The details are in [docs/PROTOCOL.md](docs/PROTOCOL.md), including a trap worth knowing if you write HID++ software for
Android: the kernel driver competes for the keyboard's events.

## Credits

- [logifollow](https://github.com/akachun/logifollow) worked out the Bluetooth service and packet format.
- [Solaar](https://github.com/pwr-Solaar/Solaar) documents the HID++ features.

Released under the [MIT License](LICENSE). Not affiliated with or endorsed by Logitech. Logitech, Logi, Easy-Switch and
MX are trademarks of Logitech.
