package cheese.nia.player.data.scan

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

class CueTrack(
    val number: Int,
    var file: String?,
    var title: String? = null,
    var performer: String? = null,
    var start: Double = 0.0,
)

class CueSheet(
    val path: File,
    var title: String? = null,
    var performer: String? = null,
    var date: String? = null,
    val files: MutableList<String> = ArrayList(),
    val tracks: MutableList<CueTrack> = ArrayList(),
) {
    val isPerTrack: Boolean
        get() = tracks.groupBy { it.file }.values.all { it.size == 1 && it[0].start < 1.0 }

    fun resolve(audio: List<File>): Map<String, File>? {
        if (files.isEmpty() || tracks.size < 2 || isPerTrack) {
            return null
        }
        val byName = audio.associateBy { it.name.lowercase() }
        val byStem = audio.associateBy { it.nameWithoutExtension.lowercase() }
        val result = HashMap<String, File>()
        for (referenced in files.distinct()) {
            val name = referenced.replace('\\', '/').substringAfterLast('/')
            val stem = name.substringBeforeLast('.')
            val found = byName[name.lowercase()] ?: byStem[stem.lowercase()]
                ?: if (files.distinct().size == 1) byStem[path.nameWithoutExtension.lowercase()] else null
            if (found == null) {
                return null
            }
            result[referenced] = found
        }
        return result
    }

    companion object {
        private val COMMAND = Regex("^\\s*(REM\\s+)?(\\w+)\\s+(.*?)\\s*$")
        private val INDEX = Regex("(\\d+):(\\d{2}):(\\d{2})")

        fun parse(path: File): CueSheet? {
            val text = runCatching { decode(path.readBytes()) }.getOrNull() ?: return null
            val sheet = CueSheet(path)
            var currentFile: String? = null
            var current: CueTrack? = null
            for (line in text.lines()) {
                val match = COMMAND.find(line) ?: continue
                val command = match.groupValues[2].uppercase()
                val argument = match.groupValues[3]
                when (command) {
                    "FILE" -> {
                        val name = if (argument.endsWith('"')) argument else argument.substringBeforeLast(' ')
                        currentFile = unquote(name)
                        sheet.files.add(currentFile)
                    }
                    "TRACK" -> {
                        val number = Regex("\\d+").find(argument)?.value?.toIntOrNull() ?: (sheet.tracks.size + 1)
                        val track = CueTrack(number, currentFile)
                        sheet.tracks.add(track)
                        current = track
                    }
                    "TITLE" -> {
                        val track = current
                        if (track == null) {
                            sheet.title = TextFix.clean(unquote(argument))
                        } else {
                            track.title = TextFix.clean(unquote(argument))
                        }
                    }
                    "PERFORMER" -> {
                        val track = current
                        if (track == null) {
                            sheet.performer = TextFix.clean(unquote(argument))
                        } else {
                            track.performer = TextFix.clean(unquote(argument))
                        }
                    }
                    "DATE" -> {
                        if (current == null) {
                            sheet.date = unquote(argument)
                        }
                    }
                    "INDEX" -> {
                        val track = current
                        val parts = argument.trim().split(Regex("\\s+"))
                        val time = INDEX.find(argument)
                        if (track != null && time != null && parts.firstOrNull()?.toIntOrNull() == 1) {
                            track.file = currentFile
                            val (minutes, seconds, frames) = time.destructured
                            track.start = minutes.toInt() * 60 + seconds.toInt() + frames.toInt() / 75.0
                        }
                    }
                }
            }
            if (sheet.tracks.isEmpty()) {
                return null
            }
            return sheet
        }

        private fun decode(bytes: ByteArray): String {
            val body = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                bytes.copyOfRange(3, bytes.size)
            } else {
                bytes
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(body)).toString()
            } catch (e: CharacterCodingException) {
                String(body, charset("windows-1251"))
            }
        }

        private fun unquote(text: String): String {
            val trimmed = text.trim()
            if (trimmed.length >= 2 && trimmed.startsWith('"')) {
                val end = trimmed.lastIndexOf('"')
                return if (end > 0) trimmed.substring(1, end) else trimmed.substring(1)
            }
            return trimmed
        }
    }
}
