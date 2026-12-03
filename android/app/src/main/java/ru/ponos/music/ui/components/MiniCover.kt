package ru.ponos.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import ru.ponos.music.data.AppSettings
import ru.ponos.music.ui.cover.CoverColor
import ru.ponos.music.ui.cover.CoverLines
import ru.ponos.music.ui.cover.displayColor
import ru.ponos.music.ui.cover.matchClusters
import ru.ponos.music.ui.cover.rememberCoverLines
import ru.ponos.music.ui.theme.hsl
import ru.ponos.music.ui.theme.hslFromRgb
import kotlin.math.min

private const val MINI_COVER_FALLBACK = 0xFF8C8C8C.toInt()

data class MiniCoverStyle(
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

@Composable
fun MiniCover(
    src: String?,
    target: List<CoverColor>? = null,
    native: Boolean = false,
    always: Boolean = false,
    shapeAlpha: Float = 0.78f,
    modifier: Modifier = Modifier
) {
    val stylizedEnabled = AppSettings.stylizedCovers
    val active = if (native) stylizedEnabled || always else target != null
    val lines = rememberCoverLines(if (active) src else null)
    val targetColors: List<CoverColor>? = if (native) lines?.centers else target
    if (lines == null || targetColors == null || lines.centers.size != targetColors.size) {
        return
    }
    val style = remember(lines, targetColors) { MiniCoverStyle.build(lines, targetColors) }
    Canvas(modifier) {
        drawMiniCover(lines, style, shapeAlpha)
    }
}

fun DrawScope.drawMiniCover(lines: CoverLines, style: MiniCoverStyle, shapeAlpha: Float = 0.78f) {
    val scale = maxOf(size.width / lines.width, size.height / lines.height)
    val dx = (size.width - lines.width * scale) / 2f
    val dy = (size.height - lines.height * scale) / 2f
    val fillPaint = Paint()
    val strokePaint = Paint()
    fillPaint.style = PaintingStyle.Fill
    strokePaint.style = PaintingStyle.Stroke
    strokePaint.strokeCap = StrokeCap.Round
    strokePaint.strokeJoin = StrokeJoin.Round
    val backgroundPaint = Paint()
    backgroundPaint.color = Color(style.background)
    backgroundPaint.style = PaintingStyle.Fill
    drawIntoCanvas { canvas ->
        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        canvas.drawRect(0f, 0f, lines.width.toFloat(), lines.height.toFloat(), backgroundPaint)
        fillPaint.alpha = shapeAlpha
        for (shape in lines.shapes) {
            val fill = style.fills.getOrNull(shape.cluster) ?: continue
            fillPaint.color = Color(fill)
            canvas.drawPath(shape.path, fillPaint)
        }
        for (stroke in lines.strokes) {
            if (stroke.tier <= 0) {
                continue
            }
            val strokeColor = style.strokes.getOrNull(stroke.cluster) ?: continue
            strokePaint.color = Color(strokeColor)
            if (stroke.tier == 2) {
                strokePaint.strokeWidth = 1.5f / scale
                strokePaint.alpha = 1f
            } else {
                strokePaint.strokeWidth = 1f / scale
                strokePaint.alpha = 0.75f
            }
            canvas.drawPath(stroke.path, strokePaint)
        }
        canvas.restore()
    }
}
