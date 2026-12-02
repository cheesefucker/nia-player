package ru.ponos.music.ui.screens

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

@Composable
fun SyncScreen() {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<SyncProgress?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    fun fmt(ts: Long): String =
        if (ts <= 0) "ещё не было" else SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(Date(ts))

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
                message = buildString {
                    append("С ПК получено: ")
                    append(result.tracksDownloaded).append(" новых, ")
                    append(result.tracksUpdated).append(" обновлённых треков, ")
                    append(result.coversDownloaded).append(" обложек.")
                    if (result.errors.isNotEmpty()) {
                        append("\nОшибок: ").append(result.errors.size)
                    }
                }
            } catch (e: Exception) {
                message = "Ошибка: ${e.message}"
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
                message = buildString {
                    append("На ПК отправлено: ").append(result.pushed)
                    if (result.errors.isNotEmpty()) {
                        append("\nОшибок: ").append(result.errors.size)
                    }
                }
            } catch (e: Exception) {
                message = "Ошибка: ${e.message}"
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
        message = "Запуск сканирования библиотеки на ПК…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Api.startScan(full = false) }
                message = "Сканирование запущено на ПК."
            } catch (e: Exception) {
                message = "Ошибка: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = "Синхронизация",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        Text(
            text = "Синхронизация идёт с библиотекой ПК (${AppSettings.serverUrl}).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        Button(onClick = { pull() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Скачать библиотеку ПК на телефон")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { push() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Отправить треки с телефона на ПК")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { scan() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Обновить библиотеку на ПК (сканирование)")
        }

        if (busy) {
            Spacer(Modifier.height(16.dp))
            val p = progress
            if (p != null && p.total > 0) {
                LinearProgressIndicator(
                    progress = { p.fraction().toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${p.current}/${p.total} ${p.message}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(message ?: "Выполняется…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        message?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(Modifier.height(24.dp))
        Text("Последняя загрузка: ${fmt(AppSettings.lastPull)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text("Последняя отправка: ${fmt(AppSettings.lastPush)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
}
