package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.ServerStatus
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.sync.AlbumDownloads
import ru.ponos.music.data.sync.AutoUpload
import ru.ponos.music.ui.components.ProgressLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf

@Composable
fun SyncScreen() {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    val online by ServerStatus.online
    val progress by AutoUpload.progress
    val uploadMessage by AutoUpload.message
    val pending = AutoUpload.pending.intValue
    val downloads = AlbumDownloads.states

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { AutoUpload.refreshPending() }
    }

    fun fmt(ts: Long): String =
        if (ts <= 0) tr("ещё не было") else SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(Date(ts))

    fun scan() {
        message = tr("Запуск сканирования библиотеки на ПК…")
        scope.launch {
            message = try {
                withContext(Dispatchers.IO) { Api.startScan(full = false) }
                tr("Сканирование запущено на ПК.")
            } catch (e: Exception) {
                trf("Ошибка: {}", e.message)
            }
        }
    }

    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item { ru.ponos.music.ui.library.BackBar() }
        item { PageTitle(tr("Синхронизация"), null) }
        item {
            SettingsCard(tr("Телефон → ПК")) {
                Muted(trf("Сервер: {}", AppSettings.serverUrl))
                Muted(if (online) tr("Сервер доступен") else tr("Сервер недоступен"), if (online) ru.ponos.music.ui.theme.Accent else ru.ponos.music.ui.theme.Danger)
                Muted(
                    when {
                        !AppSettings.autoUpload -> tr("Автоотправка выключена в настройках.")
                        AppSettings.uploadWifiOnly -> tr("Музыка с телефона уходит на ПК сама, когда есть Wi‑Fi и сервер доступен.")
                        else -> tr("Музыка с телефона уходит на ПК сама, когда сервер доступен.")
                    },
                )
                val current = progress
                if (current != null) {
                    ProgressLine(current.fraction())
                    Muted(trf("Отправляю {} из {}: {}", current.current, current.total, current.message), ru.ponos.music.ui.theme.TextPrimary)
                } else {
                    Muted(if (pending > 0) trf("Ждут отправки: {}", pending) else tr("Всё уже на ПК"), ru.ponos.music.ui.theme.TextPrimary)
                }
                uploadMessage?.let { Muted(it) }
                ru.ponos.music.ui.library.PonosButton(tr("Отправить сейчас"), "up", accent = true, enabled = current == null && pending > 0) {
                    AutoUpload.trigger(force = true)
                }
                Muted(trf("Последняя отправка: {}", fmt(AppSettings.lastPush)))
            }
        }
        item {
            SettingsCard(tr("ПК → телефон")) {
                Muted(tr("Откройте альбом с ПК и нажмите «Скачать на телефон» — он будет играть без сети. Там же его можно удалить с телефона."))
                val active = downloads.entries.toList()
                if (active.isEmpty()) {
                    Muted(trf("Последнее скачивание: {}", fmt(AppSettings.lastPull)))
                }
                for ((_, state) in active) {
                    val step = state.progress
                    when {
                        state.error != null -> Muted(state.error, ru.ponos.music.ui.theme.Danger)
                        step == null -> Muted(tr("В очереди…"))
                        else -> {
                            ProgressLine(step.fraction())
                            Muted("${step.current}/${step.total} ${step.message}", ru.ponos.music.ui.theme.TextPrimary)
                        }
                    }
                }
            }
        }
        item {
            SettingsCard(tr("Библиотека ПК")) {
                ru.ponos.music.ui.library.PonosButton(tr("Сканировать библиотеку на ПК"), "sync", enabled = online) { scan() }
                message?.let { Muted(it, ru.ponos.music.ui.theme.TextPrimary) }
            }
        }
    }
}
