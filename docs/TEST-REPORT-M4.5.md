# KinoTV — Отчёт о выполнении и проверке этапа M4.5

**Дата:** 2026-12-25  
**Статус:** исправления M4.5 **реализованы и проверены локально** (JVM + Robolectric API 28 + полная сборка обоих проектов, включая нативную библиотеку `armeabi-v7a`). Физические испытания на Fire TV Stick 4K Max (`AFTKA`) **не выполнялись** (этап M5 отложен до отдельного разрешения владельца).

> Исторические отчёты `docs/TEST-REPORT.md` (M3.1) и `docs/TEST-REPORT-M4.md` (M4.0–M4.4), а также папка и артефакты экспорта M4 оставлены без изменений.

---

## 1. Ограничения и границы соблюдения

- Только локальная разработка: подключений к Fire TV, `adb install`, реального mDNS-вещания и изменений DNS / Home / Amazon Launcher / Projectivy **не было**.
- Без покупок, iCloud, новых экранов и изменения темы; управление — штатный 6-кнопочный пульт ТВ (стрелки, OK, Back).
- Раздельные APK сохранены; стандартные сборки (`debug`, `liveDebug`, `release`) не запрашивают разрешений; режим AirPlay по умолчанию `OFF`; `ALWAYS` включается только после явного подтверждения; автозапуск при загрузке Fire OS отсутствует.
- Файл `M45LifecycleTest.kt` из пакета аудита перенесён без единого изменения (`diff` с эталоном пустой).
- В экспортируемых исходниках, логах, патчах, отчёте и снимках отсутствуют ключи подписи, пароли, токены, `local.properties`, `gcs-mirror.gradle.kts`, реальные цифры PIN и локальные пути сборочной машины.

---

## 2. Воспроизведение базовых падений на исходном M4 (`m45-before.log` → `m45-after.log`)

До внесения правок на неизменённой логике M4 скомпилировались и упали **5 из 5** проверок `dev.kinotv.core.M45LifecycleTest` (код возврата `1`, см. `m45-before.log`):

| Тест | На M4 до правок | После исправлений M4.5 |
|---|---|---|
| `visibleRestoredAfterAsyncLoad` | FAIL (нет команды старта `VISIBLE` после загрузки настроек) | PASS (`m45-after.log`, `core:test`) |
| `alwaysRestoredAfterAsyncLoad` | FAIL (нет команды старта `ALWAYS` при подтверждённом режиме) | PASS |
| `lateStreamingCannotOverrideOff` | FAIL (поздний `STREAMING` перезаписывает `OFF`) | PASS |
| `staleEpochIsNotReaccepted` | FAIL (после `A10 → B1 → A11` снова принята эпоха `A`) | PASS |
| `missingAtBootMustBeReported` | FAIL (отсутствующий пакет оставался `UNKNOWN`) | PASS |

---

## 3. Реализованные исправления M4.5

### §2. Жизненный цикл, централизованное согласование и идентичность IPC
- **`UiState.kt`, `Effect.kt`, `ReceiverPort.kt`, `Reducer.kt`:**
  - Введено централизованное согласование `reconcileReceiver` для обеих очередностей `StateReady` и `Visibility`, повторного `Resume`, поздних снимков и восстановления связи.
  - Добавлены поля `retiredReceiverEpochs`, `receiverCommandInFlight`, `receiverCommandRequestId`, `receiverCapabilitiesFetched`, `receiverPausedForHiddenVisible`, `receiverStopRequestedByUser` и константа `ReceiverSnapshot.ERROR_STAGE_USER_STOPPED = "user_stopped_notification"`.
  - Явный `OFF` блокирует все активные состояния (`STARTING`, `ADVERTISED`, `PAIRING`, `CONNECTING`, `STREAMING`), закрывает `S15`/`S16`, отменяет таймеры и не вызывает `OpenReceiverSessionUi`.
  - Остановка из уведомления службы (`ERROR_STAGE_USER_STOPPED`) сохраняет `OFF` и отвязывает Binder, не перезапуская приёмник при возврате в KinoTV. При переходе на новую эпоху устаревший флаг `user_stopped_notification` игнорируется, если в полёте явная команда включения (`VISIBLE`/`ALWAYS`).
  - Пассивный локальный probe (`instanceId == ""`, `OFF`, `installed == true`) больше не перезаписывает уже известную удалённую эпоху и её `sequence`.
  - Ключ `cancelledSessionIds` привязан к `"$instanceId:$sessionId"`.
  - Внутри одной эпохи требуется строго `seq > current.sequence` (сохраняет `R5`); для новой подтверждённой эпохи допускается начальный `seq = 0`.
  - Локальный `MISSING` (пустое `instanceId`, `seq = 0`) обрабатывается отдельно и отображается на UI вместе с ошибкой `UNAUTHORIZED_SIGNATURE` (`ReceiverStatus.kt`).
  - Выбор `ALWAYS` в `S14` больше не блокируется до первой привязки (блокируется только при отсутствии IPC, `MISSING`, `UNAUTHORIZED_SIGNATURE` или после получения реальных возможностей, если `ALWAYS` не поддержан).
- **`IReceiverV1.aidl` (оба репозитория), `ReceiverIpcClient.kt`, `EffectRunner.kt`, `ReceiverBridgeService.kt`:**
  - Добавлен метод `void setLocale(String locale);` в конец `IReceiverV1.aidl` (порядковый номер 8, побайтно идентичный в обоих проектах) и защита `enforcePartner()` в `ReceiverBridgeService.setLocale`.
  - `IReceiverCallbackV1` и `IBinder.DeathRecipient` привязаны к токену конкретной привязки (`bindingToken`). События от старой привязки, пустой или выведенной из оборота эпохи, молчаливая смена `instanceId` на той же привязке и невозрастающий `sequence` отбрасываются **до** изменения `lastSnapshot`.
  - `stopObserving()` сбрасывает `activeBindingToken` без вывода из оборота текущей эпохи процесса, чтобы последующий цикл включения работал штатно.
- **Почему прежние тесты не ловили маршрут IPC:** часть прежних проверок (`M4EntryTest`, `M4VerificationTest`) использует синтетические действия `IncomingSession` и `SessionAccepted` напрямую в `KinoReducer` и потому не проходит через `IReceiverCallbackV1` → `ReceiverIpcClient` → `EffectRunner` → `Action.ReceiverChanged`. Все прежние проверки сохранены без удаления; дополнительно добавлен сквозной тест `M45IpcAndZeroIdleTest.endToEndCallbackRouteThroughClientEffectRunnerAndReducer`, а также тест привязки callback / `DeathRecipient` (`bindingScopedCallbacksAndDeathRecipientDropStaleEventsBeforeLastSnapshot`).

### §3. Минимизация расхода ОЗУ при выключенном AirPlay (zero-idle в `OFF`)
- При холодном старте и `Resume` в `OFF` вызывается `Effect.ProbeReceiver` → `ReceiverIpcClient.probeLocalStatus()` (проверка пакета и подписи через `PackageManager` без `bindService` с `BIND_AUTO_CREATE`).
- В `KinoTV-Receiver` (`LabRuntime.kt`, `ReceiverEngineController.kt`) регистрация `NetworkCallback` перенесена из ленивой инициализации `LabRuntime.controller()` строго на время `mode != MODE_OFF`; при `MODE_OFF` и `stopFromNotification()` callback снимается.
- В `ReceiverEngineController.kt` добавлен флаг `wakeLockHeld`, чтобы вызовы `acquireSessionWakeLock()` и `releaseSessionWakeLock()` были строго сбалансированы (1:1 даже после 10 циклов и остановки из уведомления).
- Проверено счётчиками вызовов (`M45IpcAndZeroIdleTest` и `ReceiverEngineControllerTest`): в холодном `OFF`, при повторном `Resume` и открытии `S14` — **0** `bindService`, **0** вызовов `setMode`, **0** регистраций сети приёмника; после 10 циклов `VISIBLE ↔ OFF` и остановки из уведомления `bindCount == unbindCount == 11`, `activeConnections == 0`, баланс сетевых регистраций и wake-lock соблюдён.
- Реальные значения PSS/CPU на Fire OS будут сняты только в M5 (см. `docs/M5-CHECKLIST.md`).

### §4. Подтверждение фактического начала передачи
- Удалено преждевременное событие `onEngineAudioPlayoutStarted`, которое ранее переводило `CONNECTING → STREAMING` сразу при получении формата аудио.
- В нативном коде (`timeline_buffer.h`, `audio_output.h`, `audio_engine.h`, `audio_engine.cpp`, `native_bridge.cpp`) добавлены счётчик реальных декодированных семплов `mRealSamplesWritten` (без учёта заполнения тишиной при priming, сбрасывается в `flushAndReprime`) и lock-free атомарные счётчики `AudioPlayoutCounters` (`deliveredFrames`, `outputErrorCount`) без JNI и блокировок на аудиопотоке.
- В `AirPlayService.kt` и `ReceiverEngineController.kt` добавлены `onEngineAudioFormat` (остаётся в `CONNECTING`), `onEngineAudioSamplesRendered(sessionToken, renderedFrames, usingScreen)` (переход в `STREAMING` только при `renderedFrames > 0` и совпадении `sessionToken`) и `onEngineAudioOutputError`. Наблюдатель доставки аудио ограничен временем жизни `CONNECTING` (тик 40 мс, до 265 тиков).
- В `VideoPipeline.kt` и новом `FirstFrameGate.kt` проверяется успешный возврат `egl?.swap(window) == true` с проверкой `sessionToken` и потери `Surface`. В `AirPlayVideoPlayer.kt` слушатель первого кадра привязан к `sessionToken` конкретного воспроизведения.
- При отсутствии реального вывода срабатывает тайм-аут `10 с` с освобождением ресурсов и ошибкой.
- **Важное ограничение:** успешный программный callback (`deliveredFrames > 0`, `egl.swap == true`, `Player.Listener`) подтверждает работу программной ветки, но **не доказывает**, что изображение реально видно или звук слышен на физическом телевизоре. Это проверяется только на устройстве в M5.

### §5. Реальное окно `ReceiverSessionActivity`, пульт, локаль и детерминизм снимков
- В `ReceiverSessionActivity.kt` добавлен `removeControlsBar()`, вызываемый перед созданием новой панели в `renderSession()` и обнуляющий ссылку в остальных состояниях (при `CONNECTING → STREAMING` остаётся ровно одна панель, а при скрытии панели через 3 с на экране не остаётся текста ожидания).
- Повторные события `ACTION_DOWN` с `event.repeatCount > 0` для `OK`/`ENTER`/`BACK` игнорируются, чтобы удержание OK не открывало панель и сразу не останавливало сеанс; раздельные нажатия OK и Back завершают показ корректно.
- Локаль окна берётся из `EXTRA_LOCALE` / `LabRuntime.preferredLocale()` (синхронизируется через `IReceiverV1.setLocale` и `onNewIntent`), проверены RU на немецкой системе и DE на русской.
- Сняты 8 реальных Robolectric-снимков `ReceiverSessionActivity` с маскированным PIN (`•  •  •  •`, без настоящих цифр): `Receiver-S15-RU.png`, `Receiver-S15-DE.png`, `Receiver-S16-Connecting-RU.png`, `Receiver-S16-Streaming-RU.png`, `Receiver-S16-HiddenBar-RU.png`, `Receiver-S16-AudioOnly-RU.png`, `Receiver-S17-RU.png`, `Receiver-S17-DE.png`.
- В `FlowProbeTest.kt` зафиксированы часовой пояс `UTC` (с восстановлением в `finally`), детерминированные часы `12:00` / `Четверг, 1 января` (через `internal var timeProvider`/`dateProvider` в `UiBinder.kt`) и задержка стабилизации hero `400 мс`.

---

## 4. Результаты проверок по слоям

### 4.1. Чистые JVM unit-тесты (без Android framework)

| Репозиторий / модуль / набор | Всего | Ошибки | Пропуски | Лог |
|---|---:|---:|---:|---|
| `KinoTV` `:core:test` (в т.ч. `M45LifecycleTest` 5/5, `M45ReconciliationTest` 7/7) | 50 | 0 | 0 | `kinotv-m45-tests.log` / `m45-after.log` |
| `KinoTV-Receiver` `ReceiverEngineControllerTest` | 12 | 0 | 0 | `receiver-m45-build.log` |
| **Итого JVM** | **62** | **0** | **0** | — |

### 4.2. Robolectric API 28 (локальная симуляция Android framework)

| Репозиторий / вариант | Всего | Ошибки | Пропуски | Лог |
|---|---:|---:|---:|---|
| `KinoTV` `app:testDebugUnitTest` (в т.ч. `M45IpcAndZeroIdleTest` 3/3) | 58 | 0 | 0 | `kinotv-m45-tests.log` |
| `KinoTV` `app:testLiveDebugUnitTest` (в т.ч. `M45IpcAndZeroIdleTest` 3/3) | 28 | 0 | 0 | `kinotv-m45-tests.log` |
| `KinoTV` `app:testReceiverLabUnitTest` (в т.ч. `M45IpcAndZeroIdleTest` 3/3) | 28 | 0 | 0 | `kinotv-m45-tests.log` |
| `KinoTV` `app:testReleaseUnitTest` (в т.ч. `M45IpcAndZeroIdleTest` 3/3) | 28 | 0 | 0 | `kinotv-m45-tests.log` |
| `KinoTV-Receiver` `ReceiverSessionActivityTest` | 4 | 0 | 0 | `receiver-m45-build.log` |
| **Итого Robolectric** | **146** | **0** | **0** | — |

**Суммарно по всем прогонам: 208/208 пройдено (0 падений, 0 ошибок, 0 пропусков).** Часть общих тестовых классов `KinoTV` повторяется между вариантами сборки (`debug`, `liveDebug`, `receiverLab`, `release`).

### 4.3. Не проверялось (требует физического оборудования — этап M5)

- Fire TV Stick 4K Max (`AFTKA`), реальная установка `adb`, эмулятор AVD.
- Реальный межпроцессный Binder IPC между установленными APK на API 28.
- Фактическая работа `libairplay_native.so` (`armeabi-v7a`), аппаратный `MediaCodec` H.264/HEVC и реальный аудиовывод Oboe на ТВ.
- Реальный mDNS-поиск с MacBook/iPhone/iPad, ввод PIN, прямое видео HLS, фоновый запуск `ReceiverSessionActivity` в `ALWAYS` поверх других приложений.
- Реальные замеры PSS, CPU, температуры, 3 цикла сна, 2 перезагрузки и 30-минутный прогон (`H01`–`H19`).

---

## 5. Двухпрогонная пиксельная стабильность (`pixel-stability-m45.txt`)

Команда: `./gradlew :app:testLiveDebugUnitTest :app:testReleaseUnitTest --tests '*FlowProbeTest' --rerun-tasks` (сравнение прогона 1 и прогона 2 через PIL):

| Файл | Различающихся пикселей | `above8` | `max` | `meanARGB` |
|---|---:|---:|---:|---:|
| `FirstLiveDebug.png` | `0 / 2 073 600` | `0` | `0` | `0.000000` |
| `FirstRelease.png` | `0 / 2 073 600` | `0` | `0` | `0.000000` |
| `FirstLiveDebug` vs `FirstRelease` (run 2) | `0 / 2 073 600` | `0` | `0` | `0.000000` |

Оба снимка проверены визуально: часы `12:00`, стабильное состояние hero «Приём экрана Mac». Все 8 снимков `Receiver-*.png` также проверены визуально: маскированный PIN (`•  •  •  •`), одна панель в `CONNECTING`/`STREAMING`, чистый чёрный кадр в `HiddenBar` без оставшегося текста ожидания, корректные RU/DE на `S15`/`S17` (`audio_output`).

---

## 6. Среда сборки, APK, SHA-256 и состав нативных библиотек (`apk-audit-m45.txt`)

- **KinoTV:** JDK `17.0.21.1`, Gradle `8.9`, `compileSdk`/`targetSdk = 35`, `build-tools 37.0.0`.
- **KinoTV-Receiver:** JDK `21.0.13.0.3`, Gradle `9.8.1`, `compileSdk`/`targetSdk = 37`, `build-tools 37.0.0`, NDK `28.2.13676358`, CMake `3.22.1`, ABI `armeabi-v7a`.
- **Команда полной сборки приёмника:** `./gradlew --init-script <local-maven-mirror> -Pabis=armeabi-v7a :app:testLabDebugUnitTest :app:assembleLabDebug --rerun-tasks` (с очисткой пути pyenv для корректного `FindPython` в CMake 3.22.1).
- **Общий сертификат подписи лабораторной пары** (`app-receiverLab.apk` и `kinotv-receiver-lab-armeabi-v7a.apk`):  
  `SHA-256: 40efbaabe2819d3a9f2eef5a5b1aad7ab275c16ae65b494971dc19021653c672` (`CN=Android Debug`, V2 verified).

| APK | Пакет | Разрешения | SHA-256 |
|---|---|---|---|
| `app-debug.apk` | `dev.kinotv.launcher.debug` | 0 | `92ed875dadc37ab2c2ebd78f0b80830869b8ef3f4b70b29c6b1294aad4659331` |
| `app-debug-androidTest.apk` | `dev.kinotv.launcher.debug.test` | `REORDER_TASKS` | `a17680ac60d81f0588f34576bb5076b958fe41b0803b1ca0e0966dce66371a86` |
| `app-liveDebug.apk` | `dev.kinotv.launcher.live` | 0 | `8a8d16d223d96239369a7cf272901713dbb19804ad6d7ae6e6c97af3fe3f0f45` |
| `app-receiverLab.apk` | `dev.kinotv.launcher.receiverlab` | `RECEIVER_IPC_V1` | `993bb4508a27cc47b0112a1d0a4dfb10441072130c0a12c8645a26951e6d1623` |
| `app-release-unsigned.apk` | `dev.kinotv.launcher` (unsigned) | 0 | `6148741a5f216827f9979ef1323063f041b49870556910ffed5f31cee97f4245` |
| `kinotv-receiver-lab-armeabi-v7a.apk` | `dev.kinotv.receiver.lab` (`armeabi-v7a`) | `RECEIVER_IPC_V1` + сетевые/FGS/POST_NOTIFICATIONS/WAKE_LOCK | `545a454c25cd9fd93b364f3c4b2d5dffb54db77b62a1622fcc3db1e0c218ac46` |

- **Примечание по DEX стандартных APK:** стандартные сборки (`debug`, `liveDebug`, `release`) не содержат разрешения `dev.kinotv.permission.RECEIVER_IPC_V1` и не запускают IPC (`Capabilities(receiverIpcAvailable = false)`), однако сами классы AIDL-клиента (`IReceiverV1`, `IReceiverCallbackV1`, `ReceiverSnapshotParcel`, `ReceiverIpcClient`) находятся в `src/main` и присутствуют в DEX (используются для компиляции `ReceiverIpcContractTest` на всех вариантах).
- **Нативные библиотеки (`armeabi-v7a`):** `libairplay_native.so` (1 438 692 Б), `libc++_shared.so` (850 380 Б), `libcrypto.so` (3 032 664 Б), `liboboe.so` (191 588 Б), `libandroidx.graphics.path.so` (7 252 Б), `libdatastore_shared_counter.so` (4 416 Б).
  - `DT_NEEDED` для `libairplay_native.so`: `liboboe.so`, `libmediandk.so`, `libm.so`, `liblog.so`, `libandroid.so`, `libcrypto.so`, `libc++_shared.so`, `libdl.so`, `libc.so`.
  - Проверка `llvm-strings` на всех 6 `.so`: **0 локальных путей** сборочной машины.

---

## 7. Классификация предупреждений Lint и компилятора

Подавления lint (`@Suppress`/`lint.xml`) не добавлялись. Все ошибки lint равны **0** (`lintDebug`, `lintReceiverLab`, `lintVitalRelease`):

| Issue ID | Severity | `debug` | `receiverLab` | Примечание |
|---|---|---:|---:|---|
| `UnusedResources` | Warning | 244 | 244 | Неиспользуемые шаблонные/резервные ресурсы (без изменений с M4) |
| `AndroidGradlePluginVersion` | Warning | 3 | 2 | Внешняя проверка доступности AGP `9.5.3` поверх `8.7.2` |
| `DiscouragedApi` | Warning | 3 | 3 | Фиксированная ориентация ТВ (`AndroidManifest.xml:38`) и `getIdentifier` (`HomeActivity.kt:273,279`) |
| `AppBundleLocaleChanges` | Warning | 1 | 1 | Динамическая смена локали без Play Core (для sideload APK) |
| `DataExtractionRules` | Warning | 1 | 1 | Атрибут `allowBackup="false"` без XML для Android 12+ |
| `IconMissingDensityFolder` | Warning | 1 | 1 | Нет папок hdpi/mdpi/xxhdpi (цель — TV xhdpi) |
| `OldTargetApi` | Warning | 1 | 1 | Проверка более нового API поверх `targetSdk = 35` |
| `ViewConstructor` | Warning | 1 | 1 | `HeroView` создаётся программно |
| **Всего** | **0 Error** | **255** (+4 к 251 из аудита M4) | **254** (+3 к 251 из аудита M4) | **0 новых предупреждений в файлах M4.5** |

- Компиляция Kotlin в `KinoTV`: **0 предупреждений**.
- Компиляция Kotlin в `KinoTV-Receiver`: устранено предупреждение `Locale("ru", "RU")` в `ReceiverSessionActivityTest.kt`; остались только исходные предупреждения upstream AirShow (`MainActivity.kt`, `DacpController.kt`, `AirPlayService.kt`, `VideoControls.kt`) и штатное `[CXX5202]` (32-bit `armeabi-v7a`).

---

## 8. Переход к M5

Все программные критерии M4.5 выполнены. Физические испытания (`H01`–`H19`, замеры PSS/CPU и проверка `ALWAYS` на Fire OS 7) описаны в обновлённом `docs/M5-CHECKLIST.md` и выполняются только после отдельного разрешения владельца.
