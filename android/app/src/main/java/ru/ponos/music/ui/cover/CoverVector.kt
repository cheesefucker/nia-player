package ru.ponos.music.ui.cover

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Path
import ru.ponos.music.ui.theme.hsl
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CoverColor(val r: Float, val g: Float, val b: Float) {
    fun luma(): Float = r * 0.299f + g * 0.587f + b * 0.114f
}

data class CoverShape(val path: Path, val fill: Int?, val band: Int, val cluster: Int)

data class CoverStroke(val path: Path, val stroke: Int?, val tier: Int, val band: Int, val cluster: Int)

data class CoverLines(
    val width: Int,
    val height: Int,
    val shapes: List<CoverShape>,
    val strokes: List<CoverStroke>,
    val colors: List<Int>,
    val centers: List<CoverColor>,
    val weights: List<Float>,
    val dominant: Int,
)

private const val SIZE = 640
private const val BLUR_RADIUS = 3
private const val EDGE_PERCENTILE = 0.88f
private const val MIN_STROKE = 40
private const val MIN_POINTS = 10
private const val SMOOTH_RADIUS = 2
private const val SIMPLIFY_EPSILON = 0.6f
private val TIER_LIMITS = floatArrayOf(0.45f, 0.75f)
private const val CLUSTERS = 8
private const val CLUSTER_ITERATIONS = 10
private const val FIELD_SIZE = 112
private const val FIELD_BLUR = 2
private const val MIN_SHAPE_POINTS = 8
private const val MAX_SHAPES = 140
private const val GRAY_SATURATION = 0.1f
private const val BANDS = 4

private val NEIGHBORS = arrayOf(
    intArrayOf(1, 0),
    intArrayOf(0, 1),
    intArrayOf(-1, 0),
    intArrayOf(0, -1),
    intArrayOf(1, 1),
    intArrayOf(-1, 1),
    intArrayOf(-1, -1),
    intArrayOf(1, -1),
)

private data class EdgeMap(
    val strength: FloatArray,
    val rgb: IntArray,
    val width: Int,
    val height: Int,
)

private data class Chain(
    val points: List<FloatArray>,
    val weight: Float,
    val color: CoverColor,
)

private data class FieldSample(
    val colors: List<CoverColor>,
    val fieldWidth: Int,
    val fieldHeight: Int,
    val scale: Float,
)

private data class OuterLoop(
    val loop: List<FloatArray>,
    val area: Float,
    val d: Path,
)

private data class ShapeCandidate(
    val d: Path,
    val fill: Int?,
    val band: Int,
    val cluster: Int,
    val area: Float,
)

private data class StrokeGroup(
    val d: Path,
    val stroke: Int?,
    val tier: Int,
    val band: Int,
    val cluster: Int,
)

private fun rgbToHsl(r: Float, g: Float, b: Float): FloatArray {
    val rN = r / 255f
    val gN = g / 255f
    val bN = b / 255f
    val maxC = maxOf(rN, gN, bN)
    val minC = minOf(rN, gN, bN)
    val l = (maxC + minC) / 2f
    if (maxC == minC) {
        return floatArrayOf(0f, 0f, l)
    }
    val d = maxC - minC
    val s = d / (1f - abs(2f * l - 1f))
    var h: Float
    when (maxC) {
        rN -> h = (((gN - bN) / d) % 6f) * 60f
        gN -> h = ((bN - rN) / d + 2f) * 60f
        else -> h = ((rN - gN) / d + 4f) * 60f
    }
    if (h < 0f) {
        h += 360f
    }
    return floatArrayOf(h, s, l)
}

fun displayColor(color: CoverColor, lMin: Float, lMax: Float): Int? {
    val value = rgbToHsl(color.r, color.g, color.b)
    if (value[1] < GRAY_SATURATION) {
        return null
    }
    return hsl(value[0], min(0.95f, maxOf(0.5f, value[1] * 1.4f)), value[2].coerceIn(lMin, lMax))
}

private fun rgbDistance(a: CoverColor, b: CoverColor): Float {
    val dr = a.r - b.r
    val dg = a.g - b.g
    val db = a.b - b.b
    return dr * dr + dg * dg + db * db
}

private fun nearest(color: CoverColor, centers: List<CoverColor>): Int {
    var best = 0
    for (i in 1 until centers.size) {
        if (rgbDistance(color, centers[i]) < rgbDistance(color, centers[best])) {
            best = i
        }
    }
    return best
}

private fun clusterField(colors: List<CoverColor>): Pair<List<CoverColor>, ByteArray> {
    var centers = listOf(colors[colors.size / 2])
    val closest = FloatArray(colors.size) { rgbDistance(colors[it], centers[0]) }
    while (centers.size < CLUSTERS) {
        var farthest = 0
        for (i in 1 until colors.size) {
            if (closest[i] > closest[farthest]) {
                farthest = i
            }
        }
        centers = centers + colors[farthest]
        for (i in colors.indices) {
            closest[i] = min(closest[i], rgbDistance(colors[i], colors[farthest]))
        }
    }
    val labels = ByteArray(colors.size)
    repeat(CLUSTER_ITERATIONS) {
        val sums = Array(centers.size) { floatArrayOf(0f, 0f, 0f, 0f) }
        for (i in colors.indices) {
            val label = nearest(colors[i], centers)
            labels[i] = label.toByte()
            sums[label][0] += colors[i].r
            sums[label][1] += colors[i].g
            sums[label][2] += colors[i].b
            sums[label][3] += 1f
        }
        centers = centers.mapIndexed { i, center ->
            if (sums[i][3] > 0f) {
                CoverColor(sums[i][0] / sums[i][3], sums[i][1] / sums[i][3], sums[i][2] / sums[i][3])
            } else {
                center
            }
        }
    }
    return centers to labels
}

private fun blur(source: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
    val sigma = radius * 0.7f
    val kernel = FloatArray(radius * 2 + 1)
    var sum = 0f
    for (k in -radius..radius) {
        val weight = exp((-k * k) / (2f * sigma * sigma))
        kernel[k + radius] = weight
        sum += weight
    }
    for (k in kernel.indices) {
        kernel[k] /= sum
    }
    val horizontal = FloatArray(source.size)
    val result = FloatArray(source.size)
    for (y in 0 until height) {
        for (x in 0 until width) {
            var acc = 0f
            for (k in -radius..radius) {
                val sx = x + k.coerceIn(0, width - 1)
                acc += source[y * width + sx] * kernel[k + radius]
            }
            horizontal[y * width + x] = acc
        }
    }
    for (y in 0 until height) {
        for (x in 0 until width) {
            var acc = 0f
            for (k in -radius..radius) {
                val sy = y + k.coerceIn(0, height - 1)
                acc += horizontal[sy * width + x] * kernel[k + radius]
            }
            result[y * width + x] = acc
        }
    }
    return result
}

private fun removeShortStrokes(strength: FloatArray, width: Int, height: Int) {
    val visited = ByteArray(strength.size)
    val stack = IntArray(strength.size)
    val component = IntArray(strength.size)
    for (start in strength.indices) {
        if (visited[start] == 1.toByte() || strength[start] == 0f) {
            continue
        }
        var sp = -1
        var cp = 0
        stack[++sp] = start
        visited[start] = 1
        while (sp >= 0) {
            val index = stack[sp--]
            component[cp++] = index
            val x = index % width
            val y = index / width
            for (dy in -1..1) {
                for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) {
                        continue
                    }
                    val next = ny * width + nx
                    if (visited[next] == 0.toByte() && strength[next] > 0f) {
                        visited[next] = 1
                        stack[++sp] = next
                    }
                }
            }
        }
        if (cp < MIN_STROKE) {
            for (i in 0 until cp) {
                strength[component[i]] = 0f
            }
        }
    }
}

private fun traceEdges(width: Int, height: Int, pixels: IntArray): EdgeMap {
    val ratio = width.toDouble() / height.toDouble()
    val tw = if (ratio >= 1.0) SIZE else (SIZE * ratio).roundToInt()
    val th = if (ratio >= 1.0) (SIZE / ratio).roundToInt() else SIZE
    val src = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    val scaled = Bitmap.createScaledBitmap(src, tw, th, true)
    val scaledPixels = IntArray(tw * th)
    scaled.getPixels(scaledPixels, 0, tw, 0, 0, tw, th)
    src.recycle()
    if (scaled !== src) {
        scaled.recycle()
    }
    val size = tw * th
    val luma = FloatArray(size)
    for (i in 0 until size) {
        val p = scaledPixels[i]
        luma[i] = (((p shr 16) and 0xFF) * 0.299f + ((p shr 8) and 0xFF) * 0.587f + (p and 0xFF) * 0.114f) / 255f
    }
    val smooth = blur(luma, tw, th, BLUR_RADIUS)
    val magnitude = FloatArray(size)
    val direction = ByteArray(size)
    for (y in 1 until th - 1) {
        for (x in 1 until tw - 1) {
            val gx = smooth[(y - 1) * tw + x + 1] + 2f * smooth[y * tw + x + 1] + smooth[(y + 1) * tw + x + 1]
                - smooth[(y - 1) * tw + x - 1] - 2f * smooth[y * tw + x - 1] - smooth[(y + 1) * tw + x - 1]
            val gy = smooth[(y + 1) * tw + x - 1] + 2f * smooth[(y + 1) * tw + x] + smooth[(y + 1) * tw + x + 1]
                - smooth[(y - 1) * tw + x - 1] - 2f * smooth[(y - 1) * tw + x] - smooth[(y - 1) * tw + x + 1]
            val index = y * tw + x
            magnitude[index] = sqrt(gx * gx + gy * gy)
            val angle = (Math.toDegrees(Math.atan2(gy.toDouble(), gx.toDouble())) + 180.0) % 180.0
            direction[index] = when {
                angle < 22.5 || angle >= 157.5 -> 0
                angle < 67.5 -> 1
                angle < 112.5 -> 2
                else -> 3
            }
        }
    }
    val sorted = magnitude.copyOf().apply { sort() }
    val threshold = maxOf(0.04f, sorted[(size * EDGE_PERCENTILE).toInt()])
    val strength = FloatArray(size)
    val offsets = arrayOf(
        intArrayOf(1, 0),
        intArrayOf(1, 1),
        intArrayOf(0, 1),
        intArrayOf(-1, 1),
    )
    for (y in 1 until th - 1) {
        for (x in 1 until tw - 1) {
            val index = y * tw + x
            val m = magnitude[index]
            if (m < threshold * 0.5f) {
                continue
            }
            val offset = offsets[direction[index].toInt()]
            val dx = offset[0]
            val dy = offset[1]
            if (m < magnitude[index + dy * tw + dx] || m < magnitude[index - dy * tw - dx]) {
                continue
            }
            strength[index] = min(1f, (m - threshold * 0.5f) / threshold)
        }
    }
    removeShortStrokes(strength, tw, th)
    return EdgeMap(strength, scaledPixels, tw, th)
}

private fun walkChains(map: EdgeMap): List<Chain> {
    val strength = map.strength
    val rgb = map.rgb
    val width = map.width
    val height = map.height
    val visited = ByteArray(strength.size)
    val chains = mutableListOf<Chain>()

    fun isEdge(x: Int, y: Int): Boolean {
        return x >= 0 && y >= 0 && x < width && y < height && strength[y * width + x] > 0f
    }

    fun degree(x: Int, y: Int): Int {
        var count = 0
        for (n in NEIGHBORS) {
            if (isEdge(x + n[0], y + n[1])) {
                count++
            }
        }
        return count
    }

    fun walk(start: Int) {
        val points = mutableListOf<FloatArray>()
        var weight = 0f
        var cr = 0f
        var cg = 0f
        var cb = 0f
        var index = start
        while (index >= 0) {
            visited[index] = 1
            val x = index % width
            val y = index / width
            points.add(floatArrayOf(x.toFloat(), y.toFloat()))
            weight += strength[index]
            val p = rgb[index]
            cr += (p shr 16) and 0xFF
            cg += (p shr 8) and 0xFF
            cb += p and 0xFF
            var next = -1
            for (n in NEIGHBORS) {
                val nx = x + n[0]
                val ny = y + n[1]
                if (isEdge(nx, ny) && visited[ny * width + nx] == 0.toByte()) {
                    next = ny * width + nx
                    break
                }
            }
            index = next
        }
        if (points.size >= MIN_POINTS) {
            chains.add(
                Chain(
                    points = points,
                    weight = weight / points.size,
                    color = CoverColor(cr / points.size, cg / points.size, cb / points.size),
                ),
            )
        }
    }

    for (index in strength.indices) {
        val x = index % width
        val y = index / width
        if (strength[index] > 0f && visited[index] == 0.toByte() && degree(x, y) == 1) {
            walk(index)
        }
    }
    for (index in strength.indices) {
        if (strength[index] > 0f && visited[index] == 0.toByte()) {
            walk(index)
        }
    }
    return chains
}

private fun smoothPoints(points: List<FloatArray>): List<FloatArray> {
    return points.mapIndexed { i, point ->
        if (i == 0 || i == points.size - 1) {
            point
        } else {
            var sx = 0f
            var sy = 0f
            var count = 0
            for (k in (i - SMOOTH_RADIUS).coerceAtLeast(0)..min(points.size - 1, i + SMOOTH_RADIUS)) {
                sx += points[k][0]
                sy += points[k][1]
                count++
            }
            floatArrayOf(sx / count, sy / count)
        }
    }
}

private fun simplify(points: List<FloatArray>): List<FloatArray> {
    if (points.size < 3) {
        return points
    }
    val keep = ByteArray(points.size)
    keep[0] = 1
    keep[points.size - 1] = 1
    val stack = ArrayDeque<IntArray>()
    stack.addLast(intArrayOf(0, points.size - 1))
    while (stack.isNotEmpty()) {
        val segment = stack.removeLast()
        val first = segment[0]
        val last = segment[1]
        val ax = points[first][0]
        val ay = points[first][1]
        val bx = points[last][0]
        val by = points[last][1]
        val length = sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay)).takeIf { it > 0f } ?: 1f
        var farthest = -1
        var distance = SIMPLIFY_EPSILON
        for (i in first + 1 until last) {
            val d = abs((by - ay) * points[i][0] - (bx - ax) * points[i][1] + bx * ay - by * ax) / length
            if (d > distance) {
                distance = d
                farthest = i
            }
        }
        if (farthest >= 0) {
            keep[farthest] = 1
            stack.addLast(intArrayOf(first, farthest))
            stack.addLast(intArrayOf(farthest, last))
        }
    }
    return points.filterIndexed { i, _ -> keep[i] == 1.toByte() }
}

private fun toPath(points: List<FloatArray>): Path {
    val path = Path()
    path.moveTo(points[0][0], points[0][1])
    for (i in 0 until points.size - 1) {
        val p0 = points.getOrNull(i - 1) ?: points[i]
        val p1 = points[i]
        val p2 = points[i + 1]
        val p3 = points.getOrNull(i + 2) ?: p2
        path.cubicTo(
            p1[0] + (p2[0] - p0[0]) / 6f,
            p1[1] + (p2[1] - p0[1]) / 6f,
            p2[0] - (p3[0] - p1[0]) / 6f,
            p2[1] - (p3[1] - p1[1]) / 6f,
            p2[0],
            p2[1],
        )
    }
    return path
}

private fun toClosedPath(points: List<FloatArray>, scale: Float): Path {
    val path = Path()
    val count = points.size
    path.moveTo(points[0][0] * scale, points[0][1] * scale)
    for (i in 0 until count) {
        val p0 = points[(i - 1 + count) % count]
        val p1 = points[i]
        val p2 = points[(i + 1) % count]
        val p3 = points[(i + 2) % count]
        path.cubicTo(
            (p1[0] + (p2[0] - p0[0]) / 6f) * scale,
            (p1[1] + (p2[1] - p0[1]) / 6f) * scale,
            (p2[0] - (p3[0] - p1[0]) / 6f) * scale,
            (p2[1] - (p3[1] - p1[1]) / 6f) * scale,
            p2[0] * scale,
            p2[1] * scale,
        )
    }
    path.close()
    return path
}

private fun sampleField(map: EdgeMap): FieldSample {
    val scale = maxOf(map.width, map.height) / FIELD_SIZE.toFloat()
    val fieldWidth = maxOf(2, (map.width.toDouble() / scale).roundToInt())
    val fieldHeight = maxOf(2, (map.height.toDouble() / scale).roundToInt())
    val colors = mutableListOf<CoverColor>()
    for (y in 0 until fieldHeight) {
        for (x in 0 until fieldWidth) {
            val sx = min(map.width - 1, ((x + 0.5) * scale).toInt())
            val sy = min(map.height - 1, ((y + 0.5) * scale).toInt())
            val p = map.rgb[sy * map.width + sx]
            colors.add(CoverColor(((p shr 16) and 0xFF).toFloat(), ((p shr 8) and 0xFF).toFloat(), (p and 0xFF).toFloat()))
        }
    }
    return FieldSample(colors, fieldWidth, fieldHeight, map.width / fieldWidth.toFloat())
}

private fun traceContours(field: FloatArray, width: Int, height: Int): List<List<FloatArray>> {
    val gw = width + 2
    val gh = height + 2

    fun at(x: Int, y: Int): Float {
        return if (x <= 0 || y <= 0 || x > width || y > height) {
            0f
        } else {
            field[(y - 1) * width + (x - 1)]
        }
    }

    val hId = { x: Int, y: Int -> (y * (gw + 1) + x) * 2 }
    val vId = { x: Int, y: Int -> (y * (gw + 1) + x) * 2 + 1 }
    val positions = HashMap<Int, FloatArray>()
    val links = HashMap<Int, MutableList<Int>>()

    fun edgePoint(id: Int, x: Int, y: Int, horizontal: Boolean): Int {
        if (!positions.containsKey(id)) {
            val point = if (horizontal) {
                floatArrayOf(x + (0.5f - at(x, y)) / (at(x + 1, y) - at(x, y)) - 1f, (y - 1).toFloat())
            } else {
                floatArrayOf((x - 1).toFloat(), y + (0.5f - at(x, y)) / (at(x, y + 1) - at(x, y)) - 1f)
            }
            positions[id] = point
        }
        return id
    }

    fun link(a: Int, b: Int) {
        links.getOrPut(a) { mutableListOf() }.add(b)
        links.getOrPut(b) { mutableListOf() }.add(a)
    }

    val table: Map<Int, Array<Array<String>>> = mapOf(
        1 to arrayOf(arrayOf("L", "B")),
        2 to arrayOf(arrayOf("B", "R")),
        3 to arrayOf(arrayOf("L", "R")),
        4 to arrayOf(arrayOf("T", "R")),
        5 to arrayOf(arrayOf("L", "T"), arrayOf("B", "R")),
        6 to arrayOf(arrayOf("T", "B")),
        7 to arrayOf(arrayOf("L", "T")),
        8 to arrayOf(arrayOf("L", "T")),
        9 to arrayOf(arrayOf("T", "B")),
        10 to arrayOf(arrayOf("T", "R"), arrayOf("L", "B")),
        11 to arrayOf(arrayOf("T", "R")),
        12 to arrayOf(arrayOf("L", "R")),
        13 to arrayOf(arrayOf("B", "R")),
        14 to arrayOf(arrayOf("L", "B")),
    )

    for (y in 0 until gh - 1) {
        for (x in 0 until gw - 1) {
            var code = 0
            if (at(x, y) > 0.5f) code = code or 8
            if (at(x + 1, y) > 0.5f) code = code or 4
            if (at(x + 1, y + 1) > 0.5f) code = code or 2
            if (at(x, y + 1) > 0.5f) code = code or 1
            val segments = table[code] ?: continue
            for (segment in segments) {
                val a = when (segment[0]) {
                    "T" -> edgePoint(hId(x, y), x, y, true)
                    "B" -> edgePoint(hId(x, y + 1), x, y + 1, true)
                    "L" -> edgePoint(vId(x, y), x, y, false)
                    else -> edgePoint(vId(x + 1, y), x + 1, y, false)
                }
                val b = when (segment[1]) {
                    "T" -> edgePoint(hId(x, y), x, y, true)
                    "B" -> edgePoint(hId(x, y + 1), x, y + 1, true)
                    "L" -> edgePoint(vId(x, y), x, y, false)
                    else -> edgePoint(vId(x + 1, y), x + 1, y, false)
                }
                link(a, b)
            }
        }
    }

    val visited = HashSet<Int>()
    val loops = mutableListOf<List<FloatArray>>()
    for (start in links.keys.toList()) {
        if (start in visited) {
            continue
        }
        val loop = mutableListOf<FloatArray>()
        var previous = -1
        var current = start
        while (current >= 0 && current !in visited) {
            visited.add(current)
            loop.add(positions.getValue(current))
            var next: Int? = null
            for (id in links[current] ?: emptyList()) {
                if (id != previous && id !in visited) {
                    next = id
                    break
                }
            }
            previous = current
            current = next ?: -1
        }
        if (loop.size >= MIN_SHAPE_POINTS) {
            loops.add(loop)
        }
    }
    return loops
}

private fun polygonArea(loop: List<FloatArray>): Float {
    var area = 0f
    for (i in loop.indices) {
        val x1 = loop[i][0]
        val y1 = loop[i][1]
        val x2 = loop[(i + 1) % loop.size][0]
        val y2 = loop[(i + 1) % loop.size][1]
        area += x1 * y2 - x2 * y1
    }
    return abs(area) / 2f
}

private fun contains(loop: List<FloatArray>, px: Float, py: Float): Boolean {
    var inside = false
    var j = loop.size - 1
    for (i in loop.indices) {
        val xi = loop[i][0]
        val yi = loop[i][1]
        val xj = loop[j][0]
        val yj = loop[j][1]
        if ((yi > py) != (yj > py) && px < ((xj - xi) * (py - yi)) / (yj - yi) + xi) {
            inside = !inside
        }
        j = i
    }
    return inside
}

private fun luminanceBands(centers: List<CoverColor>): IntArray {
    val order = centers.mapIndexed { i, center -> i to center.luma() }.sortedBy { it.second }
    val bands = IntArray(centers.size)
    order.forEachIndexed { rank, pair ->
        bands[pair.first] = min(BANDS - 1, rank * BANDS / centers.size)
    }
    return bands
}

private fun buildShapes(
    centers: List<CoverColor>,
    bands: IntArray,
    labels: ByteArray,
    fieldWidth: Int,
    fieldHeight: Int,
    scale: Float,
): List<CoverShape> {
    val counts = IntArray(centers.size) { i -> labels.count { it == i.toByte() } }
    val dominant = counts.indices.maxByOrNull { counts[it] } ?: 0
    val candidates = mutableListOf<ShapeCandidate>()
    for (i in centers.indices) {
        if (i == dominant || counts[i] == 0) {
            continue
        }
        val fill = displayColor(centers[i], 0.35f, 0.6f)
        val mask = FloatArray(labels.size) { index -> if (labels[index] == i.toByte()) 1f else 0f }
        val field = blur(mask, fieldWidth, fieldHeight, FIELD_BLUR)
        val loops = traceContours(field, fieldWidth, fieldHeight)
            .map { simplify(it) }
            .filter { it.size >= 3 }
            .sortedByDescending { polygonArea(it) }
        val outers = mutableListOf<OuterLoop>()
        for (loop in loops) {
            val parent = outers.firstOrNull { contains(it.loop, loop[0][0], loop[0][1]) }
            val path = toClosedPath(loop, scale)
            if (parent != null) {
                parent.d.addPath(path)
            } else {
                outers.add(OuterLoop(loop, polygonArea(loop), path))
            }
        }
        for (outer in outers) {
            candidates.add(ShapeCandidate(outer.d, fill, bands[i], i, outer.area))
        }
    }
    return candidates
        .sortedByDescending { it.area }
        .take(MAX_SHAPES)
        .map { CoverShape(it.d, it.fill, it.band, it.cluster) }
}

fun vectorize(width: Int, height: Int, pixels: IntArray): CoverLines {
    val map = traceEdges(width, height, pixels)
    val fieldSample = sampleField(map)
    val (centers, labels) = clusterField(fieldSample.colors)
    val bands = luminanceBands(centers)
    val counts = IntArray(centers.size) { i -> labels.count { it == i.toByte() } }
    val groups = LinkedHashMap<String, StrokeGroup>()
    for (chain in walkChains(map)) {
        val tier = when {
            chain.weight < TIER_LIMITS[0] -> 0
            chain.weight < TIER_LIMITS[1] -> 1
            else -> 2
        }
        val label = nearest(chain.color, centers)
        val stroke = displayColor(centers[label], 0.62f, 0.8f)
        val key = "$label|$tier"
        val group = groups[key]
        if (group == null) {
            groups[key] = StrokeGroup(Path(), stroke, tier, bands[label], label)
        } else {
            group.d.addPath(toPath(simplify(smoothPoints(chain.points))))
            groups[key] = group
        }
    }
    val palette = centers
        .map { center -> displayColor(center, 0.55f, 0.72f) to (center.r + center.g + center.b) }
        .filter { it.first != null }
        .sortedBy { it.second }
        .map { it.first!! }
    val dominant = counts.indices.maxByOrNull { counts[it] } ?: 0
    return CoverLines(
        width = map.width,
        height = map.height,
        shapes = buildShapes(centers, bands, labels, fieldSample.fieldWidth, fieldSample.fieldHeight, fieldSample.scale),
        strokes = groups.values
            .sortedBy { it.tier }
            .map { CoverStroke(it.d, it.stroke, it.tier, it.band, it.cluster) },
        colors = palette,
        centers = centers,
        weights = counts.map { it / labels.size.toFloat() },
        dominant = dominant,
    )
}

fun vectorizeImage(bitmap: Bitmap): CoverLines {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return vectorize(bitmap.width, bitmap.height, pixels)
}
