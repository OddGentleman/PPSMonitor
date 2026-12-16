[Home](../README.md) · [Українська](installation.uk.md)

# Set up the ESP32

Use Windows, PowerShell 7, Python 3.11 and an ESP32 compatible with the PlatformIO `esp32dev` target. Run the commands from the repository root in the same PowerShell session.

> [!IMPORTANT]
> The dashboard, diagnostics and `/power-history` endpoint use HTTP without a login. Keep them on a trusted LAN. The ESP32, TV and router need power during an outage for the overlay to work.

## Choose a build

| Goal | ESP32 firmware | TV software |
| --- | --- | --- |
| Live readings in a browser | Base | None |
| Live readings and outage schedule on TV | Base | [Tizen web app](samsung-tv.md) |
| Add 24-hour power history | Alerts 0.8.0 | [Tizen web app 0.4.0](samsung-tv.md) |
| Add notifications over video | Alerts 0.8.0 | [Tizen .NET overlay](notifications.md) with a Partner profile |

The base firmware stops regular Bluetooth polling about 10 seconds after the last viewer leaves. Alerts samples every second by default, even with the TV off. Reserve stable LAN addresses for the TV and ESP32.

## Prepare the tools and OTA key

```powershell
py -3.11 -m venv .venv
$python = ".\.venv\Scripts\python.exe"
& $python -m pip install -r requirements.lock
& $python tools/ota.py init
```

Keep the keys in `%LOCALAPPDATA%\FossibotMonitorCommunity\keys` private. Use the same Windows account for future builds.

## Build one firmware image

### Base

```powershell
.\build.ps1
& $python tools/ota.py check
```

The base images are in `dist/`.

### Alerts

Enter the TV address. This build requires a local notification key even if you only want the history chart.

```powershell
$tv = Read-Host "TV IPv4"
& $python tools/alert.py init
.\build.ps1 -Alerts -TvIP $tv
& $python tools/ota.py check --alerts
```

The Alerts images are in `.pio/dist-alerts/`.

## Install and connect

The commands above build and check the firmware locally without writing to the board. If your board already has the matching OTA key, follow the [Wi-Fi update guide](ota.md) instead of the USB step.

1. **Flash over USB.** Confirm the board, serial port and partition layout. Back up the current flash, then use your ESP32 flashing tool with the images from the selected build and the offsets for your board.
2. **Pair the station.** Open a serial terminal at 115200 baud. Identify your station in the scan and send `bind <BLE_MAC> <type>` with the colon-separated address and type `0` or `1` from that entry. Use `unbind` to clear the pairing.
3. **Connect Wi-Fi.** Close the terminal. With one CH340 adapter connected, run `WiFi.cmd` and enter the credentials locally. Reopen the terminal and send `ip`. Open the reported address in a browser on the same network.

Once you see live readings in the browser, you can stop here or [install the TV dashboard](samsung-tv.md).
