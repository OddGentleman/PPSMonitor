[Home](../README.md) · [Українська](ota.uk.md)

# Update the ESP32 over Wi-Fi

OTA requires an ESP32 already running firmware with the matching verification key. Use the board’s **Wi-Fi STA MAC** here. The BLE address used for pairing belongs to the station.

[Build and check the firmware](installation.md) using the original keys. Run these commands from the repository root in PowerShell. An update restarts the board and clears its power history.

## Check the device

```powershell
$python = ".\.venv\Scripts\python.exe"
$esp = Read-Host "ESP32 IPv4"
$sta = Read-Host "ESP32 Wi-Fi STA MAC with colons"
& $python tools/ota.py status --host $esp
```

Confirm the target and current version before installing.

## Install the checked build

For the base firmware, remove `--alerts` before running this command.

```powershell
# This installs the checked Alerts image and reboots the board.
& $python tools/ota.py install --host $esp --device $sta --alerts
```

When the board reconnects, run the status command again to verify the version.

Keep the original keys in `%LOCALAPPDATA%\FossibotMonitorCommunity\keys`. Windows DPAPI protects the OTA signing key. Keep firmware binaries, TV packages, backups, certificates and serial logs private. They can contain secrets or device addresses.
