# KinoTV M5.5 — локальная проверка

**Версия launcher:** `versionName 5.5.0`, `versionCode 550`.

## Результат

Локально реализована опциональная настройка S11 для запуска KinoTV UI после `BOOT_COMPLETED`. Начальное значение выключено. В `receiverLab` зарегистрирован закрытый launcher receiver с `RECEIVE_BOOT_COMPLETED`; остальные варианты показывают понятный fallback. Receiver запускает только `HomeActivity`, не запускает AirPlay и не реагирует на пробуждение/разблокировку. Перехват Home, удаление Projectivy и изменения устройства не выполнялись.

## Проверки

Успешно прошли:

- `:core:test`
- `:app:testDebugUnitTest`
- `:app:testLiveDebugUnitTest`
- `:app:testReceiverLabUnitTest`
- `:app:assembleReceiverLab`

Robolectric проверяет default OFF, запуск только после `BOOT_COMPLETED`, отсутствие запуска на `USER_PRESENT`, отрисовку и выбор русских/немецких пунктов через DPAD/OK, действие Back без сохранения, сохранение выбора после повторного открытия, S11 row6 внутри панели при 125% и шесть строк S12. Manifest policy проверяет `versionCode 550` и то, что разрешение/receiver существуют только во flavor `receiverLab`.

## Границы проверки

Fire OS может блокировать запуск Activity из фонового broadcast без явной ошибки. Это нельзя подтвердить Robolectric: нужны тесты на самом Fire TV после согласованной установки. Замеры AirPlay, RAM, CPU и задержки запуска на устройстве не выполнялись. Порядок будущего перехода и отката — `docs/M5.5-TRANSITION.md`.
