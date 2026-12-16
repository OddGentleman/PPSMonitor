[Home](../README.md) · [Українська](notifications.uk.md)

# Power alerts over video

On a compatible TV, a card appears in the upper-right corner for **30 seconds**. It refreshes station readings every second while the video continues.

The ESP32 detects changes at the station’s AC input, so an unscheduled outage can also trigger an alert. The schedule provides an estimate. A lost Bluetooth connection alone never triggers a power alert.

## Before you start

The overlay needs .NET SDK 8, a Samsung Partner signing profile and a TV that permits `window.priority.set`. Support varies by model. Build both components on the same computer so they share a local notification key.

[Build and install Alerts](installation.md#alerts) first. Keep the ESP32, TV and router powered during an outage. Set `TIZEN_STUDIO` as described in the [TV guide](samsung-tv.md).

## Build and install the overlay

From the repository root in PowerShell, enter the same addresses and outage group you used for setup. Append `-Sign -Profile <profile>` to the last command with the name of your Partner profile.

```powershell
$python = ".\.venv\Scripts\python.exe"
$tv = Read-Host "TV IPv4"
$esp = Read-Host "ESP32 IPv4"
$group = [int](Read-Host "Outage group")
.\alerts\build.ps1 -MonitorIP $esp -Group $group
```

Install the signed `.tpk` from `%LOCALAPPDATA%\FossibotMonitorCommunity\AlertSigned` with Tizen Studio. Launch the overlay once, then start a video on the TV.

## Simulate an outage without cutting power

```powershell
& $python tools/alert.py demo --host $tv
```

Look for the card in the upper-right corner. Playback should continue with the dashboard closed.
