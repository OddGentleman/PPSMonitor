param(
    [ValidateSet('Android','Tizen')][string]$Target,
    [string]$Device,
    [switch]$NoInstall
)
# Choose which dashboard app to build and install.
#   Android : one APK for phones and Android/Google TV. It adapts its interface to the device,
#             and can read the station through the ESP32 or directly over Bluetooth.
#   Tizen   : the Samsung TV web app. It needs the ESP32 (tv/build.ps1, docs/samsung-tv.md).
$ErrorActionPreference='Stop'
Set-Location -LiteralPath $PSScriptRoot

if(!$Target){
    Write-Host ''
    Write-Host 'Which app do you want to install?'
    Write-Host '  1  Android phone, tablet or Android TV / Google TV  (ESP32 or direct Bluetooth)'
    Write-Host '  2  Samsung TV (Tizen)                                (needs the ESP32)'
    $answer=Read-Host 'Choose 1 or 2'
    $Target=switch($answer){ '1' {'Android'} '2' {'Tizen'} default { throw 'Choose 1 or 2' } }
}

if($Target -eq 'Tizen'){
    . "$PSScriptRoot\tools\lan.ps1"
    $esp=Read-Host 'ESP32 IPv4'
    Assert-LanAddress $esp
    $group=Read-Host 'Ivano-Frankivsk outage queue (Enter: 4.2)'
    if(!$group){ $group='4.2' }
    $signing=Read-Host 'Samsung signing profile (empty: build without signing)'
    if($signing){ & "$PSScriptRoot\tv\build.ps1" -MonitorIP $esp -Group $group -Sign -Profile $signing }
    else { & "$PSScriptRoot\tv\build.ps1" -MonitorIP $esp -Group $group }
    Write-Host 'Install the signed .wgt with Tizen Studio, see docs/samsung-tv.md.'
    return
}

$apk=& "$PSScriptRoot\android\build.ps1" | Select-Object -Last 1
if($NoInstall){ return }
$sdk=$env:ANDROID_HOME
if(!$sdk){$sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk'}
$adb=Join-Path $sdk 'platform-tools\adb.exe'
if(!(Test-Path $adb)){ Write-Host "adb not found. Copy $apk to the device and open it there."; return }

if(!$Device){
    Write-Host ''
    Write-Host 'Install on:'
    Write-Host '  1  A phone or tablet connected by USB (USB debugging on)'
    Write-Host '  2  An Android TV on this network (Developer options > Network/ADB debugging on)'
    $how=Read-Host 'Choose 1 or 2'
    if($how -eq '2'){
        . "$PSScriptRoot\tools\lan.ps1"
        $tv=Read-Host 'TV IPv4'
        Assert-LanAddress $tv
        $Device="${tv}:5555"
    }
}
if($Device){
    & $adb connect $Device | Out-Host
    Write-Host 'Confirm the debugging prompt on the TV if it appears.'
    $adbArgs=@('-s',$Device)
}else{ $adbArgs=@('-d') }

& $adb @adbArgs install -r $apk
if($LASTEXITCODE){ throw 'Install failed' }
$tvDevice=(& $adb @adbArgs shell pm has-feature android.software.leanback) -match 'true'
if($tvDevice){
    # Google TV hides the "display over other apps" screen. Grant it so alerts can show over video.
    & $adb @adbArgs shell appops set ua.ppsmonitor SYSTEM_ALERT_WINDOW allow | Out-Null
    Write-Host 'Installed on a TV: the remote-control interface will open. Overlay alerts allowed.'
}else{
    Write-Host 'Installed on a phone or tablet: the touch interface will open.'
}
& $adb @adbArgs shell monkey -p ua.ppsmonitor -c android.intent.category.LAUNCHER 1 | Out-Null
