[Home](README.md) · [Українська](CONTRIBUTING.uk.md)

# Contributing

Follow the [environment setup](docs/installation.md) through dependency installation. Run the tests from the repository root in PowerShell. No board or TV is needed.

## Local tests

The tests use simulated data. Install Node.js for the interface tests and .NET 8 for the cards.

```powershell
$python = ".\.venv\Scripts\python.exe"
.\tests\test.ps1
& $python tests/ota.py
& $python tests/tv.py
& $python tv/prepare.py 192.0.2.42 7
node tests/reception.cjs
dotnet run --project tests/Cards.csproj
.\android\build.ps1
```

`android\build.ps1` builds the APK and runs the Kotlin unit tests in `android/app/src/test`. They mirror `tests/protocol.cpp`: keep `src/protocol.h` and `Bluetti.kt` in step.

Run `node tests/schedule.cjs` and `node tests/power.cjs` with Playwright and Chromium. You can set `TV_CHROME` to the browser executable.

## Before committing

Enable the local hook with `git config --local core.hooksPath .githooks`. Run `python tools/check_public.py` and review `git diff --cached` before committing. New files require entries in both `.gitignore` and the checker. Review each image and pin its SHA-256 in `ASSETS`. Check your Git author name and email separately.

Keep generated packages, firmware images, keys, serial logs, device identifiers and certificates out of Git.

## Credits

BLUETTI register maps and model names follow [bluetti_mqtt](https://github.com/warhammerkid/bluetti_mqtt) and [bluetti-bt-lib](https://github.com/Patrick762/bluetti-bt-lib), both MIT licensed. `BluettiCrypto.kt` ports the encrypted link from bluetti-bt-lib, which builds on [nhurman/bluetti_mqtt](https://github.com/nhurman/bluetti_mqtt). The project started as a FOSSiBOT monitor, built with help from [ESP-FBot](https://github.com/Ylianst/ESP-FBot/tree/742fbb9), [fossibot-ha](https://github.com/ldiogoz/fossibot-ha/tree/d700d22) and [fossibot-bluetooth](https://github.com/dandwhelan/fossibot-bluetooth/tree/de9a6c7).

The overlay adapts window handling from [Tizen Notifier](https://github.com/busycursor/tizen-notifier/tree/fbe9323) under its [MIT license](alerts/LICENSE-notifier.txt).
