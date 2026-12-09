package cheese.nia.player.ui.nowplaying

import kotlin.random.Random

/**
 * Text glitch for track changes, in two phases. Scramble: every step one random letter of the old
 * text turns into a random symbol, and one random symbol is inserted at a random place (or one
 * random character is cut) until the text is all symbols and has the new text's length. Reveal:
 * every step the symbols change to other random symbols and one random position settles on the
 * new text's letter.
 */
private const val SYMBOLS = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#$%&*+=?!<>/ЖФЯЮШДЛБ"
private const val SCRAMBLE_MS = 500L
private const val REVEAL_MS = 700L
private const val MIN_STEP_MS = 25L
private const val MAX_STEP_MS = 60L

class GlitchFrames(val frames: List<String>, val scramble: Int) {
    val scrambleMs: Long get() = stepMs(SCRAMBLE_MS, scramble)
    val revealMs: Long get() = stepMs(REVEAL_MS, frames.size - scramble)
}

private fun stepMs(total: Long, steps: Int): Long = (total / steps.coerceAtLeast(1)).coerceIn(MIN_STEP_MS, MAX_STEP_MS)

private fun Random.symbol(): Char = SYMBOLS[nextInt(SYMBOLS.length)]

private class Cell(val char: Char, val original: Boolean)

fun glitchFrames(from: String, to: String, random: Random = Random.Default): GlitchFrames {
    val frames = ArrayList<String>()
    val cells = from.map { Cell(it, true) }.toMutableList()
    while (true) {
        val originals = cells.indices.filter { cells[it].original }
        if (originals.isEmpty() && cells.size == to.length) {
            break
        }
        if (originals.isNotEmpty()) {
            cells[originals[random.nextInt(originals.size)]] = Cell(random.symbol(), false)
        }
        if (cells.size < to.length) {
            cells.add(random.nextInt(cells.size + 1), Cell(random.symbol(), false))
        } else if (cells.size > to.length) {
            cells.removeAt(random.nextInt(cells.size))
        }
        frames.add(cells.joinToString("") { it.char.toString() })
    }
    val scramble = frames.size
    val pending = to.indices.toMutableList()
    val settled = BooleanArray(to.length)
    while (pending.isNotEmpty()) {
        settled[pending.removeAt(random.nextInt(pending.size))] = true
        frames.add(String(CharArray(to.length) { if (settled[it]) to[it] else random.symbol() }))
    }
    return GlitchFrames(frames, scramble)
}

/** Cuts `text` into as many rows as `lines`, in proportion to their lengths (joined with one separator). */
fun splitLike(text: String, lines: List<String>): List<String> {
    if (lines.size <= 1) {
        return listOf(text)
    }
    val total = lines.sumOf { it.length } + lines.size - 1
    val rows = ArrayList<String>(lines.size)
    var consumed = 0
    var start = 0
    lines.forEachIndexed { index, line ->
        consumed += line.length
        val end = if (index == lines.lastIndex) text.length else Math.round(consumed.toFloat() * text.length / total).coerceIn(start, text.length)
        rows.add(text.substring(start, end))
        consumed += 1
        start = Math.round(consumed.toFloat() * text.length / total).coerceIn(end, text.length)
    }
    return rows
}
