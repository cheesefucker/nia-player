# Автоматическое сканирование музыки на Android при первом запуске

## Цель
После установки и запуска приложения библиотека музыки заполняется автоматически,
без необходимости заходить в настройки и нажимать кнопку сканирования.

## Причина (из разведки)
- `MainActivity.launchLocalScan()` на Android 13+ (targetSdk 35) запрашивает только
  `READ_MEDIA_AUDIO`/`READ_MEDIA_IMAGES`. Эти разрешения НЕ дают прямого доступа к
  списку файлов в `/sdcard/Music` (только MediaStore), поэтому `LocalScanner.walk`
  через `File.listFiles()` находит 0 треков — библиотека пуста.
- В настройках есть «Дать доступ к файлам» (MANAGE_EXTERNAL_STORAGE) и «Пересканировать
  Music», но после возврата из системных настроек скан не запускается сам — пользователь
  жмёт кнопку вручную.
- Доп. баг: при уже выданных разрешениях `doLocalScan()` вызывается дважды;
  `localScanDone` — статик, блокирующий повторный скан после возврата из настроек.

## Файлы для изменения
- `android/app/src/main/java/cheese/nia/player/MainActivity.kt` —
  1. Новый launcher `ManageAllFilesLauncher` (StartActivityForResult): при resultCode == RESULT_OK
     и `isExternalStorageManager()` → `doLocalScan()`; при RESULT_CANCELED — ничего.
  2. Переписать `launchLocalScan()`:
     - API ≥ 30 и `isExternalStorageManager()` → `doLocalScan()`;
     - API < 30 → запросить `READ_EXTERNAL_STORAGE` (рабочее разрешение для raw-доступа),
       по результату → `doLocalScan()`;
     - API ≥ 33 и разрешения не выданы → показать диалог «Для чтения папки Music нужен
       доступ ко всем файлам» с кнопками «Открыть настройки» / «Отмена»;
     - API ≥ 33 и разрешения выданы, но не все-файлы → сразу открыть экран
       `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` через launcher.
  3. Убрать двойной вызов `doLocalScan()` в callbacks разрешений.
- `android/app/src/main/java/cheese/nia/player/ui/screens/SettingsScreen.kt` —
  кнопка «Дать доступ к файлам» остаётся как fallback (если пользователь отказал);
  текст «Новые файлы добавляются при запуске приложения» уже верный.

## Как проверю
- `cd android && ./gradlew :app:compileDebugKotlin` (компиляция Kotlin).
- На устройстве: чистая установка → при первом запуске откроется экран «Доступ ко всем
  файлам» → после выдачи доступа библиотека заполняется без ручного рескана.
- Полноценный прогон на устройстве недоступен (нет Android SDK/adb на машине) — будет
  отмечено в итоге.

## Решения (ответы на вопросы шага 2)
- Путь доступа: авто-запрос MANAGE_EXTERNAL_STORAGE при первом запуске на Android 13+.
- Кнопка «Пересканировать Music»: оставить.

## Прогресс
- [x] Переписать `launchLocalScan` + добавить launcher в MainActivity.kt
  (ветка R+manager → doLocalScan; TIRAMISU без все-файлов → диалог «нужен доступ ко
  всем файлам» с кнопками «Открыть настройки»/«Отмена» либо сразу экран управления,
  если READ_MEDIA_AUDIO уже выдан; API < 30 → READ_EXTERNAL_STORAGE; новый
  `manageAllFilesLauncher` (StartActivityForResult): RESULT_OK + isExternalStorageManager
  → doLocalScan). Диалог показывается из RootContent через `manageAllFilesPrompt`.
- [x] Убрать двойной вызов doLocalScan в callback разрешений
  (callback теперь зовёт doLocalScan один раз и только по факту выдачи; хак с
  rebuildLibrary в callback удалён; launchLocalScan больше не вызывает doLocalScan
  параллельно с запуском лаунчера)
- [x] Компиляция `./gradlew :app:compileDebugKotlin` — BUILD SUCCESSFUL
  (JAVA_HOME=~/tools/jdk-17.0.21.1+2, ANDROID_HOME=~/.local/share/android-sdk;
  два warning'а — существующий код, не связанные с правкой: MainActivity.kt:743
  «Condition is always true», SettingsScreen.kt:211 «always false»)
- [x] Доп. находка при проверке на устройстве (Xiaomi, HyperOS): экран
  `AppManageExternalStorageActivity` возвращает RESULT_CANCELED даже при выдаче
  доступа (проверено: appops MANAGE_EXTERNAL_STORAGE=allow, но скан не запускался —
  callback требовал RESULT_OK). Исправлено: callback `manageAllFilesLauncher`
  проверяет только `isExternalStorageManager()`; добавлен safety-net в `onResume`
  (тоже покрывает путь кнопки «Дать доступ к файлам» из настроек и перезапуск
  процесса после убийства MIUI).
- [x] Окно прогресса сканирования: `ScanProgressDialog` в MainActivity.kt (стиль
  NiaDialog) показывается из RootContent, пока `App.scanState != null`: заголовок
  «Сканирование музыки», прогресс-бар + счётчик «done / total», имя текущей папки.
  Проверено на устройстве (touch всех треков → полный скан 694 треков): диалог
  появился («Сканирование музыки», «7 / 57»), исчез после завершения, библиотека
  автоматически обновилась (Albums 65). Строку «Найдено альбомов» убран — LibraryScan
  не передаёт artist/album в ScanProgress, счётчик всегда был бы 0.
- [x] Диалог не поверх сплэш-скрина: Compose Dialog — отдельное окно поверх окна
  activity, поэтому сплэш (контент activity) его не перекрывал. Исправлено: состояние
  видимости сплэша вынесено в `App.splashVisible` (Splash.kt больше не хранит его
  локально), `ScanProgressDialog` и `AllFilesAccessDialog` показываются только при
  `!App.splashVisible`. Проверено на устройстве по таймстемпам logcat + опрос
  dumpsys window: процесс 00:27:00.072 → первый кадр 00:27:01.363 (сплэш) →
  01.703/02.068 диалога нет → 02.430 диалог появился (сплэш ушёл) → скан завершён
  00:27:27 → диалог исчез, Albums 65.

## Итог
- Причина: на Android 13+ (targetSdk 35) `READ_MEDIA_AUDIO`/`READ_MEDIA_IMAGES` не
  дают raw-доступ к `/sdcard/Music`, `LocalScanner.walk` через `File.listFiles()`
  находил 0 треков; плюс двойной вызов `doLocalScan()` и ручной скан после настроек.
- Изменено: `android/app/src/main/java/cheese/nia/player/MainActivity.kt` —
  новый `manageAllFilesLauncher` (RESULT_OK + isExternalStorageManager → doLocalScan),
  переписанный `launchLocalScan` (R+manager → скан; TIRAMISU → диалог
  «нужен доступ ко всем файлам» / сразу экран управления при выданном
  READ_MEDIA_AUDIO; API < 30 → READ_EXTERNAL_STORAGE), упрощённый callback
  разрешений (один вызов doLocalScan), диалог `AllFilesAccessDialog` из RootContent.
  SettingsScreen не менялся (кнопка «Дать доступ к файлам» — fallback, как в плане).
- Проверено: компиляция Kotlin — BUILD SUCCESSFUL; `assembleDebug` — BUILD SUCCESSFUL;
  установка на устройство (Xiaomi 2311DRK48G, Android 16) через adb — Success.
- Проверка на устройстве (Xiaomi 2311DRK48G, Android 16/HyperOS) — ВЫПОЛНЕНА:
  - запуск с невыданным READ_MEDIA_AUDIO → диалог «Для чтения папки Music нужен
    доступ ко всем файлам» («Открыть настройки»/«Отмена») — подтверждено
    uiautomator-дамп;
  - после выдачи все-файлового доступа и перезапуска: скан запустился автоматически
    (LocalScan: 57 папок, 694 треков), библиотека заполнена (Albums 65) без ручного
    рескана;
  - ретест после «стереть данные» (00:06): appop MANAGE_EXTERNAL_STORAGE на HyperOS
    не сбрасывается стиранием → при запуске доступ уже выдан, скан стартовал сразу
    из onCreate и завершил полную пересборку (57 папок / 694 треков, Albums 65);
    во время скана счётчик альбомов был 0 — теперь это видно через окно прогресса
    `ScanProgressDialog` (добавлено позже), UI обновляется после rebuildLibrary.
  - баг HyperOS (RESULT_CANCELED при выдаче доступа) исправлен проверкой
    `isExternalStorageManager()` в callback + safety-net в onResume.