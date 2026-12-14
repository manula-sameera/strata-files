package dev.strata.files.rename

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class NameCase { KEEP, LOWER, UPPER, TITLE, SENTENCE }

sealed interface ExtensionRule {
    data object Keep : ExtensionRule
    data object Lowercase : ExtensionRule
    data object Remove : ExtensionRule
    /** New extension without the dot; blank means remove. */
    data class Replace(val extension: String) : ExtensionRule
}

/**
 * What a batch rename does to each name, applied in this order:
 * 1. [template] builds the base name (the name without its extension) from fields,
 * 2. [find] is replaced by [replace] in it (plain text or a regular expression),
 * 3. [case] changes its letter case,
 * 4. [extension] decides the extension that is added back.
 *
 * Template fields: `{name}` (old base name), `{ext}` (old extension), `{parent}` (folder name),
 * `{n}` or `{n:3}` (counter, zero-padded to 3 digits), `{date}` / `{date:yyyyMMdd}` (modified),
 * `{taken}` / `{taken:HHmm}` (date taken, or modified when unknown). `{{` and `}}` are literal braces.
 * Folders have no extension: their whole name is `{name}`.
 */
data class RenameRules(
    val template: String = "{name}",
    val find: String = "",
    val replace: String = "",
    val regex: Boolean = false,
    val ignoreCase: Boolean = true,
    val case: NameCase = NameCase.KEEP,
    val extension: ExtensionRule = ExtensionRule.Keep,
    val counterStart: Long = 1,
    val counterStep: Long = 1,
    /** Minimum counter digits when `{n}` has no width of its own. */
    val counterPadding: Int = 1,
    /** Restart the counter in each folder (useful for renames across search results). */
    val counterPerFolder: Boolean = false,
    val datePattern: String = "yyyy-MM-dd",
    val timeZone: TimeZone = TimeZone.getDefault(),
)

class RenameRuleException(message: String) : Exception(message)

/** One parsed piece of a template. */
internal sealed interface Piece {
    data class Text(val text: String) : Piece
    data class Field(val name: String, val arg: String?) : Piece
}

internal object Template {
    private val FIELDS = setOf("name", "ext", "parent", "n", "date", "taken")

    fun parse(template: String): List<Piece> {
        val out = mutableListOf<Piece>()
        val text = StringBuilder()
        var i = 0
        while (i < template.length) {
            val c = template[i]
            when {
                c == '{' && template.startsWith("{{", i) -> { text.append('{'); i += 2 }
                c == '}' && template.startsWith("}}", i) -> { text.append('}'); i += 2 }
                c == '{' -> {
                    val end = template.indexOf('}', i)
                    if (end < 0) throw RenameRuleException("A { has no closing }")
                    val body = template.substring(i + 1, end)
                    val name = body.substringBefore(':').trim().lowercase(Locale.ROOT)
                    val arg = if (':' in body) body.substringAfter(':') else null
                    if (name !in FIELDS) throw RenameRuleException("Unknown field {$body}")
                    if (name == "n" && arg != null && arg.toIntOrNull()?.takeIf { it in 1..12 } == null) {
                        throw RenameRuleException("Counter width must be 1 to 12")
                    }
                    if ((name == "date" || name == "taken") && arg != null) {
                        try { SimpleDateFormat(arg, Locale.ROOT) } catch (e: IllegalArgumentException) {
                            throw RenameRuleException("Bad date pattern: $arg")
                        }
                    }
                    if (text.isNotEmpty()) { out += Piece.Text(text.toString()); text.setLength(0) }
                    out += Piece.Field(name, arg)
                    i = end + 1
                }
                c == '}' -> throw RenameRuleException("A } has no opening {")
                else -> { text.append(c); i++ }
            }
        }
        if (text.isNotEmpty()) out += Piece.Text(text.toString())
        return out
    }
}

internal fun splitName(name: String, isDirectory: Boolean): Pair<String, String> {
    if (isDirectory) return name to ""
    val dot = name.lastIndexOf('.')
    // ".bashrc" is all name; "archive." has an empty extension.
    return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot + 1)
}

/** Builds new names from [rules]; one instance per batch so the counter runs across it. */
internal class NameBuilder(private val rules: RenameRules) {
    private val pieces = Template.parse(rules.template)
    private val findRegex: Regex? = when {
        rules.find.isEmpty() -> null
        rules.regex -> try {
            Regex(rules.find, if (rules.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        } catch (e: Exception) {
            throw RenameRuleException("Bad regular expression: ${e.message?.lineSequence()?.firstOrNull() ?: rules.find}")
        }
        else -> Regex(Regex.escape(rules.find), if (rules.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
    }
    private val formats = HashMap<String, SimpleDateFormat>()

    fun build(item: RenameItem, counter: Long): String {
        val (base, ext) = splitName(item.entry.name, item.entry.isDirectory)
        val sb = StringBuilder()
        for (p in pieces) when (p) {
            is Piece.Text -> sb.append(p.text)
            is Piece.Field -> sb.append(field(p, item, base, ext, counter))
        }
        var newBase = sb.toString()
        findRegex?.let { re ->
            newBase = if (rules.regex) {
                try { re.replace(newBase, rules.replace) } catch (e: Exception) {
                    throw RenameRuleException("Bad replacement: ${e.message ?: rules.replace}")
                }
            } else {
                re.replace(newBase, Regex.escapeReplacement(rules.replace))
            }
        }
        newBase = applyCase(newBase, rules.case)
        if (item.entry.isDirectory) return newBase
        val newExt = when (val r = rules.extension) {
            ExtensionRule.Keep -> ext
            ExtensionRule.Lowercase -> ext.lowercase(Locale.ROOT)
            ExtensionRule.Remove -> ""
            is ExtensionRule.Replace -> r.extension.trim().removePrefix(".")
        }
        val hadDot = item.entry.name.lastIndexOf('.') > 0
        return when {
            newExt.isNotEmpty() -> "$newBase.$newExt"
            hadDot && (rules.extension == ExtensionRule.Keep || rules.extension == ExtensionRule.Lowercase) -> "$newBase." // "archive." keeps its dot
            else -> newBase
        }
    }

    private fun field(p: Piece.Field, item: RenameItem, base: String, ext: String, counter: Long): String = when (p.name) {
        "name" -> base
        "ext" -> ext
        "parent" -> item.entry.path.parent?.name.orEmpty()
        "n" -> {
            val width = p.arg?.toInt() ?: rules.counterPadding
            val digits = kotlin.math.abs(counter).toString().padStart(width, '0')
            if (counter < 0) "-$digits" else digits
        }
        "date" -> format(p.arg, item.entry.lastModified)
        "taken" -> format(p.arg, item.taken ?: item.entry.lastModified)
        else -> ""
    }

    private fun format(pattern: String?, millis: Long): String {
        val key = pattern ?: rules.datePattern
        val f = formats.getOrPut(key) {
            try { SimpleDateFormat(key, Locale.ROOT) } catch (e: IllegalArgumentException) {
                throw RenameRuleException("Bad date pattern: $key")
            }.apply { timeZone = rules.timeZone }
        }
        // Times like 12:30 would put ':' in names, which shared storage refuses; validation reports it.
        return f.format(Date(millis))
    }

    companion object {
        fun applyCase(s: String, case: NameCase): String = when (case) {
            NameCase.KEEP -> s
            NameCase.LOWER -> s.lowercase(Locale.ROOT)
            NameCase.UPPER -> s.uppercase(Locale.ROOT)
            NameCase.SENTENCE -> s.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
            NameCase.TITLE -> buildString {
                var start = true
                for (ch in s) {
                    append(if (start) ch.titlecase(Locale.ROOT) else ch.lowercase(Locale.ROOT))
                    start = !ch.isLetterOrDigit() && ch != '\''
                }
            }
        }
    }
}
