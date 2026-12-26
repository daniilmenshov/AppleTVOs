# KinoTV — STATUS

**Текущий этап:** M5.5 launcher изменения собраны и проверены локально; физическая проверка на Fire TV ещё не выполнялась. К стику не подключались, Projectivy не меняли.

## Сводка по этапам

| Этап | Статус | Примечание |
|---|---|---|
| M0–M3 | Выполнено | Базовая архитектура (`:core` + `:app`), 22 сцены, RU+DE, атомарное хранилище, политика release. |
| M3.1 | Выполнено | Закрыты дефекты `REVIEW.md`, оптимизирован рендеринг/память, добавлен `liveDebug`. Исторический отчёт: `docs/TEST-REPORT.md`. |
| M4.0–M4.4 | Выполнено | Закрыты `B1`–`B3` и `R1`–`R6`, AIDL-мост `IReceiverV1`, `receiverLab` и приёмник `KinoTV-Receiver` (`armeabi-v7a`, GPL-3.0). Исторический отчёт: `docs/TEST-REPORT-M4.md`. |
| M4.5 | Выполнено | Закрыты 5/5 `M45LifecycleTest`, zero-idle `OFF`, подтверждение реального вывода аудио/EGL/HLS, `ReceiverSessionActivity`, стабильность `FirstLiveDebug`/`FirstRelease` (`0/2 073 600`). Исторический отчёт: `docs/TEST-REPORT-M4.5.md`. |
| **M4.6** | **Готово к M5** | Воспроизведены 4/5 падений из `M46-tests.patch` на M4.5 → исправлены P0 (отмена отложенной привязки, `intentVersion`, per-bind `BindingConnection`, lock-free Binder, компенсирующий `MODE_OFF`, отсутствие дублей) и P1 (подтверждаемая остановка `STOPPING` + watchdog `10 с` по `requestId`, отказ от `initialSnapshot`, асинхронное подтверждение teardown в `KinoTV-Receiver`, повторное обнаружение `MISSING`/подписи/переустановки с `0` привязок в `OFF`). **242/242** локальных тестов (68 JVM + 174 Robolectric), 10× повторы всех 3 delayed-bind сценариев, 0 ошибок lint (`debug`: 255, `receiverLab`: 254, `+0` к M4.5). |
| M5 | Не начат (по условиям) | Физические испытания лабораторной пары M4.6 на Fire TV Stick 4K Max (`AFTKA`) по `docs/M5-CHECKLIST.md` (`H01`–`H19`, PSS/CPU). |
| M5.5 | Готово локально | KinoTV 5.5.0: S11 opt-in UI launch после `BOOT_COMPLETED`, default OFF, manifest только `receiverLab`; локальные JVM/Robolectric тесты и сборка `receiverLab` прошли. На Fire OS не проверяли. Projectivy сохранён. |

## Варианты сборки

- `debug` (`dev.kinotv.launcher.debug`) — детерминированный demo-вариант, 0 разрешений.
- `liveDebug` (`dev.kinotv.launcher.live`) — реальные источники `release`, приёмник выключен, 0 разрешений.
- `receiverLab` (`dev.kinotv.launcher.receiverlab`) — реальные источники `release` + подписанный `IReceiverV1`, opt-in receiver UI autostart (`RECEIVE_BOOT_COMPLETED`), 0 сетевых прав.
- `release` (`dev.kinotv.launcher`, unsigned) — чистый выпуск: 0 разрешений, без `CATEGORY_HOME`, `allowBackup=false`, `usesCleartextTraffic=false`.
- `KinoTV-Receiver` `labDebug` (`dev.kinotv.receiver.lab`, `armeabi-v7a`) — отдельный APK приёмника на базе AirShow `v1.0.0` (GPL-3.0) с общей V2-подписью с `receiverLab` (`40efbaabe2819d3a9f2eef5a5b1aad7ab275c16ae65b494971dc19021653c672`).

## Что не проверялось на этапе M4.6

- Физический Fire TV Stick 4K Max (`AFTKA`), `adb`-установка, реальный межпроцессный Binder IPC, `libairplay_native.so` на железе, реальный mDNS, аппаратный `MediaCodec`/Oboe, фоновый показ окна в `ALWAYS`, реальные PSS/CPU, сон, перезагрузки и 30-минутный прогон (`H01`–`H19`).

Подробности: `docs/TEST-REPORT-M4.6.md`, `docs/TEST-REPORT-M5.5.md`, `docs/MATRIX.csv`, `docs/M5-CHECKLIST.md`.
