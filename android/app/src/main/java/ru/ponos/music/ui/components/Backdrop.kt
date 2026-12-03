package ru.ponos.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import kotlinx.coroutines.delay
import ru.ponos.music.audio.AudioTap
import ru.ponos.music.audio.BandMeter
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.cover.CoverLines
import ru.ponos.music.ui.cover.rememberCoverLines

const val BACKDROP_SCALE = 0.035f
const val BACKDROP_IDLE_FRAMES = 40

@Composable
fun Backdrop(
    src: String?,
    coveredByNowPlaying: Boolean = false,
    opaque: Boolean = false,
    modifier: Modifier = Modifier
) {
    val lines = rememberCoverLines(src)
    var levels by remember { mutableStateOf(FloatArray(BandMeter.BANDS)) }

    LaunchedEffect(lines) {
        if (lines == null) {
            return@LaunchedEffect
        }
        var idle = 0
        while (true) {
            if (!coveredByNowPlaying) {
                val snapshot = AudioTap.meter.levelsSnapshot()
                if (!PlayerController.state.value.isPlaying && idle > BACKDROP_IDLE_FRAMES) {
                    delay(120)
                    idle++
                    continue
                }
                idle = if (snapshot.any { it >= 0.005f }) 0 else idle + 1
                levels = snapshot
            }
            delay(16)
        }
    }

    if (lines != null) {
        Box(modifier) {
            Canvas(Modifier.fillMaxSize()) {
                drawCoverLines(lines, levels, opaque)
            }
        }
    }
}

fun DrawScope.drawCoverLines(lines: CoverLines, levels: FloatArray, opaque: Boolean) {
    val scale = maxOf(size.width / lines.width, size.height / lines.height)
    val dx = (size.width - lines.width * scale) / 2f
    val dy = (size.height - lines.height * scale) / 2f
    val cx = lines.width / 2f
    val cy = lines.height / 2f
    val fillPaint = Paint()
    val strokePaint = Paint()
    drawIntoCanvas { canvas ->
        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        for (band in 0 until BandMeter.BANDS) {
            val level = levels.getOrElse(band) { 0f }
            val groupScale = 1f + level * BACKDROP_SCALE
            val baseAlpha = if (opaque) 1f else 0.72f + level * 0.28f
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(groupScale, groupScale)
            canvas.translate(-cx, -cy)
            fillPaint.alpha = baseAlpha
            fillPaint.style = PaintingStyle.Fill
            for (shape in lines.shapes) {
                if (shape.band == band && shape.fill != null) {
                    fillPaint.color = Color(shape.fill)
                    canvas.drawPath(shape.path, fillPaint)
                }
            }
            for (stroke in lines.strokes) {
                if (stroke.band == band && stroke.stroke != null) {
                    strokePaint.color = Color(stroke.stroke)
                    val tierAlpha = if (stroke.tier == 2) 1f else 0.75f
                    strokePaint.alpha = baseAlpha * tierAlpha
                    strokePaint.style = PaintingStyle.Stroke
                    strokePaint.strokeWidth = if (stroke.tier == 2) 1.5f else 1f
                    strokePaint.strokeCap = StrokeCap.Round
                    strokePaint.strokeJoin = StrokeJoin.Round
                    canvas.drawPath(stroke.path, strokePaint)
                }
            }
            canvas.restore()
        }
        canvas.restore()
    }
}
