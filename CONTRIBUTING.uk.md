[Головна](README.uk.md) · [English](CONTRIBUTING.md)

# Як долучитися

За [інструкцією](docs/installation.uk.md) створи віртуальне середовище та встанови залежності. Запускай тести з кореня репозиторію в PowerShell. Плата й телевізор для цього не потрібні.

## Локальні тести

Тести використовують демонстраційні дані. Для перевірки інтерфейсу потрібен Node.js, для карток — .NET 8.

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

`android\build.ps1` збирає APK і запускає модульні тести Kotlin з `android/app/src/test`. Вони повторюють `tests/protocol.cpp`: змінюй `src/protocol.h` і `Bluetti.kt` узгоджено.

Для `node tests/schedule.cjs` і `node tests/power.cjs` потрібні Playwright і Chromium. Шлях до браузера можна задати через `TV_CHROME`.

## Перед комітом

Увімкни автоматичну перевірку командою `git config --local core.hooksPath .githooks`. Перед комітом запусти `python tools/check_public.py` і переглянь `git diff --cached`. Для нового файла додай його шлях до `.gitignore` і скрипта перевірки. Переглянь кожне зображення та внеси його SHA-256 до `ASSETS`. Окремо звір ім’я й адресу автора коміту в Git.

Не додавай до Git зібрані пакети, прошивки, ключі, журнали послідовного порту, ідентифікатори пристроїв та сертифікати.

## Джерела

Карти регістрів і назви моделей BLUETTI взято з [bluetti_mqtt](https://github.com/warhammerkid/bluetti_mqtt) та [bluetti-bt-lib](https://github.com/Patrick762/bluetti-bt-lib), обидва за ліцензією MIT. `BluettiCrypto.kt` переносить шифроване з’єднання з bluetti-bt-lib, яка спирається на [nhurman/bluetti_mqtt](https://github.com/nhurman/bluetti_mqtt). Проєкт починався як монітор FOSSiBOT за допомогою [ESP-FBot](https://github.com/Ylianst/ESP-FBot/tree/742fbb9), [fossibot-ha](https://github.com/ldiogoz/fossibot-ha/tree/d700d22) та [fossibot-bluetooth](https://github.com/dandwhelan/fossibot-bluetooth/tree/de9a6c7).

Керування вікном сповіщення адаптовано з [Tizen Notifier](https://github.com/busycursor/tizen-notifier/tree/fbe9323) за [ліцензією MIT цього компонента](alerts/LICENSE-notifier.txt).
