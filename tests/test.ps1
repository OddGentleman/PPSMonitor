$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
New-Item -ItemType Directory -Force .pio | Out-Null
$env:ZIG_GLOBAL_CACHE_DIR="$PWD\.pio\zig"
$zig='.venv\Lib\site-packages\ziglang\zig.exe'
& $zig cc -x c++ -target x86_64-windows-gnu -O2 -ffreestanding -fno-exceptions -fno-rtti -fno-stack-protector -c tests/protocol.cpp -o .pio/test.obj
if($LASTEXITCODE){ throw 'compile' }
& $zig lld-link /dll /noentry /nodefaultlib /out:.pio/test.dll .pio/test.obj
if($LASTEXITCODE){ throw 'link' }
.venv\Scripts\python.exe -c "import ctypes,pathlib; n=ctypes.CDLL(str(pathlib.Path('.pio/test.dll').resolve())).runTests(); assert n==0,n;print('OK adaptive demand, 10s window, single preview, CRC, 167 splits, zero, errors and stale frame')"
if($LASTEXITCODE){ throw 'protocol' }
& $zig cc -x c++ -target x86_64-windows-gnu -O2 -ffreestanding -fno-exceptions -fno-rtti -fno-stack-protector -c tests/history.cpp -o .pio/history.obj
if($LASTEXITCODE){throw 'history compile'}
& $zig lld-link /dll /noentry /nodefaultlib /out:.pio/history.dll .pio/history.obj
if($LASTEXITCODE){throw 'history link'}
.venv\Scripts\python.exe -c "import ctypes,pathlib; n=ctypes.CDLL(str(pathlib.Path('.pio/history.dll').resolve())).testHistory(); assert n==0,n;print('OK: 86400 seconds, minute peaks, gaps, rollover, long uptime')"
if($LASTEXITCODE){throw 'history'}
node tests/page.cjs
if($LASTEXITCODE){ throw 'page' }
