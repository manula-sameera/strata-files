package dev.strata.files.syntax

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CsvMarkdownTest {
    @Test fun csvQuotesNewlinesAndLineEndings() {
        val t = Csv.parse("﻿name,note\r\n\"Smith, J\",\"said \"\"hi\"\"\nthen left\"\r\nx,\n,y\n")
        assertEquals(
            listOf(listOf("name", "note"), listOf("Smith, J", "said \"hi\"\nthen left"), listOf("x", ""), listOf("", "y")),
            t.rows,
        )
        assertEquals(2, t.columns)
        assertEquals(listOf(listOf("a", "b"), listOf("c")), Csv.parse("a,b\rc", ',').rows)
        assertEquals(listOf(listOf("")), Csv.parse("\"\"", ',').rows)
        assertEquals(listOf(listOf("a\"b")), Csv.parse("a\"b", ',').rows)
    }

    @Test fun csvSniffsTheDelimiter() {
        assertEquals('\t', Csv.sniff("a,b\tc", "data.tsv"))
        assertEquals(';', Csv.sniff("a;b;c\n1,5;2;3\n"))
        assertEquals(',', Csv.sniff("a,b,c\n1,2,3\n"))
        assertEquals('\t', Csv.sniff("a\tb\n1\t2\n"))
        assertEquals(',', Csv.sniff("just one column\nhere\n"))
        assertEquals(',', Csv.sniff("\"x;y\",z\n\"p;q\",r\n"))
    }

    @Test fun csvStopsAtMaxRows() {
        val t = Csv.parse("1\n2\n3\n4\n", ',', maxRows = 2)
        assertEquals(listOf(listOf("1"), listOf("2")), t.rows)
        assertTrue(t.truncated)
    }

    @Test fun markdownBlocks() {
        val doc = Markdown.parse(
            """
            # Title #
            Sub
            ---
            Text with **bold** and *it* and `co*de` and ~~gone~~.
            line two

            > quoted **x**
            > more

            - one
            - [x] done
              still done
                - nested
            3. three
            4) four

            ```kotlin
            val x = 1
            ```

                indented

            | a | b \| c |
            |---|:--:|
            | 1 | 2 |

            ***
            """.trimIndent(),
        )
        val kinds = doc.map { it::class.simpleName }
        assertEquals(listOf("Heading", "Heading", "Paragraph", "Quote", "ListBlock", "ListBlock", "Code", "Code", "Table", "Rule"), kinds)
        assertEquals(MdBlock.Heading(1, listOf(MdRun("Title"))), doc[0])
        assertEquals(2, (doc[1] as MdBlock.Heading).level)
        val para = (doc[2] as MdBlock.Paragraph).runs
        assertTrue(MdRun("bold", bold = true) in para)
        assertTrue(MdRun("it", italic = true) in para)
        assertTrue(MdRun("co*de", code = true) in para)
        assertTrue(MdRun("gone", strike = true) in para)
        assertTrue(para.joinToString("") { it.text }.contains("\nline two"))
        val list = doc[4] as MdBlock.ListBlock
        assertEquals(listOf(null, true, null), list.items.map { it.checked })
        assertEquals("done still done", list.items[1].runs.joinToString("") { it.text })
        assertEquals(2, list.items[2].depth)
        val ordered = doc[5] as MdBlock.ListBlock
        assertTrue(ordered.ordered)
        assertEquals(3, ordered.start)
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), doc[6])
        assertEquals(MdBlock.Code("", "indented"), doc[7])
        val table = doc[8] as MdBlock.Table
        assertEquals(listOf("a", "b | c"), table.header.map { c -> c.joinToString("") { it.text } })
        assertEquals(1, table.rows.size)
    }

    @Test fun markdownInlineEdges() {
        assertEquals(listOf(MdRun("snake_case_name")), Markdown.inline("snake_case_name"))
        assertEquals(listOf(MdRun("2 * 3 * 4")), Markdown.inline("2 * 3 * 4"))
        assertEquals(listOf(MdRun("docs", link = "https://x.org/a"), MdRun(" and "), MdRun("https://y.org", link = "https://y.org")),
            Markdown.inline("[docs](https://x.org/a \"t\") and <https://y.org>"))
        assertEquals(listOf(MdRun("bold ", bold = true), MdRun("link", bold = true, link = "u")), Markdown.inline("**bold [link](u)**"))
        assertEquals(listOf(MdRun("*not*")), Markdown.inline("\\*not\\*"))
        assertEquals(listOf(MdRun("<b>html</b>")), Markdown.inline("<b>html</b>"))
        assertEquals(listOf(MdRun("[x] (y")), Markdown.inline("[x] (y"))
    }
}
