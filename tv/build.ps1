param([Parameter(Mandatory)][string]$MonitorIP,
      [Parameter(Mandatory)][ValidatePattern('^[1-9][0-9]?\.[1-9]$')][string]$Group,
      [string]$Profile="FossibotMonitor", [switch]$Sign)
$ErrorActionPreference='Stop'
. "$PSScriptRoot\..\tools\lan.ps1"
Assert-LanAddress $MonitorIP
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
$base=Join-Path $env:LOCALAPPDATA PPSMonitor
$sdk=$env:TIZEN_STUDIO
if(!$sdk){throw 'Set TIZEN_STUDIO first'}
$env:JAVA_HOME=Join-Path $sdk 'jdk'
$env:PATH="$env:JAVA_HOME\bin;$sdk\tools;$env:PATH"
$tz=Join-Path $sdk 'tools\ide\bin\tizen.bat'
$tv=Join-Path $base 'FossibotTV'
$release=Join-Path $base 'signed'
.venv\Scripts\python.exe tv\prepare.py $MonitorIP $Group
if($LASTEXITCODE){throw 'Failed to generate TV app'}
New-Item -ItemType Directory -Force $tv | Out-Null
Copy-Item tv\app\* $tv -Force
Set-Location $base
& $tz build-web -- $tv
if($LASTEXITCODE){throw 'Tizen build failed'}
foreach($f in 'index.html','config.xml','icon.png'){
    if((Get-FileHash "$tv\$f").Hash -ne (Get-FileHash "$tv\.buildResult\$f").Hash){throw "Build mismatch $f"}
}
if($Sign){
    New-Item -ItemType Directory -Force $release | Out-Null
    & $tz package -t wgt -s $Profile -o $release -- "$tv\.buildResult"
    if($LASTEXITCODE){throw 'Signing failed'}
    Get-ChildItem $release -Filter '*.wgt' | Select-Object Name,Length
}
} finally { Pop-Location }
