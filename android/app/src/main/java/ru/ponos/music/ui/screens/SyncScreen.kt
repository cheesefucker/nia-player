package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.sync.SyncManager
import ru.ponos.music.data.sync.SyncProgress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf

@Composable
fun SyncScreen() {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<SyncProgress?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    fun fmt(ts: Long): String =
        if (ts <= 0) tr("ещё не было") else SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(Date(ts))

    fun onProgress(p: SyncProgress) {
        progress = p
    }

    fun pull() {
        if (busy) return
        busy = true
        message = null
        progress = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SyncManager.pull(App.context, App.db, ::onProgress)
                }
                AppSettings.lastPull = System.currentTimeMillis()
                App.libraryTick.value++
                message = buildString {
                    append(trf(tr("С ПК получено: {} новых, {} обновлённых треков, {} обложек."), result.tracksDownloaded, result.tracksUpdated, result.coversDownloaded))
                    if (result.errors.isNotEmpty()) {
                        append("\n").append(trf(tr("Ошибок: {}"), result.errors.size))
                    }
                }
            } catch (e: Exception) {
                message = trf("Ошибка: {}", e.message)
            } finally {
                busy = false
                progress = null
                refreshTick++
            }
        }
    }

    fun push() {
        if (busy) return
        busy = true
        message = null
        progress = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SyncManager.push(App.context, App.db, ::onProgress)
                }
                AppSettings.lastPush = System.currentTimeMillis()
                message = buildString {
                    append(trf(tr("На ПК отправлено: {}"), result.pushed))
                    if (result.errors.isNotEmpty()) {
                        append("\n").append(trf(tr("Ошибок: {}"), result.errors.size))
                    }
                }
            } catch (e: Exception) {
                message = trf("Ошибка: {}", e.message)
            } finally {
                busy = false
                progress = null
                refreshTick++
            }
        }
    }

    fun scan() {
        if (busy) return
        busy = true
        message = tr("Запуск сканирования библиотеки на ПК…")
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Api.startScan(full = false) }
                message = tr("Сканирование запущено на ПК.")
            } catch (e: Exception) {
                message = trf("Ошибка: {}", e.message)
            } finally {
                busy = false
            }
        }
    }

    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item { ru.ponos.music.ui.library.BackBar() }
        item { PageTitle(tr("Синхронизация"), null) }
        item {
            SettingsCard(tr("Библиотека ПК")) {
                Muted(trf("Сервер: {}", AppSettings.serverUrl))
                ru.ponos.music.ui.library.PonosButton(tr("Скачать библиотеку ПК на телефон"), "download", accent = true, enabled = !busy) { pull() }
                ru.ponos.music.ui.library.PonosButton(tr("Отправить треки с телефона на ПК"), "up", enabled = !busy) { push() }
                ru.ponos.music.ui.library.PonosButton(tr("Сканировать библиотеку на ПК"), "sync", enabled = !busy) { scan() }
                if (busy) {
                    val p = progress
                    if (p != null && p.total > 0) {
                        androidx.compose.foundation.layout.Box(
                            Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                                .background(ru.ponos.music.ui.theme.Surface1),
                        ) {
                            androidx.compose.foundation.layout.Box(
                                Modifier
                                    .fillMaxWidth(p.fraction().toFloat().coerceIn(0f, 1f))
                                    .height(4.dp)
                                    .background(ru.ponos.music.ui.theme.Accent),
                            )
                        }
                        Muted("${p.current}/${p.total} ${p.message}")
                    } else {
                        Muted(message ?: tr("Выполняется…"))
                    }
                }
                val note = message
                if (note != null && !busy) {
                    Muted(note, ru.ponos.music.ui.theme.TextPrimary)
                }
                Muted(trf("Последняя загрузка: {}\nПоследняя отправка: {}", fmt(AppSettings.lastPull), fmt(AppSettings.lastPush)))
            }
        }
    }
}
