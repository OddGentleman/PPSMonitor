param([Parameter(Mandatory)][string]$MonitorIP,
      [Parameter(Mandatory)][ValidatePattern('^[1-9][0-9]?\.[1-9]$')][string]$Group,
      [string]$Profile="FossibotAlerts", [switch]$Sign)
$ErrorActionPreference='Stop'
. "$PSScriptRoot\..\tools\lan.ps1"
Assert-LanAddress $MonitorIP
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    $base=Join-Path $env:LOCALAPPDATA PPSMonitor
    $sdk=$env:TIZEN_STUDIO
if(!$sdk -and $Sign){throw 'Set TIZEN_STUDIO first'}
    if($env:DOTNET_ROOT){ $env:PATH="$env:DOTNET_ROOT;$env:PATH" }
    if($sdk){
        $env:JAVA_HOME="$sdk\jdk"
        $env:PATH="$env:JAVA_HOME\bin;$sdk\tools;$env:PATH"
    }

    $env:DOTNET_CLI_TELEMETRY_OPTOUT='1'
    $env:DOTNET_NOLOGO='1'
    $env:DOTNET_CLI_HOME="$base\alert-cli"
    $env:NUGET_PACKAGES="$base\alert-nuget"
    $work="$base\AlertBuild"
    $out="$base\AlertSigned"
    $key="$base\keys\notify.local.bin"
    if(!(Test-Path -LiteralPath $key) -or (Get-Item $key).Length -ne 32) { throw 'Missing local notification key' }
    New-Item -ItemType Directory -Force "$work\shared\res","$work\res",$out | Out-Null
    Copy-Item alerts\*.cs, alerts\*.csproj, alerts\tizen-manifest.xml -Destination $work -Force
    Copy-Item alerts\LICENSE-notifier.txt -Destination "$work\res" -Force
    Copy-Item tv\icon.png -Destination "$work\shared\res\FossibotAlerts.png" -Force
    Copy-Item -LiteralPath $key -Destination "$work\res\notice.key" -Force
    Set-Content -Encoding ascii -LiteralPath "$work\LocalConfig.cs" -Value ('internal static class LocalConfig { public const string MonitorIP="'+$MonitorIP+'"; public const string Group="'+$Group+'"; }')
    Set-Location $work
    $version=([xml](Get-Content tizen-manifest.xml -Raw)).manifest.version
    $name="FmAlert360-$version.tpk"
    dotnet restore --source https://api.nuget.org/v3/index.json
    if($LASTEXITCODE){throw 'NuGet restore failed'}
    dotnet build --no-restore -c Release -nologo
    if($LASTEXITCODE){throw 'Build failed'}
    if($Sign){
        Set-Location $base
        & "$sdk\tools\ide\bin\tizen.bat" package -t tpk -s $Profile -o $out -- "$work\bin\Release\tizen50\$name"
        if($LASTEXITCODE){throw 'Signing failed'}
        Get-FileHash "$out\$name"
    }
} finally { Pop-Location }
