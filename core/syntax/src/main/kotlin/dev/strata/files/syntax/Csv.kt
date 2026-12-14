package dev.strata.files.syntax

/** A parsed delimited text file. [rows] keep their own length; [columns] is the widest row. */
data class CsvTable(val rows: List<List<String>>, val delimiter: Char, val truncated: Boolean = false) {
    val columns: Int get() = rows.maxOfOrNull { it.size } ?: 0
}

/** RFC 4180 CSV (and TSV, semicolon, pipe) reading for the table viewer. */
object Csv {
    private val CANDIDATES = charArrayOf(',', '\t', ';', '|')

    /** The delimiter for [name] (`.tsv` is tab) or, failing that, the one that splits the first lines most evenly. */
    fun sniff(text: String, name: String = ""): Char {
        if (name.endsWith(".tsv", ignoreCase = true) || name.endsWith(".tab", ignoreCase = true)) return '\t'
        val sample = text.lineSequence().filter { it.isNotBlank() }.take(20).toList()
        if (sample.isEmpty()) return ','
        // Most fields per line with the same count on every sampled line wins; ties go to the comma.
        return CANDIDATES.maxByOrNull { d ->
            val counts = sample.map { line -> countOutsideQuotes(line, d) }
            if (counts.distinct().size == 1) counts[0] * 1000 else counts.minOrNull() ?: 0
        }?.takeIf { d -> sample.any { countOutsideQuotes(it, d) > 0 } } ?: ','
    }

    private fun countOutsideQuotes(line: String, d: Char): Int {
        var n = 0
        var quoted = false
        for (c in line) {
            if (c == '"') quoted = !quoted else if (c == d && !quoted) n++
        }
        return n
    }

    /**
     * Parses [text]: quoted fields may hold delimiters, `""` for a quote and line breaks; CRLF, LF and CR all end a
     * row; a trailing empty line is not a row. Stops after [maxRows] rows and sets [CsvTable.truncated].
     */
    fun parse(text: String, delimiter: Char = sniff(text), maxRows: Int = Int.MAX_VALUE): CsvTable {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var fieldStarted = false
        var i = if (text.startsWith('﻿')) 1 else 0
        fun endField() { row.add(field.toString()); field.setLength(0); fieldStarted = false }
        fun endRow() { endField(); rows.add(row); row = ArrayList() }
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i++ } else quoted = false
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> if (!fieldStarted && field.isEmpty()) { quoted = true; fieldStarted = true } else field.append(c)
                    delimiter -> endField()
                    '\r', '\n' -> {
                        if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                        endRow()
                        if (rows.size >= maxRows) return CsvTable(rows, delimiter, truncated = i + 1 < text.length)
                    }
                    else -> { field.append(c); fieldStarted = true }
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty() || quoted || fieldStarted) endRow()
        return CsvTable(rows, delimiter)
    }
}
