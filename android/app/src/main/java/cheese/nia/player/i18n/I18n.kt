package cheese.nia.player.i18n

import androidx.compose.runtime.mutableStateOf
import java.util.Locale

enum class Lang(val code: String, val nativeName: String) {
    RU("ru", "Русский"),
    EN("en", "English"),
    ES("es", "Español"),
    KY("ky", "Кыргызча");

    fun pluralForm(count: Long): Int = when (this) {
        RU -> {
            val mod10 = count % 10
            val mod100 = count % 100
            if (mod10 == 1L && mod100 != 11L) {
                0
            } else if (mod10 in 2..4 && mod100 !in 12..14) {
                1
            } else {
                2
            }
        }
        EN, ES -> if (count == 1L) 0 else 1
        KY -> 0
    }

    companion object {
        fun fromCode(code: String?): Lang? {
            val lower = code.orEmpty().trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { lower == it.code || lower.startsWith("${it.code}-") || lower.startsWith("${it.code}_") }
        }
    }
}

/**
 * Interface translations from the shared i18n/strings.tsv catalog: the Russian text is the key.
 * The current language is Compose state, so composables re-read their strings when it changes.
 */
object I18n {
    private val current = mutableStateOf(systemLanguage())
    private val columns: List<Map<String, String>>
    private val templates: List<String>

    init {
        val maps = List(Lang.entries.size) { HashMap<String, String>() }
        val found = ArrayList<String>()
        val text = I18n::class.java.getResourceAsStream("/strings.tsv")?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        for (line in text.lineSequence().drop(1)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue
            }
            val fields = line.split('\t').map(::unescape)
            val key = fields[0]
            for (index in Lang.entries.indices) {
                val value = fields.getOrNull(index + 1).orEmpty()
                if (value.isNotEmpty()) {
                    maps[index][key] = value
                }
            }
            if (key.contains("{}") && key.replace("{}", "").length >= 6) {
                found.add(key)
            }
        }
        columns = maps
        templates = found.sortedByDescending { it.replace("{}", "").length }
    }

    val language: Lang get() = current.value

    fun systemLanguage(): Lang = Lang.fromCode(Locale.getDefault().toLanguageTag()) ?: Lang.EN

    /** Applies the saved setting: a language code, or empty for the system language. */
    fun apply(setting: String) {
        current.value = Lang.fromCode(setting) ?: systemLanguage()
    }

    internal fun lookup(key: String): String = columns[current.value.ordinal][key] ?: key

    internal fun fill(text: String, values: List<Any?>): String {
        val out = StringBuilder()
        var at = 0
        var start = 0
        while (true) {
            val slot = text.indexOf("{}", start)
            if (slot < 0) {
                break
            }
            out.append(text, start, slot).append(values.getOrNull(at++)?.toString().orEmpty())
            start = slot + 2
        }
        return out.append(text, start, text.length).toString()
    }

    internal fun message(message: String): String {
        val column = columns[current.value.ordinal]
        column[message]?.let { return it.substringBefore('|') }
        if (current.value == Lang.RU) {
            return message
        }
        for (key in templates) {
            val values = matchTemplate(key, message) ?: continue
            val text = column[key] ?: continue
            return fill(text, values.map(::message))
        }
        return message
    }

    private fun matchTemplate(key: String, message: String): List<String>? {
        val parts = key.split("{}")
        if (!message.startsWith(parts.first()) || !message.endsWith(parts.last()) || message.length < parts.first().length + parts.last().length) {
            return null
        }
        var rest = message.substring(parts.first().length, message.length - parts.last().length)
        val values = ArrayList<String>()
        for (part in parts.subList(1, parts.size - 1)) {
            val at = rest.indexOf(part)
            if (at < 0) {
                return null
            }
            values.add(rest.substring(0, at))
            rest = rest.substring(at + part.length)
        }
        values.add(rest)
        return if (values.any { it.isEmpty() }) null else values
    }

    private fun unescape(field: String): String = field.replace("\\n", "\n").replace("\\t", "\t")
}

/** Translates a fixed interface string; the Russian text is the key. */
fun tr(key: String): String = I18n.lookup(key).substringBefore('|')

/** Translates a template and fills its `{}` slots in order. */
fun trf(key: String, vararg values: Any?): String = I18n.fill(tr(key), values.toList())

/** Translates a counted phrase: the catalog holds `|`-separated plural forms. */
fun trn(key: String, count: Number): String {
    val forms = I18n.lookup(key).split('|')
    val form = forms[I18n.language.pluralForm(count.toLong()).coerceAtMost(forms.size - 1)]
    return I18n.fill(form, listOf(count))
}

/** Translates a message produced by the server, matching catalog templates when it carries values. */
fun trm(message: String?): String = if (message.isNullOrEmpty()) "" else I18n.message(message)
