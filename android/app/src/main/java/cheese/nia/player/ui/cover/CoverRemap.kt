package cheese.nia.player.ui.cover

import kotlin.math.max
import kotlin.math.min

private fun rankValues(values: FloatArray): FloatArray {
    val order = values.mapIndexed { i, v -> i to v }.sortedBy { it.second }
    val ranks = FloatArray(values.size)
    if (values.size > 1) {
        for (position in order.indices) {
            ranks[order[position].first] = position / (values.size - 1).toFloat()
        }
    }
    return ranks
}

private fun features(centers: List<CoverColor>): List<FloatArray> {
    val luma = FloatArray(centers.size)
    val chroma = FloatArray(centers.size)
    for (i in centers.indices) {
        val c = centers[i]
        luma[i] = c.luma()
        chroma[i] = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b)
    }
    val lumaRanks = rankValues(luma)
    val chromaRanks = rankValues(chroma)
    return centers.indices.map { i -> floatArrayOf(lumaRanks[i], chromaRanks[i]) }
}

fun matchClusters(source: List<CoverColor>, weights: List<Float>, target: List<CoverColor>): IntArray {
    if (source.isEmpty() || target.isEmpty()) {
        return IntArray(source.size)
    }
    val from = features(source)
    val to = features(target)
    val cost = Array(source.size) { i ->
        FloatArray(target.size) { j ->
            val dl = from[i][0] - to[j][0]
            val dc = from[i][1] - to[j][1]
            dl * dl + 1.3f * dc * dc
        }
    }
    val best = IntArray(source.size) { i -> i % target.size }
    var bestCost = Float.MAX_VALUE
    val used = BooleanArray(target.size)
    val current = IntArray(source.size)
    fun search(index: Int, total: Float) {
        if (total >= bestCost) {
            return
        }
        if (index == source.size) {
            bestCost = total
            System.arraycopy(current, 0, best, 0, source.size)
            return
        }
        for (j in 0 until target.size) {
            if (used[j]) {
                continue
            }
            used[j] = true
            current[index] = j
            search(index + 1, total + cost[index][j] * (0.3f + weights[index]))
            used[j] = false
        }
    }
    search(0, 0f)
    return best
}
