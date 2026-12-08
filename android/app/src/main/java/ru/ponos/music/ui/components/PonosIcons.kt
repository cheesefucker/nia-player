package ru.ponos.music.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object PonosIcons {
    private val paths = mapOf(
        "play" to "M8 5.5v13a1 1 0 0 0 1.5.86l10.5-6.5a1 1 0 0 0 0-1.72L9.5 4.64A1 1 0 0 0 8 5.5z",
        "pause" to "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z",
        "next" to "M6 5.5v13l9-6.5zM16 5h2.5v14H16z",
        "prev" to "M18 5.5v13l-9-6.5zM5.5 5H8v14H5.5z",
        "shuffle" to "M16 4h4v4M4 20 20 4M20 16v4h-4M15 15l5 5M4 4l5 5",
        "repeat" to "M17 2l3 3-3 3M4 11V9a4 4 0 0 1 4-4h12M7 22l-3-3 3-3M20 13v2a4 4 0 0 1-4 4H4",
        "queue" to "M4 6h12M4 12h12M4 18h8M18 14v6l4-3z",
        "volume" to "M4 9v6h4l5 4V5L8 9zM16 8.5a5 5 0 0 1 0 7M18.5 6a8.5 8.5 0 0 1 0 12",
        "home" to "M3 11 12 3l9 8M5 9.5V21h5v-6h4v6h5V9.5",
        "albums" to "M4 4h16v16H4zM12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z",
        "artists" to "M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21a8 8 0 0 1 16 0",
        "search" to "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4",
        "settings" to "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM4 12h2M18 12h2M12 4v2M12 18v2M6.3 6.3l1.4 1.4M16.3 16.3l1.4 1.4M6.3 17.7l1.4-1.4M16.3 7.7l1.4-1.4",
        "close" to "M6 6l12 12M18 6 6 18",
        "plus" to "M12 5v14M5 12h14",
        "down" to "M6 9l6 6 6-6",
        "up" to "M6 15l6-6 6 6",
        "back" to "M15 6l-6 6 6 6",
        "forward" to "M9 6l6 6-6 6",
        "expand" to "M15 4h5v5M9 20H4v-5M20 4l-6 6M4 20l6-6",
        "mute" to "M4 9v6h4l5 4V5L8 9zM17 9l5 6M22 9l-5 6",
        "clock" to "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 7v5l3 2",
        "download" to "M12 4v11M7 10l5 5 5-5M5 20h14",
        "check" to "M5 12l5 5 9-10",
        "trash" to "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13",
        "radio" to "M4.9 19.1a10 10 0 0 1 0-14.2M19.1 4.9a10 10 0 0 1 0 14.2M7.8 16.2a6 6 0 0 1 0-8.4M16.2 7.8a6 6 0 0 1 0 8.4M12 11a1 1 0 1 0 0 2 1 1 0 0 0 0-2z",
        "dice" to "M5 4h14a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM8.5 8.5h.01M15.5 15.5h.01M12 12h.01",
        "more" to "M5 12h.01M12 12h.01M19 12h.01",
        "sync" to "M20 11a8 8 0 0 0-14.5-4.5L4 8M4 4v4h4M4 13a8 8 0 0 0 14.5 4.5L20 16M20 20v-4h-4",
        "playnext" to "M4 6h10M4 12h10M4 18h6M15 15l3 3 3-3M18 9v9",
        "phone" to "M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM11 18h2",
        "peer" to "M3 5h12v8H3zM7 17h4M9 13v4M16 8h5v12h-5M18.5 17h.01",
        "pc" to "M3 4h18v12H3zM8 20h8M12 16v4",
        "server" to "M4 5h16v6H4zM4 13h16v6H4zM8 8h.01M8 16h.01",
        "grip" to "M9 5h.01M15 5h.01M9 12h.01M15 12h.01M9 19h.01M15 19h.01",
        "headphones" to "M4 15v-3a8 8 0 0 1 16 0v3M4 15h3v5H5a1 1 0 0 1-1-1zM20 15h-3v5h2a1 1 0 0 0 1-1z",
        "upload" to "M12 20V9M7 14l5-5 5 5M5 4h14",
        "unlink" to "M15 5.6l.7-.7a4 4 0 0 1 5.6 5.6l-.7.7M9 18.4l-.7.7a4 4 0 0 1-5.6-5.6l.7-.7M4 4l16 16",
        "wifi" to "M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01",
        "share" to "M18 3a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM6 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM18 15a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM8.6 13.5l6.8 4M15.4 6.5l-6.8 4",
        "link" to "M10 14a4 4 0 0 0 5.66 0l3-3a4 4 0 0 0-5.66-5.66l-1 1M14 10a4 4 0 0 0-5.66 0l-3 3a4 4 0 0 0 5.66 5.66l1-1",
    )

    private val filled = setOf("play", "pause", "next", "prev")
    private val cache = HashMap<String, ImageVector>()

    fun get(name: String): ImageVector {
        val cached = cache[name]
        if (cached != null) {
            return cached
        }
        val data = paths[name] ?: paths.getValue("close")
        val nodes = PathParser().parsePathString(data).toNodes()
        val isFilled = name in filled
        val vector = ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = nodes,
            fill = if (isFilled) SolidColor(Color.Black) else null,
            stroke = if (isFilled) null else SolidColor(Color.Black),
            strokeLineWidth = if (isFilled) 0f else 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
        cache[name] = vector
        return vector
    }
}

@Composable
fun PIcon(name: String, size: Dp = 20.dp, tint: Color = LocalContentColor.current, modifier: Modifier = Modifier) {
    Icon(
        imageVector = PonosIcons.get(name),
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(size),
    )
}
