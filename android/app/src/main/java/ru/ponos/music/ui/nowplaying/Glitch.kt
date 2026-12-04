package ru.ponos.music.ui.nowplaying

import kotlin.random.Random

/**
 * Text glitch for track changes: every step the letters not yet settled turn into random symbols,
 * and one more letter, from the left, settles on the new text. Spaces and line breaks of the new
 * text stay in place.
 */
private const val SYMBOLS = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#$%&*+=?!<>/ЖФЯЮШДЛБ"
private const val TOTAL_MS = 800L
private const val MIN_STEP_MS = 25L
private const val MAX_STEP_MS = 60L

fun glitchStepMs(target: String): Long = (TOTAL_MS / target.length.coerceAtLeast(1)).coerceIn(MIN_STEP_MS, MAX_STEP_MS)

fun glitchFrame(from: String, to: String, step: Int, random: Random = Random.Default): String {
    val total = to.length.coerceAtLeast(1)
    val length = (from.length + (to.length - from.length) * step.toFloat() / total).let { Math.round(it) }.coerceAtLeast(step)
    val out = StringBuilder(length)
    for (index in 0 until length) {
        if (index < step) {
            out.append(to[index])
            continue
        }
        val near = if (index < to.length) to[index] else from.getOrNull(index)
        if (near != null && near.isWhitespace()) {
            out.append(near)
        } else {
            out.append(SYMBOLS[random.nextInt(SYMBOLS.length)])
        }
    }
    return out.toString()
}
