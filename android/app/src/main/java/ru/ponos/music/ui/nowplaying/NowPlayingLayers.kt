package ru.ponos.music.ui.nowplaying

import android.graphics.Paint
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.graphics.Typeface
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.res.ResourcesCompat
import ru.ponos.music.R
import ru.ponos.music.audio.AnalyserFrame
import ru.ponos.music.audio.BandMeter
import ru.ponos.music.audio.BarsMeter
import ru.ponos.music.audio.SpectrumFrame
import ru.ponos.music.ui.cover.CoverLines
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

private const val WALL_REPETITIONS = 6
private const val WALL_MIN_LINES = 30
private const val WALL_LINE_GAP = 0.95f
private const val BACKDROP_SCALE = 0.035f
private const val BACKDROP_MIX = 0.216f
private const val SHAPE_RESOLUTION = 0.5f
private const val BAR_SLICES = 24
private const val PAGE_BACKDROP_ALPHA = 0.34f
private const val BAND_BASE = 100f
private const val BAND_LIMIT = 100f
private const val GHOST_MIN_OFFSET = 6f
private const val GHOST_OFFSET_STEP = 4f
private const val BAND_IDLE_FRAMES = 30
private const val BACKDROP_IDLE_FRAMES = 40
private const val BARS_IDLE_FRAMES = 90

@Composable
fun rememberDisplayTypeface(): Typeface {
    val context = LocalContext.current
    return remember {
        ResourcesCompat.getFont(context, R.font.unbounded) ?: Typeface.DEFAULT_BOLD
    }
}

private fun outlinePaint(typeface: Typeface, sizePx: Float, letterSpacingEm: Float, strokePx: Float, color: Color): Paint {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.typeface = typeface
    paint.fontVariationSettings = "'wght' 900"
    paint.textSize = sizePx
    paint.letterSpacing = letterSpacingEm
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = strokePx
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = color.toArgb()
    return paint
}

@Composable
fun AlbumWall(text: String, accent: Color, modifier: Modifier = Modifier) {
    if (text.isBlank()) {
        return
    }
    val typeface = rememberDisplayTypeface()
    val density = LocalDensity.current.density
    val line = remember(text) { List(WALL_REPETITIONS) { text.uppercase() }.joinToString("  ·  ") }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val bitmap by produceState<ImageBitmap?>(null, line, width, height, typeface) {
            value = withContext(Dispatchers.Default) { renderWall(line, typeface, width, height, density) }
        }
        val ready = bitmap ?: return@BoxWithConstraints
        Image(
            bitmap = ready,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            colorFilter = ColorFilter.tint(accent.copy(alpha = 0.1f)),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private fun renderWall(line: String, typeface: Typeface, width: Int, height: Int, density: Float): ImageBitmap? {
    if (width <= 0 || height <= 0) {
        return null
    }
    val fontPx = (width / density * 0.135f).coerceIn(90f, 204f) * density
    val paint = outlinePaint(typeface, fontPx, -0.02f, density, Color.White)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
    val canvas = android.graphics.Canvas(bitmap)
    val rowHeight = fontPx * WALL_LINE_GAP
    val lines = max(WALL_MIN_LINES, ceil(height / rowHeight).toInt() + 1)
    val ascent = -paint.fontMetrics.ascent
    for (i in 0 until lines) {
        val y = i * rowHeight + ascent * 0.92f
        if (y - ascent > height) {
            break
        }
        val shift = if (i % 2 == 1) -1.6f * fontPx else 0f
        canvas.drawText(line, shift, y, paint)
    }
    bitmap.prepareToDraw()
    return bitmap.asImageBitmap()
}

@Composable
fun SpectrumBars(
    colors: List<Int>,
    base: Color,
    accent: Color,
    active: Boolean,
    count: Int,
    maxHeight: Float,
    modifier: Modifier = Modifier,
) {
    val meter = remember(count) { BarsMeter(count) }
    val frame = remember { SpectrumFrame() }
    val tick = remember { mutableIntStateOf(0) }
    val idle = remember { mutableIntStateOf(0) }
    AnalyserFrame(true) {
        if (!active && idle.intValue > BARS_IDLE_FRAMES) {
            return@AnalyserFrame false
        }
        val total = meter.update(frame.refresh(active))
        idle.intValue = if (total < 0.01f) idle.intValue + 1 else 0
        tick.intValue += 1
        true
    }
    val from = lerp(base, if (colors.isEmpty()) accent else Color(colors.first()), 0.22f)
    val to = lerp(base, if (colors.isEmpty()) accent else Color(colors.last()), 0.22f)
    val slices = remember(from, to) { barSlices(from, to) }
    Canvas(modifier.fillMaxSize().graphicsLayer()) {
        tick.intValue
        drawBars(meter.levels, slices, maxHeight)
    }
}

private fun DrawScope.drawBars(levels: FloatArray, slices: List<Color>, maxHeight: Float) {
    val count = levels.size
    val width = size.width
    val height = size.height
    val padding = width * 0.011f
    val gap = width * 0.022f
    val barWidth = (width - padding * 2 - gap * (count - 1)) / count
    val sliceHeight = height / BAR_SLICES
    for (i in 0 until count) {
        val level = max(BarsMeter.MIN_LEVEL, levels[i] * maxHeight)
        val top = height - height * level
        val x = padding + i * (barWidth + gap)
        for (s in slices.indices) {
            val sliceBottom = height - s * sliceHeight
            if (sliceBottom <= top) {
                break
            }
            val y = max(top, sliceBottom - sliceHeight)
            drawRect(
                color = slices[s],
                topLeft = androidx.compose.ui.geometry.Offset(x, y),
                size = Size(barWidth, sliceBottom - y + 0.5f),
            )
        }
    }
}

private fun barSlices(from: Color, to: Color): List<Color> {
    val result = ArrayList<Color>()
    for (s in 0 until BAR_SLICES) {
        val t = (s + 0.5f) / BAR_SLICES
        val alpha = when {
            t <= 0.18f -> 1f
            t >= 0.52f -> 0f
            else -> (0.52f - t) / (0.52f - 0.18f)
        }
        if (alpha <= 0f) {
            break
        }
        result.add(lerp(from, to, t).copy(alpha = alpha))
    }
    return result
}

private class BackdropLayers(val shapes: List<ImageBitmap>, val strokes: List<ImageBitmap>)

@Composable
fun CoverBackdrop(lines: CoverLines?, base: Color, active: Boolean, modifier: Modifier = Modifier) {
    val meter = remember { BandMeter() }
    val frame = remember { SpectrumFrame() }
    val levels = remember { mutableStateListOf(0f, 0f, 0f, 0f) }
    val idle = remember { mutableIntStateOf(0) }
    AnalyserFrame(lines != null) {
        if (!active && idle.intValue > BACKDROP_IDLE_FRAMES) {
            return@AnalyserFrame false
        }
        val values = meter.update(frame.refresh(active))
        idle.intValue = if (values.all { it < 0.005f }) idle.intValue + 1 else 0
        for (band in 0 until BandMeter.BANDS) {
            levels[band] = values[band]
        }
        true
    }
    val density = LocalDensity.current.density
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val layers by produceState<BackdropLayers?>(null, lines, width, height) {
            value = null
            if (lines != null && width > 0 && height > 0) {
                value = withContext(Dispatchers.Default) { renderBackdrop(lines, width, height, density, page = false) }
            }
        }
        val alpha by animateFloatAsState(if (layers != null) 1f else 0f, tween(600), label = "backdrop")
        val ready = layers ?: return@BoxWithConstraints
        val filter = remember(base) { mixFilter(base, BACKDROP_MIX) }
        val all = ready.shapes + ready.strokes
        all.forEachIndexed { index, bitmap ->
            val band = index % BandMeter.BANDS
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = filter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scale = 1f + levels[band] * BACKDROP_SCALE
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                        transformOrigin = TransformOrigin.Center
                    },
            )
        }
    }
}

private fun mixFilter(base: Color, amount: Float): ColorFilter {
    val keep = 1f - amount
    return ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                amount, 0f, 0f, 0f, base.red * keep * 255f,
                0f, amount, 0f, 0f, base.green * keep * 255f,
                0f, 0f, amount, 0f, base.blue * keep * 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}

private fun renderBackdrop(lines: CoverLines, width: Int, height: Int, density: Float, page: Boolean): BackdropLayers {
    val shapes = ArrayList<ImageBitmap>()
    val strokes = ArrayList<ImageBitmap>()
    for (band in 0 until BandMeter.BANDS) {
        shapes.add(renderLayer(lines, width, height, SHAPE_RESOLUTION) { canvas, scale ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.style = Paint.Style.FILL
            for (shape in lines.shapes) {
                val fill = shape.fill
                if (shape.band == band && fill != null) {
                    paint.color = fill
                    canvas.drawPath(shape.path.asAndroidPath(), paint)
                }
            }
        })
        strokes.add(renderLayer(lines, width, height, 1f) { canvas, scale ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            for (stroke in lines.strokes) {
                val color = stroke.stroke
                if (stroke.band == band && color != null) {
                    val widthPx = when (stroke.tier) {
                        0 -> 1.4f
                        1 -> 2f
                        else -> 2.6f
                    }
                    val alpha = if (!page) {
                        1f
                    } else {
                        when (stroke.tier) {
                            0 -> 0.5f
                            1 -> 0.72f
                            else -> 0.9f
                        }
                    }
                    paint.color = color
                    paint.alpha = (alpha * 255).toInt()
                    paint.strokeWidth = widthPx * density / scale
                    canvas.drawPath(stroke.path.asAndroidPath(), paint)
                }
            }
        })
    }
    return BackdropLayers(shapes, strokes)
}

private inline fun renderLayer(
    lines: CoverLines,
    width: Int,
    height: Int,
    resolution: Float,
    draw: (android.graphics.Canvas, Float) -> Unit,
): ImageBitmap {
    val w = (width * resolution).toInt().coerceAtLeast(1)
    val h = (height * resolution).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val scale = max(w.toFloat() / lines.width, h.toFloat() / lines.height)
    canvas.translate((w - lines.width * scale) / 2f, (h - lines.height * scale) / 2f)
    canvas.scale(scale, scale)
    draw(canvas, scale / resolution)
    bitmap.prepareToDraw()
    return bitmap.asImageBitmap()
}

private class TextStrip(val bitmap: ImageBitmap, val top: Float)

private class BandStrips(val artistMain: TextStrip?, val artistGhost: TextStrip?, val titleMain: TextStrip?, val titleGhost: TextStrip?)

@Composable
fun TitleBand(
    artist: String,
    title: String,
    accent: Color,
    tints: List<Int>,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val typeface = rememberDisplayTypeface()
    val density = LocalDensity.current.density
    val meter = remember { BandMeter() }
    val frame = remember { SpectrumFrame() }
    val levels = remember { mutableStateListOf(0f, 0f, 0f, 0f) }
    val idle = remember { mutableIntStateOf(0) }
    AnalyserFrame(true) {
        if (!active && idle.intValue > BAND_IDLE_FRAMES) {
            return@AnalyserFrame false
        }
        val values = meter.update(frame.refresh(active))
        idle.intValue = if (values.all { it < 0.01f }) idle.intValue + 1 else 0
        for (band in 0 until BandMeter.BANDS) {
            levels[band] = values[band]
        }
        true
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val strips by produceState<BandStrips?>(null, artist, title, width, height, typeface) {
            value = withContext(Dispatchers.Default) {
                renderBand(artist.uppercase(), title.uppercase(), typeface, width, height, density)
            }
        }
        val alpha by animateFloatAsState(if (strips != null) 1f else 0f, tween(600), label = "band")
        val ready = strips ?: return@BoxWithConstraints
        for (band in 0 until BandMeter.BANDS) {
            val tint = bandTint(tints, band) ?: continue
            val filter = ColorFilter.tint(tint.copy(alpha = 0.4f))
            BandImage(ready.artistGhost, filter) {
                val offset = levels[band] * (GHOST_MIN_OFFSET + band * GHOST_OFFSET_STEP) * density
                translationX = -offset
                translationY = -offset
                this.alpha = alpha
            }
            BandImage(ready.titleGhost, filter) {
                val offset = levels[band] * (GHOST_MIN_OFFSET + band * GHOST_OFFSET_STEP) * density
                translationX = offset
                translationY = offset
                this.alpha = alpha
            }
        }
        val mainFilter = ColorFilter.tint(accent.copy(alpha = 0.35f))
        BandImage(ready.artistMain, mainFilter) { this.alpha = alpha }
        BandImage(ready.titleMain, mainFilter) { this.alpha = alpha }
    }
}

@Composable
private fun BandImage(strip: TextStrip?, filter: ColorFilter, layer: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit) {
    if (strip == null) {
        return
    }
    val density = LocalDensity.current
    Image(
        bitmap = strip.bitmap,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        colorFilter = filter,
        modifier = Modifier
            .offset(y = with(density) { strip.top.toDp() })
            .size(with(density) { strip.bitmap.width.toDp() }, with(density) { strip.bitmap.height.toDp() })
            .graphicsLayer(layer),
    )
}

private fun bandTint(colors: List<Int>, band: Int): Color? {
    if (colors.isEmpty()) {
        return null
    }
    val index = min(colors.size - 1, ((band + 0.5f) * colors.size / BandMeter.BANDS).toInt())
    return Color(colors[index])
}

private fun renderBand(artist: String, title: String, typeface: Typeface, width: Int, height: Int, density: Float): BandStrips? {
    if (width <= 0 || height <= 0) {
        return null
    }
    val padX = 32f * density
    val available = width - padX * 2
    val probe = outlinePaint(typeface, BAND_BASE * density, -0.03f, 1f, Color.White)
    val artistSize = min(BAND_LIMIT * density, 2f * BAND_BASE * density * available / max(1f, probe.measureText(artist)))
    val titleSize = min(BAND_LIMIT * density, 2f * BAND_BASE * density * available / max(1f, probe.measureText(title)))
    return BandStrips(
        artistMain = renderStrip(artist, typeface, artistSize, 1.5f * density, width, height, padX, 14f * density, false),
        artistGhost = renderStrip(artist, typeface, artistSize, density, width, height, padX, 14f * density, false),
        titleMain = renderStrip(title, typeface, titleSize, 1.5f * density, width, height, padX, 64f * density, true),
        titleGhost = renderStrip(title, typeface, titleSize, density, width, height, padX, 64f * density, true),
    )
}

private fun renderStrip(
    text: String,
    typeface: Typeface,
    sizePx: Float,
    strokePx: Float,
    width: Int,
    height: Int,
    padX: Float,
    edge: Float,
    alignEnd: Boolean,
): TextStrip? {
    if (text.isEmpty()) {
        return null
    }
    val paint = outlinePaint(typeface, sizePx, -0.03f, strokePx, Color.White)
    val metrics = paint.fontMetrics
    val margin = 4f * strokePx
    val stripHeight = ceil(margin * 2 + metrics.descent - metrics.ascent).toInt()
    val baseline = if (alignEnd) height - edge - metrics.descent * 0.35f else edge - metrics.ascent * 0.82f
    val top = baseline - margin + metrics.ascent
    val bitmap = Bitmap.createBitmap(width, stripHeight, Bitmap.Config.ALPHA_8)
    val canvas = android.graphics.Canvas(bitmap)
    val x = if (alignEnd) width - padX - paint.measureText(text) else padX
    canvas.drawText(text, x, baseline - top, paint)
    bitmap.prepareToDraw()
    return TextStrip(bitmap.asImageBitmap(), top)
}

@Composable
fun PageBackdrop(cover: String?, modifier: Modifier = Modifier) {
    val lines = ru.ponos.music.ui.cover.rememberCoverLines(cover)
    val state by ru.ponos.music.player.PlayerController.state.collectAsState()
    val covered by ru.ponos.music.App.nowPlayingOpen
    val active = state.isPlaying && !covered
    val meter = remember { BandMeter() }
    val frame = remember { SpectrumFrame() }
    val levels = remember { mutableStateListOf(0f, 0f, 0f, 0f) }
    val idle = remember { mutableIntStateOf(0) }
    AnalyserFrame(lines != null && !covered) {
        if (!active && idle.intValue > BACKDROP_IDLE_FRAMES) {
            return@AnalyserFrame false
        }
        val values = meter.update(frame.refresh(active))
        idle.intValue = if (values.all { it < 0.005f }) idle.intValue + 1 else 0
        for (band in 0 until BandMeter.BANDS) {
            levels[band] = values[band]
        }
        true
    }
    val density = LocalDensity.current.density
    val base = ru.ponos.music.ui.theme.Base
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val layers by produceState<BackdropLayers?>(null, lines, width, height) {
            value = null
            val source = lines
            if (source != null && width > 0 && height > 0) {
                value = withContext(Dispatchers.Default) { renderBackdrop(source, width, height, density, page = true) }
            }
        }
        val alpha by animateFloatAsState(if (layers != null) PAGE_BACKDROP_ALPHA else 0f, tween(600), label = "page")
        val ready = layers ?: return@BoxWithConstraints
        val all = ready.shapes + ready.strokes
        all.forEachIndexed { index, bitmap ->
            val band = index % BandMeter.BANDS
            val shape = index < BandMeter.BANDS
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val level = levels[band]
                        val scale = 1f + level * BACKDROP_SCALE
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha * (0.72f + level * 0.28f) * (if (shape) 0.3f else 1f)
                        transformOrigin = TransformOrigin.Center
                    },
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Color.Transparent,
                        1f to base.copy(alpha = 0.45f),
                    ),
                ),
        )
    }
}
