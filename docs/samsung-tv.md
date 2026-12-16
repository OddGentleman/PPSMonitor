[Home](../README.md) · [Українська](samsung-tv.uk.md)

# Samsung TV dashboard

Start with the [ESP32 setup](installation.md). Use the **Alerts** firmware for history. The dashboard itself only needs a Samsung TV signing profile. The Partner profile is for [notifications](notifications.md).

## Build and sign the web app

Set `TIZEN_STUDIO` to your Tizen Studio directory with the TV SDK installed. Reserve stable LAN addresses for the ESP32 and TV. The TV fetches the schedule online. Use your utility group number for both TV apps.

Run from the repository root in PowerShell. The commands below build the app. To sign it as well, append `-Sign -Profile <profile>` to the last command using your Samsung profile name.

```powershell
$esp = Read-Host "ESP32 IPv4"
$group = [int](Read-Host "Outage group")
.\tv\build.ps1 -MonitorIP $esp -Group $group
```

Install the signed `.wgt` from `%LOCALAPPDATA%\FossibotMonitorCommunity\signed` with Tizen Studio. Pin FOSSiBOT to Home. Smart Hub can cache the tile preview. Open the app for live readings.

**OK** refreshes the dashboard. **Back** exits. The schedule uses green for grid power, red for planned outages and amber stripes for possible restoration.

## Power history

Open the TV app to see the **last 24 hours** of output power below the outage schedule. In this example, the station is supplying 270 W now, but the yellow marker shows a brief **1,960 W peak at 12:15:36**. Press **↑** twice to see the hour around that peak.

![One-hour view of simulated output power with a 1,960 W peak marked in yellow at 12:15:36](images/power-history.png)

| Remote | Action |
| --- | --- |
| **↑** | Zoom in on the highest reading in view. Each press narrows the window from 24 h to 6 h, 1 h and finally 15 min. |
| **↓** | Zoom out one level. |
| **← / →** | When zoomed in, move back or forward by half the visible time range. |

The Alerts firmware samples output once a second by default, even with the TV off. It keeps the highest reading for each minute and the time it first occurred. The TV uses its clock to display the peak time. Missing minutes leave gaps. Restarting the ESP32 clears the history stored in RAM.
