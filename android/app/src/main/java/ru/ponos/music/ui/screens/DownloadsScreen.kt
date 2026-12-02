package ru.ponos.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.DownloadItem
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView

@Composable
fun DownloadsScreen() {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<DownloadItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var statuses by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var generation by remember { mutableStateOf(0) }

    fun refresh() {
        scope.launch {
            try {
                statuses = withContext(Dispatchers.IO) { Api.sourcesStatus() }
                items = withContext(Dispatchers.IO) { Api.downloads() }
            } catch (e: Exception) {
                error = e.message ?: "ошибка"
            }
        }
    }

    LaunchedEffect(generation) {
        items = null
        error = null
        refresh()
    }

    LaunchedEffect(items) {
        while (items != null && items.orEmpty().any { it.status == "downloading" || it.status == "queued" }) {
            delay(3000)
            try {
                items = withContext(Dispatchers.IO) { Api.downloads() }
            } catch (e: Exception) {
                error = e.message ?: "ошибка"
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                text = "Загрузки",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        item {
            SourceStatusRow(statuses)
            Spacer(Modifier.height(8.dp))
        }
        when (val list = items) {
            null -> {
                if (error == null) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                } else {
                    item { ErrorView(error ?: "ошибка") { generation++ } }
                }
            }
            else -> {
                if (list.isEmpty()) {
                    item { EmptyView("Активных загрузок нет") }
                } else {
                    items(list) { item ->
                        DownloadRow(
                            item = item,
                            onDelete = {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { Api.deleteDownload(item.id) }
                                        refresh()
                                    } catch (e: Exception) {
                                        error = e.message ?: "ошибка"
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SourceStatusRow(statuses: Map<String, Any?>?) {
    val map = statuses ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusBadge("qBittorrent", map["qbittorrent"])
        StatusBadge("SoulSeek", map["soulseek"])
    }
}

@Composable
private fun StatusBadge(name: String, value: Any?) {
    val ok = when (value) {
        is Map<*, *> -> value["ok"] == true
        else -> false
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error),
        )
        Spacer(Modifier.width(6.dp))
        Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DownloadRow(item: DownloadItem, onDelete: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = item.title.ifBlank { item.ref },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDelete) { Text("Удалить") }
        }
        Text(
            text = listOfNotNull(
                item.source.uppercase(),
                statusLabel(item.status),
                if (item.progress > 0 && item.status == "downloading") "${(item.progress * 100).toInt()}%" else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (item.error != null) {
            Text(item.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

private fun statusLabel(status: String): String = when (status) {
    "queued" -> "в очереди"
    "downloading" -> "загрузка"
    "done", "finished" -> "готово"
    "error" -> "ошибка"
    else -> status
}
