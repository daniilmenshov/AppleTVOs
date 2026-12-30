# Кино (KinoTV)

Самостоятельный Android TV лаунчер для **Fire TV Stick 4K Max (AFTKA, Fire OS 7 / Android 9)** на чистом Kotlin + Android Views, без WebView, Compose, рекламы, аналитики и встроенных покупок.

- **Пакет (release):** `dev.kinotv.launcher` (`versionCode = 1`, `versionName = "0.1.0"`)
- **Пакет (debug, детерминированный demo):** `dev.kinotv.launcher.debug`
- **Пакет (liveDebug, реальные источники, приёмник выключен):** `dev.kinotv.launcher.live`
- **Пакет (receiverLab, реальные источники + подписанный `IReceiverV1` IPC):** `dev.kinotv.launcher.receiverlab`
- **Парный приёмник (отдельный проект `KinoTV-Receiver`, GPL-3.0):** `dev.kinotv.receiver.lab` (`armeabi-v7a`)
- **Платформа:** `minSdk = 28`, `compileSdk = 35`, `targetSdk = 35`, `buildToolsVersion = "35.0.0"`
- **Языки интерфейса:** Русский (`ru`, fallback) и Deutsch (`de`), переключаются внутри оболочки без изменения языка Fire OS.

## Требования к среде

- **JDK 17** (`JAVA_HOME=<path-to-jdk-17>`) — для `KinoTV`
- **Android SDK 35** (`ANDROID_HOME=<path-to-android-sdk>`) и Build Tools `35.0.0`
- Gradle wrapper **8.9** включён в репозиторий (`./gradlew`), AGP `8.7.2`, Kotlin `2.1.21`
- Для отдельного проекта `KinoTV-Receiver`: **JDK 21**, SDK 37, NDK `28.2.13676358`, CMake `3.22.1` (подробно в `BUILD-RECEIVER.md`).

## Проверка с телефона через GitHub Actions

Когда файл `.github/workflows/android.yml` появится в основной ветке, откройте
**Actions → KinoTV Android → Run workflow** в браузере телефона. Выберите ветку
и нажмите **Run workflow**. Для запуска нужны включённые Actions и права на запись.

Выберите режим в поле **mode**.

- `fast` собирает debug APK для быстрой проверки. Проверка переводов входит в сборку.
- `standard` выбран по умолчанию. Он собирает debug APK и запускает тесты ядра и debug-варианта.
- `full` дополнительно выполняет остальные тесты, Lint и сборки из раздела ниже.

Gradle сохраняет кэш между запусками, поэтому повторная сборка может быть быстрее.
В разделе **Artifacts** доступны архив `KinoTV-APKs` с собранными APK и
`test-reports` с созданными отчётами тестов и Lint. При ошибке сборки могут
сохраниться частичные результаты. Срок хранения — 7 дней. Установка на Fire TV
и публикация релиза в эту задачу не входят.

## Команды локальной сборки и проверок (без устройства)

Для повседневной работы с JDK 17 и Android SDK 35 выберите одну команду.

| Цель | Команда |
|---|---|
| Собрать только демоверсию с проверкой переводов | `./gradlew :app:assembleDebug` |
| Проверить ядро без сборки APK | `./gradlew :core:test` |
| Собрать демоверсию и проверить ядро и debug | `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` |

При повторной сборке сохраняйте каталоги `build` и кэш Gradle. Локально Gradle
по умолчанию переиспользует совместимый daemon. Для сравнения времени выполните
одну команду дважды с `--profile` и сравните отчёты в `build/reports/profile/`.
`UP-TO-DATE` означает, что результаты уже на месте, а `FROM-CACHE` — что Gradle
восстановил их из кэша.

Полный набор проверок перед выпуском приведён ниже.

```sh
export JAVA_HOME=<path-to-jdk-17>
export ANDROID_HOME=<path-to-android-sdk>

./gradlew --version
./gradlew :core:test :app:testDebugUnitTest :app:testLiveDebugUnitTest :app:testReceiverLabUnitTest :app:testReleaseUnitTest
./gradlew :app:lintDebug :app:lintReceiverLab :app:lintVitalRelease
./gradlew :app:assembleDebug :app:assembleLiveDebug :app:assembleReceiverLab :app:assembleDebugAndroidTest :app:assembleRelease
```

Артефакты:
- `app/build/outputs/apk/debug/app-debug.apk` — детерминированный demo-вариант (`DemoCatalog`, `FakeClock`, `FakeReceiver`, `ScenarioPicker`)
- `app/build/outputs/apk/liveDebug/app-liveDebug.apk` — реальные источники `release` (0 разрешений, приёмник выключен)
- `app/build/outputs/apk/receiverLab/app-receiverLab.apk` — реальные источники `release` + клиент `IReceiverV1` (`RECEIVER_IPC_V1` и `RECEIVE_BOOT_COMPLETED`, 0 сетевых прав; запуск оболочки после загрузки выключен по умолчанию)
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` — инструментальные тесты для эмулятора API 28
- `app/build/outputs/apk/release/app-release-unsigned.apk` — неподписанный release APK (0 разрешений, без `CATEGORY_HOME`, без тестового/demo-кода)

> **Важно:** Не запускайте `install*` или `connectedAndroidTest` против подключённого Fire TV без отдельного решения владельца. Физические испытания описаны в `docs/M5-CHECKLIST.md`.

## Архитектура

- **`:core`** — чистый Kotlin/JVM модуль без зависимостей Android: модели, `KinoReducer` (M4.0–M4.3: выбор папки `S05b`, действия папки `S05c`, часы `clock` → `S09`, 6-я строка «Управление плитками», машина состояний приёмника `OFF`/`STARTING`/`ADVERTISED`/`PAIRING`/`CONNECTING`/`STREAMING`/`STOPPING`/`ERROR`), `GridMath`/`StageMath`, `KeyInterpreter`, `Reorder`, поиск.
- **`:app`** — единственный `HomeActivity`, `StageLayout`, `GlassPlate`, `HeroView`, `ImageCache` (уровни trim 5/10/15/20/40/60/80, `invalidatePackage`, ограниченный `MediaWorkPool`), асинхронный `StartupGuard`, `IReceiverV1` AIDL + `PartnerVerifier` + `ReceiverIpcClient`, сцены `S01`–`S19`, `S25`/`S25b`.
- **`src/debug`** — изолированные `DemoCatalog`, `FakeClock`, `FakeReceiver`, `ScenarioPicker`.
- **`src/liveDebug`** — реальные источники `release` без приёмника.
- **`src/receiverLab`** — реальные источники `release` с `ReceiverIpcClient` (`dev.kinotv.receiver.lab`).
- Только `receiverLab` объявляет receiver для `BOOT_COMPLETED`; этот opt-in запускает KinoTV UI, а отдельный receiver AirPlay продолжает управляться собственным режимом `ALWAYS`.
- **`src/release`** — чистые источники `release` (0 разрешений, приёмник выключен).

## Документация

- [TEST-REPORT-M4.md](docs/TEST-REPORT-M4.md) — отчёт этапа M4 (регрессии, тесты, приёмник, аудит 6 APK)
- [MATRIX.csv](docs/MATRIX.csv) — матрица проверок `B1–B3`, `R1–R6`, `V01–V12`, `H01–H19`
- [M5-CHECKLIST.md](docs/M5-CHECKLIST.md) — протокол будущих испытаний на Fire TV Stick 4K Max и откат
- [M5.5-TRANSITION.md](docs/M5.5-TRANSITION.md) — опциональный запуск KinoTV после загрузки и безопасный переход с Projectivy
- [TEST-REPORT-M5.5.md](docs/TEST-REPORT-M5.5.md) — локальные тесты и ограничения автозапуска M5.5
- [STATUS.md](docs/STATUS.md) — статус этапов M0–M5
- [TEST-REPORT.md](docs/TEST-REPORT.md) — исторический отчёт M3.1 (без изменений)
- [PRIVACY.md](docs/PRIVACY.md), [ROLLBACK.md](docs/ROLLBACK.md), [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)
