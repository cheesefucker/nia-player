package ru.ponos.music.ui.nowplaying

import kotlin.random.Random

/**
 * Text glitch for track changes, in two phases: first the whole text turns into random symbols
 * while its length moves to the new text's length, then the symbols settle on the new text one
 * letter per step, from the left. Line breaks stay in place so the band keeps its rows.
 */
private const val SYMBOLS = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#$%&*+=?!<>/ЖФЯЮШДЛБ"
const val GLITCH_SCRAMBLE_STEPS = 6
const val GLITCH_SCRAMBLE_MS = 50L
private const val REVEAL_MS = 700L
private const val MIN_STEP_MS = 25L
private const val MAX_STEP_MS = 60L

fun glitchRevealMs(target: String): Long = (REVEAL_MS / target.length.coerceAtLeast(1)).coerceIn(MIN_STEP_MS, MAX_STEP_MS)

/** The text at `step`: steps up to GLITCH_SCRAMBLE_STEPS scramble and resize, the later ones settle letters. */
fun glitchFrame(from: String, to: String, step: Int, random: Random = Random.Default): String {
    val scrambling = step <= GLITCH_SCRAMBLE_STEPS
    val length = if (scrambling) Math.round(from.length + (to.length - from.length) * step.toFloat() / GLITCH_SCRAMBLE_STEPS) else to.length
    val settled = if (scrambling) 0 else (step - GLITCH_SCRAMBLE_STEPS).coerceAtMost(to.length)
    val out = StringBuilder(length)
    for (index in 0 until length) {
        val keep = if (index < to.length) to[index] else from.getOrNull(index)
        when {
            index < settled -> out.append(to[index])
            keep == '\n' -> out.append('\n')
            else -> out.append(SYMBOLS[random.nextInt(SYMBOLS.length)])
        }
    }
    return out.toString()
}
