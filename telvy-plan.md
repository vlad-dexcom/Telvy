# План: Telvy — YouTube-клиент на KMP + Compose Multiplatform (Android TV, Android Mobile, Desktop)

## 1. Цель и принятые решения

Переписать функционал SmartTube с нуля, в **новом отдельном репозитории** под названием **Telvy**, с безопасностью «by design».

### Название и идентификаторы

| Что | Значение |
|---|---|
| Название продукта | **Telvy** (в UI, иконке, магазинах); слова «YouTube»/«Tube» в названии не использовать — товарные знаки Google |
| Репозиторий | [`vlad-dexcom/Telvy`](https://github.com/vlad-dexcom/Telvy) |
| Домен | `telvy.tv` (по DNS выглядит свободным; проверить у регистратора перед покупкой) |
| Android applicationId | `tv.telvy` (flavor `full`), `tv.telvy.foss` (flavor `foss`); пакет кода — `tv.telvy.*` |
| Desktop | имя приложения `Telvy`, bundle ID macOS `tv.telvy.desktop`, UpgradeCode MSI — фиксированный UUID |
| Gradle | `rootProject.name = "telvy"`, модули `:core:*`, `:data:*`, `:player:*`, `:feature:*`, `:app:android`, `:app:desktop` |

> Перед публичным релизом проверить товарные знаки «Telvy» в EUIPO/USPTO. Если домен `telvy.tv` не будет куплен, использовать applicationId `io.github.vlad_dexcom.telvy`.

| Решение | Выбор |
|---|---|
| Платформы | Android TV + Android Mobile (один APK) + Desktop (Windows, macOS, Linux) — все в MVP |
| Стек | Kotlin Multiplatform, Compose Multiplatform, Ktor, kotlinx.serialization, Coroutines/Flow, SQLDelight, Koin |
| Источник данных YouTube | NewPipeExtractor за интерфейсом `YouTubeSource` (заменяемый) + собственный модуль InnerTube для авторизованных запросов |
| Вход | Google-аккаунт в MVP: OAuth 2.0 Device Authorization Flow (подписки, история, лайки, плейлисты) с client ID/secret клиента YouTube TV — константы вшиты в приложение, **не** загружаются из изменяемого удалённого источника; риск нарушения ToS принят осознанно |
| Плеер | Android: Media3 ExoPlayer; Desktop: libmpv (JNA) |
| UI | Один общий UI в Compose Multiplatform, адаптивная раскладка + собственная система D-pad фокуса |
| Навигация | **JetBrains navigation-compose (Multiplatform)** — официальный порт Jetpack Navigation от JetBrains: типобезопасные маршруты на kotlinx.serialization, единый API для Android и Desktop, back stack, deep links, интеграция с ViewModel/Lifecycle; меньше собственной инфраструктуры, чем Decompose, и активнее поддерживается, чем Voyager |
| Хранение настроек | **DataStore Preferences (KMP)** — атомарная запись, Flow-API, поддержка Google на Android и JVM; multiplatform-settings не выбран (синхронный API, на Desktop — `java.util.prefs` без атомарности). Секреты в DataStore не хранятся — только в SecureStorage |
| Локализация | Compose Multiplatform resources (`composeResources/values*/strings.xml`): ru + en в MVP, добавление языка — новый каталог `values-<lang>` без изменений кода |
| PoToken / BotGuard | Изолированный WebView (Android) и JCEF (Desktop) **только** для выполнения BotGuard и получения PoToken; требования — §3 п.7 |
| minSdk / target | minSdk 28 (Android 9) — покрывает Fire TV и большинство ТВ-боксов; targetSdk/compileSdk — последний стабильный |
| Desktop JVM | JDK 21, упаковка jpackage/Compose Desktop (MSI, DMG, DEB/RPM/AppImage) |
| Сторонние сервисы в MVP | SponsorBlock, Return YouTube Dislike, DeArrow |
| Функции плеера в MVP | AFR (автопереключение частоты кадров дисплея на ТВ), выбор кодека AV1/VP9/H.264 (с учётом аппаратной поддержки), выбор аудиодорожки, скорость воспроизведения |
| Дистрибуция | Пока только GitHub Releases (vlad-dexcom/Telvy); flavor `foss` сохраняется как задел для будущей публикации в F-Droid |
| Обновления | Самообновление с проверкой подписи манифеста + SHA-256 + сертификата подписи APK; манифест обновлений публикуется в GitHub Releases |
| Крэши | Firebase Crashlytics (только Android, opt-in, отсутствует во flavor `foss`); Desktop — локальные крэш-логи |
| Лицензия | GPL-3.0 |
| После MVP (приоритет) | Управление с телефона (DIAL / cast-протокол YouTube Lounge) + голосовой поиск |

> Замечание: minSdk 28 выбран ради Fire TV (Fire OS 7/8 = Android 9/11) и большинства ТВ-боксов. API выше 28 (например, `Display.Mode`-переключение для AFR через `Surface.setFrameRate` на API 30+, StrongBox, `PackageInstaller`-нюансы) — только через обёртки в `androidMain` с проверкой `SDK_INT`; lint `NewApi` в режиме error.

## 2. Архитектура модулей

```
build-logic/                    Convention-плагины Gradle (kmp-library, compose, android-app, desktop-app, detekt, kover)
gradle/libs.versions.toml       Version catalog

core/
  common          Result/Error-модель, DispatcherProvider, Clock, логгер с редактированием секретов
  model           Доменные модели: Video, Channel, Playlist, StreamInfo, Segment, Account...
  network         Ktor HttpClient (OkHttp на Android, Java/OkHttp на Desktop), HTTPS-only, таймауты, ретраи, редактирующий логгер
  security        SecureStorage (expect/actual), Crypto (AES-GCM, Ed25519 verify), redaction-утилиты
  database        SQLDelight: локальная история, кеш, очередь, настройки SponsorBlock
  settings        Несекретные настройки (DataStore Preferences KMP)
  designsystem    Тема, типографика, компоненты, FocusSystem (D-pad), InputMode (touch/mouse/remote), WindowSizeClass
  resources       Строки ru/en (Compose Multiplatform resources), форматирование чисел/дат по локали
  navigation      Навигация на JetBrains navigation-compose (MP): типобезопасные маршруты, deep links
  testing         Фейки, фикстуры, правила корутин

data/
  youtube-api           Интерфейсы YouTubeSource, AuthenticatedYouTube, модели запросов, контракт PoTokenProvider (commonMain)
  youtube-newpipe       Реализация на NewPipeExtractor (общий JVM source set: androidMain + desktopMain)
  youtube-innertube     Авторизованные InnerTube-запросы на Ktor (лента подписок, рекомендации, история и запись прогресса, лайки, плейлисты, «Смотреть позже», подписка/отписка)
  auth                  OAuth Device Flow, хранение/обновление токенов, мультиаккаунт
  sponsorblock          API по SHA-256 хеш-префиксу, кеш, категории
  ryd                   Return YouTube Dislike
  dearrow               Заголовки/превью от сообщества (по хеш-префиксу)
  updater               Проверка манифеста, загрузка, верификация
  potoken               Реализация PoTokenProvider из youtube-api + изолированный BotGuard-раннер: WebView (androidMain), JCEF (desktopMain)

player/
  api             PlayerController, PlayerState (Flow), выбор качества/кодека (AV1/VP9/H.264)/аудиодорожек/субтитров, скорость, SegmentSkipper, FrameRateController (AFR)
  media3          Android: Media3 ExoPlayer + MediaSession, MergingMediaSource (раздельные видео/аудио), HDR, PiP, AFR (Display.Mode / Surface.setFrameRate), проверка аппаратных декодеров
  mpv             Desktop: libmpv через JNA, рендер в Compose (OpenGL render API → текстура / SwingPanel fallback), сборка libmpv под 3 ОС

feature/
  auth            Экран входа: код + QR (генерация QR локально, без внешних сервисов)
  home            Главная, рекомендации, разделы
  search          Поиск, подсказки, история поиска (локально)
  video           Карточка видео, описание, related, лайк/дизлайк (RYD), DeArrow
  player-ui       Оверлей плеера, управление с пульта/клавиатуры/жестов, скип сегментов
  channel         Канал, вкладки, подписка
  playlist        Плейлисты, очередь
  library         Подписки, история, «Смотреть позже», лайки
  settings        Настройки, приватность, сторонние сервисы, аккаунты
  update          UI обновлений

app/
  android         Один APK: LAUNCHER + LEANBACK_LAUNCHER, flavors `full` (Crashlytics, self-update) и `foss`
  desktop         Compose Desktop, упаковка, подпись (Authenticode / notarization macOS)
```

Правило зависимостей: `feature → data/*-api, player/api, core/*`; реализации подключаются только в `app/*` через DI. Feature-модули не знают про NewPipe/Media3/mpv.

## 3. Требования безопасности (обязательные, проверяются локальным `./gradlew prePr` и на ревью)

1. **Сеть**: только HTTPS; `cleartextTrafficPermitted=false` (network_security_config), системный trust store, никаких кастомных TrustManager/HostnameVerifier (detekt-правило-запрет). TLS 1.2+.
2. **Токены**: Android — AES-GCM ключ в Android Keystore (StrongBox при наличии), данные в private storage; Desktop — OS keyring (macOS Keychain, Windows Credential Manager/DPAPI, Linux Secret Service) через `java-keyring`; fallback — явный отказ хранить, а не plaintext.
3. **Изоляция заголовков авторизации**: Ktor-плагин добавляет `Authorization` только для allow-list хостов Google (`*.youtube.com`, `*.googleapis.com`, `oauth2.googleapis.com`). Отдельные HttpClient для сторонних сервисов без auth-плагина.
4. **Бэкапы**: `allowBackup=false` (или `dataExtractionRules` исключающие токены). Экспорт настроек — только без токенов, зашифрованный паролем (Argon2/PBKDF2 + AES-GCM), через SAF.
5. **Компоненты Android**: все `exported=false`, кроме launcher activity и явно нужных deep link (валидация URI, без смены аккаунта/опасных действий из intent). Нет exported ContentProvider без permission.
6. **Обновления**: манифест подписан Ed25519 (оффлайн ключ, публичный ключ вшит), содержит версию, SHA-256 и для APK — SHA-256 сертификата подписи. Проверка: подпись манифеста → хеш файла → (Android) `getPackageArchiveInfo` сертификат совпадает с текущим → установка через `PackageInstaller`. Защита от даунгрейда. Desktop — аналогично, плюс подпись кода ОС.
7. **Удалённый JS**: код YouTube для дешифровки (n-param/sig) исполняется только в Rhino-песочнице Telvy (`TelvyRhinoContextFactory`: запрещающий всё `ClassShutter`, `initSafeStandardObjects`, интерпретируемый режим, лимиты времени и стека) — через NewPipeExtractor или собственный экстрактор n/sig ([signed-in-streams](docs/specs/signed-in-streams.md) §3.3: препроцессор на Kotlin, на вход и выход только строки, без сети и без загрузки кода решателя), без JS-мостов. Для PoToken допускается **изолированный** BotGuard-раннер: WebView на Android и JCEF на Desktop, используемые **только** для BotGuard. Обязательно: никаких `addJavascriptInterface`/JS-мостов к коду приложения (результат возвращается только через `evaluateJavascript`/CEF query-callback c проверкой формата); навигация запрещена — `shouldOverrideUrlLoading`/`CefRequestHandler` блокируют всё, кроме фиксированного allow-list (локальная страница-обёртка + хосты BotGuard Google); `file://`/`content://` доступ, геолокация, камера/микрофон, всплывающие окна и загрузки выключены; отдельные cookie/storage, не разделяемые с основным HTTP-клиентом и OAuth-токенами (на Android — `setDataDirectorySuffix`/отдельный процесс, на Desktop — отдельный cache-path JCEF); WebView/JCEF не показываются пользователю и уничтожаются после получения токена; Safe Browsing и обновляемый системный WebView, JCEF фиксированной проверенной версии с контролем SHA-256 нативных бинарников.
8. **Логи**: никаких токенов/кук/URL с подписями в логах; release-сборки — только warn+; редактирование `Authorization`, `access_token`, `refresh_token`, `sig`.
9. **Приватность**: SponsorBlock/DeArrow — запросы по 4-символьному префиксу SHA-256; каждый сторонний сервис можно выключить; Crashlytics — opt-in, без PII, отсутствует в `foss`.
10. **Supply chain**: Gradle dependency verification (`verification-metadata.xml`), Dependabot/Renovate, OSV-scanner, подпись релизов, воспроизводимые сборки (для F-Droid). GitHub Actions для проверок не используется; если позже появятся workflow — только `pull_request` (не `pull_request_target`), read-only токен, actions по SHA, без секретов для PR из форков.
11. **R8/ProGuard** в release, `debuggable=false`, отключён `android:testOnly`.
12. **Будущий DIAL/cast**: привязка только к LAN-интерфейсу, явное подтверждение сопряжения на ТВ, выключен по умолчанию, токен сопряжения в SecureStorage.

## 4. Этапы и приоритеты

**P0 — Фундамент**
- Репозиторий vlad-dexcom/Telvy, лицензия GPL-3.0, build-logic, version catalog, локальная проверка `./gradlew prePr` (вместо CI для PR; релизы собирает `release.yml`), detekt/ktlint, Kover, dependency verification.
- core/common, model, network, security, settings, database, testing.
- designsystem: тема, FocusSystem для D-pad, InputMode, адаптивные раскладки (TV / phone / desktop).
- Локализация: core/resources, строки ru + en через Compose Multiplatform resources.
- Скелеты app/android и app/desktop с навигацией и DI.

**P0 — Данные и воспроизведение (без входа)**
- youtube-api интерфейсы; youtube-newpipe: поиск, видео, стримы, канал, плейлист, related, trending.
- data/potoken: изолированный BotGuard-раннер (WebView / JCEF) по §3 п.7.
- player/api; player/media3; player/mpv (самая рискованная часть — начать прототип рано).
- Плеер: AFR на ТВ, выбор кодека AV1/VP9/H.264, аудиодорожки, скорость воспроизведения.
- feature: search, video, player-ui, channel, playlist, home (trending/публичные разделы).

**P0 — Аккаунт**
- auth: OAuth Device Flow, SecureStorage, refresh, logout/revoke, мультиаккаунт.
- youtube-innertube: лента подписок, рекомендации, история (запись прогресса), лайки, плейлисты, «Смотреть позже», подписка/отписка.
- feature: auth (код + локальный QR), library.

**P1 — Сторонние сервисы**
- sponsorblock + SegmentSkipper в плеере (категории, режимы: скип/спросить/показать).
- ryd, dearrow (кеш, настройки, переключатели приватности).

**P1 — Релизный контур**
- updater (Android + Desktop) с полной цепочкой проверки, UI обновлений.
- Crashlytics (flavor `full`, opt-in), локальные крэш-логи на Desktop.
- Упаковка и подпись: APK (full/foss), MSI, DMG (notarization), DEB/RPM/AppImage; публикация только в GitHub Releases (F-Droid — позже, на основе flavor `foss`).
- Настройки, экспорт/импорт настроек (зашифрованный, без токенов).

**P2 — После MVP**
- Управление с телефона: DIAL-сервер + YouTube Lounge (pairing code), безопасность по п.12.
- Голосовой поиск: Android `SpeechRecognizer`/RECORD_AUDIO по запросу; интеграция с поиском Android TV (Assistant) через защищённый provider.
- Android TV: Watch Next / каналы на главном экране.

**P3 — Позже**
- Живой чат, комментарии, субтитры-перевод, загрузки, PiP на mobile, фоновое аудио, iOS-таргет (возможная замена NewPipe на собственный InnerTube).

## 5. Тестирование и качество
- Unit-тесты в commonTest (Kotest/kotlin.test), Turbine для Flow.
- Контрактные тесты `YouTubeSource` на записанных фикстурах + ночной живой smoke-тест (раннее обнаружение поломок YouTube).
- Тесты безопасности: запрет cleartext, редактирование логов, allow-list auth-заголовков, верификация обновлений (подмена хеша/подписи/сертификата/даунгрейд должны отвергаться).
- UI-тесты Compose (навигация D-pad), скриншот-тесты (Roborazzi/Paparazzi).
- Тесты BotGuard-раннера: блокировка навигации вне allow-list, отсутствие JS-мостов, изоляция cookie/storage.
- Ручная матрица устройств: Chromecast GTV (Android 12/14), Nvidia Shield (Android 11), Fire TV Stick 4K (Fire OS 7/8, Android 9/11), бюджетный ТВ-бокс на Android 9, телефоны Android 9/14, Windows/macOS/Linux. Проверять AFR и выбор кодека на ТВ-устройствах.

## 6. Риски
- libmpv в Compose Desktop: встраивание/рендер, сборка нативных библиотек под 3 ОС, аппаратное ускорение.
- Изменения YouTube (n-param, PoToken, SABR) — зависимость от скорости обновлений NewPipeExtractor; мониторинг через ночные тесты. Для собственного экстрактора n/sig (signed-in-streams) — самопроверка при подготовке плеера, проверка потока перед воспроизведением и `playerJsCheck` на записанных версиях плеера.
- Авторизованный InnerTube: используются вшитые client ID/secret клиента YouTube TV — риск нарушения ToS принят; Google может отозвать/ограничить клиент → обновление констант только через релиз приложения.
- PoToken через WebView/JCEF: дополнительная поверхность атаки (исполнение удалённого JS BotGuard) — смягчается изоляцией по §3 п.7; JCEF увеличивает размер Desktop-дистрибутива (~100+ МБ) и требует отслеживать CVE Chromium.
- Единый UI для TV/mobile/desktop — сложность фокуса и раскладок.
- minSdk 28 — нужно аккуратно обходить API 29+ (обёртки, lint `NewApi`), старые WebView на Fire TV/боксах; AFR и аппаратные AV1-декодеры есть не везде — нужен фолбэк на VP9/H.264.

## 7. Задачи и зависимости (порядок выполнения)

| ID | Задача | Описание | Зависит от |
|---|---|---|---|
| repo-setup | Настройка репозитория и сборки | Репозиторий vlad-dexcom/Telvy, GPL-3.0, build-logic, version catalog, локальный агрегатный таск `prePr` (без CI для PR), detekt/ktlint, Kover, dependency verification | — |
| core-modules | Core-модули | core/common, model, network (Ktor, HTTPS-only), security (SecureStorage expect/actual), settings, database (SQLDelight), testing | repo-setup |
| designsystem | Дизайн-система и фокус | Тема, компоненты, D-pad FocusSystem, InputMode, адаптивные раскладки TV/phone/desktop; core/resources со строками ru/en (Compose resources) | repo-setup |
| app-shells | Каркасы приложений | app/android (LAUNCHER+LEANBACK, flavors full/foss, защищённый манифест) и app/desktop с навигацией и DI | core-modules, designsystem |
| youtube-newpipe | Источник YouTube через NewPipe | Интерфейсы data/youtube-api + реализация youtube-newpipe: поиск, видео, потоки, канал, плейлист, related, trending | core-modules |
| potoken | Изолированный BotGuard/PoToken | data/potoken: PoTokenProvider, WebView-раннер (Android) и JCEF-раннер (Desktop) с изоляцией по §3 п.7, тесты блокировки навигации | core-modules |
| player-api | API плеера | player/api: PlayerController, PlayerState, выбор кодека AV1/VP9/H.264, аудиодорожек, скорость, FrameRateController (AFR), хук SegmentSkipper | core-modules |
| player-media3 | Плеер Media3 | Android Media3 ExoPlayer, MediaSession, объединение видео/аудио, HDR, PiP, AFR на ТВ, выбор кодека по аппаратной поддержке | player-api |
| player-mpv | Плеер libmpv для Desktop | JNA-биндинги, рендер в Compose, нативные библиотеки Win/macOS/Linux; прототип делать рано (главный риск) | player-api |
| features-public | Публичные экраны | feature: home, search, video, player-ui (кодек, аудиодорожка, скорость), channel, playlist; все строки через ресурсы ru/en | app-shells, player-media3, player-mpv, youtube-newpipe, potoken |
| auth | OAuth Device Flow | data/auth: device flow с вшитыми client ID/secret YouTube TV, токены в SecureStorage, refresh, revoke, мультиаккаунт; feature/auth с локальным QR | core-modules |
| innertube | Авторизованный InnerTube | Лента подписок, рекомендации, история/прогресс, лайки, плейлисты, «Смотреть позже», подписка; allow-list для auth-заголовков | auth |
| library | Экран библиотеки | feature/library: подписки, история, «Смотреть позже», понравившиеся | features-public, innertube |
| account-actions | Действия аккаунта на экранах | Лайк/дизлайк, подписка/отписка, «Сохранить в…», «Смотреть позже» (добавить/удалить) на экранах video, channel и player; удаление из «Смотреть позже»/«Понравившиеся» в library (spec library §7 решение 1) | features-public, library |
| library-playlists | Плейлисты аккаунта в библиотеке | Раздел «Плейлисты» в library (`myPlaylists`) и экран плейлиста с учётом аккаунта (`playlistEntries`: приватные, WL, LL), «Воспроизвести все» и контекст плейлиста в плеере для них (spec library §7 решения 2–3) | library |
| home-personalized | Персональная главная | Для вошедшего пользователя — его домашняя лента YouTube TV (полки рекомендаций, пагинация), чипы-категории («Для вас», чипы YouTube, темы); гость — публичный trending без изменений; смена аккаунта/выход по `loadState` без смешивания данных; при AuthRequired/400/401 — публичная главная с уведомлением | features-public, innertube, library |
| third-party | SponsorBlock, RYD, DeArrow | Запросы по хеш-префиксу, кеш, переключатели, пропуск сегментов в плеере | features-public |
| updater | Безопасное самообновление | Манифест с подписью Ed25519, SHA-256, проверка сертификата APK, запрет даунгрейда, PackageInstaller; аналог для Desktop | app-shells |
| crash-reporting | Крэш-репорты | Crashlytics по согласию, только во flavor full; локальные крэш-логи на Desktop | app-shells |
| packaging | Упаковка и подпись релизов | APK full/foss, MSI, DMG с notarization, DEB/RPM/AppImage, воспроизводимые сборки; публикация в GitHub Releases. Первый релиз 0.1.0 — APK `full` и DMG arm64 без нотаризации, процедура релиза и ключи пользователя ([spec](docs/specs/packaging.md), [ключи](docs/release-keys.ru.md)) | updater |
| settings-feature | Настройки и шифрованный экспорт | feature/settings, переключатели приватности, экспорт настроек с паролем и без токенов | features-public |
| security-tests | Тесты безопасности | Запрет cleartext, редактирование логов, allow-list auth-заголовков, отказ updater при подмене/даунгрейде, контрактные и ночные smoke-тесты | innertube, updater |
| remote-control | Управление с телефона (P2) | DIAL + YouTube Lounge pairing, только LAN, подтверждение на устройстве, выключено по умолчанию | library |
| voice-search | Голосовой поиск (P2) | Android SpeechRecognizer, интеграция с поиском Android TV через защищённый provider | features-public |
| designsystem-v2 | Дизайн-система v2: токены и фокус (P0 дизайн-концепта) | Палитра Ember Sunset: примитивы → семантические токены → компоненты, `ThemeVariant` (пока только Dark), WCAG AA; шрифты Manrope (заголовки) + Inter (текст) с кириллицей, бандл в Compose resources; токены отступов, радиусов, обводок, elevation, motion; фокус v2 — двойное кольцо, матрица состояний, без обрезки кольца в Lazy-списках (spec `designsystem-v2`) | designsystem |
| cards-and-rows-restyle | Рестайл карточек и рядов (P1) | `VideoCard`/`PlaylistCard`/`ChannelCard` по концепту, публичные `LiveBadge`/`DurationBadge`/`QualityBadge`, заголовок секции + «Все», `TelvyIconButton`, скелетоны вместо «Загрузка…», пустые и ошибочные состояния с иконкой, гаттеры `AdaptiveInfo.gutter` | designsystem-v2 |
| navigation-restyle | Рестайл навигации (P1) | Иконки в `TopLevelNavigation`, selected = индикатор 3dp + золотой текст, focused = кольцо; bottom bar 56dp без blur; опц. схлопнутый drawer на TV (раскрытие оверлеем, без reflow) | designsystem-v2 |
| player-overlay-restyle | Рестайл оверлея плеера (P1) | Тёплый скрим + градиенты вместо blur, крупная Play, seek bar (рост трека в фокусе, buffered, thumb, маркеры глав), LIVE-бейдж, меню Quality/Codec/Audio/Speed/Subtitles как side panel / bottom sheet, стили SponsorBlock и Up next, опц. подсказки клавиш на TV; таблица клавиш AC-32 без изменений | cards-and-rows-restyle |
| tv-home-hero | Hero на главной TV/Desktop (P2; заменён `continue-watching`, hero удалён) | Billboard первого элемента (или «Продолжить просмотр») под overscan, градиент, Play/Details; фон по фокусу — кроссфейд с дебаунсом, без blur; сохранение restore-фокуса | cards-and-rows-restyle |
| screens-restyle | Рестайл остальных экранов (P2) | Search (полноэкранный на TV, голос), Channel (табы), Library, Settings (switch/radio/row), Sign-in (QR остаётся чёрно-белым), диалог одобрения пульта (фокус на Deny), баннер обновления — по токенам и компонентам designsystem-v2 и P1 | cards-and-rows-restyle, navigation-restyle |
| continue-watching | Строка «Продолжить просмотр» на всех платформах (P2) | Недосмотренные видео (гость — локальная `watch_history`, аккаунт — история YouTube) первой строкой Home; меню по долгому нажатию «Удалить из истории просмотра» с подтверждением (аккаунт — `feedback` YouTube, гость — локальная строка); hero с TV удалён ([spec](docs/specs/continue-watching.md)) | library, innertube, home-personalized, screens-restyle |
| account-switcher | Быстрая смена аккаунта в навигации (P2) | Аватар и имя (или «Гость») первым пунктом TV drawer и Desktop rail/side menu (на телефоне — только Настройки); нажатие — следующий аккаунт (как в SmartTube) с уведомлением и защитой от двойного нажатия, долгое нажатие — выбор в `TelvySheet`: аккаунты с e-mail и отметкой активного, «Гость», «Добавить аккаунт» (вход по коду), «Управление аккаунтами» (Настройки › Аккаунты); перезагрузка данных — существующими правилами смены identity; нет смены при открытом запросе сопряжения или диалоге ([spec](docs/specs/account-switcher.md)) | auth, navigation-restyle, screens-restyle, settings-feature |
| progressive-seek | Прогрессивная перемотка (P2) | Нажатие — ±10 с как раньше; удержание ◀▶/FF/REW (TV, Desktop) двигает превью с ускоряющимся шагом 10 с → 30 с → 1 → 2 → 5 → 10 мин (не больше 2 % длительности) и делает один `seekTo` при отпускании; плашка «+4:30 · 1 мин» над превью, одна запись seek в историю за жест; live — без ускорения; PR-2 — превью-кадры из storyboard NewPipe ([spec](docs/specs/progressive-seek.md)) | player-overlay-restyle, tv-performance, library |
| video-card-menu | Меню карточек видео (до релиза) | Меню по долгому нажатию у всех карточек видео на Home (лента, персональные ряды, «Продолжить просмотр»), в Поиске, Плейлисте и Библиотеке (не на экране канала); пункт «Перейти на канал» первым — ID канала, если его нет в плитке, запрашивается при открытии меню через `videoDetails`, с состоянием загрузки, ошибкой и повтором; возврат фокуса на карточку ([spec](docs/specs/video-card-menu.md)) | continue-watching, features-public, library |
| remote-sender | Пульт с телефона Telvy (P2) | Telvy на Android-телефоне как пульт YouTube Lounge для Telvy на TV/Desktop (и любого экрана YouTube): подключение по 12-значному коду с TV или поиск DIAL в той же Wi-Fi, обязательное одобрение на TV без изменений приёмника; экран пульта (play/pause, перемотка, ±10, громкость, очередь), мини-плеер, «Смотреть на TV» в плеере, на экране видео и в меню карточек; секреты только в SecureStorage, без данных аккаунта ([spec](docs/specs/remote-sender.md)) | remote-control |
| signed-in-streams | Возрастные видео для вошедшего пользователя (после 0.1.1) | Если анонимный NewPipe отвечает `Unavailable(AgeRestricted)` и есть активный аккаунт — один авторизованный TV-`player` (`tv_samsung`) и детали/потоки из него; гость — без изменений; без `Authorization` на `googlevideo`; `n`/sig дешифрует собственный экстрактор Telvy в Rhino-песочнице, PoToken не нужен (спайки G1/G2 2026-12-06) ([spec](docs/specs/signed-in-streams.md)) | youtube-newpipe, innertube |

## 8. Указания для агента-исполнителя
- Одна сессия на задачу из §7; результат каждой задачи — отдельный PR в `vlad-dexcom/Telvy`.
- CI (GitHub Actions) для проверок PR **не используется**: ни одного workflow на `pull_request`/`push`. Единственный разрешённый workflow — релизный `.github/workflows/release.yml` (ручной запуск на теге `v*`, [spec release-ci](docs/specs/release-ci.md)); его правила проверяет `checkWorkflows` в `prePr`. Перед публикацией (и каждым обновлением) PR обязательно локально выполнить `./gradlew prePr` — detekt/ktlint, Android lint, тесты, Kover, dependency verification, сборка всех Android-вариантов (full/foss × debug/release) и Desktop-приложения. Красный `prePr` — PR не публикуется.
- В описании PR обязательно указать, что `./gradlew prePr` пройден: ОС, на которой запускался, и результат. Desktop собирается только под текущую ОС; изменения, зависящие от ОС (player-mpv, packaging, keyring), дополнительно проверять вручную на остальных ОС и указывать это в PR.
- Выполнять задачи в порядке зависимостей; независимые (например, player-mpv прототип и youtube-newpipe) можно вести параллельно.
- Требования раздела 3 обязательны для каждой задачи; нарушение — блокер ревью.
- Не тащить код SmartTube напрямую (другая архитектура и известные уязвимости: trust-all TLS, токены в plaintext-бэкапах, exported-компоненты без защиты).
