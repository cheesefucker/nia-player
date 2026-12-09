package cheese.nia.player.ui.nowplaying

import android.graphics.Paint
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.background
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import cheese.nia.player.R
import cheese.nia.player.audio.AnalyserFrame
import cheese.nia.player.audio.BandMeter
import cheese.nia.player.audio.BarsMeter
import cheese.nia.player.audio.SpectrumFrame
import cheese.nia.player.ui.cover.CoverLines
import cheese.nia.player.ui.theme.Accent
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

private const val DECOR_ALPHA = 0.16f
private const val DECOR_RESOLUTION = 0.5f
private const val DECOR_SHAPE_ALPHA = 0.5f
private const val DECOR_FADE_START = 0.35f
private const val WAVE_TOP_ALPHA = 0.2f
private const val WAVE_BOTTOM_ALPHA = 0.02f
private const val WALL_REPETITIONS = 6
private const val WALL_MIN_LINES = 30
private const val WALL_LINE_GAP = 0.95f
private const val BACKDROP_SCALE = 0.035f
private const val BACKDROP_SHAPE_ALPHA = 0.3f
private const val SHAPE_RESOLUTION = 0.5f
private const val BARS_FADE_START = 0.18f
private const val BARS_FADE_END = 0.52f
private const val BACKDROP_ALPHA = 0.34f
private const val BACKDROP_OPAQUE_SHAPE_MIX = BACKDROP_ALPHA * BACKDROP_SHAPE_ALPHA * 0.8f
private const val BAND_BASE = 100f
private const val BAND_MAX_LINES = 3
private const val BAND_LINE_SPACING = 0.92f
private const val BAND_LINE_FILL = 0.84f
private val HYPHEN_BREAK = Regex("(?<=[-/,&])")
private const val BAND_MARGIN = 4f
private const val GHOST_MIN_OFFSET = 3f
private const val GHOST_OFFSET_STEP = 2f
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
    Canvas(modifier.fillMaxSize().graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)) {
        tick.intValue
        drawBars(meter.levels, from, to, maxHeight)
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                (1f - BARS_FADE_END) to Color.Transparent,
                (1f - BARS_FADE_START) to Color.Black,
            ),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
    }
}

@Composable
fun SpectrumWave(
    accent: Color,
    active: Boolean,
    visible: Boolean,
    count: Int,
    maxHeight: Float,
    modifier: Modifier = Modifier,
) {
    val meter = remember(count) { BarsMeter(count) }
    val frame = remember { SpectrumFrame() }
    val tick = remember { mutableIntStateOf(0) }
    val idle = remember { mutableIntStateOf(0) }
    val path = remember { androidx.compose.ui.graphics.Path() }
    AnalyserFrame(visible) {
        if (!active && idle.intValue > BARS_IDLE_FRAMES) {
            return@AnalyserFrame false
        }
        val total = meter.update(frame.refresh(active))
        idle.intValue = if (total < 0.01f) idle.intValue + 1 else 0
        tick.intValue += 1
        true
    }
    Canvas(modifier.fillMaxSize()) {
        tick.intValue
        val levels = meter.levels
        val width = size.width
        val height = size.height
        val step = width / (count - 1)
        path.reset()
        path.moveTo(0f, height)
        path.lineTo(0f, waveY(levels[0], height, maxHeight))
        for (i in 1 until count) {
            val x0 = (i - 1) * step
            val x1 = i * step
            val y0 = waveY(levels[i - 1], height, maxHeight)
            val y1 = waveY(levels[i], height, maxHeight)
            path.cubicTo(x0 + step / 2f, y0, x1 - step / 2f, y1, x1, y1)
        }
        path.lineTo(width, height)
        path.close()
        drawPath(
            path,
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(accent.copy(alpha = WAVE_TOP_ALPHA), accent.copy(alpha = WAVE_BOTTOM_ALPHA)),
                startY = height * (1f - maxHeight),
                endY = height,
            ),
        )
    }
}

private fun waveY(level: Float, height: Float, maxHeight: Float): Float {
    return height - height * max(BarsMeter.MIN_LEVEL, level) * maxHeight
}

private fun DrawScope.drawBars(levels: FloatArray, from: Color, to: Color, maxHeight: Float) {
    val count = levels.size
    val width = size.width
    val height = size.height
    val padding = width * 0.011f
    val gap = width * 0.022f
    val barWidth = (width - padding * 2 - gap * (count - 1)) / count
    for (i in 0 until count) {
        val level = max(BarsMeter.MIN_LEVEL, levels[i] * maxHeight)
        val top = height - height * level
        val x = padding + i * (barWidth + gap)
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(to, from), startY = top, endY = height),
            topLeft = androidx.compose.ui.geometry.Offset(x, top),
            size = Size(barWidth, height - top),
        )
    }
}

private class BackdropLayers(
    val shapes: List<ImageBitmap>,
    val strokes: List<ImageBitmap>,
    val accentShapes: List<ImageBitmap?>,
    val accentStrokes: List<ImageBitmap?>,
)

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
                value = withContext(Dispatchers.Default) { renderBackdrop(lines, width, height, density) }
            }
        }
        val alpha by animateFloatAsState(if (layers != null) BACKDROP_ALPHA else 0f, tween(600), label = "backdrop")
        val ready = layers ?: return@BoxWithConstraints
        BackdropImages(ready, levels, alpha, base)
    }
}

@Composable
private fun BackdropImages(ready: BackdropLayers, levels: List<Float>, alpha: Float, opaqueBase: Color? = null) {
    val all = ready.shapes + ready.strokes + ready.accentShapes + ready.accentStrokes
    val accentFilter = ColorFilter.tint(Accent)
    val shapeFilter = remember(opaqueBase) { opaqueBase?.let { mixFilter(it, BACKDROP_OPAQUE_SHAPE_MIX) } }
    val accentShapeFilter = remember(opaqueBase) {
        opaqueBase?.let { ColorFilter.tint(lerp(it, Accent, BACKDROP_OPAQUE_SHAPE_MIX)) }
    }
    all.forEachIndexed { index, layer ->
        val bitmap = layer ?: return@forEachIndexed
        val band = index % BandMeter.BANDS
        val group = index / BandMeter.BANDS
        val shape = group == 0 || group == 2
        val opaque = shape && opaqueBase != null
        val filter = when {
            opaque && group == 0 -> shapeFilter
            opaque -> accentShapeFilter
            group >= 2 -> accentFilter
            else -> null
        }
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            colorFilter = filter,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val level = levels[band]
                    val scale = 1f + level * BACKDROP_SCALE
                    scaleX = scale
                    scaleY = scale
                    this.alpha = when {
                        opaque -> alpha / BACKDROP_ALPHA
                        shape -> alpha * (0.72f + level * 0.28f) * BACKDROP_SHAPE_ALPHA
                        else -> alpha * (0.72f + level * 0.28f)
                    }
                    transformOrigin = TransformOrigin.Center
                },
        )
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

@Composable
fun CoverArtDecor(lines: CoverLines?, modifier: Modifier = Modifier, opacity: Float = DECOR_ALPHA, fadeBottom: Boolean = false) {
    val density = LocalDensity.current.density
    val accent = Accent.toArgb()
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val image by produceState<ImageBitmap?>(null, lines, width, height, accent) {
            value = null
            if (lines != null && width > 0 && height > 0) {
                value = withContext(Dispatchers.Default) { renderDecor(lines, width, height, density, accent) }
            }
        }
        val alpha by animateFloatAsState(if (image != null) opacity else 0f, tween(600), label = "coverDecor")
        val ready = image ?: return@BoxWithConstraints
        Image(
            bitmap = ready,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    this.alpha = alpha
                    if (fadeBottom) {
                        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                    }
                }
                .drawWithContent {
                    drawContent()
                    if (fadeBottom) {
                        drawRect(
                            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                                DECOR_FADE_START to Color.Black,
                                1f to Color.Transparent,
                            ),
                            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                        )
                    }
                },
        )
    }
}

private fun renderDecor(lines: CoverLines, width: Int, height: Int, density: Float, accent: Int): ImageBitmap {
    return renderLayer(lines, width, height, DECOR_RESOLUTION) { canvas, scale ->
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.style = Paint.Style.FILL
        for (shape in lines.shapes) {
            fill.color = shape.fill ?: accent
            fill.alpha = (DECOR_SHAPE_ALPHA * 255).toInt()
            canvas.drawPath(shape.path.asAndroidPath(), fill)
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
        stroke.style = Paint.Style.STROKE
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        for (line in lines.strokes) {
            val widthDp = when (line.tier) {
                0 -> 1.2f
                1 -> 1.6f
                else -> 2.2f
            }
            val alpha = when (line.tier) {
                0 -> 0.45f
                1 -> 0.65f
                else -> 0.85f
            }
            stroke.color = line.stroke ?: accent
            stroke.alpha = (alpha * 255).toInt()
            stroke.strokeWidth = widthDp * density / scale
            canvas.drawPath(line.path.asAndroidPath(), stroke)
        }
    }
}

private fun renderBackdrop(lines: CoverLines, width: Int, height: Int, density: Float): BackdropLayers {
    val shapes = ArrayList<ImageBitmap>()
    val strokes = ArrayList<ImageBitmap>()
    val accentShapes = ArrayList<ImageBitmap?>()
    val accentStrokes = ArrayList<ImageBitmap?>()
    for (band in 0 until BandMeter.BANDS) {
        shapes.add(renderShapes(lines, width, height, band, accent = false))
        strokes.add(renderStrokes(lines, width, height, density, band, accent = false))
        val hasAccentShapes = lines.shapes.any { it.band == band && it.fill == null }
        val hasAccentStrokes = lines.strokes.any { it.band == band && it.stroke == null }
        accentShapes.add(if (hasAccentShapes) renderShapes(lines, width, height, band, accent = true) else null)
        accentStrokes.add(if (hasAccentStrokes) renderStrokes(lines, width, height, density, band, accent = true) else null)
    }
    return BackdropLayers(shapes, strokes, accentShapes, accentStrokes)
}

private fun renderShapes(lines: CoverLines, width: Int, height: Int, band: Int, accent: Boolean): ImageBitmap {
    return renderLayer(lines, width, height, SHAPE_RESOLUTION) { canvas, _ ->
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        for (shape in lines.shapes) {
            val fill = shape.fill
            if (shape.band == band && (fill == null) == accent) {
                paint.color = fill ?: android.graphics.Color.WHITE
                canvas.drawPath(shape.path.asAndroidPath(), paint)
            }
        }
    }
}

private fun renderStrokes(lines: CoverLines, width: Int, height: Int, density: Float, band: Int, accent: Boolean): ImageBitmap {
    return renderLayer(lines, width, height, 1f) { canvas, scale ->
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        for (stroke in lines.strokes) {
            val color = stroke.stroke
            if (stroke.band == band && (color == null) == accent) {
                val widthPx = when (stroke.tier) {
                    0 -> 1.4f
                    1 -> 2f
                    else -> 2.6f
                }
                val alpha = when (stroke.tier) {
                    0 -> 0.5f
                    1 -> 0.72f
                    else -> 0.9f
                }
                paint.color = color ?: android.graphics.Color.WHITE
                paint.alpha = (alpha * 255).toInt()
                paint.strokeWidth = widthPx * density / scale
                canvas.drawPath(stroke.path.asAndroidPath(), paint)
            }
        }
    }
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

private class BandBitmaps(val main: ImageBitmap, val ghost: ImageBitmap)

@Composable
fun rememberBandLevels(active: Boolean): List<Float> {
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
    return levels
}

private class BandLayout(val lines: List<String>, val sizePx: Float, val drift: Float, val margin: Float)

@Composable
fun BandLine(
    text: String,
    alignEnd: Boolean,
    accent: Color,
    tints: List<Int>,
    levels: List<Float>,
    modifier: Modifier = Modifier,
) {
    val typeface = rememberDisplayTypeface()
    val density = LocalDensity.current
    val scale = density.density
    val direction = if (alignEnd) 1f else -1f
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val target = text.uppercase()
        val layout by produceState<BandLayout?>(null, target, width, height, typeface) {
            value = withContext(Dispatchers.Default) { layoutBand(target, typeface, width, height, scale) }
        }
        var shownLines by remember { mutableStateOf<List<String>?>(null) }
        var settledTarget by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(layout) {
            val next = layout ?: return@LaunchedEffect
            val previous = shownLines
            val changed = settledTarget != null && settledTarget != target
            settledTarget = target
            if (previous == null || !changed || previous == next.lines) {
                shownLines = next.lines
                return@LaunchedEffect
            }
            val glitch = glitchFrames(previous.joinToString(" "), next.lines.joinToString(" "))
            glitch.frames.forEachIndexed { index, frame ->
                shownLines = splitLike(frame, next.lines)
                delay(if (index < glitch.scramble) glitch.scrambleMs else glitch.revealMs)
            }
            shownLines = next.lines
        }
        val bitmaps by produceState<BandBitmaps?>(null, layout, shownLines, alignEnd) {
            val base = layout
            val lines = shownLines
            if (base != null && lines != null) {
                value = withContext(Dispatchers.Default) {
                    renderBand(BandLayout(lines, base.sizePx, base.drift, base.margin), typeface, width, height, scale, alignEnd)
                }
            }
        }
        val alpha by animateFloatAsState(if (bitmaps != null) 1f else 0f, tween(600), label = "band")
        Box(Modifier.fillMaxSize()) {
            val ready = bitmaps ?: return@Box
            for (band in 0 until BandMeter.BANDS) {
                val tint = bandTint(tints, band) ?: accent
                Image(
                    bitmap = ready.ghost,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(tint.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val offset = levels[band] * (GHOST_MIN_OFFSET + band * GHOST_OFFSET_STEP) * scale * direction
                            translationX = offset
                            translationY = offset
                            this.alpha = alpha
                        },
                )
            }
            Image(
                bitmap = ready.main,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(accent.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { this.alpha = alpha },
            )
        }
    }
}

private fun bandTint(colors: List<Int>, band: Int): Color? {
    if (colors.isEmpty()) {
        return null
    }
    val index = min(colors.size - 1, ((band + 0.5f) * colors.size / BandMeter.BANDS).toInt())
    return Color(colors[index])
}

private class BandToken(val text: String, val spaced: Boolean)

private fun bandTokens(text: String): List<BandToken> {
    val tokens = ArrayList<BandToken>()
    for (word in text.split(' ').filter { it.isNotEmpty() }) {
        val parts = word.split(HYPHEN_BREAK).filter { it.isNotEmpty() }
        parts.forEachIndexed { index, part -> tokens.add(BandToken(part, index == 0 && tokens.isNotEmpty())) }
    }
    return tokens
}

private fun joinTokens(tokens: List<BandToken>): String {
    val builder = StringBuilder()
    tokens.forEachIndexed { index, token ->
        if (index > 0 && token.spaced) {
            builder.append(' ')
        }
        builder.append(token.text)
    }
    return builder.toString()
}

private fun splitInto(tokens: List<BandToken>, count: Int): List<String>? {
    if (tokens.size < count) {
        return null
    }
    if (count == 1) {
        return listOf(joinTokens(tokens))
    }
    var best: List<String>? = null
    var bestWidth = Int.MAX_VALUE
    val cuts = (1 until tokens.size).toList()
    val combos = if (count == 2) cuts.map { listOf(it) } else cuts.flatMap { first -> cuts.filter { it > first }.map { listOf(first, it) } }
    for (combo in combos) {
        val bounds = listOf(0) + combo + tokens.size
        val lines = bounds.zipWithNext { from, to -> joinTokens(tokens.subList(from, to)) }
        val widest = lines.maxOf { it.length }
        if (widest < bestWidth) {
            bestWidth = widest
            best = lines
        }
    }
    return best
}

private fun chunkInto(text: String, count: Int): List<String> {
    val compact = text.replace(" ", "")
    val size = ceil(compact.length / count.toFloat()).toInt().coerceAtLeast(1)
    return compact.chunked(size)
}

private fun blockHeight(lineHeight: Float, lines: Int): Float {
    return lineHeight * (1f + BAND_LINE_SPACING * (lines - 1))
}

private fun layoutBand(text: String, typeface: Typeface, width: Int, height: Int, density: Float): BandLayout? {
    if (width <= 0 || height <= 0 || text.isBlank()) {
        return null
    }
    val margin = BAND_MARGIN * density
    val drift = (GHOST_MIN_OFFSET + (BandMeter.BANDS - 1) * GHOST_OFFSET_STEP) * density
    val availableWidth = width - margin * 2
    val availableHeight = height - margin * 2 - drift
    val probe = outlinePaint(typeface, BAND_BASE * density, -0.03f, 1f, Color.White)
    val probeMetrics = probe.fontMetrics
    val probeLine = probeMetrics.descent - probeMetrics.ascent
    val tokens = bandTokens(text)
    val options = ArrayList<List<String>>()
    for (count in 1..BAND_MAX_LINES) {
        val option = splitInto(tokens, count)
        if (option != null) {
            options.add(option)
        }
    }
    if (tokens.size < 2) {
        for (count in 2..BAND_MAX_LINES) {
            options.add(chunkInto(text, count))
        }
    }
    var lines = listOf(text)
    var sizePx = 0f
    for (option in options) {
        val widest = option.maxOf { probe.measureText(it) }
        val byWidth = availableWidth / max(1f, widest)
        val byHeight = availableHeight / blockHeight(probeLine, option.size)
        val fitted = BAND_BASE * density * min(byWidth, byHeight)
        if (fitted > sizePx) {
            sizePx = fitted
            lines = option
        }
    }
    return BandLayout(lines, sizePx, drift, margin)
}

private fun renderBand(layout: BandLayout, typeface: Typeface, width: Int, height: Int, density: Float, alignEnd: Boolean): BandBitmaps {
    return BandBitmaps(
        main = drawBandLines(layout, typeface, 1.5f * density, width, height, alignEnd),
        ghost = drawBandLines(layout, typeface, density, width, height, alignEnd),
    )
}

private fun drawBandLines(layout: BandLayout, typeface: Typeface, strokePx: Float, width: Int, height: Int, alignEnd: Boolean): ImageBitmap {
    val paint = outlinePaint(typeface, layout.sizePx, -0.03f, strokePx, Color.White)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
    val canvas = android.graphics.Canvas(bitmap)
    val bounds = android.graphics.Rect()
    val top = if (alignEnd) layout.margin else layout.margin + layout.drift
    val bottom = if (alignEnd) height - layout.margin - layout.drift else height - layout.margin
    val availableWidth = width - layout.margin * 2
    val slice = (bottom - top) / layout.lines.size
    layout.lines.forEachIndexed { index, line ->
        paint.textScaleX = 1f
        paint.getTextBounds(line, 0, line.length, bounds)
        val inkWidth = max(1, bounds.width()).toFloat()
        val inkHeight = max(1, bounds.height()).toFloat()
        val stretchX = availableWidth / inkWidth
        val gap = slice * (1f - BAND_LINE_FILL)
        val stretchY = (slice - gap) / inkHeight
        val lineTop = top + slice * index + gap / 2f
        paint.strokeWidth = strokePx / kotlin.math.sqrt(stretchX * stretchY)
        canvas.save()
        canvas.translate(layout.margin, lineTop)
        canvas.scale(stretchX, stretchY)
        canvas.drawText(line, -bounds.left.toFloat(), -bounds.top.toFloat(), paint)
        canvas.restore()
    }
    bitmap.prepareToDraw()
    return bitmap.asImageBitmap()
}

@Composable
fun PageBackdrop(cover: String?, modifier: Modifier = Modifier) {
    val lines = cheese.nia.player.ui.cover.rememberCoverLines(cover)
    val state by cheese.nia.player.player.PlayerController.state.collectAsState()
    val covered by cheese.nia.player.App.nowPlayingOpen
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
    val base = cheese.nia.player.ui.theme.Base
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val layers by produceState<BackdropLayers?>(null, lines, width, height) {
            value = null
            val source = lines
            if (source != null && width > 0 && height > 0) {
                value = withContext(Dispatchers.Default) { renderBackdrop(source, width, height, density) }
            }
        }
        val alpha by animateFloatAsState(if (layers != null) BACKDROP_ALPHA else 0f, tween(600), label = "page")
        val ready = layers ?: return@BoxWithConstraints
        BackdropImages(ready, levels, alpha)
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
