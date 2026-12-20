[Home](../README.md) · [Українська](android.uk.md)

# Android app

One APK for phones, tablets, Android TV and Google TV. It needs Android 8 or later.

| On a phone or tablet | On a TV |
| --- | --- |
| Touch layout that scrolls. Buttons zoom and move the power chart. | The same 16:9 layout as the Samsung app, driven by the remote. |
| Power alerts are notifications. | Power alerts appear as a card over video. |

The app picks the layout from the device type. You can override it in **Settings → Interface**.

## Choose a data source

| Source | Needs | Notes |
| --- | --- | --- |
| **ESP32** | The [ESP32 setup](installation.md) on the same Wi-Fi | Use the **Alerts** firmware for 24-hour history that records while no app is open. |
| **Bluetooth** | The station within Bluetooth range of the device | No ESP32 required. History is kept only while the app or the alert service runs. |
| **Auto** (default) | Either or both | Uses the ESP32 and switches to Bluetooth for a minute after three failed requests. |

A station keeps only one Bluetooth connection. Close the BLUETTI app on other phones before you pair, and don't read the same station directly from several devices. With an ESP32, the ESP32 holds that connection and every phone or TV reads it over Wi-Fi.

## Build and install

You need Windows, PowerShell 7 and Android Studio with its SDK, or a JDK 17+ and the Android SDK with `ANDROID_HOME` set. Follow [Prepare the tools](installation.md#prepare-the-tools-and-ota-key) through the dependency install. The OTA key is only needed for the ESP32.

From the repository root:

```powershell
.\install.ps1 -Target Android
```

The script builds the APK, runs the unit tests and offers to install it:

- **Phone or tablet:** turn on USB debugging and connect it by USB.
- **Android TV:** turn on *Developer options → Network debugging* (or *ADB debugging*) and enter the TV address. Accept the prompt on the TV. On a TV, the script also allows the alert card to appear over other apps, because Google TV hides that setting.

Without `adb`, copy `%LOCALAPPDATA%\PPSMonitor\android\PPSMonitor.apk` to the device and open it there. To build only, run `.\android\build.ps1`.

The APK is signed with this computer's Android debug key. Build updates on the same computer, or Android refuses to install them over the old version.

## Set up the app

The settings open on first launch. Later, tap **Settings** on a phone, or press **Menu** or hold **OK** on the TV remote.

1. **ESP32 address:** the LAN address from the [ESP32 setup](installation.md), if you have one.
2. **BLUETTI station:** tap **Find station**, then choose your station. Android asks for Bluetooth permission.
3. **Outage queue (Ivano-Frankivsk):** `4.2` by default. Leave it empty to hide the schedule.
4. **Notifications:** turn on background monitoring and allow notifications. **Test notification** shows a sample.
5. **Background updates:** **Continuous**, or every 5, 10 or 15 minutes. Then tap **Don't restrict background work**.

## Remote and touch controls

| TV remote | Phone | Action |
| --- | --- | --- |
| **OK** | **Refresh** | Refresh readings, schedule and history |
| **↑ / ↓** | **+ / −** | Zoom the power chart in or out |
| **← / →** | **‹ / ›** | Move back or forward when zoomed in |
| **Menu**, or hold **OK** | **Settings** | Open the settings |
| **Back** | Back | Exit |

## Alerts

With background monitoring on, a small service keeps running, even after a reboot. It reads the ESP32, or the station over Bluetooth. Android shows a persistent notification while the service runs, for example **🔋 73% · ⚡ ON · 🔄 5 хв**: the last charge, grid power by the schedule (**ON** or **OFF**) and the update interval. Its time is the last reading. It can announce:

- **Grid power lost or restored**, always.
- **Low battery:** each level you enter, such as `30, 15, 5`, once on the way down. A level repeats only after the charge rises 5 % above it.
- **Planned outage** 15, 30 or 60 minutes ahead, with the charge and the estimated runtime.
- **Schedule for tomorrow published, or the schedule changed** for your queue.
- **Lost connection** when no reading arrives for 3 minutes, or for two missed periodic updates.

The schedule comes from the service behind [svitlo.oe.if.ua](https://svitlo.oe.if.ua/), at most every 15 minutes.

### Turn off until next launch

When there are no outages, tap **Вимкнути до наступного запуску** (*Turn off until next launch*) in the settings or on the persistent notification. Monitoring, Bluetooth, updates and alarms stop, also after a reboot. Everything starts again when you open the app from its icon. Your settings are kept.

### Background updates

| Setting | How it works | Battery use |
| --- | --- | --- |
| **Continuous** | Keeps the phone awake for a reading every 5 seconds. Alerts arrive within seconds. | Highest |
| **Every 5, 10 or 15 minutes** | The phone sleeps. An alarm wakes it for one reading, then it sleeps again. | Low |

Android may delay inexact alarms to about 10 minutes in deep sleep. If the settings show **Allow exact alarms**, tap it to keep the interval. Some phones (Xiaomi, Samsung, Huawei and others) also stop background apps on their own. Tap **Don't restrict background work**, and in the phone's battery settings set the app to *Unrestricted* or *No restrictions*.

An alert needs two readings, 2 seconds apart, that agree on the new state. A lost connection never counts as an outage. Models without a voltage reading [cannot detect an outage](installation.md#supported-stations).

## Share readings on the network

Without an ESP32, only one device can hold the Bluetooth link to the station. Turn on **Ділитися даними станції з іншими пристроями** (*Share station data with other devices*) on that device, for example a spare phone that stays at home, and other devices can read the station through it.

- It serves `http://<address>:8765/status` and `/power-history` in the same JSON format as the ESP32. The settings show this device's addresses.
- Another phone or TV with this app: enter `<address>:8765` as the **ESP32 address** and choose **ESP32 only**.
- A wall dashboard or a script on the same device: use `http://localhost:8765/status`.
- It is read only and answers only these two paths. It runs while background monitoring is on, so choose **Continuous** updates. While someone polls `/status`, readings speed up to one per second, as with the ESP32.
- Anyone on the same network, or on a VPN such as Tailscale, can read it. Turn it on only on networks you trust.
