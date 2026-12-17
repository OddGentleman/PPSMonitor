param([switch]$Release)
# Builds one APK for Android phones and Android TV. The app detects the device type itself.
$ErrorActionPreference='Stop'
$repo=Split-Path $PSScriptRoot -Parent
Push-Location $PSScriptRoot
try {
    if(!$env:JAVA_HOME){
        $studio=Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'
        if(Test-Path $studio){$env:JAVA_HOME=$studio}else{throw 'Set JAVA_HOME to a JDK 17 or newer, or install Android Studio'}
    }
    if(!(Test-Path local.properties)){
        $sdk=$env:ANDROID_HOME
        if(!$sdk){$sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk'}
        if(!(Test-Path $sdk)){throw 'Install the Android SDK with Android Studio, or set ANDROID_HOME'}
        Set-Content local.properties ('sdk.dir='+($sdk -replace '\\','\\' -replace ':','\:')) -Encoding ascii
    }
    $python=Join-Path $repo '.venv\Scripts\python.exe'
    if(!(Test-Path $python)){$python='python'}
    & $python (Join-Path $repo 'tv\prepare.py') --android (Join-Path $PSScriptRoot 'app\build\generated\pages') | Out-Host
    if($LASTEXITCODE){throw 'Failed to generate the dashboard pages'}
    $task=if($Release){'assembleRelease'}else{'assembleDebug'}
    & .\gradlew.bat --console=plain $task testDebugUnitTest | Out-Host
    if($LASTEXITCODE){throw 'Android build failed'}
    $kind=if($Release){'release'}else{'debug'}
    $apk=Get-ChildItem "app\build\outputs\apk\$kind" -Filter '*.apk' | Select-Object -First 1
    $out=Join-Path $env:LOCALAPPDATA 'PPSMonitor\android'
    New-Item -ItemType Directory -Force $out | Out-Null
    $dest=Join-Path $out 'PPSMonitor.apk'
    Copy-Item $apk.FullName $dest -Force
    Write-Host "APK: $dest"
    $dest
} finally { Pop-Location }
