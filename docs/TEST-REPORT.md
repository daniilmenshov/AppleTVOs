# KinoTV 0.1.0 · Отчёт о проверке этапа M3.1

## 1. Область проверки и границы среды

- **Среда сборки и тестов:** Linux, JDK 17, Gradle 8.9, AGP 8.7.2, Kotlin 2.1.21, Android SDK 35 (`compileSdk = 35`, `targetSdk = 35`, `minSdk = 28`, Build Tools `35.0.0`).
- **Среда исполнения UI-тестов:** **Robolectric 4.14.1 (Android API 28, native graphics)**.
- **Граница применимости (честно):**
  - Все UI-сценарии, геометрия и PNG/GIF-кадры получены в **Robolectric (API 28)**.
  - **Локальный Android TV API 28 AVD отсутствует**, **физический Fire TV Stick 4K Max (AFTKA) не подключался**, ничего не устанавливалось, системные настройки / Projectivy / DNS не изменялись, ключи подписи не создавались.
  - Инструментальный пакет `app-debug-androidTest.apk` (`HomeFlowInstrumentationTest`) успешно собран, но **не запускался** из-за отсутствия подключённого устройства/эмулятора.
  - **Не проверено на устройстве:** реальные времена холодного/тёплого старта, p95 системной кнопки Home, время первого отклика фокуса, фактический PSS/RAM на Fire OS 7, реальные баннеры установленных приложений в `PackageManager`, HDMI и приём AirPlay с Mac (M4/M5 не начинались).

---

## 2. Воспроизведение базовых дефектов и результаты прогона M3.1

### 2.1 Базовое воспроизведение (до исправлений)
На исходном коде из `KinoTV-M0-M3-source.zip` (согласно `audit-m31/tests/AuditRegressionTest.kt` и `audit-m31/evidence/results.txt`) были воспроизведены все 8 целевых регрессий (`A1`–`A8` падали 8/8) и баг с `FLAG_CANCELED` на `ACTION_UP`.

### 2.2 Полный прогон после исправлений M3.1

Команда (с `--rerun-tasks`, журнал приложен в `build-m31.log`):
```sh
./gradlew :core:test :app:testDebugUnitTest :app:testLiveDebugUnitTest :app:testReleaseUnitTest \
  :app:lintDebug :app:lintVitalRelease \
  :app:assembleDebug :app:assembleLiveDebug :app:assembleDebugAndroidTest :app:assembleRelease \
  --rerun-tasks
```
Итог: **`BUILD SUCCESSFUL in 1m 37s`** (173 задачи, **0 ошибок Kotlin**, **0 предупреждений компилятора Kotlin**, **0 ошибок тестов**, **0 ошибок lint**).

| Набор тестов | Классы | Тестов | Пропущено | Ошибок |
|---|---|---:|---:|---:|
| `:core:test` | `GridMathTest` (6), `HoldTest` (6), `LayoutTest` (5), `RecoveryTest` (3), `ReducerTest` (15), `SearchTest` (3) | **38** | 0 | **0** |
| `:app:testDebugUnitTest` | `AuditRegressionTest` (11), `CatalogAndLaunchTest` (4), `FlowProbeTest` (3), `GeometryRegressionTest` (3), `ManifestAndReleasePolicyTest` (3), `MotionAndAccessTest` (2), `PrivacyAndLocalizationTest` (2), `SceneProbeTest` (1), `StorageTest` (4) | **33** | 0 | **0** |
| `:app:testLiveDebugUnitTest` | `CatalogAndLaunchTest` (4), `FlowProbeTest` (3), `GeometryRegressionTest` (3), `ManifestAndReleasePolicyTest` (3), `MotionAndAccessTest` (2), `PrivacyAndLocalizationTest` (2), `StorageTest` (4) | **21** | 0 | **0** |
| `:app:testReleaseUnitTest` | `CatalogAndLaunchTest` (4), `FlowProbeTest` (3), `GeometryRegressionTest` (3), `ManifestAndReleasePolicyTest` (3), `MotionAndAccessTest` (2), `PrivacyAndLocalizationTest` (2), `StorageTest` (4) | **21** | 0 | **0** |
| **Всего выполнено** | | **113** | **0** | **0** |

### 2.3 Статический анализ (Android Lint)
- `:app:lintDebug`: **0 ошибок** (`ERR_COUNT: 0`). Предупреждения в HTML-отчёте (`lint-results-debug.html`): `UnusedResources` (201 — значительная часть строк/ресурсов читается динамически по ключам, автоматически не удалялись), `AndroidGradlePluginVersion` (3), `DiscouragedApi` (3), `OldTargetApi` (1), `AppBundleLocaleChanges` (1), `DataExtractionRules` (1), `IconMissingDensityFolder` (1), `ViewConstructor` (1).
- `:app:lintVitalRelease`: **0 ошибок** (пройден успешно).

---

## 3. Сохранность 55 исходных тестов и объяснение изменений

Все **55 исходных тестов** (`38` в `:core` + `17` в `:app`) сохранены и проходят. Дифф против `KinoTV-M0-M3-source.zip` показывает ровно два изменения в исходных тестовых файлах:

1. **Изменён 1 исходный тестовый метод:** `core/src/test/kotlin/dev/kinotv/core/ReducerTest.kt` → `s06b_folderEndToEndCreateVisibleAndRemoveLastItemDeletesOnlyFolder`.
   - **Причина:** по требованию `REVIEW.md` подтверждённое состояние (`state.layout`) отделено от черновика (`draftLayout` / `activeLayout`), чтобы несработавшая запись на диск не подменяла сохранённую раскладку. Создание и удаление папки теперь сначала возвращают `Effect.Persist`, оставляя `state.layout` неизменным, и фиксируют его только при получении `Action.Saved(requestId, next)`.
   - **Что изменено в тесте:** добавлена проверка, что `createT.next.layout.currentProfile().folders` пуст до `Action.Saved`, после чего в редьюсер передаётся `Action.Saved(persist.requestId, persist.next)` для шагов создания и удаления папки.
2. **Добавлен 1 новый метод** в `app/src/test/kotlin/dev/kinotv/launcher/ManifestAndReleasePolicyTest.kt` → `liveDebugBindingsUseRealReleaseSourcesAndNoDemoFakes` (исходные 2 теста файла не менялись).
   - **Назначение:** проверяет, что новый вариант `liveDebug` подключает `FireCatalog`, `LaunchResolver`, `ExternalReceiver(isFeatureEnabled = { false })`, выставляет `isDebugBuild = false` и не ссылается на `DemoCatalog`, `FakeClock`, `FakeReceiver`, `ScenarioPicker`.

Добавлены новые тестовые наборы:
- `app/src/testDebug/kotlin/dev/kinotv/launcher/AuditRegressionTest.kt` (11 тестов: портированные `A1`–`A8` + 3 проверки M3.1).
- `app/src/test/kotlin/dev/kinotv/launcher/FlowProbeTest.kt` (3 assert-теста, запускаемые на `debug`, `liveDebug` и `release`).
- `app/src/testDebug/kotlin/dev/kinotv/launcher/SceneProbeTest.kt` (1 комплексный тест, рендерящий 28 сцен + 8 кадров перехода и проверяющий геометрию).

---

## 4. Таблица: Дефект → Исправление → Доказательство

| № / ID | Дефект (`REVIEW.md`) | Исправление (файлы) | Доказательство (тесты и артефакты) |
|---|---|---|---|
| **#1** | `FLAG_CANCELED` / `FLAG_CANCELED_LONG_PRESS` на `ACTION_UP` запускал `Select`/`Launch` (`S02 → S11`). | `app/src/main/kotlin/dev/kinotv/launcher/input/RemoteAdapter.kt`: проверка `event.isCanceled` и битов `FLAG_CANCELED \| FLAG_CANCELED_LONG_PRESS` **до** обработки `DOWN`/`UP`, вызов `cancelAll()`, сброс удержания и повтора; отмена при потере фокуса окна и `onPause` (включая `S25b`). | `FlowProbeTest.endToEndOnboardingFocusHoldRepeatAndCancelChecks` (шаги 3, 4, 7 — на `debug`, `liveDebug`, `release`). |
| **A1** | В `debug` часы ввода возвращали константу `100000`, ломая удержание 550/700 мс и повтор 360/105 мс. | `app/src/debug/kotlin/dev/kinotv/launcher/Bindings.kt`, `app/src/debug/kotlin/dev/kinotv/launcher/FakeClock.kt`: разделены монотонные часы ввода (`SystemClock.elapsedRealtime()`) и детерминированные экранные часы `21:41`. | `AuditRegressionTest.A1_monotonicInputClockAndDeterministicFakeDisplayClock`, `HoldTest` (6 тестов), `FlowProbeTest` (шаги 1, 2, 5, 6 на всех 3 вариантах). |
| **A2** | Добавление в папку через «+» теряло ID папки и запускало `Effect.Launch`. | `core/src/main/kotlin/dev/kinotv/core/state/Reducer.kt`, `core/src/main/kotlin/dev/kinotv/core/model/UiState.kt`: явный режим выбора приложения с `folderPickerTargetId`; `OK` добавляет один ярлык без `Launch`, сохраняет и возвращает фокус в папку; `Back` ничего не меняет; валидация дубликатов, вложения папок, выбора из 2 папок и лимита 12 элементов. | `AuditRegressionTest.A2_folderPlusAddsWithoutLaunchAndValidatesAllEdgeCases`. |
| **A3** | Перестановка в библиотеке (`cell6` → вправо) использовала 6-слотовый dock вместо порядка библиотеки. | `core/src/main/kotlin/dev/kinotv/core/state/Reorder.kt`, `core/src/main/kotlin/dev/kinotv/core/state/Reducer.kt`, `core/src/main/kotlin/dev/kinotv/core/model/Profile.kt`: разделены порядок библиотеки по ID (`libraryOrder`) и dock; поддержано перемещение 6→7, между рядами, отмена, повторное открытие и сохранение порядка при обновлении каталога без изменения dock. | `AuditRegressionTest.A3_libraryReorderByIdAcrossRowsPreservesOrderAndNeverMutatesDock`, скриншот `S06a-Library.png`. |
| **A4** | При системном шрифте 125% и локальном 100% рисовалось 5 колонок, но навигация вниз шла на `cell6` вместо `cell5`. | `core/src/main/kotlin/dev/kinotv/core/state/GridMath.kt`, `Reducer.kt`, `app/src/main/kotlin/dev/kinotv/launcher/ui/RenderModel.kt`, `Library.kt`: единая функция вычисления эффективного масштаба и числа колонок для отрисовки, восстановления фокуса и всех переходов (включая 6-й слот и последнюю короткую строку). | `AuditRegressionTest.A4_unifiedFontScale125UsesFiveColumnsEverywhere`, скриншоты `S04-125.png`, `S11-DE-125.png`. |
| **A5 & A8** | Таймер заставки не ставился после завершения S01 и не возобновлялся после возврата `Back` из панели `S09`. | `core/src/main/kotlin/dev/kinotv/core/state/Reducer.kt`: централизованная постановка одного idle-таймера при входе в активные `S02`/`S04` и при пользовательском вводе; запрет заставки при активной передаче; поглощение первой клавиши при выходе из `S19`. | `AuditRegressionTest.A5_idleTimerArmedAfterSetupSaved`, `AuditRegressionTest.A8_returnFromPanelRearmsExpiredIdleAndStreamingBlocksScreensaver`. |
| **A6** | `AtomicStateStore` перезаписывал резервную копию новой версией, теряя предыдущий валидный снимок при порче основного файла. | `app/src/main/kotlin/dev/kinotv/launcher/storage/AtomicStateStore.kt`: хранение предыдущего валидного документа в резервной копии (`.bak`), отказ копировать битый основной файл поверх исправного backup, безопасная обработка отказов записи, первой записи и неизвестной схемы. | `AuditRegressionTest.A6_atomicStateStorePreservesPreviousValidSnapshotAndResistsCorruption`, `StorageTest` (4 теста). |
| **A7** | Холодный старт с debug-интентом (`S08`) сбрасывался на `S02` при приходе `StateReady`. | `app/src/main/kotlin/dev/kinotv/launcher/HomeActivity.kt`, `core/src/main/kotlin/dev/kinotv/core/state/Reducer.kt`: отложенное применение debug-запроса до `stateLoaded && catalogLoaded`, однократное срабатывание на `Intent`, приоритет режима восстановления `S25` над debug-сценой. | `AuditRegressionTest.A7_debugColdStartDefersUntilStateReadyAndRespectsSafeModePriority`, `FlowProbeTest.debugColdStartIntentAndOnNewIntentAreOneShotAndRespectSafeMode`. |
| **Первый запуск и каталог** | После S01 фокус попадал на `pin5` (Настройки); в `release` отображались сырые хвосты пакетов (`ninja`, `youtube`, `cloud9`, `venezia`). | `Reducer.kt`, `DockView.kt`, `RenderModel.kt`, `values*/strings.xml`: для нового профиля выбирается `pin0` (если Netflix доступен), иначе первый доступный элемент, иначе `local:settings`; понятные RU/DE подписи «Не установлено» / «Обновляется» / «Nicht installiert» / «Wird aktualisiert»; закрепления не стираются при сбое каталога; сохранён fallback `S13` для Silk/Appstore. | `AuditRegressionTest.M31_firstLaunchFocusAndHeroShowcaseMapping`, `FlowProbeTest`, сравнения `FirstDebug-before-after.png`, `FirstRelease-before-after.png`, `FirstLiveDebug.png`. |
| **S01 SaveFailed и draft/committed** | При ошибке сохранения S01 оставался без двух обязательных кнопок; запоздалые ответы могли перезаписать свежие данные. | `Reducer.kt`, `Setup.kt`, `UiState.kt`, `EffectRunner.kt`: два действия («Повторить» и «Продолжить без сохранения»), короткий локализованный текст без обрезки; разделение `layout` и `draftLayout`; отбрасывание устаревших `Saved`/`SaveFailed` по `latestPersistRequestId`. | `AuditRegressionTest.M31_setupSaveFailedShowsTwoActionsAndDropsStaleSaves`, `ReducerTest.s06b_*`, `S01-SaveFailed.png`. |
| **Межпроцессный StartupGuard (T29)** | В приложении не было сохранения факта аварийного старта между запусками процесса. | `app/src/main/kotlin/dev/kinotv/launcher/storage/StartupGuard.kt`, `HomeActivity.kt`: файловый маркер старта, сброс после первого рабочего кадра; 2 сбоя за 60 с переводят в `S25`; обычный `Back` не считается аварией. | `AuditRegressionTest.M31_startupGuardCrossProcessCrashLoopAndCleanBackExit`, `FlowProbeTest.crossProcessStartupGuardTripsS25AfterTwoCrashesWithin60Seconds`. |
| **Производительность и память** | Сортировка 209 детей `StageLayout` на каждый draw-индекс; перепривязка `Store`/`SceneHost` на неизменном состоянии; синхронные загрузки иконок/размытия на main thread; ключ blur без координат. | `StageLayout.kt` (кешируемый массив порядка O(1)), `Store.kt` (пропуск при равном состоянии), `SceneHost.kt` (дифференциальная видимость и изоляция тика часов), `ImageCache.kt` (`MediaWorkPool` + ограниченный кеш `AppIconLoader` с отменой устаревших задач), `GlassPlate.kt` (фоновое размытие + ключ с координатами фрагмента), `HeroView.kt` (фоновое декодирование WebP). | Код указанных модулей + прогон всех 113 тестов без регрессий; реальные CPU/PSS на Fire TV не измерялись (см. §1). |
| **Визуал и переходы** | Запасная графика гор/круга, нет привязки hero к фокусу, статические peek-полосы, неполное применение `Motion`, пересечение ID наложений. | 4 собственных локальных WebP-обоев (`wp_mountain`, `wp_dusk`, `wp_ocean`, `wp_midnight`), 20 векторных иконок (`ic_tile_*.xml`, `ic_kino.xml`), hero showcase с задержкой 300 мс и отменой промежуточных переходов, анимации `Motion.animateOrSnap` с поддержкой отключения анимаций, живые peek-полосы от первой строки библиотеки, префикс `bg:` для фоновых ID под оверлеями, тени для светлых подписей (`ClockView.LabelView`). | `SceneProbeTest` (31 PNG, RU/DE, 100/125%, HC, 720p/1080p/4K), 10 PNG `comparison/*-before-after.png`, `KinoTV-M3.1-transitions.gif` (8 кадров Robolectric). |
| **Вариант `liveDebug`** | Не было тестового варианта с реальными источниками `release` и отдельным `applicationId`. | `app/build.gradle.kts`, `app/src/liveDebug/kotlin/dev/kinotv/launcher/Bindings.kt`: `applicationIdSuffix = ".live"`, `FireCatalog`, `LaunchResolver`, `ExternalReceiver(isFeatureEnabled = { false })`, `isDebugBuild = false`. | `ManifestAndReleasePolicyTest.liveDebugBindingsUseRealReleaseSourcesAndNoDemoFakes`, `testLiveDebugUnitTest` (21/21), `app-liveDebug.apk`, DEX-скан. |

### 4.1 Честное примечание по таймингам в `FlowProbeTest`
В Robolectric на тяжёлых кадрах рендера/анимации виртуальные часы `ShadowPausedSystemClock` могут продвигаться за один шаг `idleFor` на 180–460 мс. Поэтому в `FlowProbeTest.endToEndOnboardingFocusHoldRepeatAndCancelChecks`:
- повтор стрелки вправо проверяется по фактической разнице `SystemClock.elapsedRealtime()` (`firstRepeatAt - downAt >= 360` мс);
- удержание OK на `local:settings` выполняется малыми шагами до ~545 мс; при `heldMs < 550` выполняется строгий `assertEquals(RouteId.S11, ...)`, а на случай перескока часов оставлена защитная ветка с выводом `NOTE:`. **В финальном прогоне `--rerun-tasks` перескока не было ни на одном из 3 вариантов (`debug`, `liveDebug`, `release`)** — строгая ветка `< 550 мс → S11` прошла на всех трёх сборках.
- Точные детерминированные границы `549/550 мс` и `360/105 мс` независимо и жёстко проверяются в `:core:test` (`HoldTest` с `FakeClock`).

---

## 5. Артефакты сборки, SHA-256 и аудит APK

### 5.1 Контрольные суммы (SHA-256)

| Файл | Размер | SHA-256 |
|---|---:|---|
| `app-debug.apk` | 3 663 762 B (3.5 MB) | `525beb94e82790a60a4fecb704f1c3b8d0e59c0f354147da46309c19f554c270` |
| `app-liveDebug.apk` | 3 631 920 B (3.5 MB) | `e100aac62e37a62d1aea1c2b442d4fd82efe39592f1ed42eacd2bc29e7cdec84` |
| `app-release-unsigned.apk` | 3 103 452 B (3.0 MB) | `04a355361779314c4d345006379ed2b9f384d8e56d64de3074d4839942ae8b34` |
| `app-debug-androidTest.apk` | 2 695 800 B (2.6 MB) | `a17680ac60d81f0588f34576bb5076b958fe41b0803b1ca0e0966dce66371a86` |

### 5.2 Аудит манифеста (`aapt2 dump badging / permissions / xmltree`) и подписи (`apksigner`)

| Проверка | `app-debug.apk` | `app-liveDebug.apk` | `app-release-unsigned.apk` |
|---|---|---|---|
| `package` | `dev.kinotv.launcher.debug` | `dev.kinotv.launcher.live` | `dev.kinotv.launcher` |
| `versionCode` / `versionName` | `1` / `0.1.0` | `1` / `0.1.0` | `1` / `0.1.0` |
| Запрошенные permissions (`aapt2 dump permissions`) | **0** | **0** | **0** |
| `android.intent.category.HOME` | Нет | Нет | Нет |
| `allowBackup` | `false` | `false` | `false` |
| `usesCleartextTraffic` | `false` | `false` | `false` |
| Подпись (`apksigner verify`) | debug-ключ | debug-ключ | **Не подписан** (`Missing META-INF/MANIFEST.MF`) |

### 5.3 Скан `classes*.dex` и содержимого ZIP (`release` и `liveDebug`)
Проверены строки в `classes*.dex` и список файлов внутри обоих APK (`app-release-unsigned.apk` и `app-liveDebug.apk`):
- `DemoCatalog`: **0**
- `FakeClock`: **0**
- `FakeReceiver`: **0**
- `ScenarioPicker`: **0**
- `org/robolectric`: **0**
- `junit`: **0**
- `QUERY_ALL_PACKAGES` / `WRITE_SECURE_SETTINGS` / `RECORD_AUDIO`: **0**
- Файлы `*.svg`, `tvOS26-original*`, `concept*`: **0**

---

## 6. Скриншоты и визуальные материалы (`KinoTV-M3.1-screens.zip`)

Все кадры отрендерены в **Robolectric (API 28, native graphics)** (не статические схемы и не запись с физического Fire TV):
- **31 экранный PNG** + файлы координат `.txt`: `FirstDebug`, `FirstLiveDebug`, `FirstRelease`, `S01`, `S01-SaveFailed`, `S02`, `S02-DE`, `S02-720p`, `S02-4K`, `S02-HeroSettled`, `S03`, `S04`, `S04-125`, `S05`, `S06a`, `S06a-Library`, `S06b`, `S08`, `S09`, `S11`, `S11-DE-125`, `S12`, `S12-HC`, `S13`, `S14`, `S15`, `S16`, `S17`, `S19`, `S25`, `S25b`.
- **10 сравнений до/после (`comparison/*-before-after.png`)**: `FirstDebug`, `FirstRelease`, `S01`, `S02`, `S04`, `S05`, `S08`, `S09`, `S11`, `S14` (слева — исходный аудит M3, справа — M3.1).
- **Анимация переходов (`KinoTV-M3.1-transitions.gif` + `anim_frames/frame_00..07.png`)**: короткий GIF, собранный из 8 последовательных кадров Robolectric (переход фокуса и сцены; в явном виде помечено, что это последовательность кадров Robolectric, а не видеозапись с Fire TV).

## 7. Состав поставки (`KinoTV-M3.1` на Google Drive)
- `KinoTV-M3.1-source.zip` — чистые исходники проекта без `.gradle/`, `build/`, `.kotlin/`, `local.properties`, `*.keystore`/`*.jks`, `.git/` и локальных путей машины.
- `app-debug.apk`, `app-liveDebug.apk`, `app-release-unsigned.apk`, `app-debug-androidTest.apk`.
- `KinoTV-M3.1-screens.zip` и отдельный `KinoTV-M3.1-transitions.gif`.
- `build-m31.log`, `TEST-REPORT.md`, `STATUS.md`.
