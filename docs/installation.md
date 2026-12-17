[Home](../README.md) · [Українська](installation.uk.md)

# Set up the ESP32

Use Windows, PowerShell 7, Python 3.11 and an ESP32 compatible with the PlatformIO `esp32dev` target. Run the commands from the repository root in the same PowerShell session.

> [!IMPORTANT]
> The dashboard, diagnostics and `/power-history` endpoint use HTTP without a login. Keep them on a trusted LAN. The ESP32, TV and router need power during an outage for the overlay to work.

## Choose a build

| Goal | ESP32 firmware | TV software |
| --- | --- | --- |
| Live readings in a browser | Base | None |
| Android phone or TV without an ESP32 | None | [Android app](android.md) over Bluetooth |
| Android phone or TV, history while closed | Alerts 1.0.0 | [Android app](android.md) |
| Live readings and outage schedule on TV | Base | [Tizen web app](samsung-tv.md) |
| Add 24-hour power history | Alerts 1.0.0 | [Tizen web app 1.0.0](samsung-tv.md) |
| Add notifications over video | Alerts 1.0.0 | [Tizen .NET overlay](notifications.md) with a Partner profile |

The base firmware stops regular Bluetooth polling about 10 seconds after the last viewer leaves. Alerts samples every second by default, even with the TV off. Reserve stable LAN addresses for the TV and ESP32.

## Prepare the tools and OTA key

```powershell
py -3.11 -m venv .venv
$python = ".\.venv\Scripts\python.exe"
& $python -m pip install -r requirements.lock
& $python tools/ota.py init
```

Keep the keys in `%LOCALAPPDATA%\PPSMonitor\keys` private. Use the same Windows account for future builds.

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
2. **Pair the station.** Close the BLUETTI app on your phones, because the station accepts one Bluetooth connection at a time. Open a serial terminal at 115200 baud. The scan lists BLUETTI stations as `BLE <address> <type> <rssi> <model> <name>`. Send `bind <BLE_MAC> <type>` with the colon-separated address and type `0` or `1` from that entry. Use `unbind` to clear the pairing.
3. **Connect Wi-Fi.** Close the terminal. With one CH340 adapter connected, run `WiFi.cmd` and enter the credentials locally. Reopen the terminal and send `ip`. Open the reported address in a browser on the same network.

Once you see live readings in the browser, you can stop here or install an app: run `.\install.ps1` and choose [Android](android.md) or [Samsung TV](samsung-tv.md).

## Supported stations

The ESP32 and the Android app recognise a station by its Bluetooth name, the model followed by the serial number, for example `AC1802330001234567`. Both read the station only. They never write settings or switch outputs.

| Protocol | Models | Grid detection | Runtime estimate |
| --- | --- | --- | --- |
| v1 | AC200M, AC300, AC500, EP500, EP500P, EB3A | AC input voltage | Except AC300 and AC500 |
| v1 | AC200L, AC200PL | Input power only | Yes |
| v2 | AC180, AC180P, AC180T, AC70, AC70P, AC60, AC60P, EL30V2, EL100V2 | AC input voltage | Yes |
| v2 | AC2A, AC2P, AC50B, AP300, EL10, PR30V2, PR100V2, Handsfree | Input power only | When the capacity is known |
| Home | EP600, EP760, EP800, EP2000 | Grid voltage | No |

- **Runtime** is estimated from the rated capacity, charge level and current load, with about 10% for losses, because BLUETTI does not report it. Capacity depends on add-on batteries, so modular models show no estimate.
- **Input power only** means readings work but an outage cannot be told apart from a full battery that is not charging. These models never send an outage alert.
- **Encrypted firmware.** Newer firmware on some models, including the AC70P and recent AC180 and AC70 updates, encrypts the Bluetooth link. The ESP32 and the [Android app](android.md) run the key exchange and read these stations as usual. If the exchange fails, the dashboard shows *Помилка шифрування* (encryption error) and the ESP32 retries once a minute.
- Register maps come from [bluetti_mqtt](https://github.com/warhammerkid/bluetti_mqtt) and [bluetti-bt-lib](https://github.com/Patrick762/bluetti-bt-lib). Models other than those tested by those projects may report differently. Use `/diagnostics` and the serial log to check.
