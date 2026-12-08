# Задача: горизонтальный скролл альбомов в поиске YouTube (мобильное приложение)

## Цель
В Android-приложении в поиске по YouTube Music список найденных альбомов отображать горизонтальным скроллом (LazyRow), как сейчас сделана секция артистов; остальная верстка поиска не меняется.

## Контекст (разведка)
- Мобильное приложение — `android/` (Kotlin, Jetpack Compose). Web-фронтенд не трогаем (решение пользователя).
- Поиск YouTube: `YtmSearch(query)` в `android/app/src/main/java/ru/ponos/music/ui/screens/HomeScreen.kt` (стр. ~605).
- Артисты уже горизонтальный скролл: `YtmArtistRow` → `LazyRow`, карточки 120dp, отступы 16dp, spacedBy(16.dp).
- Альбомы сейчас — сетка по 2 в ряд: `ytmAlbumRows` (chunked(2)) → используется **только** в `YtmSearch`. На экране Ytm-артиста своя реализация (`ytmDiscography` в `YtmScreens.kt`) — не трогаем.
- Карточка альбома `YtmAlbumCardView` (cover + title + sub «артист · тип · год», long-click меню) переиспользуется как есть.

## Что меняю
- `android/app/src/main/java/ru/ponos/music/ui/screens/HomeScreen.kt`:
  - В `YtmSearch`: секцию «Альбомы и синглы» (`ytmAlbumRows(data.albums, "yt-albums")`) заменяю на `LazyRow` по образцу `YtmArtistRow` — новый composable `YtmAlbumRow(albums)`: contentPadding horizontal 16dp, spacedBy(16.dp), карточки `YtmAlbumCardView` шириной **150dp** (решение пользователя: чуть шире артистов, диапазон 140–160dp), keys по `browse_id`.
  - Удаляю ставшую неиспользуемой функцию `ytmAlbumRows` (единственный вызов — в `YtmSearch`).
  - `YtmAlbumCardView` и остальной поиск (артисты, треки, заголовки секций) не меняются.

## Как проверю
- Компиляция: `./gradlew :app:compileDebugKotlin` из каталога `android` (SDK: `~/Android/Sdk`, при необходимости через `ANDROID_HOME`). Ошибок компиляции нет — значит правка валидна.
- Визуально на устройстве/эмуляторе не проверяю (скажу об этом в итоге).

## Решения (шаг 2)
- Где менять: только Android-приложение, web-фронтенд не трогаем.
- Ширина карточки альбома: 150dp (чуть шире артистовских 120dp, внутри выбранного диапазона 140–160dp).

## Прогресс
- [x] Разведка кода
- [x] Уточнение (вопросы заданы, ответы получены)
- [x] План записан
- [x] Правка HomeScreen.kt (YtmAlbumRow + замена вызова + удаление ytmAlbumRows)
- [x] Проверка компиляции gradle (`./gradlew :app:compileDebugKotlin`, ANDROID_HOME=~/Android/Sdk — BUILD SUCCESSFUL)