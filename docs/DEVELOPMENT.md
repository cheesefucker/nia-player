# ponos-music — для разработчиков

Личная музыкальная библиотека: API-сервер стриминга на Rust, нативное десктоп-приложение (Linux, Windows), веб-интерфейс (PWA) и нативное Android-приложение.

## Архитектура

- **Сервер** (`crates/ponos-server`, Rust + axum) — API-сервер: стриминг с Range, нарезка CUE, перекодирование в Opus, загрузки (встроенный BitTorrent-движок librqbit / Soulseek через slskd / YouTube), каталог YouTube Music, поиск, синхронизация с Android, раздача веб-интерфейса.
- **Ядро** (`crates/ponos-core`) — сканер и сборка библиотеки, теги (lofty), обложки, MusicBrainz, фото артистов (Deezer), клиент YouTube Music (InnerTube), источники загрузок. Используется и сервером, и десктопом.
- **Десктоп** (`crates/ponos-desktop`, Rust + egui) — нативное приложение для Linux и Windows: встроенный сервер (или подключение к удалённому), плеер ffmpeg → cpal с очередью и спектром, цвета по обложке, трей, MPRIS, автозапуск.
- **Веб ПК** (`frontend/`) — React 19 + Vite: поиск, альбомы, артисты, плеер с очередью, загрузки, каталог YouTube Music, Soulseek, PWA.
- **Android** (`android/`) — нативное приложение (Kotlin + Jetpack Compose, без WebView) как визуальная копия веб-интерфейса: локальная библиотека на телефоне, опциональное соединение с сервером для стриминга и синхронизации с архивом ПК.

API и схема `ponos.db` совпадают с прежним Python-бэкендом, поэтому Android и веб работают без изменений.

## Запуск на ПК

Всё работает одной программой `ponos` без Docker: окно плеера, трей, API-сервер на порту 8765 (для Android и веб-интерфейса), встроенный торрент-движок и Soulseek-клиент slskd, который ponos запускает и настраивает сам.

```bash
packaging/linux/install.sh --autostart   # сборка и установка в ~/.local, автозапуск в трей при входе
ponos --autostart on|off                  # то же, что галочка «Запускать вместе с системой»
```

Открыть веб-интерфейс: http://localhost:8765 (с телефона — через IP компа в Tailscale, порт 8765).
Снаружи по HTTPS (только внутри Tailscale): `tailscale serve --bg --https=8444 http://127.0.0.1:8765`.

Папки задаются в настройках приложения (по умолчанию «Музыка» и «Загрузки» пользователя). База, кэш, обложки, состояние торрентов (`torrents/`) и конфиг slskd (`slskd/slskd.yml` — ключ API сгенерирован, аккаунт Soulseek подключается в интерфейсе: Настройки → Soulseek) лежат в `~/.local/share/ponos` (Windows: `%APPDATA%\ponos`). Чтобы продолжить раздачу старого торрента, положи его `.torrent` в `~/.local/share/ponos/torrents/import/` — при запуске ponos проверит файлы и начнёт раздавать.

Сервер без окна (например, на машине без входа в систему): `systemctl --user enable --now ponos-server` — юнит `packaging/linux/ponos-server.service`, переменные в `~/.config/ponos/server.env` (`PONOS_MUSIC_DIR`, `PONOS_DOWNLOADS_DIR`, `PONOS_PORT`, `PONOS_SLSKD_BIN`, `PONOS_SERVE_FRONTEND=0` — только `/api/*`).

## Десктоп-приложение

Одно приложение `ponos`: окно плеера + встроенный сервер (порт 8765, при желании доступен телефону в локальной сети). Закрытие окна сворачивает в трей — музыка играет дальше, сервер работает. Если порт уже занят другим сервером ponos, приложение подключается к нему. В настройках можно указать удалённый сервер.

- Экраны: главная с поиском (библиотека / YouTube / Soulseek), альбомы, артисты, страницы альбома и артиста (популярное, MusicBrainz, «нет в библиотеке»), каталог YouTube Music, загрузки (magnet и .torrent), настройки, «сейчас играет» со спектром.
- Плеер: очередь (сохраняется между запусками), перемешивание, повтор, качество (оригинал / Opus), радио по треку, скачивание YouTube-треков.
- Горячие клавиши: пробел — пауза, Ctrl+F или `/` — поиск, Alt+← / Alt+→ или боковые кнопки мыши — назад / вперёд, Ctrl+← / Ctrl+→ — трек назад / вперёд.
- Управление из командной строки (для хоткеев оконного менеджера): `ponos --toggle`, `--next`, `--previous`, `--show`, `--quit`, `--open albums|artists|downloads|settings|now|album:ID|artist:ID|search:текст|youtube:текст`, `--play album:ID|artist:ID`.
- Linux: MPRIS (`playerctl`, медиаклавиши, виджеты панели), трей через StatusNotifierItem. Автозапуск — пользовательский systemd-юнит `ponos.service`, привязанный к `graphical-session.target` (работает и в Hyprland, который не читает `~/.config/autostart`); без systemd — обычный XDG-автозапуск.
- Настройки и база: Linux — `~/.config/ponos/desktop.json`, `~/.local/share/ponos/`; Windows — `%APPDATA%\ponos\`.

### Установка

Linux (нужны `ffmpeg`, `yt-dlp` и JS-движок для YouTube — `deno`, `node` или `bun`):

```bash
packaging/linux/install.sh              # сборка из исходников в ~/.local
packaging/linux/install.sh --autostart  # плюс автозапуск в трей
packaging/linux/build.sh                # архив dist/ponos-<версия>-linux-x86_64.tar.gz
packaging/linux/package-arch.sh         # pacman-пакет dist/ponos-<версия>-1-x86_64.pkg.tar.zst (нужен Arch с makepkg)
```

Arch Linux: AUR-вариант — `packaging/linux/PKGBUILD` (pkgver из git; рядом с PKGBUILD должен лежать `ponos-server.install` — makepkg требует файл `install=` в каталоге пакета), релизный — `packaging/linux/PKGBUILD.release` через `package-arch.sh` (pkgver из Cargo.toml, пакует готовые бинарники из stage). Debian/Ubuntu: `cargo deb -p ponos-desktop` (метаданные в `crates/ponos-desktop/Cargo.toml`, postinst/postrm в `packaging/linux/deb`). Только сервер без окна: `systemctl --user enable --now ponos-server` (юнит `packaging/linux/ponos-server.service`). При установке deb/pacman сервер включается автоматически (юнит + linger, см. `packaging/linux/ponos-server-enable.sh`); каталоги определяются сами (`~/Music`, `~/Downloads`, `~/.local/share/ponos`), переопределить можно через `~/.config/ponos/server.env` или `PONOS_*`-переменные.

Windows: `packaging/windows/build.sh` кросс-компилирует (mingw в контейнере сборки — Docker нужен только для сборки, не для работы) и собирает установщик NSIS `dist/ponos-setup-<версия>.exe` с ffmpeg, yt-dlp, deno, slskd и веб-интерфейсом внутри. Установщик ставит в профиль пользователя без прав администратора, создаёт ярлыки и по желанию автозапуск в трей.

## Источники

- **RuTracker** — полуавтомат: magnet / .torrent через страницу «Загрузки» или «Поделиться» на Android → встроенный торрент-движок (librqbit, порт 6881) → копия в библиотеку, раздача продолжается.
- **YouTube Music** — радио по треку (собственный клиент InnerTube): похожие треки, которые уже есть в библиотеке, играют локально, остальные стримятся с YouTube через yt-dlp (прокси через сервер, клиент `visionos`). Кнопка «скачать» сохраняет трек в `music/YouTube/<артист>/` в Opus с тегами и обложкой.
- **Каталог YouTube Music** — поиск артистов и альбомов, страница артиста (популярное, альбомы, синглы, похожие), страница альбома с отметкой «уже в библиотеке», скачивание альбома целиком в `music/YouTube/<артист>/<год - альбом>/NN - трек.opus`. Картинки проксируются и кэшируются в `data/cache/images`.
- **Soulseek** — slskd (запускается самим ponos, API на 127.0.0.1:5030, порт Soulseek 50300): поиск и загрузка прямо из поиска ponos, скачанное переносится в библиотеку.

## Android-приложение

- Стек: Kotlin, Jetpack Compose, Media3 ExoPlayer, OkHttp + kotlinx-serialization (без Retrofit), Coil, собственный SQLiteOpenHelper (без Room).
- Сборка: `cd android && ./gradlew assembleDebug` (JDK 17, `sdk.dir` в `local.properties`).
- Локальная библиотека: файлы и обложки в `files/library/<исполнитель>/<альбом>/`, локальная БД `ponos_local.db`. Треки добавляются вручную (Настройки → «Добавить трек») с выбором обложки.
- Синхронизация с ПК (`data/sync/`):
  - телефон → ПК — автоматически: после каждой удачной проверки сервера (`ServerStatus`, раз в 30 с), после скана папки Music и после загрузок на телефоне `AutoUpload` отправляет неотправленные треки (`is_local = 1 AND pushed = 0`) через `/api/sync/upload/track`. Перед отправкой берётся манифест ПК: трек с тем же альбомом, названием и длительностью (±3 с) только помечается отправленным. Ошибочные треки повторяются через 30 минут. Настройки: «Отправлять музыку с телефона на ПК» и «Только по Wi‑Fi» (по умолчанию включены, лимитная сеть пропускается);
  - ПК → телефон — вручную, по альбому: кнопка «Скачать на телефон» на странице альбома ПК (`AlbumDownloads`, очередь по одному альбому). Файлы ложатся в `files/library/pc/<артист>/<альбом> [id]/`, записи — в `tracks` (`is_local = 0`, `remote_id`) и `pc_tracks`/`pc_albums`. «Удалить с телефона» удаляет только скачанные с ПК треки, записанное на телефоне остаётся.
  - Экран «Синхронизация» показывает очередь отправки, прогресс скачивания альбомов и запускает скан библиотеки на ПК.
- Качество стриминга: «Оригинал» (файл, 206 Range), «Высокое» (Opus 160 кбит/с), «Экономия» (Opus 64 кбит/с).
- Плеер: очередь, перемотка, повтор (все / один / выкл), перемешивание, mini-player поверх нижней навигации.

## Релизы

Готовые сборки — на странице [Releases](https://github.com/cheesefucker/ponos-music/releases):

| Файл | Платформа |
| --- | --- |
| `ponos-<версия>-linux-x86_64.tar.gz` | Linux, архив с `install.sh` |
| `ponos_<версия>-1_amd64.deb` | Debian / Ubuntu |
| `ponos-<версия>-1-x86_64.pkg.tar.zst` | Arch Linux, pacman-пакет |
| `ponos-setup-<версия>.exe` | Windows, установщик |
| `ponos-<версия>-android.apk` | Android 8+ |

Выпуск новой версии:

1. Поднять `version` во всех трёх крейтах — `crates/ponos-core`, `crates/ponos-server`, `crates/ponos-desktop` (из последнего берётся имя архивов), — собрать (`cargo build -p ponos-desktop`), чтобы обновился `Cargo.lock`, и закоммитить эти четыре файла: `release <версия>`.
2. `git tag -a v<версия> -m v<версия> && git push origin main && git push origin v<версия>`.
3. Workflow `.github/workflows/release.yml` соберёт Windows, Linux и Android (APK получает версию из тега) и создаст релиз. Linux-задача сначала сверяет тег с версией в `crates/ponos-desktop/Cargo.toml` и падает, если они не совпадают. Заметки к релизу — блок «Download» со ссылками, разбитыми по платформам (Windows / Linux / Android), плюс автоматический список изменений GitHub. Теги с дефисом (`v0.2.0-beta.1`) публикуются как pre-release. Ручной запуск (Actions → release → Run workflow) собирает артефакты без релиза.
4. Ход сборки: вкладка Actions или публичный API без авторизации — `curl -s https://api.github.com/repos/cheesefucker/ponos-music/actions/runs?per_page=3`; готовый релиз — `…/releases/tags/v<версия>`. Сборка занимает около 8 минут.

Только Android: `git tag android-v<версия> && git push origin android-v<версия>` — собирается один APK (версия приложения берётся из тега), релиз «ponos Android <версия>» публикуется без пометки Latest, так что основным остаётся последний полный релиз.

Подпись APK: если в секретах репозитория заданы `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, релизный APK подписывается этим ключом, иначе — отладочным ключом сборщика, который в CI каждый раз новый: такие APK нельзя поставить поверх друг друга, и обновление из приложения откажет. Ключ должен быть постоянным — тем же, что у локальных сборок (`~/.android/debug.keystore`, пароль `android`, алиас `androiddebugkey`), тогда и локальная сборка, и релиз обновляют друг друга.

Версия Android-приложения: `versionName` берётся из `-PponosVersion` (CI — из тега), иначе из `crates/ponos-desktop/Cargo.toml`; `versionCode` = `major·1000000 + minor·10000 + patch·100`.

### Обновления из приложения

- Десктоп (`crates/ponos-desktop/src/update.rs`): через 8 с после запуска и затем раз в 6 часов (Настройки → «Обновления») читает `api.github.com/repos/cheesefucker/ponos-music/releases`, берёт самый новый не-pre-release `v*` с файлом для своей платформы и сравнивает с версией крейта. Баннер «Доступна новая версия» над страницей; «Позже» прячет его до следующей версии (`skipped_update` в `desktop.json`).
  - Windows: скачивает `ponos-setup-*.exe` во временную папку, запускает с `/S` и закрывается. В тихом режиме установщик сохраняет прежний выбор автозапуска и ярлыка и после установки запускает ponos.
  - Linux, установка через `install.sh` в домашнюю папку (`~/.local/bin/ponos`): скачивает архив, распаковывает и запускает его `install.sh --prefix=…` отдельным процессом (из-под `ponos.service` — через `systemd-run --user`, чтобы systemd не убил его вместе с ponos), затем перезапускает ponos (`systemctl --user restart ponos.service` или напрямую). Лог — `/tmp/ponos-update-<версия>/install.log`.
  - Пакет (`/usr/bin`, deb, PKGBUILD) и запуск из `target/` — только уведомление и ссылка на релиз.
- Android (`data/Updates.kt`): то же по `*-android.apk` (включая релизы `android-v*`), сравнение с `versionName`. Кнопка скачивает APK в кэш, проверяет, что подпись совпадает с установленной, просит разрешение «Установка неизвестных приложений» (после возврата установка продолжается) и открывает системный установщик через `FileProvider`.

## Разработка

```bash
PONOS_DATA_DIR=data cargo run -p ponos-server   # API на :8765
cargo run -p ponos-desktop                      # десктоп
cd frontend && npm run dev                      # веб, Vite проксирует /api на :8765
cargo test --workspace
```

## Переводы

Интерфейс переведён на русский, английский, испанский и кыргызский. Все переводы лежат в одном файле `i18n/strings.tsv`, его читают все три клиента: ПК (`crates/ponos-desktop/src/i18n.rs`, `include_str!`), веб (`frontend/src/i18n.ts`, импорт `?raw`) и Android (`android/app/src/main/java/ru/ponos/music/i18n/I18n.kt`, файл попадает в APK как Java-ресурс).

- Колонки: `key`, `ru`, `en`, `es`, `ky`, через табуляцию. Ключ — русская строка из кода. Колонка `ru` заполняется только для слов с числом: формы через `|` (`трек|трека|треков`).
- В коде: `t("…")`, `tf("… {} …", значения)` и `tn("{} треков", n)` на ПК и в вебе; `tr`, `trf`, `trn` в Kotlin.
- Сообщения сервера (ошибки загрузок, Soulseek, торрентов) переводятся на клиенте через `tm`/`trm`: точное совпадение или шаблон с `{}`. Поэтому сервер продолжает отвечать по-русски.
- Язык выбирается в настройках, по умолчанию — язык системы (если он не из четырёх — английский).

Новая строка: оберни её в `t`/`tr`, запусти `scripts/i18n.py check` и добавь недостающие ключи в `strings.tsv`. Скрипт падает, если ключа или перевода нет.

## Библиотека

Сканер (`scanner.rs`) хранит «сырые» теги треков, а `library_build.rs` пересобирает из них артистов, альбомы, издания и дубли:
- совместные релизы («JEEMBO, BATO», «A & B», «feat.») разбиваются на отдельных артистов, фиты из названий треков попадают в «Участвует в»;
- издания одного альбома (ремастеры, deluxe, разные источники) группируются в одну карточку с переключателем;
- одинаковые треки разных изданий склеиваются, в списках остаётся лучшая версия (lossless > lossy);
- `musicbrainz.rs` в фоне сверяет альбомы с MusicBrainz (1 запрос/1.6 с), результаты в таблице `mb_cache`.

## Устройство

- `crates/ponos-core/src/scanner.rs` — сканирование папки: теги (lofty + запасной разбор битых ID3), CUE-образы, исправление cp1251-кракозябр
- `crates/ponos-core/src/library_build.rs` — артисты, альбомы, издания, дубли
- `crates/ponos-core/src/ytmusic.rs` — клиент YouTube Music (InnerTube): поиск, артист, альбом, плейлисты, радио
- `crates/ponos-core/src/downloads.rs` + `crates/ponos-core/src/sources/` — очередь загрузок, торрент-движок (`engine.rs`), запуск slskd (`slskd.rs`), Soulseek, yt-dlp, импорт
- `crates/ponos-server/src/stream.rs` — стриминг с Range, нарезка CUE-треков в кэш, перекодирование в Opus
- `crates/ponos-server/src/sync.rs` — API синхронизации с Android: манифест библиотеки, файлы и обложки, загрузка/удаление треков, скан
- `crates/ponos-desktop/src/player.rs` — плеер десктопа: ffmpeg → PCM → cpal, очередь, перемотка, сохранение состояния
- `crates/ponos-desktop/src/ui/` — интерфейс egui, `shell.rs` — встроенный сервер, единственный экземпляр, автозапуск, `tray.rs`, `mpris.rs`
- `frontend/src/player/PlayerContext.tsx` — веб-плеер, очередь, Media Session (управление с экрана блокировки)
- `android/app/src/main/java/ru/ponos/music/` — Android-приложение: `App.kt` (навигация, плеер-коннектор), `data/` (API-клиент, локальная БД, настройки, синхронизация), `player/` (ExoPlayer), `ui/` (экраны)
