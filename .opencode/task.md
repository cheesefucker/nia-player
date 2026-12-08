# Задача: P2P-сеть устройств — равноправный обмен музыкой по локальной сети

## Цель
Заменить архитектуру «сервер-клиент» (телефон подключается к одному серверу) на горизонтальную P2P-сеть: каждое устройство (десктоп, Android) само раздаёт свою библиотеку, само находит другие устройства в LAN и подключается к нескольким сразу. Модель обмена — **автоматическая сводная библиотека** (решение пользователя): поиск, альбомы и артисты показывают и локальные треки, и треки всех найденных устройств; трек с чужого устройства играет/скачивается напрямую оттуда, без отдельного шага «копирование».

Старый сценарий «телефон к одному серверу» остаётся частным случаем P2P (десктоп всё ещё может работать отдельным сервером для web-клиентов).

## Контекст (разведка)
- **Сервер** `crates/ponos-server`: axum-роутер (`lib.rs`: library, stream, sync, downloads, radio, health, spa); `sync.rs` — каталог (manifest), отдача файлов/обложек, multipart-загрузка; `discovery.rs` — UDP-резпондер на 8766 (магия `PONOS-DISCOVER`, ответ `{name, port}`); дедуп треков по file path; SQLite + music_dir — источник правды.
- **Десктоп** `crates/ponos-desktop`: `shell.rs::start_backend` — встроенный сервер (bind 0.0.0.0 при `lan_access`) либо подключение к `remote_url`; `discovery.rs::scan` — UDP-скан (COLLECT 2500ms, исключение себя по hostname); `config.rs` — `DesktopConfig` (use_remote, remote_url, port 8765).
- **Android** (Kotlin/Compose, без WebView): `Api.kt` — OkHttp-клиент к одному `baseUrl`; `App.remoteAlbumsCache` + `LibraryData.albums()` — уже объединяют локальную БД и «удалённые» альбомы в один список (флаг `onPc`); `PlayItem` — `remoteId` + `Api.streamUrl(remoteId)`; `SyncManager` — pull альбомов и push записанных треков на сервер (дедуп album+title+duration, допуск 3.0s); `ServerDiscovery` — TCP-скан порта 8765; `AppSettings` — `server_url`; `Transfers`/`AlbumRemoval` — загрузки и удаление.
- **Web** `frontend/src/api.ts` — тот же HTTP API, работает с любой нодой.
- Устройства равноправны: десктоп и Android могут быть и источником, и потребителем.

## Ключевые решения
- Топология: «все со всеми», устройства равноправны (подтверждено пользователем).
- Модель обмена: автоматическая сводная библиотека (вариант 1, подтверждён пользователем).
- Сводная библиотека объединяется **на стороне приложения, показывающего каталог**:
  - десктоп — в Rust (ponos-server, новый модуль peers + агрегация в library-эндпоинтах), UI десктопа при этом почти не меняется;
  - Android — в Kotlin (расширение существующего паттерна merge в `LibraryData`/`HomeScreen`).
- Web-фронтенд не трогаем: он продолжает работать с одной нодой как раньше (её локальная база + при желании агрегация с пирами на стороне этой ноды).
- Пуш-синхронизация `SyncManager` (запись с телефона → сервер) в P2P не нужна: телефон и так раздаёт свою библиотеку всем пирам.

## Протокол и идентификация
- Discovery-ответ расширяется: `{"id": "<stable-uuid>", "name": "...", "port": 8765}`. `id` генерируется один раз и хранится в конфиге устройства (десктоп: `~/.config/ponos/desktop.json` или рядом; Android: SharedPreferences). UUID позволяет отличать устройства с одинаковым hostname и переживать смену имени.
- Каталог пира: существующий `GET /api/sync/manifest` (треки/альбомы/артисты метаданных) + новые поля `peer_id` у записей.
- Файлы/обложки чужого устройства: прямой запрос к пиру (`/api/sync/track/{id}/file`, `/api/album/{id}/cover`) по его base URL.
- Дедуп между устройствами: ключ (artist, album, title, duration ±3s) — тот же, что уже использует Android; локальная копия всегда приоритетнее чужой; из двух чужих — первый найденный (стабильный порядок: id пира).

## План работ (шаги)
### Этап 1. Discovery и идентичность (Rust)
- `ponos-server/src/discovery.rs`: в ответ добавить `id`; `id` принимать из `ponos_core::config` (постоянный UUID в конфиг-каталоге ноды).
- `ponos-desktop/src/discovery.rs` / `config.rs`: скан возвращает `FoundServer { id, name, url }`; исключение себя — по `id`, а не hostname.
- Android `ServerDiscovery.kt`: UDP-резпондер и скан на 8766 с тем же контрактом (`id` из AppSettings). TCP-скан 8765 остаётся как fallback для совместимости.

### Этап 2. Реестр пиров и агрегация каталога (Rust, ponos-server)
- Новый модуль `ponos-server/src/peers.rs`: фоновый цикл (раз в ~30s) сканирует LAN, хранит список пиров `{id, name, base_url, last_seen}`, кэширует их manifest (с периодическим обновлением), помечает недоступных.
- Новый эндпоинт `GET /api/peers` — список онлайн-пиров + свой `id`/`name`.
- Агрегация в library-эндпоинтах (`/api/library/*`, поиск, `/api/sync/manifest`): локальные записи + записи пиров с дедупом; каждая запись получает поле `origin: null | {"peer_id","peer_name","url"}`.
- Стриминг/обложки чужих треков: клиент ходит напрямую в пира (origin.url), проксирование через свою ноду не добавляем.

### Этап 3. Десктоп
- `shell.rs`: при `use_remote=false` (встроенный сервер) запускать реестр пиров; `remote_url`-режим не трогаем.
- UI: раздел/панель «Устройства» — список пиров (имя, адрес, число треков, онлайн/офлайн); пометка «с устройства X» у чужих треков в списках; проигрывание чужого трека через его URL (расширение `api.rs::Track::stream_path` с учётом origin).

### Этап 4. Android — серверная часть (раздача своей библиотеки)
- Новый модуль `data/peers/`: лёгкий HTTP-сервер на `ServerSocket` (без новых зависимостей; в dependencies уже только OkHttp как клиент) с эндпоинтами:
  - `GET /api/sync/manifest` — свой каталог из LocalDb (те же поля, что отдаёт Rust-сервер, + `peer_id`);
  - `GET /api/sync/track/{id}/file` — отдача файла трека с поддержкой Range (для стриминга Media3);
  - `GET /api/album/{id}/cover` — обложка;
  - UDP-резпондер/сканер discovery (из этапа 1).
- Порт: по умолчанию 8765 (совпадение с десктопным — при конфликте auto-increment + сохранение выбранного).
- Запуск/остановка сервера: lifecycle приложения (`App.kt`), настройка «раздавать библиотеку по сети» в `AppSettings` (по умолчанию вкл., когда LAN доступен).

### Этап 5. Android — клиентская часть (сводная библиотека)
- `PeerCatalog` (новый): кэш manifest каждого пира + его base URL; обновление по событиям (изменение сети, вход в экраны, периодический refresh).
- `LibraryData.albums()` / `HomeScreen` (треки и артисты): три источника — LocalDb + все пиры; дедуп по (artist, album, title, duration±3s); чужая копия показывает бейдж «на устройстве X» (аналог текущего `onPc`).
- `PlayItem`: поле `peerUrl` (или origin) вместо жёсткой привязки к `Api.baseUrl`; `streamUrl` строится по пиру-источнику; для локальных треков — как сейчас.
- `ServerStatus`/настройки: вместо «адрес сервера» — список найденных устройств (с возможность вручную ввести адрес — старый сценарий «телефон к десктопу-серверу» сохраняется).
- `SyncManager` (push записей на сервер): отключить — телефон раздаёт свою библиотеку сам; pull-альбомов из «папки сервера» больше нет (треки приходят через сводную библиотеку и копирование по требованию… см. вопрос ниже про авто-скачивание).

### Этап 6. Проверка
- Rust: `cargo build` + `cargo test` (workspace); ручной прогон: два десктопа (или десктоп+эмулятор) видят друг друга, сводный поиск показывает треки с обоих, чужой трек играет.
- Android: `./gradlew :app:compileDebugKotlin` (ANDROID_HOME=~/Android/Sdk); ручной прогон на устройстве не гарантирую — скажу об этом в итоге.
- Обратная совместимость: web-клиент и десктоп-в-режиме-remote продолжают работать.

## Что НЕ делаем
- Не трогаем web-фронтенд (`frontend/`).
- Не добавляем NAT traversal / интернет — только LAN.
- Не делаем шифрование/авторизацию сети (LAN, как и сейчас).
- Не трогаем SoulSeek/YouTube-интеграции.

## Решения (шаг 2)
- Модель обмена: автоматическая сводная библиотека (вариант 1).
- Чужие треки: как сейчас — играются стримингом с устройства-источника по требованию; отдельная кнопка «скачать» копирует на устройство.
- Раздел синхронизации Android (push записей на сервер): убрать — телефон раздаёт свою библиотеку сам через свой сервер.
- План согласован пользователем: «Да, начинай».

## Прогресс
- [x] Разведка кода
- [x] Уточнение (модель обмена выбрана: автоматическая сводная библиотека)
- [x] План согласован
- [x] Этап 1 — discovery и идентичность:
  - `ponos-core/src/config.rs`: `device_id()` — постоянный UUID в `{data_dir}/id`;
  - `ponos-server/src/discovery.rs`: резпондер отвечает `{"id","name","port"}`;
  - `ponos-desktop/src/discovery.rs`: `FoundServer { id, name, url }`, исключение себя по `id` (fallback — hostname для старых серверов без id);
  - Android `ServerDiscovery.kt`: `scanUdp` + `startResponder/stopResponder` на 8766, `AppSettings.deviceId`; TCP-скан 8765 остался;
  - Проверено: `cargo build/test --workspace` — ok, `:app:compileDebugKotlin` — BUILD SUCCESSFUL (исправлена ошибка компиляции: `socket.receive()` возвращает Unit).
- [x] Этап 2 — реестр пиров и агрегация каталога (проверено по коду 08.12.2026):
  - [x] `ponos-server/src/peers.rs`: фоновый цикл 30s (scan UDP + manifest-кэш, timeout 60s), `GET /api/peers`, `POST /api/peers/refresh`;
  - [x] модуль подключён в `ponos-server/src/lib.rs` (`mod peers`, роуты смёржены, `spawn_background()` вызывается в `serve()`);
  - [x] агрегация в library-эндпоинтах (`/api/artists`, `/api/albums`, `/api/search`) через `aggregate.rs` (дедуп ±3s, `origin`); `/api/sync/manifest` остаётся сырым (с `peer_id`) — пиры кэшируют чужие манифесты через него;
  - [x] `/api/sync/track/{id}/file` и `/api/sync/album/{id}/cover` в `sync.rs` — для стриминга чужих треков по origin.url.
  - Проверено: `cargo build/test --workspace` — ok.
- [x] Этап 3 — десктоп (проверено 08.12.2026):
  - [x] `shell.rs`: реестр пиров запускается при встроенном сервере под `config.lan_access`; remote-режим не тронут;
  - [x] `api.rs`: `PeerOrigin`/`PeerInfo`/`PeersData`, поле `origin` у `Track`/`Album`/`Artist`, `Track::stream_path`/`cover` и `Album::cover` с учётом origin (прямой запрос к пиру), хелпер `peer_album_tracks`;
  - [x] UI: `Route::Peers` + `PeersPage` (список пиров, имя/адрес/треки, онлайн-статус, кнопка «Обновить» → POST `/api/peers/refresh`), `Route::PeerAlbum` + `PeerAlbumPage` (треки с пира через его `/api/sync/manifest`, играет напрямую);
  - [x] бейдж «с устройства X» в строках треков (включён для результатов поиска), origin-ветки в `album_grid`/`album_menu`/`track_menu_body`/`artist_grid`/tile home/`now.rs` (без радио и ссылок на локальных артистов с коллидирующими id), peer-альбом id не попадает в историю (`record_history`);
  - Проверено: `cargo build --workspace` (0 предупреждений) + `cargo test --workspace` — ok; origin-артисты не открываются локально (id коллидируют).
- [x] Этап 4 — Android серверная часть (проверено компиляцией 08.12.2026):
  - [x] `data/peers/PeerServer.kt`: HTTP-сервер на `ServerSocket` без новых зависимостей; эндпоинты `GET /api/health` (`music_dir` — для TCP-скана), `GET /api/sync/manifest` (формат 1-в-1 как Rust `sync.rs::manifest`: schema/peer_id/music_dir/generated_at/stats/artists/albums/tracks, `duplicate_of`/`album_id`/`cue`/`rel_path`/`cover_v` из substr(key,1,10)), `GET /api/sync/track/{id}/file` (Range-поддержка, 410 если файл пропал), `GET /api/sync/album/{id}/cover`;
  - [x] `AppSettings`: `shareLibrary` (по умолчанию вкл.) и `peerServerPort` (8765, при конфликте auto-increment до +19 и сохранение выбранного);
  - [x] `App.kt`: `peerServer` + `startPeerSharing()/stopPeerSharing()` — запуск сервера и `ServerDiscovery.startResponder(port)` при `shareLibrary` в `init()`;
  - Примечание: `/api/artist-photo` на Android не реализуем (нет хранилища фото артистов, а fallback на обложку запрещён решением) — десктоп для origin-артистов с Android просто не покажет фото; клипы (clip_start/clip_end) отдаются как полный файл.
  - Проверено: `./gradlew :app:compileDebugKotlin` — ok; ручной прогон на устройстве не выполнялся.
- [x] Этап 5 — Android клиентская часть (сводная библиотека, проверено компиляцией 08.12.2026):
  - [x] `data/peers/PeerCatalog.kt`: кэш манифестов пиров (TTL 5 мин), `refresh(force)` (UDP-скан + манифесты, `revision` — compose state), `peerAlbums()`, `searchTracks(query)`/`searchArtists(query)` (дедуп по albumMergeKey/artistMergeKey, приоритет — порядок пиров), `coverUrl`;
  - [x] Сводная библиотека: `LibraryData.albums()` объединяет LocalDb + remote + peer-альбомы; `ArtistsScreen`/поиск в `HomeScreen` — локальные + remote + peer-артисты и треки; origin-копия не вытесняет локальную/remote-копию;
  - [x] `PlayItem`: `Source.PEER`, `peerUrl`/`peerName`, `streamUri()` строится по пиру-источнику; `PlayerController` — seed радио не грузит peer-треки как remote/youtube; `PlayerUi.rememberAlbumInfo` не грузит `Api.albumDetail` для PEER (id коллидируют); `History.albumKey` для PEER → null;
  - [x] `AlbumEntry`/`ArtistEntry`: peer-поля, `fromPeer`, бейдж «на устройстве X» (`PeerBadge`); origin-альбомы не открываются локально — `NavTarget.PeerAlbum` → `PeerAlbumScreen` (треки через `/api/sync/manifest` пира, играет напрямую); origin-артисты не открываются (меню только «Поиск»); в строках треков — иконка `peer` (`SourceMark`, `PonosIcons`); у origin-треков радио скрыто, «К артисту» скрыт;
  - [x] Push-синхронизация отключена: триггеры AutoUpload убраны (MainActivity, ServerStatus, PhoneDownloads), карточка «Синхронизация с ПК» из SettingsScreen, строка «Синхронизация» из MoreScreen (код SyncScreen/SyncManager не удалён); pull-альбомов и AlbumDownloads («копирование по требованию») сохранены;
  - [x] Настройки: карточка «Устройства» — список найденных пиров (scanUdp), toggle «раздавать библиотеку» (`shareLibrary` → startPeerSharing/stopPeerSharing); ручной ввод адреса сервера сохранён;
  - [x] `App.kt`: `NavTarget.PeerAlbum` + screenKey/`isDetail`/theme; `startPeerCatalogLoop()` — refresh каждые 60s;
  - Проверено: `./gradlew :app:compileDebugKotlin` — BUILD SUCCESSFUL (2 предупреждения — существующие, не от этих правок); ручной прогон на устройстве не выполнялся.
- [x] Этап 6 — проверка (08.12.2026):
  - [x] Rust: `cargo build --workspace` (0 предупреждений) + `cargo test --workspace` — 22 теста, 0 ошибок;
  - [x] Smoke-тест Rust-сервера (временный каталог, порт 18765): `/api/health` ok; `/api/peers` возвращает `own_id` (постоянный UUID); `/api/sync/manifest` содержит `peer_id`; `/api/peers/refresh` → `{queued: true}`; `/api/artists`, `/api/search` — пустые (пустая библиотека) без ошибок; SPA `/` → 200; UDP-скан нашёл 2 реальных пира в LAN (discovery работает);
  - [x] Android: `./gradlew :app:compileDebugKotlin` — BUILD SUCCESSFUL (2 предупреждения — существующие);
  - [x] Обратная совместимость: web-фронтенд не тронут (SPA отдаётся), десктоп remote-режим не изменён;
  - Ограничение: ручной прогон «два десктопа/десктоп+эмулятор» и ручной прогон Android на устройстве не выполнялся — проверено только компиляцией, тестами и smoke-запуском сервера.
## Доработки после ревью (08.12.2026)
- Исправлено: на десктопе при `lan_access` `spawn_responder`/`spawn_background` вызывались до `ponos_core::config::init` → `device_id()` инициализировал настройки из env, и конфиг десктопа (music_dir, data_dir, ffmpeg, slskd…) молча игнорировался. Запуск перенесён после init.
- Исправлено: кнопка «Обновить» (`POST /api/peers/refresh`) срабатывала только через ~30 с — цикл теперь проверяет флаг раз в секунду.
- Исправлено: манифест каждого пира перекачивался каждые 30 с — теперь TTL 120 с (принудительный refresh игнорирует TTL); имя пира без имени — его адрес, а не hostname своей машины.
- Исправлено: пиры старых версий (ответ discovery без `id`) игнорировались — id = base_url (Rust и Android).
- Исправлено (Android): поиск по пирам показывал один трек на альбом (дедуп по ключу альбома) — ключ теперь альбом+название+длительность; кэши `PeerCatalog` — `ConcurrentHashMap`, таймаут манифеста 45 с.
- Исправлено (Android): без `WifiManager.MulticastLock` телефон не получает broadcast-запросы discovery; `stopResponder` не закрывал сокет (повторный старт падал на bind). Добавлены MulticastLock + `CHANGE_WIFI_MULTICAST_STATE`.
- PeerServer (Android): HEAD для файлов треков, `RandomAccessFile.seek` вместо `skip`, клипы помечаются `clip: true` (отдаются целым файлом — синк их не качает).
- **Синхронизация библиотек** (новое):
  - Rust `peer_sync.rs`: `POST /api/peers/{id}/sync?enabled=` (вкл/выкл авто-синка с пиром, хранится в `{data_dir}/peer_sync.json`), `POST /api/peers/{id}/pull[?album_id=]` (ручное скачивание альбома/всего); в `/api/peers` — `sync` и `sync_state`. Скачиваются треки, которых нет локально (artist+album+title, ±3 с), в `music_dir/rel_path` (с защитой от `..`) или `Artist/Album/NN - Title.ext`, плюс обложка; затем инкрементальный скан. Удаления не распространяются; уже скачанное с пира и удалённое локально повторно не качается.
  - Десктоп: переключатель синка у каждого устройства на странице «Устройства» (с прогрессом), кнопка «Скачать на этот компьютер» на странице альбома с пира.
  - Android `PeerSync`: то же поведение, файлы в `filesDir/library/peers/…`, треки в LocalDb (`addPeerTrack`) — они раздаются дальше другим пирам; переключатели в «Настройки → Устройства», кнопка «Скачать на телефон» на экране альбома с пира.
- Проверено: `cargo build/test --workspace`, `:app:compileDebugKotlin`, живой прогон: тестовый узел нашёл 2 реальных пира в LAN, скачал альбом (3 трека + обложка) с `bayraktar`, после скана треки стали локальными и дедуплицированы в поиске; повторный pull — 0 треков.
- Не проверено: Android на устройстве, двусторонний авто-синк двух узлов с большими библиотеками.

## Отдельный раздел «Устройства» (08.12.2026)
- Десктоп (`ui/devices.rs`): вкладка «Устройства» в сайдбаре — карточка «Это устройство» (имя, адрес `http://ip:port`, id, переключатель «Раздавать библиотеку в сети» — перенесён из настроек, кнопка «Перезапустить»), карточки пиров (статус, треки/альбомы, переключатель синхронизации, прогресс-бар, последняя синхронизация, ошибки, кнопки «Библиотека устройства» и «Синхронизировать сейчас»), страница `Route::PeerLibrary` — сетка альбомов пира с фильтром и «Скачать всё на этот компьютер».
- Сервер: `GET /api/peers/{id}/albums`, в `/api/peers` — `own_name`, `album_count`.
- Android: «Ещё → Устройства» (`DevicesScreen`, `NavTarget.Devices`) и «Библиотека устройства» (`PeerLibraryScreen`, `NavTarget.PeerLibrary`); карточка «Устройства» убрана из настроек.
- Проверено: сборки/тесты, эндпоинт albums на живом пире. UI вживую не смотрел.

## Спаривание устройств и права (08.12.2026)
- Протокол (`ponos-server/src/pairing.rs`, Android `data/peers/Pairing.kt` — одинаковый): ECDH P-256 (ring / `KeyAgreement "ECDH"`), секрет = SHA-256("ponos-pair-v1" ‖ x ‖ pubR ‖ pubA), код сверки — 6 цифр из SHA-256("ponos-code-v1" ‖ pubR ‖ pubA), подтверждение — HMAC(секрет, "accepted.{rid}.{права}"), запросы к спаренному устройству подписываются токеном `{id}.{ts}.{hmac}` (заголовок `X-Ponos-Auth` или `?pa=`, ts округлён до часа, живёт 7 дней). Пары хранятся в `{data_dir}/pairing.json` / SharedPreferences `ponos_pairing`.
- Эндпоинты: публичные `GET /api/pair/info`, `POST /api/pair/request`, `GET /api/pair/request/{rid}`; только локально — `GET /api/pair/pending`, `POST /api/pair/pending/{rid}/accept|reject`, `POST /api/pair/start`, `GET /api/pair/outgoing`, `POST /api/pair/devices/{id}/grant|remove`; спаренным — `POST /api/pair/remove`.
- Права: listen (манифест, обложки, стрим), download (`?download=1`), upload (`POST /api/peer/upload` — сырое тело + метаданные в query, `/api/peer/upload-cover`), delete (`POST /api/sync/delete/track/{id}`). Middleware `pairing::guard`: localhost — всё; неспаренным — 401 на весь `/api/*` (health отвечает только `{ok}`); новая настройка `lan_open` (десктоп: «Открытый доступ без спаривания», env `PONOS_LAN_OPEN`) возвращает старое открытое поведение для веб-интерфейса/клиентов.
- Реестр пиров: `/api/peers` → `devices` (все спаренные с online/offline, granted/received, синк) + `nearby` (неспаренные, старые версии помечены `pairable: false`); спаренные, не ответившие на broadcast, проверяются по сохранённому адресу. В общую библиотеку/поиск попадают только спаренные с правом listen; origin несёт токен.
- peer_sync: скачивание с `download=1` и токеном, только при выданном праве; новое — `POST /api/peers/{id}/push?album_id=` (отправка своего альбома) и `POST /api/peers/{id}/delete?album_id=` (удаление альбома на устройстве); прогресс в `sync_state.mode` (pull/push/delete).
- Десктоп: страница «Устройства» — «Найти устройства», список спаренных (в сети/не в сети, права в обе стороны, «Изменить права», синк, «Разорвать пару»), раздел «Рядом» + подключение по адресу, диалог спаривания с кодом; глобальное окно входящего запроса (код + выбор прав); «Отправить на устройство» на странице альбома, «Удалить с устройства» на альбоме пира.
- Android: то же — `DevicesScreen`, `PairingUi.kt` (окно запроса в корне `MainActivity`, диалог спаривания), `PeerServer` принимает POST, проверяет токен и права, принимает и удаляет треки; «Отправить на устройство» на альбоме, «Удалить с устройства» на альбоме пира.
- Проверено: `cargo build/test --workspace` (тесты протокола и прав), `:app:compileDebugKotlin`; живой прогон двух серверов: неспаренный доступ → 401, коды совпали, права применились (pull/delete без права → 403, stream 200, download=1 → 403, подделанный токен → 401, полный API по токену → 403), отправка альбома с обложкой, разрыв пары удалил её на обеих сторонах. Совместимость криптографии JVM↔Rust проверена Java-клиентом по алгоритму `Pairing.kt` (код, подтверждение, токен приняты сервером).
- Не проверено: UI вживую (десктоп и Android), спаривание с реальным телефоном.

## Android без клиента ПК-сервера (08.12.2026)
- Каждое устройство — самостоятельный узел; с другими устройствами телефон общается только через спаривание (P2P).
- Удалено:
  - настройки «Сервер», «Качество потока», «Библиотека ПК», MusicBrainz и серверный Soulseek;
  - экран «Синхронизация с ПК» и пакет `data/sync` (`SyncManager`, `AlbumDownloads`, `AutoUpload`), `ServerStatus`, HTTP-поиск серверов по подсети;
  - кэши удалённых альбомов и артистов и их слияние с библиотекой;
  - `Source.REMOTE` и серверный стрим;
  - серверные фолбэки YouTube и радио, фото и топ артиста с сервера;
  - функции `pc_tracks`/`pc_albums` в `LocalDb`;
  - серверные методы `Api` — остались только общий HTTP-клиент и JSON;
  - флаг `local` у `NavTarget.Album/Artist`;
  - бейдж «телефон/ПК» на обложках.
- Один Soulseek: карточка «Soulseek» в настройках — локальный клиент телефона (бывший «Soulseek на телефоне»).
- Удаление альбома (`data/local/AlbumRemoval`) — только с этого устройства, файлы удаляются насовсем.
- i18n: удалены 67 неиспользуемых ключей, добавлены 4 новых (0 missing, 0 unused).
- Проверено: `:app:compileDebugKotlin`, `:app:assembleDebug`. На устройстве не проверено.
