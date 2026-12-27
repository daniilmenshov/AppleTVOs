# KinoTV — Отчёт о выполнении и проверке этапа M4.6

**Дата:** 2026-12-25  
**Статус:** исправления M4.6 (P0 и P1) **реализованы и проверены локально** (JVM + Robolectric API 28 + полная сборка обоих проектов, включая нативную библиотеку `armeabi-v7a`). Физические испытания на Fire TV Stick 4K Max (`AFTKA`) **не выполнялись** (этап M5 ждёт отдельного разрешения владельца).

> Исторические отчёты `docs/TEST-REPORT.md` (M3.1), `docs/TEST-REPORT-M4.md` (M4.0–M4.4), `docs/TEST-REPORT-M4.5.md` (M4.5), а также папки и архивы экспорта M4 и M4.5 оставлены без изменений (`export/m4.5` сверен: 24/24 ОК по `inputs.sha256`).

---

## 1. Ограничения и соблюдение контракта

- Только локальная разработка: к Fire TV не подключались, `adb install` не запускался, Home / Projectivy / DNS / системные разрешения не менялись.
- Сохранены режим по умолчанию `OFF`, явное подтверждение `ALWAYS`, подтверждение подключения по одноразовому PIN и штатный 6-кнопочный пульт ТВ.
- Патч `M46-tests.patch` применён без изменения проверок (`M46RecoveryTest.kt`, `M45LifecycleTest.kt` и 3 добавленных `delayed*`-теста в `M45IpcAndZeroIdleTest.kt` не редактировались; в `M45IpcAndZeroIdleTest.kt` только `flushAll` переведён с `Thread.sleep` на детерминированный барьер `awaitIdleForTest()`).
- В наших прежних тестах `M4VerificationTest.kt` (`v04_offDuringStartingWinsOverDelayedAdvertisedSnapshot`, `v11_and_v12_visibleModePreservesActiveSessionOnHideButPausesWhenIdleAndAlwaysRequiresConfirm`) ожидания обновлены под новый контракт подтверждаемой остановки: явный `SetReceiverMode(OFF)` сначала переводит состояние в `STOPPING` с watchdog-таймером, блокирует отложенные `ADVERTISED`/`IncomingSession` и переходит в `OFF` только после подтверждения.
- В экспортируемых файлах нет приватных ключей, паролей, токенов, реальных цифр PIN и локальных путей сборочной машины.

---

## 2. Воспроизведение базовых падений на исходном M4.5 (`m46-before.log` → `m46-after.log`)

Команда: `./gradlew :core:test --tests '*M46RecoveryTest' :app:testReceiverLabUnitTest --tests '*M45IpcAndZeroIdleTest.delayed*' --continue --rerun-tasks`

| Тест | На M4.5 до правок (`m46-before.log`) | После правок M4.6 (`m46-after.log`) |
|---|---|---|
| `M46RecoveryTest.installedAfterMissingOnResume` | FAIL (`expected:<OFF> but was:<MISSING>`) | PASS |
| `M46RecoveryTest.stopNeedsConfirmationOrBoundedFailure` | FAIL (`missing watchdog for explicit OFF`) | PASS |
| `M45IpcAndZeroIdleTest.delayedBindThenExplicitOff` | FAIL (`bridge must remain OFF after cancellation expected:<0> but was:<4>`) | PASS |
| `M45IpcAndZeroIdleTest.delayedBindThenLauncherHidden` | FAIL (`bridge must remain OFF after cancellation expected:<0> but was:<4>`) | PASS |
| `M45IpcAndZeroIdleTest.delayedBindWithoutCancellationStartsNormally` | PASS | PASS |

---

## 3. Реализованные исправления M4.6

### P0 · Отмена отложенного запуска, версионирование намерений и lock-free Binder
- **`ReceiverIpcClient.kt`, `ReceiverPort.kt`, `EffectRunner.kt`:**
  - Введена монотонная версия намерения `intentVersion` (отдельная от удалённого `sequence`), синхронно обновляемая на главном потоке через `ReceiverPort.updateIntent(mode, requestId)` до постановки задачи в `catalogExecutor`.
  - В `EffectRunner` добавлен `receiverIntentSeq` (устаревшие `SetReceiverMode` и `DisconnectReceiver` отбрасываются до вызова `ReceiverPort`), инъекция `ioExecutor`/`catalogExecutor` и барьер `awaitIdleForTest()`.
  - Единый общий `ServiceConnection` заменён на экземпляр `BindingConnection(bindToken)` на каждую попытку привязки с атомарным флагом `unbound`. Разделены `activeBindToken` (инвалидирует отменённые/старые `ServiceConnection`) и `activeCallbackToken` (инвалидирует старые `IReceiverCallbackV1` и `IBinder.DeathRecipient` на каждом новом подключении).
  - Локальный `lock` **не удерживается** при вызовах удалённого Binder (`version`, `linkToDeath`, `setLocale`, `registerCallback`, `snapshot`, `setMode`, `unregisterCallback`), `bindService`/`unbindService` и listener-ов.
  - Интервал между извлечением ожидающей команды и фактическим `remote.setMode` защищён повторной проверкой `(cmdVersion, cmdBindToken, service === remote)`. Если отмена пришла во время выполнения уже отправленного запуска, выполняется компенсирующий `remote.setMode(MODE_OFF)`.
  - При `isNewIntent == false` (когда `autoConnect` или компенсирующая остановка уже отправили команду) `pendingDelivery` не перевзводится повторно — исключены дублирующие `MODE_VISIBLE` и `MODE_OFF`.
  - При `OFF` или скрытии `VISIBLE` без активной сессии до подключения службы отложенный `ServiceConnection` немедленно инвалидируется и отвязывается, возвращается локальное подтверждение `localStopConfirmed = true`. При активных `PAIRING`/`CONNECTING`/`STREAMING` переход в окно приёмника не прерывает показ; возвращение в KinoTV после паузы восстанавливает `VISIBLE` ровно один раз.

### P1 · Подтверждаемая остановка, таймеры операций и повторное обнаружение пакета
- **`UiState.kt`, `Effect.kt`, `Action.kt`, `Reducer.kt`, `ReceiverStatus.kt`, `SceneHost.kt`:**
  - `ReceiverSnapshot` расширен полями `isInitialSnapshot` и `localStopConfirmed` (по умолчанию `false`).
  - `Effect.ScheduleStartTimeout` привязан к `requestId` конкретной операции; добавлен `Action.ReceiverOperationTimeout(requestId)` (прежний `Action.StartTimeout` сохранён для совместимости с `M46RecoveryTest`). Устаревший таймер прежней операции игнорируется.
  - При явном `OFF` для потенциально активной службы состояние переходит в `STOPPING` (приём новых входящих событий блокируется сразу), ставится watchdog-таймер `10 с`, а `S14` показывает `Остановка…` / `Wird beendet…`. При сбое открывается `S17` с этапом остановки и действием повтора (повтор переотправляет `OFF`, а не запускает `VISIBLE`).
  - Начальный снимок старого/подключающегося подключения (`isInitialSnapshot = true`) не засчитывается как подтверждение остановки; удалённый `STOPPING` и поздние активные события не сбрасывают watchdog.
  - Локальные ответы `PackageManager` (`instanceId == ""`, `sequence == 0`) полностью отделены от правил порядка удалённого Binder: обрабатываются `MISSING → установлен`, исправление подписи (`UNAUTHORIZED_SIGNATURE → OFF`), удаление и повторная установка (при сохранённом `VISIBLE`/`ALWAYS` запускается `RefreshReceiver`, в холодном `OFF` остаётся `0` привязок). Поздний локальный ответ не затирает живой удалённый сеанс.
  - В `onResume` и `Action.PackageChanged` (для `dev.kinotv.receiver.lab`) добавлена повторная локальная проверка `ProbeReceiver`.
- **`KinoTV-Receiver` (`LabEngineObserver.kt`, `AirPlayService.kt`, `ReceiverEngineController.kt`, `LabRuntime.kt`):**
  - `ACTION_LAB_START` в `AirPlayService.onStartCommand` проверяет `labObserver?.isServerDesired() == false` и завершает службу без запуска сервера, если режим уже сброшен в `OFF`.
  - В `ReceiverEngineController` добавлена асинхронная остановка `driver.stop(onStopped)` со счётчиком поколений `stopGeneration` и таймером `TIMER_STOP` (`10 с`): `STATE_OFF` (и `ERROR_STAGE_USER_STOPPED` для уведомления) публикуется только после завершения `stopServer()`/`stopService()` в `LabRuntime.mainHandler`. Новый старт инкрементирует `stopGeneration`, отменяя устаревший callback.

---

## 4. Результаты проверок по слоям

### 4.1. Чистые JVM unit-тесты

| Репозиторий / модуль / набор | Всего | Ошибки | Пропуски | Лог |
|---|---:|---:|---:|---|
| `KinoTV` `:core:test` (`M45LifecycleTest` 5, `M45ReconciliationTest` 7, `M46RecoveryTest` 2, `M46LifecycleAndDetectionTest` 3, базовые 38) | 55 | 0 | 0 | `kinotv-m46-tests.log` / `m46-after.log` |
| `KinoTV-Receiver` `ReceiverEngineControllerTest` (вкл. асинхронную остановку, тайм-аут и вытеснение новым стартом) | 13 | 0 | 0 | `receiver-m46-build.log` |
| **Итого JVM** | **68** | **0** | **0** | — |

### 4.2. Robolectric API 28

| Репозиторий / вариант | Всего | Ошибки | Пропуски | Лог |
|---|---:|---:|---:|---|
| `KinoTV` `app:testDebugUnitTest` (вкл. `M45IpcAndZeroIdleTest` 6, `M46AsyncIpcRaceTest` 4) | 65 | 0 | 0 | `kinotv-m46-tests.log` |
| `KinoTV` `app:testLiveDebugUnitTest` (вкл. `M45IpcAndZeroIdleTest` 6, `M46AsyncIpcRaceTest` 4) | 35 | 0 | 0 | `kinotv-m46-tests.log` |
| `KinoTV` `app:testReceiverLabUnitTest` (вкл. `M45IpcAndZeroIdleTest` 6, `M46AsyncIpcRaceTest` 4) | 35 | 0 | 0 | `kinotv-m46-tests.log` |
| `KinoTV` `app:testReleaseUnitTest` (вкл. `M45IpcAndZeroIdleTest` 6, `M46AsyncIpcRaceTest` 4) | 35 | 0 | 0 | `kinotv-m46-tests.log` |
| `KinoTV-Receiver` `ReceiverSessionActivityTest` | 4 | 0 | 0 | `receiver-m46-build.log` |
| **Итого Robolectric** | **174** | **0** | **0** | — |

- Все 3 сценария задержки привязки повторены **по 10 раз** в `M46AsyncIpcRaceTest` с управляемым `ManualExecutor` и проверкой полной истории `setModeHistory`.
- **Суммарно по всем прогонам: 242/242 (0 падений, 0 ошибок, 0 пропусков).** Часть общих тестовых классов повторяется между вариантами сборки.

### 4.3. Не проверялось (требуется физическое оборудование — этап M5)

- Fire TV Stick 4K Max (`AFTKA`), установка по `adb`, межпроцессный Binder IPC между реальными процессами API 28.
- Работа `libairplay_native.so` (`armeabi-v7a`), реальный mDNS, аппаратный `MediaCodec`/Oboe, ввод PIN с Mac, зеркалирование, аудио и прямое видео HLS.
- `ALWAYS` поверх YouTube/Netflix, ограничения background Activity start Fire OS 7, реальные замеры PSS/CPU, сон, перезагрузки и 30-минутный прогон (`H01`–`H19`).

---

## 5. APK, SHA-256, среда сборки и Lint (`apk-audit-m46.txt`)

- **KinoTV:** JDK `17.0.21.1`, Gradle `8.9`, `compileSdk`/`targetSdk = 35`, `build-tools 37.0.0`.
- **KinoTV-Receiver:** JDK `21.0.13.0.3`, Gradle `9.8.1`, `compileSdk`/`targetSdk = 37`, `build-tools 37.0.0`, NDK `28.2.13676358`, CMake `3.22.1`, ABI `armeabi-v7a`.
- **Общий V2-сертификат подписи лабораторной пары** (`app-receiverLab.apk` + `kinotv-receiver-lab-armeabi-v7a.apk`):  
  `SHA-256: 40efbaabe2819d3a9f2eef5a5b1aad7ab275c16ae65b494971dc19021653c672`

| APK | Пакет | Разрешения | SHA-256 |
|---|---|---|---|
| `app-debug.apk` | `dev.kinotv.launcher.debug` | 0 | `893d5e992c1bd1eb5eb502ad1bf0a1c8f5a623b85275c008b1c1b8cd443d2074` |
| `app-debug-androidTest.apk` | `dev.kinotv.launcher.debug.test` | `REORDER_TASKS` | `a17680ac60d81f0588f34576bb5076b958fe41b0803b1ca0e0966dce66371a86` |
| `app-liveDebug.apk` | `dev.kinotv.launcher.live` | 0 | `139f54e10b45b2c6ba72534144d16c3b370e936097f31cb760266a7865abb7a9` |
| `app-receiverLab.apk` | `dev.kinotv.launcher.receiverlab` | `RECEIVER_IPC_V1` | `1cc2ab0c596985caa571eb99b35949b5e51df35c23154dcc40acd736a1ce24a9` |
| `app-release-unsigned.apk` | `dev.kinotv.launcher` (unsigned) | 0 | `3e76d833b4767c2c89d03161eb71d717a354d89c63cc173faec52d7846584912` |
| `kinotv-receiver-lab-armeabi-v7a.apk` | `dev.kinotv.receiver.lab` (`armeabi-v7a`) | `RECEIVER_IPC_V1` + сетевые/FGS/POST_NOTIFICATIONS/WAKE_LOCK | `7faed7b20207404f527f66b8ee8755bc0dfedfb7facde6888f418f08f4f36a4b` |

- Все 6 `.so` в `kinotv-receiver-lab-armeabi-v7a.apk` проверены через `llvm-readelf -d` и `llvm-strings`: **0 локальных путей**.
- **Примечание по DEX стандартных APK:** стандартные APK (`debug`, `liveDebug`, `release`) не содержат `RECEIVER_IPC_V1` и отключают IPC в рантайме (`Capabilities(receiverIpcAvailable = false)`); классы AIDL-клиента остаются в `src/main` для сборки `ReceiverIpcContractTest` во всех вариантах.
- **Lint (свежие XML, без подавлений, 0 ошибок):** `debug` — `255` предупреждений (`+0` к M4.5: `UnusedResources` 244, `AndroidGradlePluginVersion` 3, `DiscouragedApi` 3, `AppBundleLocaleChanges` 1, `DataExtractionRules` 1, `IconMissingDensityFolder` 1, `OldTargetApi` 1, `ViewConstructor` 1); `receiverLab` — `254` предупреждения (`+0` к M4.5: `AndroidGradlePluginVersion` 2); `lintVitalRelease` — `0` ошибок. **0 новых предупреждений Kotlin/lint** в файлах M4.6.
