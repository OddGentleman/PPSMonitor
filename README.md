<p align="center"><strong>English</strong> · <a href="README.uk.md">Українська</a></p>

<h1 align="center">PPS Monitor for BLUETTI</h1>

See how long your **BLUETTI** power station can keep the lights on. Watch the battery on an Android phone, an Android TV or a Samsung TV. See the planned outage schedule for your area, and get notified when grid power goes out or comes back.

**[Android guide](docs/android.md)** · [ESP32 setup](docs/installation.md) · [Samsung TV](docs/samsung-tv.md) · [TV notifications](docs/notifications.md) · [OTA updates](docs/ota.md)

![TV dashboard with battery, load, outage schedule and power chart](docs/images/tv-dashboard.png)

## What the app does

- **Live station readings:** battery charge, input and output power, and the estimated runtime, updated every second. On grid power, the runtime shows how long the battery would last at the current load if the grid went out.
- **Planned outage schedule** for Ivano-Frankivsk (Prykarpattiaoblenergo) for your queue, `4.2` by default. It shows today and tomorrow once published, with the current status and the next outage.
- **24-hour power history:** the peak output for each minute, with zoom and pan.
- **Notifications (Android):**
  - Grid power lost or restored.
  - Low battery, at levels you choose, such as `30, 15, 5` %.
  - A reminder 15, 30 or 60 minutes before a planned outage.
  - Tomorrow's schedule published, or the schedule changed.
  - Lost connection to the station.
- **Background updates (Android):** a continuous link, or a reading every 5, 10 or 15 minutes while the phone sleeps.
- **Phone or TV:** one Android APK detects whether it runs on a phone or a TV and switches between a touch layout and a remote-control layout.
- **Read only:** the app never switches outputs or changes station settings.

<img src="docs/images/android-phone.png" alt="Android phone layout with battery, schedule and a zoomable power chart" width="300">

*Screenshots use sample data. The interface is in Ukrainian.*

## How it works

**BLUETTI → Bluetooth LE → Android**, with no extra hardware, or **BLUETTI → Bluetooth LE → ESP32 → Wi-Fi → phone or TV**.

The Android app can read the station itself within Bluetooth range. An optional ESP32 reads the station all the time and serves a local dashboard. Samsung TVs need the ESP32.

## Setup

### Android (phone, tablet, Android TV, Google TV)

The device needs Android 8 or later. To build the app you need Windows with PowerShell 7, Python 3.11, and Android Studio (or a JDK 17+ and the Android SDK with `ANDROID_HOME` set). Install `adb` to install from the computer. See the [Android guide](docs/android.md) for details.

1. Clone the repository. Prepare Python as in [Prepare the tools](docs/installation.md#prepare-the-tools-and-ota-key), up to the dependency install. Then run the installer from the repository root:

   ```powershell
   .\install.ps1
   ```

2. Choose **1 · Android**. The script builds the APK and installs it over USB, or over the network for a TV. Without `adb`, copy `%LOCALAPPDATA%\PPSMonitor\android\PPSMonitor.apk` to the device and open it.
3. On first launch the settings open. Later, tap **Settings** on a phone, or press **Menu** or hold **OK** on a TV remote.
   1. **BLUETTI station:** tap **Find station** and choose yours. Close the official BLUETTI app first, because the station accepts one Bluetooth connection.
   2. **ESP32 address** (optional): the LAN address of your ESP32, if you have one.
   3. **Outage queue:** see [Change the outage queue](#change-the-outage-queue).
   4. **Notifications:** turn on background monitoring and allow notifications. Enter the battery levels, the reminder time and the other alerts you want.
   5. **Background updates:** choose **Continuous**, or every **5, 10 or 15 minutes**. Then tap **Don't restrict background work**. If the **Allow exact alarms** button appears, tap it too.
   6. Tap **Save**. **Test notification** shows a sample alert.

> [!TIP]
> Some phones (Xiaomi, Samsung, Huawei and others) stop background apps on their own. In the phone's battery settings, set the app to *Unrestricted* so updates continue while the phone is locked.

### Samsung TV and ESP32

1. Set up the ESP32 with the [ESP32 guide](docs/installation.md).
2. Run `.\install.ps1`, choose **2 · Samsung TV**, and enter the ESP32 address and your outage queue (press Enter for `4.2`).
3. Sign and install the app as described in the [Samsung TV guide](docs/samsung-tv.md). For alerts over video, see [TV notifications](docs/notifications.md).

## Change the outage queue

The schedule follows Prykarpattiaoblenergo's queues, such as `1.1` or `4.2`. Look up yours by address on [svitlo.oe.if.ua](https://svitlo.oe.if.ua/).

- **Android:** open **Settings**, enter the queue under **Outage queue (Ivano-Frankivsk)** and tap **Save**. The dashboard and the reminders switch at once. Leave the field empty to hide the schedule.
- **Samsung TV:** rebuild and reinstall with the new queue, either through `.\install.ps1` or directly:

  ```powershell
  .\tv\build.ps1 -MonitorIP 192.0.2.42 -Group 1.1
  .\alerts\build.ps1 -MonitorIP 192.0.2.42 -Group 1.1   # only for the TV notification overlay
  ```

  Replace `192.0.2.42` with your ESP32 address.

## Change the city

The app supports **Ivano-Frankivsk only**. Each regional utility publishes its schedule on its own site and in its own format, so another city needs a small code change. The schedule always comes down to a list of outage periods per day for one queue or group.

| Part | File | What to change |
| --- | --- | --- |
| Android: download and alerts | `OutageSchedule.kt` in [android/…/ppsmonitor](android/app/src/main/java/ua/ppsmonitor/) | `URL` and `parse()`: turn the utility's answer into days with outage periods. `validGroup()`: the group format. |
| Android: settings labels | [strings.xml](android/app/src/main/res/values/strings.xml) | `settings_group`, `settings_group_hint` and `error_group` |
| Dashboard pages | [schedule.js.in](tv/schedule.js.in) | `parse()`: read the same answer in the browser |
| City name on screen | [schedule.html.in](tv/schedule.html.in) | `Івано-Франківськ · Черга` |
| Samsung TV source | [prepare.py](tv/prepare.py), [config.xml.in](tv/config.xml.in) | The `TIZEN_SCHEDULE` URL, the `QUEUE` pattern and the allowed `<access origin>` |
| Samsung TV overlay | [CardData.cs](alerts/CardData.cs), [LiveCard.cs](alerts/LiveCard.cs) | `OutageSchedule.Days()` and `Row()`, and `HoursUrl` |
| Group check in scripts | [install.ps1](install.ps1), [tv/build.ps1](tv/build.ps1), [alerts/build.ps1](alerts/build.ps1) | The group prompt and `ValidatePattern` |

The Android app downloads the schedule itself and serves it to its pages as `/schedule`, always in the Ivano-Frankivsk JSON form:

```json
[{"eventDate": "15.12.2030", "scheduleApprovedSince": "15.12.2030 18:00",
  "queues": {"4.2": [{"from": "10:30", "to": "12:30"}, {"from": "18:30", "to": "20:30"}]}}]
```

So for a new city on Android it is enough to make `OutageSchedule.parse()` read the new source and to change the labels. `pageJson()` already hands the pages this form. An earlier version of this repository supported Chernivtsi (oblenergo.cv.ua) with an HTML parser; see the Git history for an example.

After a change, run the tests from the repository root:

```powershell
.\tests\test.ps1
.\.venv\Scripts\python.exe tests\tv.py
node tests\schedule.cjs   # needs Playwright and Chromium
.\android\build.ps1       # builds the APK and runs the Android unit tests
```

## Supported stations

| Protocol | Models | Grid detection |
| --- | --- | --- |
| v1 | AC200M, AC300, AC500, EP500, EP500P, EB3A | AC input voltage |
| v1 | AC200L, AC200PL | Input power only |
| v2 | AC180, AC180P, AC180T, AC70, AC70P, AC60, AC60P, EL30V2, EL100V2 | AC input voltage |
| v2 | AC2A, AC2P, AC50B, AP300, EL10, PR30V2, PR100V2, Handsfree | Input power only |
| Home | EP600, EP760, EP800, EP2000 | Grid voltage |

The station's Bluetooth name tells the app which model it is. Newer **encrypted** firmware, such as on the AC70P, is supported through a key exchange. Models marked *input power only* show readings but cannot detect an outage. See [supported stations](docs/installation.md#supported-stations).

---

Based on [FossibotMonitor](https://github.com/andpzk/FossibotMonitor) by [@andpzk](https://github.com/andpzk) · [MIT License](LICENSE) · [Contributing and credits](CONTRIBUTING.md)
