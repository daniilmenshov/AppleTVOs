# Third-Party Notices

KinoTV минимизирует внешние зависимости (SPEC §1). В основной runtime-код release APK (`app-release-unsigned.apk`) входят **только** Android SDK и стандартная библиотека Kotlin (`0` дополнительных runtime-библиотек).

| Компонент | Версия | Назначение | Область (Scope) | Лицензия |
|---|---|---|---|---|
| Kotlin Standard Library (`org.jetbrains.kotlin:kotlin-stdlib`) | 2.1.21 | Runtime языка Kotlin (`:core`, `:app`) | Runtime | Apache-2.0 |
| Android Gradle Plugin (`com.android.application`) | 8.7.2 | Только сборка (build-time) | Build | Apache-2.0 |
| Gradle Wrapper | 8.9 | Только сборка (build-time) | Build | Apache-2.0 |
| JUnit (`junit:junit`) | 4.13.2 | Локальные unit-тесты | `testImplementation` (не входит в APK) | EPL-1.0 |
| Robolectric (`org.robolectric:robolectric`) | 4.14.1 | Локальные регрессионные, Activity-потоковые и графические тесты API 28 (M3.1/M4) | `testImplementation` (не входит в APK) | Apache-2.0 / MIT |
| AndroidX Test Runner (`androidx.test:runner`) | 1.6.2 | Инструментальные тесты | `androidTestImplementation` (не входит в release APK) | Apache-2.0 |
| AndroidX Test Ext JUnit (`androidx.test.ext:junit`) | 1.2.1 | Инструментальные тесты | `androidTestImplementation` (не входит в release APK) | Apache-2.0 |
| Espresso Core (`androidx.test.espresso:espresso-core`) | 3.6.1 | Инструментальные тесты | `androidTestImplementation` (не входит в release APK) | Apache-2.0 |

## Отдельный компонент приёмника (`KinoTV-Receiver`, M4)

На этапе M4 приёмник AirPlay собирается как **отдельное приложение** `KinoTV-Receiver` (`dev.kinotv.receiver.lab`, `kinotv-receiver-lab-armeabi-v7a.apk`) и взаимодействует с `KinoTV` (`receiverLab`) **исключительно** через версионированный AIDL Binder-мост `IReceiverV1` (отдельный процесс и APK). Код и нативные библиотеки `KinoTV-Receiver` **не линкуются и не включаются** ни в один APK `KinoTV` (`debug`, `liveDebug`, `receiverLab`, `release`).

| Компонент в `KinoTV-Receiver` | Ревизия / версия | Лицензия |
|---|---|---|
| AirShow (основа, форк `jqssun/android-airplay-server`) | `v1.0.0` (`b384fabbf67998c5f47a897e1f402e787755eb91`) | GPL-3.0 |
| UxPlay | `df67c212a433cf6dda3676dd40c097900d24e645` | GPL-3.0 |
| FFmpeg (статический, только ALAC/AAC, без GPL-модулей) | `38b88335f99e76ed89ff3c93f877fdefce736c13` | LGPL-2.1+ |
| libplist | `f41b1ea67045e0c09339974d83e389972d84f166` | LGPL-2.1 |
| OpenSSL (через `openssl-cmake` `4edd36a8…`) | 3.4.4 | Apache-2.0 |
| Oboe | 1.9.3 | Apache-2.0 |
| AndroidX Media3 (ExoPlayer) | 1.11.1 | Apache-2.0 |

Полный текст GPL-3.0 (`LICENSE`), уведомления (`NOTICE`), список ревизий (`UPSTREAM-REVISIONS.txt`), патч (`receiver-lab-changes.patch`) и воспроизводимая инструкция сборки (`BUILD-RECEIVER.md`) поставляются в отдельном архиве исходников `KinoTV-Receiver-M4-source.zip`.

## Обоснование добавления Robolectric (`testImplementation`)

Зависимость `org.robolectric:robolectric:4.14.1` используется **исключительно в `testImplementation`** для воспроизводимого локального прогона регрессионных, потоковых и графических тестов (Android API 28, `@GraphicsMode(NATIVE)`). Зависимость закреплена в `gradle/libs.versions.toml` и `app/gradle.lockfile`, и **полностью отсутствует** в `classes.dex` и ресурсах всех собираемых APK.

## Собственные графические ассеты (M3.1)

- 4 встроенных пейзажных фона (`res/drawable-nodpi/wp_{mountain,ocean,dusk,midnight}.webp`, `1280×720` WebP) сгенерированы специально для KinoTV, не содержат логотипов, водяных знаков, рекламы и сторонних товарных знаков.
- 20 векторных значков (`res/drawable/ic_tile_*.xml`) созданы с нуля в проекте для встроенных разделов и локальных заглушек.

## Встроенные шрифты (M6.10)

| Компонент | Версия | Файлы | Лицензия |
|---|---|---|---|
| Inter (Rasmus Andersson / The Inter Project Authors) | 4.1 (static TTF `400/500/600/700`) | `app/src/main/res/font/inter_{regular,medium,semibold,bold}.ttf` | SIL OFL 1.1 |

Статические TrueType-файлы Inter (`Regular`, `Medium`, `SemiBold`, `Bold`, ~1.63 MiB без сжатия) встроены для типографики с поддержкой кириллицы, немецких умлаутов и табличных цифр (`tnum`). Шрифты Apple SF Pro не используются.

В APK `KinoTV` **не включены** шрифты или изображения Apple, логотипы сторонних приложений, аналитические SDK, рекламные модули, `RenderEffect`-библиотеки, JSON-библиотеки или код приёмника AirShow.
