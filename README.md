<p align="center"><strong>English</strong> · <a href="README.uk.md">Українська</a></p>

<h1 align="center">FOSSiBOT Monitor</h1>

<p align="center">
  <strong>See how long your F3600 Pro can keep the lights on.</strong><br>
  Check battery life on a Samsung TV and get power alerts while your video keeps playing.
</p>

<p align="center">
  <a href="#power-history">Power history</a> ·
  <a href="#power-alerts">Power alerts</a> ·
  <a href="#esp32-setup">ESP32 setup</a> ·
  <a href="#samsung-tv">Samsung TV</a> ·
  <a href="#firmware-updates">OTA updates</a> ·
  <a href="LICENSE">MIT</a>
</p>

![Samsung TV dashboard showing 65% battery, a 270 W load, a two-day outage schedule and a 24-hour power chart](docs/images/tv-dashboard.png)

*TV dashboard with simulated readings. The interface is in Ukrainian. The green and red bars show scheduled periods with and without grid power. Amber stripes mark possible restoration.*

An **ESP32** reads the FOSSiBOT F3600 Pro over Bluetooth LE and serves a dashboard on your local Wi-Fi. Open it in a browser or install the Samsung Tizen app to see the [Chernivtsi outage schedule](https://oblenergo.cv.ua/shutdowns/) alongside the readings. The ESP32 only reads station data. It cannot switch the station’s outputs.

## Power history

Open the TV app to see the **last 24 hours** of output power below the outage schedule. In this example, the station is supplying 270 W now, but the yellow marker shows a brief **1,960 W peak at 12:15:36**. Press **↑** twice to see the hour around that peak.

![One-hour view of simulated output power with a 1,960 W peak marked in yellow at 12:15:36](docs/images/power-history.png)

| Remote | Action |
| --- | --- |
| **↑** | Zoom in on the highest reading in view. Each press narrows the window from 24 h to 6 h, 1 h and finally 15 min. |
| **↓** | Zoom out one level. |
| **← / →** | When zoomed in, move back or forward by half the visible time range. |

The Alerts firmware samples output once a second by default, even with the TV off. It keeps the highest reading for each minute and the time it first occurred. The TV uses its clock to display the peak time. Missing minutes leave gaps. Restarting the ESP32 clears the history stored in RAM.

## Power alerts

On a compatible TV, a card appears in the upper-right corner for **30 seconds**. It refreshes station readings every second while the video continues.

| Power lost · Світла нема | Power restored · Світло є |
| :---: | :---: |
| ![Outage card showing 65% charge, 850 W output and a scheduled return at 18:00](docs/images/power-outage.png) | ![Restoration card showing 39.3% charge, 171 W input and the next scheduled outage from 06:00 to 08:00](docs/images/power-restored.png) |

The two cards above are previews with sample data. The first shows **2 h 40 min of battery life** at the current load and **1 h 25 min until the scheduled return**. When power returns, the card shows input power and the next planned outage, if published.

The ESP32 detects changes at the station’s AC input, so an unscheduled outage can also trigger an alert. The schedule provides an estimate. A lost Bluetooth connection alone never triggers a power alert.

## Choose your setup

| What you want | What to build |
| --- | --- |
| Battery, watts and runtime in a browser | [Base firmware](src/) on an ESP32 |
| A full-screen TV dashboard and Smart Hub tile | Add the [Tizen web app](tv/) and a Samsung signing profile |
| [24-hour power history](#power-history) | [Alerts firmware](#alerts-firmware) 0.8.0 and the TV web app 0.4.0 |
| Notifications over video, even with the dashboard closed | Use the Alerts firmware and [Tizen .NET app](alerts/) with a Partner profile |

The dashboard polls once a second. After the last viewer leaves, the base firmware stops regular polling after about 10 seconds. Smart Hub may cache its tile preview. Open the app for live readings.

## ESP32 setup

Use Windows, PowerShell 7, Python 3.11 and an ESP32 compatible with the PlatformIO `esp32dev` target. Run the commands from the repository root in the same PowerShell session.

```powershell
py -3.11 -m venv .venv
$python = ".\.venv\Scripts\python.exe"
& $python -m pip install -r requirements.lock
& $python tools/ota.py init
.\build.ps1
& $python tools/ota.py check
```

1. **Install the firmware over USB.** The build puts the base images in `dist/`. The check runs locally. Before flashing, confirm the board, port and partition layout, and back up the existing flash. For history or notifications, build the [Alerts firmware](#alerts-firmware) before flashing.
2. **Pair the station.** Open a serial terminal at 115200 baud. Identify your station in the scan and send `bind <BLE_MAC> <type>` with the colon-separated address and type `0` or `1` from that entry. Use `unbind` to clear the pairing.
3. **Connect Wi-Fi.** Close the terminal. With one CH340 adapter connected, run `WiFi.cmd` and enter the credentials locally. Reopen the terminal and send `ip`. Open the reported address in a browser on the same network.

> [!IMPORTANT]
> The dashboard, diagnostics and `/power-history` endpoint use HTTP without a login. Keep them on a trusted LAN. The ESP32, TV and router need power during an outage for the overlay to work.

## Samsung TV

Set `TIZEN_STUDIO` to your Tizen Studio directory with the TV SDK installed. Reserve stable LAN addresses for the ESP32 and TV. The TV fetches the schedule online. Use your utility group number for both TV apps.

```powershell
$esp = Read-Host "ESP32 IPv4"
$group = [int](Read-Host "Outage group")
.\tv\build.ps1 -MonitorIP $esp -Group $group
```

Append `-Sign -Profile <profile>` with your own Samsung signing profile to build a signed package. Install the `.wgt` with Tizen Studio, then pin FOSSiBOT to Home. **OK** refreshes the dashboard. **Back** exits.

### Alerts firmware

For power history, build the following firmware and install the web app above. This build requires a TV address and a local notification key even if you skip the overlay.

```powershell
$tv = Read-Host "TV IPv4"
& $python tools/alert.py init
.\build.ps1 -Alerts -TvIP $tv
& $python tools/ota.py check --alerts
```

Install the firmware from `.pio/dist-alerts/` over USB or use [signed OTA](#firmware-updates). For history alone, you can stop here.

### Video overlay

The overlay needs .NET SDK 8, a Samsung Partner signing profile and a TV that permits `window.priority.set`. Support varies by model. Build both components on the same computer so they share a local notification key.

```powershell
.\alerts\build.ps1 -MonitorIP $esp -Group $group
```

Add `-Sign -Profile <profile>` to the last command to sign the TV app. Install the `.tpk` with Tizen Studio and launch it. Try a simulated outage without disconnecting power.

```powershell
& $python tools/alert.py demo --host $tv
```

## Firmware updates

OTA requires an ESP32 already running firmware with the matching verification key. Use the board’s **Wi-Fi STA MAC** here. The BLE address above belongs to the station.

```powershell
$sta = Read-Host "ESP32 Wi-Fi STA MAC with colons"
& $python tools/ota.py status --host $esp
# This installs the checked Alerts image and reboots the board.
& $python tools/ota.py install --host $esp --device $sta --alerts
```

Omit `--alerts` for the base build. Keep the original keys in `%LOCALAPPDATA%\FossibotMonitorCommunity\keys`. Windows DPAPI protects the OTA signing key. Keep firmware binaries, TV packages, backups, certificates and serial logs private. They can contain secrets or device addresses.

<details>
<summary><strong>Local tests and contribution checks</strong></summary>

The tests use simulated data. Install Node.js for the interface tests and .NET 8 for the cards.

```powershell
.\tests\test.ps1
& $python tests/ota.py
& $python tests/tv.py
& $python tv/prepare.py 192.0.2.42 7
node tests/reception.cjs
dotnet run --project tests/Cards.csproj
```

Run `node tests/schedule.cjs` and `node tests/power.cjs` with Playwright and Chromium. You can set `TV_CHROME` to the browser executable.

Enable the local hook with `git config --local core.hooksPath .githooks`. Run `python tools/check_public.py` and review `git diff --cached` before committing. New files require entries in both `.gitignore` and the checker. Review each image and pin its SHA-256 in `ASSETS`. Check your Git author name and email separately.

</details>

## Credits and license

Created by [@andpzk](https://github.com/andpzk) · [MIT License](LICENSE)

Protocol references include [ESP-FBot](https://github.com/Ylianst/ESP-FBot/tree/742fbb9), [fossibot-ha](https://github.com/ldiogoz/fossibot-ha/tree/d700d22) and [fossibot-bluetooth](https://github.com/dandwhelan/fossibot-bluetooth/tree/de9a6c7).

The overlay adapts window handling from [Tizen Notifier](https://github.com/busycursor/tizen-notifier/tree/fbe9323) under its [MIT license](alerts/LICENSE-notifier.txt).
