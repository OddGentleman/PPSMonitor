param([switch]$Alerts, [string]$TvIP)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
# Keep the legacy Xtensa toolchain away from non-ASCII project paths.
$base=Join-Path $env:LOCALAPPDATA 'FossibotMonitorCommunity'
$work=Join-Path $base 'build'
if(!(Test-Path -LiteralPath "$base\keys\ota_key.h")){ throw 'Run tools/ota.py init first' }
$dist='dist'
if($Alerts) {
  . "$PSScriptRoot\tools\lan.ps1"
  Assert-LanAddress $TvIP
  $work=Join-Path $base 'build-alerts'
  $dist='.pio\dist-alerts'
}
New-Item -ItemType Directory -Force "$work\src", $dist | Out-Null
if (!(Test-Path "$work\platformio.ini") -or (Get-FileHash platformio.ini).Hash -ne (Get-FileHash "$work\platformio.ini").Hash) {
  Copy-Item -LiteralPath platformio.ini -Destination $work
}
foreach($name in 'demand.h','history.h','icon.h','main.cpp','ota.cpp','ota.h','page.h','protocol.h'){
  Copy-Item -LiteralPath "src\$name" -Destination "$work\src" -Force
}
Copy-Item -LiteralPath "$base\keys\ota_key.h" -Destination "$work\src" -Force
if($Alerts){
  $key=[IO.File]::ReadAllBytes("$base\keys\notify.local.bin")
  if($key.Length -ne 32){throw 'Invalid local key'}
  Copy-Item -LiteralPath alerts\grid.h, alerts\notify.h -Destination "$work\src" -Force
  Set-Content -LiteralPath "$work\src\notify.local.h" -Value ('static const IPAddress tvAddress('+($TvIP -replace '\.',',')+'); static const uint8_t noticeKey[32]={'+($key -join ',')+'};') -Encoding ascii
  $ini=(Get-Content platformio.ini -Raw).Replace('build_flags = ', 'build_flags = -DFM_ALERTS=1 ')
  Set-Content -LiteralPath "$work\platformio.ini" -Value $ini -Encoding ascii -NoNewline
}
$env:PYTHONUTF8 = '1'
& .venv\Scripts\python.exe -m platformio run -d $work -j 6
if ($LASTEXITCODE) { throw 'Build failed' }
Copy-Item -Path "$work\.pio\build\monitor\*.bin" -Destination $dist -Force
Copy-Item -LiteralPath "$HOME\.platformio\packages\framework-arduinoespressif32\tools\partitions\boot_app0.bin" -Destination $dist -Force
Get-FileHash "$dist\*.bin" | ForEach-Object { "$($_.Hash)  $(Split-Path $_.Path -Leaf)" } | Set-Content "$dist\SHA256SUMS.txt" -Encoding ascii
