package cheese.nia.player.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import java.io.File
import java.security.MessageDigest
import cheese.nia.player.ui.cover.CoverColor
import cheese.nia.player.ui.cover.CoverLines
import cheese.nia.player.ui.cover.coverLines
import cheese.nia.player.ui.cover.displayColor
import cheese.nia.player.ui.cover.matchClusters
import cheese.nia.player.ui.theme.hsl
import cheese.nia.player.ui.theme.hslFromRgb
import kotlin.math.max
import kotlin.math.min

private const val MINI_COVER_FALLBACK = 0xFF8C8C8C.toInt()
private const val MINI_SHAPE_ALPHA = 0.75f

class MiniCoverStyle(
    val background: Int,
    val fills: List<Int>,
    val strokes: List<Int>,
) {
    companion object {
        fun build(lines: CoverLines, target: List<CoverColor>): MiniCoverStyle {
            val mapping = matchClusters(lines.centers, lines.weights, target)
            val background = target[mapping[lines.dominant]]
            val (h, s) = hslFromRgb(background.r, background.g, background.b)
            val fills = lines.centers.indices.map { i ->
                displayColor(target[mapping[i]], 0.3f, 0.55f) ?: MINI_COVER_FALLBACK
            }
            val strokes = lines.centers.indices.map { i ->
                displayColor(target[mapping[i]], 0.62f, 0.82f) ?: MINI_COVER_FALLBACK
            }
            return MiniCoverStyle(
                background = hsl(h, min(0.5f, s), 0.14f),
                fills = fills,
                strokes = strokes,
            )
        }
    }
}

object MiniCoverCache {
    private val memory = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount
        }
    }

    fun get(key: String): Bitmap? {
        return memory.get(key)
    }

    fun load(key: String): Bitmap? {
        val cached = memory.get(key)
        if (cached != null) {
            return cached
        }
        val file = file(key)
        if (!file.exists()) {
            return null
        }
        val bitmap = BitmapFactory.decodeFile(file.path) ?: return null
        memory.put(key, bitmap)
        return bitmap
    }

    fun put(key: String, bitmap: Bitmap) {
        memory.put(key, bitmap)
        try {
            val file = file(key)
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it) }
        } catch (e: Exception) {
            android.util.Log.w("MiniCover", "cache write failed", e)
        }
    }

    private fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(File(App.context.cacheDir, "minicovers"), "$name.webp")
    }
}

fun renderMiniCover(lines: CoverLines, style: MiniCoverStyle, size: Int, density: Float): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(style.background)
    val scale = max(size.toFloat() / lines.width, size.toFloat() / lines.height)
    canvas.translate((size - lines.width * scale) / 2f, (size - lines.height * scale) / 2f)
    canvas.scale(scale, scale)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    fill.style = Paint.Style.FILL
    for (shape in lines.shapes) {
        val color = style.fills.getOrNull(shape.cluster) ?: continue
        fill.color = color
        fill.alpha = (MINI_SHAPE_ALPHA * 255).toInt()
        canvas.drawPath(shape.path.asAndroidPath(), fill)
    }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    stroke.style = Paint.Style.STROKE
    stroke.strokeCap = Paint.Cap.ROUND
    stroke.strokeJoin = Paint.Join.ROUND
    for (line in lines.strokes) {
        if (line.tier <= 0) {
            continue
        }
        val color = style.strokes.getOrNull(line.cluster) ?: continue
        stroke.color = color
        if (line.tier == 2) {
            stroke.strokeWidth = 1.5f * density / scale
            stroke.alpha = 255
        } else {
            stroke.strokeWidth = 1f * density / scale
            stroke.alpha = (0.75f * 255).toInt()
        }
        canvas.drawPath(line.path.asAndroidPath(), stroke)
    }
    bitmap.prepareToDraw()
    return bitmap
}

@Composable
fun MiniCover(
    src: String?,
    target: List<CoverColor>? = null,
    modifier: Modifier = Modifier,
) {
    if (src == null) {
        return
    }
    val density = LocalDensity.current.density
    BoxWithConstraints(modifier) {
        val size = min(constraints.maxWidth, constraints.maxHeight).coerceAtMost(720)
        val targetKey = target?.joinToString(";") { "${it.r.toInt()},${it.g.toInt()},${it.b.toInt()}" } ?: "native"
        val key = "$src|$size|$targetKey"
        val bitmap by produceState<ImageBitmap?>(MiniCoverCache.get(key)?.asImageBitmap(), key) {
            if (value != null || size <= 0) {
                return@produceState
            }
            val stored = withContext(Dispatchers.IO) { MiniCoverCache.load(key) }
            if (stored != null) {
                value = stored.asImageBitmap()
                return@produceState
            }
            val lines = coverLines(src) ?: return@produceState
            val colors = target ?: lines.centers
            if (colors.size != lines.centers.size) {
                return@produceState
            }
            val rendered = withContext(Dispatchers.Default) {
                renderMiniCover(lines, MiniCoverStyle.build(lines, colors), size, density)
            }
            withContext(Dispatchers.IO) { MiniCoverCache.put(key, rendered) }
            value = rendered.asImageBitmap()
        }
        val ready = bitmap
        val alpha by animateFloatAsState(if (ready != null) 1f else 0f, tween(400), label = "mini")
        if (ready != null) {
            Image(
                bitmap = ready,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { this.alpha = alpha },
            )
        }
    }
}
