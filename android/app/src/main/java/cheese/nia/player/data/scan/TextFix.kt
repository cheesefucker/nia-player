package cheese.nia.player.data.scan

object TextFix {
    private val INVISIBLE = Regex("[\\u200B-\\u200F\\u2060\\uFEFF\\u00AD]")
    private val LATIN1_HIGH = Regex("[\\u00C0-\\u00FF]")
    private val NON_LATIN1 = Regex("[^\\u0000-\\u00FF]")
    private val CYRILLIC = Regex("[\\u0400-\\u04FF]")
    private val LETTER = Regex("\\p{L}")
    private val SPACES = Regex("\\s+")
    private val CP1251 = charset("windows-1251")

    fun clean(text: String?): String? {
        if (text == null) {
            return null
        }
        val result = SPACES.replace(fixMojibake(INVISIBLE.replace(text, "")), " ").trim()
        return result.ifEmpty { null }
    }

    fun cleanArtist(text: String?): String? {
        return clean(text)?.removeSuffix(" - Topic")?.trim()?.ifEmpty { null }
    }

    private fun fixMojibake(text: String): String {
        if (NON_LATIN1.containsMatchIn(text) || !LATIN1_HIGH.containsMatchIn(text)) {
            return text
        }
        val whole = fixToken(text)
        if (whole != text) {
            return whole
        }
        return text.split(' ').joinToString(" ") { fixToken(it) }
    }

    private fun fixToken(text: String): String {
        if (!LATIN1_HIGH.containsMatchIn(text)) {
            return text
        }
        val letters = LETTER.findAll(text).count()
        if (letters == 0 || LATIN1_HIGH.findAll(text).count().toDouble() / letters < 0.5) {
            return text
        }
        val decoded = String(text.toByteArray(Charsets.ISO_8859_1), CP1251)
        if (CYRILLIC.findAll(decoded).count().toDouble() / letters < 0.5) {
            return text
        }
        return decoded
    }
}
