<p align="center"><strong>English</strong> · <a href="README.uk.md">Українська</a></p>

<h1 align="center">FOSSiBOT Monitor</h1>

See how long your **F3600 Pro** can keep the lights on. Check the battery on a Samsung TV and get notified when grid power goes out or comes back, even while watching a video.

**[Get started](docs/installation.md)** · [Samsung TV](docs/samsung-tv.md) · [Notifications](docs/notifications.md) · [OTA updates](docs/ota.md)

![Samsung TV dashboard showing 65% battery, a 270 W load, a two-day outage schedule and a 24-hour power chart](docs/images/tv-dashboard.png)

## On the dashboard

- Battery charge, estimated runtime, input and output power, updated every second.
- [24-hour power history](docs/samsung-tv.md#power-history) with peak times and zoom from the TV remote.
- The [Chernivtsi outage schedule](https://oblenergo.cv.ua/shutdowns/) for your group, including tomorrow when available.

## Power alerts over video

A 30-second card shows battery life and the scheduled return time when available. When power returns, it shows input power and the next scheduled outage if available.

| Power lost · Світла нема | Power restored · Світло є |
| :---: | :---: |
| ![Outage card showing 65% charge, 850 W output and a scheduled return at 18:00](docs/images/power-outage.png) | ![Restoration card showing 39.3% charge, 171 W input and the next scheduled outage from 06:00 to 08:00](docs/images/power-restored.png) |

*Screenshots use sample data. The TV interface is in Ukrainian.*

## How it works

**FOSSiBOT F3600 Pro → Bluetooth LE → ESP32 → Wi-Fi → Samsung TV**

The ESP32 reads the station and serves a local browser dashboard. It cannot switch the outputs. The TV app adds the schedule and history. No home server is required.

## What you need

- **Browser** · F3600 Pro, an ESP32 compatible with `esp32dev` and a trusted Wi-Fi network. The local dashboard has no login.
- **TV** · Samsung Tizen TV and a Samsung signing profile. Choose the **Alerts** firmware for 24-hour history.
- **Video alerts** · A compatible TV and a Samsung **Partner** profile. Support varies by model.

**[Set up your ESP32 on Windows →](docs/installation.md)**

---

Created by [@andpzk](https://github.com/andpzk) · [MIT License](LICENSE) · [Contributing and credits](CONTRIBUTING.md)
