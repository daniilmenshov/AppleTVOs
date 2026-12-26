# KinoTV — отчёт этапа M4 (M4.0–M4.4)

**Статус этапа M4:** **готово к испытаниям** (локальная сборка, JVM/Robolectric API 28 + native graphics, реальная сборка приёмника `armeabi-v7a` из исходников AirShow `v1.0.0`, подписанная лабораторная пара APK). Физический Fire TV Stick 4K Max (AFTKA), MacBook, iPhone/iPad и эмулятор AVD (`/dev/kvm` отсутствует) **не запускались** и **не подключались**.

> Исторический отчёт M3.1 (`docs/TEST-REPORT.md`) сохранён без изменений.

---

## 1. Входные регрессии `M4EntryTest`: 9/9 красных → 9/9 зелёных

### Исходное состояние до правок (`m4entry-before.log`)

Команда: `./gradlew :app:testDebugUnitTest --tests '*M4EntryTest'`

```text
M4EntryTest > R4_staleEndCannotAnnounceUnregisteredService FAILED (AssertionError at M4EntryTest.kt:60)
M4EntryTest > B2_hideUiIsNotCriticalMemoryPressure FAILED (AssertionError at M4EntryTest.kt:37)
M4EntryTest > R2_secondSenderCannotReplacePairing FAILED (ComparisonFailure at M4EntryTest.kt:50)
M4EntryTest > R3_backCancelsAndLateAcceptanceCannotStart FAILED (AssertionError at M4EntryTest.kt:55)
M4EntryTest > R5_zeroSequenceCannotReplaceLiveSnapshot FAILED (AssertionError at M4EntryTest.kt:64)
M4EntryTest > B3_sixKeysCanOpenControls FAILED (ComparisonFailure at M4EntryTest.kt:41)
M4EntryTest > R6_acceptanceAloneDoesNotProvePlayback FAILED (AssertionError at M4EntryTest.kt:68)
M4EntryTest > B1_chooseFolderBeforePersisting FAILED (AssertionError at M4EntryTest.kt:31)
M4EntryTest > R1_ignoreIncomingWhenDisabled FAILED (ComparisonFailure at M4EntryTest.kt:46)
9 tests completed, 9 failed
BUILD FAILED in 16s
```

### Итоговое состояние после правок (`m4entry-after.log` и финальный прогон)

| ID | Тест | Как закрыто | Итог |
|---|---|---|---|
| **B1** | `B1_chooseFolderBeforePersisting` | При наличии существующих папок `S05 → В папку` открывает экран выбора `S05b` («Новая папка» + список папок с отметками дубликата/заполненности) без записи до явного выбора. Путь `+` внутри папки сохранён. | **проверено** |
| **B2** | `B2_hideUiIsNotCriticalMemoryPressure` | В `ImageCache.onTrimMemory` введён явный разбор уровней 5/10/15/20/40/60/80: `TRIM_MEMORY_UI_HIDDEN` (20), 5, 10, 40, 60 не отключают blur; 15 и 80 отключают до `onReturnToForeground()`. Добавлена инвалидация `invalidatePackage()` и ограниченный `MediaWorkPool` (`ArrayBlockingQueue(64)`). | **проверено** |
| **B3** | `B3_sixKeysCanOpenControls` | Из `pin0` одиночное нажатие влево переводит фокус на часы (`clock`), OK открывает `S09`; `Back` возвращает `clock` → `pin0`. Автоповтор удержания влево (`RemoteAdapter` → `isRepeat = true`) останавливается на `pin0`. В `S09` добавлена 6-я прокручиваемая строка «Управление плитками», в `S06b` — экранная кнопка «Действия» (`S05c`). | **проверено** |
| **R1** | `R1_ignoreIncomingWhenDisabled` | `IncomingSession` при выключенном приёмнике (`OFF`/незарегистрирован) игнорируется; экран остаётся на `S02`. | **проверено** |
| **R2** | `R2_secondSenderCannotReplacePairing` | При активном `PAIRING`/`CONNECTING`/`STREAMING` второй отправитель получает `BUSY` без подмены `sessionId`, PIN и без дубликата `S15`. | **проверено** |
| **R3** | `R3_backCancelsAndLateAcceptanceCannotStart` | `Back` или «Отклонить» на `S15` отзывает сеанс (`Effect.RejectReceiverSession`), записывает `sessionId` в `cancelledSessionIds`, очищает PIN и блокирует позднее `SessionAccepted`. | **проверено** |
| **R4** | `R4_staleEndCannotAnnounceUnregisteredService` | Устаревший `SessionEnded` не переводит `ERROR`/`STOPPING`/незарегистрированное состояние в `ADVERTISED`. | **проверено** |
| **R5** | `R5_zeroSequenceCannotReplaceLiveSnapshot` | В одной эпохе `instanceId` строго отбрасываются события с `sequence <= current.sequence`, включая `0` после положительного номера. | **проверено** |
| **R6** | `R6_acceptanceAloneDoesNotProvePlayback` | `SessionAccepted` переводит приёмник строго в `CONNECTING` (тайм-аут первого кадра 10 с). Переход в `STREAMING` — только после `FirstFrameRendered` либо подтверждённого аудиовывода. | **проверено** |

---

## 2. Полная статистика тестов, компиляции и lint

Все 6 наборов тестов выполнены повторно после финальных правок UI:

| Модуль / вариант | Тестов | Упало | Ошибок | Пропущено |
|---|---:|---:|---:|---:|
| `:core:test` (JVM) | 38 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` (Robolectric API 28 + native graphics) | 55 | 0 | 0 | 0 |
| `:app:testLiveDebugUnitTest` | 25 | 0 | 0 | 0 |
| `:app:testReceiverLabUnitTest` | 25 | 0 | 0 | 0 |
| `:app:testReleaseUnitTest` | 25 | 0 | 0 | 0 |
| `KinoTV-Receiver :app:testLabDebugUnitTest` (JVM) | 9 | 0 | 0 | 0 |
| **Итого** | **177** | **0** | **0** | **0** |

- **Предупреждения Kotlin (`build-m4.log`):** `0`.
- **Lint (`lintDebug`, `lintReceiverLab`, `lintVitalRelease`):** `0` ошибок `Error`/`Fatal` (`lint-results-debug.xml`: 255 предупреждений, `lint-results-receiverLab.xml`: 254 предупреждения).
- **Новые наборы M4:**
  - `M4EntryTest` (9 тестов — B1–B3, R1–R6).
  - `M4VerificationTest` (9 тестов — V01–V12 на стороне оболочки, B2 trim-уровни 5/10/15/20/40/60/80, `invalidatePackage`, ограниченный `MediaWorkPool`, сохранение hero на оверлеях, асинхронный `StartupGuard`, `StageLayout.dispatchDraw`).
  - `ReceiverIpcContractTest` (3 теста — `IReceiverV1` AIDL Stub/Parcel round-trip без PIN/PII, отклонение неверной подписи/версии V02, колбэки/смерть Binder/отписка V03).
  - `ManifestAndReleasePolicyTest.receiverLabBindingsAndManifestPolicy` (проверка `receiverLab`: реальные `FireCatalog`/`LaunchResolver`/`ReceiverIpcClient`, только `RECEIVER_IPC_V1`, без `INTERNET`/`CATEGORY_HOME`/`SYSTEM_ALERT_WINDOW`).
  - `ReceiverEngineControllerTest` (9 тестов — полный жизненный цикл, `OFF` во время `STARTING`, `BUSY`, `reject` + ротация PIN, потеря сети и восстановление, тайм-аут 10 с первого кадра + 1 повтор, audio-only без видеодекодера + `AudioFocus`, отсутствие полей PIN/IP/MAC/URI в `ReceiverSnapshotParcel`, `ReceiverPartnerVerifier`).

### Обоснование изменённых существующих тестов (в рамках M4.md §M4.4)

1. **`ReducerTest.t25_to_t28_receiverGuards`:** обновлено под новую модель M4.3 — перед проверкой `S15`/`S16` приёмник явно включается и получает подтверждение регистрации (`registered = true`), перед `STREAMING` отправляется `FirstFrameRendered`. Все проверки `OFF` и T25–T28 сохранены.
2. **`FlowProbeTest`:**
   - Навигация до `pin0` заменена с устаревшего `repeat(6) { LEFT }` на явное перемещение по ID узлов (проверены переход на `clock`, открытие `S09`, `Back` и остановка автоповтора на `pin0`).
   - В `crossProcessStartupGuardTripsS25AfterTwoCrashesWithin60Seconds` добавлен `guard.awaitIdle()` перед запуском третьего симулированного процесса, так как запись маркера `StartupGuard` вынесена на фоновый упорядоченный поток `kino-guard`.

---

## 3. Реальный приёмник AirPlay (`KinoTV-Receiver` из AirShow `v1.0.0`)

### Зафиксированные ревизии (`UPSTREAM-REVISIONS.txt`)

| Компонент | Commit |
|---|---|
| `airshow` (`v1.0.0`) | `b384fabbf67998c5f47a897e1f402e787755eb91` |
| `UxPlay` | `df67c212a433cf6dda3676dd40c097900d24e645` |
| `ffmpeg` | `38b88335f99e76ed89ff3c93f877fdefce736c13` |
| `libplist` | `f41b1ea67045e0c09339974d83e389972d84f166` |
| `openssl-cmake` (OpenSSL 3.4.4) | `4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8` |

Чистая исходная ревизия AirShow `v1.0.0` предварительно собрана под `armeabi-v7a` (`app-debug.apk`, 29 861 387 байт, SHA-256 `1a87e6b5fb0d182d509d74d24e5ba303778db549a048bf5ccac22065180dd671`, `lib/armeabi-v7a/libairplay_native.so` — `ELF32 ARM EABI5`). Сборка потребовала JDK 21, SDK 37, NDK 28.2, CMake 3.22 и системного `/usr/bin/python3` (исключение `pyenv` shims из `PATH` при кросс-сборке OpenSSL).

### Изолированный вариант `dev.kinotv.receiver.lab` (`receiver-lab-changes.patch`)

- **Изоляция манифеста:** удалены `SYSTEM_ALERT_WINDOW`, `RECEIVE_BOOT_COMPLETED`, `MainActivity`, `SettingsReceiver`, `FileProvider` и отладочный `androidx.compose.ui.tooling.PreviewActivity`; `BootReceiver` выключен (`enabled=false`, `exported=false`); `AirPlayService` остаётся `exported=false` в основном процессе. Экспортируются **только** `ReceiverBridgeService` и `ReceiverSessionActivity`, оба защищены разрешением уровня `signature` (`dev.kinotv.permission.RECEIVER_IPC_V1`).
- **Минимальный простой по ОЗУ и батарее:** собственный `LabReceiverApp` без Hilt/Compose; в `OFF` сервис остановлен; в ожидании `ADVERTISED` нет `PARTIAL_WAKE_LOCK`, нет `MediaCodec`, нет `EGL`/`SurfaceTexture`, нет опроса сети (только пассивный `ConnectivityManager.NetworkCallback`). `VideoRenderer.releasePipelineOnStop = true` немедленно освобождает GL/Surface после `stopSession()`.
- **Нативные и медиа-доработки:** потокобезопасная очистка регистраций (`reg_lock`), событие `onPairingVerified()` из `_register_client()`, `nativeClearRegistrations`, `nativeRotatePin`, `nativeDisconnectClients`, фильтрация строк с PIN в `_log_callback`, колбэк завершения/ошибки в `NsdServiceManager` с защитой от дублирования регистрации, честный `fitCenter` viewport и `onFirstFrameRendered` в `VideoPipeline` / `AirPlayVideoPlayer`, приоритет H.264 на Fire OS API ≤ 28 и запрет программного фолбэка выше `1920×1080` в `DecoderSelector`.
- **Обработка аудио и сеанса:** `AudioFocusRequest` (`FAILED` → `ERROR(AUDIO_FOCUS_DENIED, "audio_focus")`, `LOSS` → завершение сеанса, `LOSS_TRANSIENT` → mute, `CAN_DUCK` → 20% gain), audio-only поток без создания видеодекодера, постоянное уведомление в `ALWAYS` без PIN с кнопкой «Остановить».
- **Лёгкий интерфейс `ReceiverSessionActivity`:** чистые Android Views по координатам `S15`/`S16`/`S17` `1920×1080` (RU/DE), локальный PIN хранится только в памяти процесса и никогда не передаётся через IPC.

### Цепочка диагностики чёрного экрана

`ReceiverEngineController` ведёт кольцевой журнал (32 записи, без PIN/IP/MAC/URI) с относительным временем `relativeMs` и очищенным кодом по стадиям:
`abi/native_init` → `permission` → `network` → `httpd` → `register` (NSD, 10 с) → `pairing` (PIN, 60 с) → `audio_focus` → `video_format` → `decoder` → `surface` → `first_frame` (10 с) → `audio`.

---

## 4. Исправления в ходе визуального осмотра и финальной проверки

1. В `Reducer.kt` (`onReceiverChanged` и `onReceiverError`) учтено состояние `CONNECTING`, чтобы ошибки после закрытия `S15` (например, `AUDIO_FOCUS_DENIED`) гарантированно показывали `S17`.
2. В `TileMenu.kt` поднят `zOrder` (`6.8f–7.5f`), чтобы меню `S05c` не перекрывалось карточками открытой папки `S06b`.
3. В `TileView.kt` увеличен горизонтальный отступ кнопок (`26f`) и добавлено мягкое автомасштабирование текста до `78%` для длинных немецких подписей при 125% (`S14-DE-125.png`).
4. На всех скриншотах `S15-RU`/`S15-DE` отображается только маска `"• • • •"` без реальных цифр PIN.

---

## 5. Аудит 6 APK (`apk-audit.txt`)

| Файл | Пакет | Байт | SHA-256 | ABI / права / подпись |
|---|---|---:|---|---|
| `app-debug.apk` | `dev.kinotv.launcher.debug` | 3 912 053 | `e81856205512ff6e79bdbd3ace834b740a7ced98aa57209a248bb1bafe1f0983` | 0 разрешений, без `CATEGORY_HOME`, debug-подпись |
| `app-liveDebug.apk` | `dev.kinotv.launcher.live` | 3 879 519 | `da7591ef5557d780f751929820ac86af1834272b7cf914dba04a55fda22cb1d6` | 0 разрешений, без `CATEGORY_HOME`, DEX чист (`[]`), debug-подпись |
| `app-receiverLab.apk` | `dev.kinotv.launcher.receiverlab` | 3 879 239 | `daf805db71c5882bcca5e064373b214f6c248bbea09e4daa4a3a4f42fdc4d8c2` | только `RECEIVER_IPC_V1` + `<queries> dev.kinotv.receiver.lab`, 0 сетевых прав, DEX чист (`[]`), SHA-256 сертификата `40efbaab…3c672` |
| `app-release-unsigned.apk` | `dev.kinotv.launcher` | 3 227 052 | `4a3ea123e853c77fa89ff63f336184265631178e0e7eb4fbc8e4f842691352dd` | 0 разрешений, без `CATEGORY_HOME`, `allowBackup=false`, `usesCleartextTraffic=false`, DEX чист (`[]`), **не подписан** |
| `app-debug-androidTest.apk` | `dev.kinotv.launcher.debug.test` | 2 695 800 | `a17680ac60d81f0588f34576bb5076b958fe41b0803b1ca0e0966dce66371a86` | инструментальные тесты для эмулятора API 28 |
| `kinotv-receiver-lab-armeabi-v7a.apk` | `dev.kinotv.receiver.lab` | 29 922 691 | `5be43ba17caf2339a8fb9a6c1022f99eb503eaed0fac62ea85c1fddbaa5e6663` | `armeabi-v7a` (`ELF32 ARM EABI5`), `RECEIVER_IPC_V1` (`signature`), без `SYSTEM_ALERT_WINDOW`/`RECEIVE_BOOT_COMPLETED`/`MainActivity`/`SettingsReceiver`/`FileProvider`/`PreviewActivity`, **идентичный** SHA-256 сертификата `40efbaab…3c672` |

- Полный SHA-256 подписи лабораторной пары: `40efbaabe2819d3a9f2eef5a5b1aad7ab275c16ae65b494971dc19021653c672`.
- Проверка утечек путей (`LOCAL_PATH_HITS`): `0`.
- Сканирование DEX (`release`, `liveDebug`, `receiverLab`) на `DemoCatalog|FakeClock|FakeReceiver|ScenarioPicker|org/robolectric|junit`: `[]`.

---

## 6. Граница проверенного и непроверенного

- **Проверено локально:** логика `:core`, `M4EntryTest`, `M4VerificationTest`, `ReceiverIpcContractTest` (AIDL `Stub`/`Parcel`), `ReceiverEngineControllerTest` (JVM-машина состояний), политика манифестов/DEX/подписей 6 APK, сборка реального нативного `libairplay_native.so` (`armeabi-v7a`), скриншоты RU/DE 100/125% в Robolectric API 28 + native graphics.
- **Не проверялось (требуется этап M5 на оборудовании):** реальный Binder IPC между двумя процессами на Android/ARM, запуск `libairplay_native.so` на AFTKA, mDNS-обнаружение на MacBook/iPhone/iPad, реальное декодирование H.264/HEVC и звук AAC/ALAC через Oboe/MediaCodec, фон поверх сторонних приложений, сон/перезагрузка, смена Wi-Fi, 30-минутный прогон, замеры PSS и CPU. Подробная матрица — `docs/MATRIX.csv`, протокол M5 — `docs/M5-CHECKLIST.md`.
