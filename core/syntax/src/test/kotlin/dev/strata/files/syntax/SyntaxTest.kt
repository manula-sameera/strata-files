package dev.strata.files.syntax

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxTest {
    /** Each token as `kind:text`, in order. */
    private fun spans(file: String, text: String): List<String> {
        val lang = Languages.forFileName(file) ?: error("no language for $file")
        val tokens = lang.lexer.tokenize(text)
        // Ordered and never overlapping: the editor relies on it.
        tokens.zipWithNext().forEach { (a, b) -> assertTrue("$a overlaps $b", a.end <= b.start) }
        tokens.forEach { assertTrue(it.start < it.end && it.end <= text.length) }
        return tokens.map { "${it.kind.name.lowercase()}:${text.substring(it.start, it.end)}" }
    }

    private fun kindsOf(file: String, text: String, kind: TokenKind): List<String> =
        spans(file, text).filter { it.startsWith(kind.name.lowercase() + ":") }.map { it.substringAfter(':') }

    @Test
    fun findsLanguages() {
        assertEquals("Kotlin", Languages.forFileName("Main.kt")?.name)
        assertEquals("Kotlin", Languages.forFileName("build.gradle.kts")?.name)
        assertEquals("Dockerfile", Languages.forFileName("Dockerfile")?.name)
        assertEquals("Dockerfile", Languages.forFileName("Dockerfile.dev")?.name)
        assertEquals("Makefile", Languages.forFileName("Makefile")?.name)
        assertEquals("INI", Languages.forFileName(".env")?.name)
        assertEquals("JSON", Languages.forFileName("DATA.JSON")?.name)
        assertNull(Languages.forFileName("notes.txt"))
        assertNull(Languages.forFileName("README"))
    }

    @Test
    fun kotlin() {
        val code = """
            @Suppress("x")
            data class Point(val x: Int = 0x1F, val y: Double = 1.5e3) // point
            /* block
               comment */
            val s = ""${'"'}raw "quoted" ""${'"'}
            val c = 'a'
        """.trimIndent()
        assertEquals(listOf("@Suppress"), kindsOf("a.kt", code, TokenKind.ANNOTATION))
        assertEquals(listOf("data", "class", "val", "val", "val", "val"), kindsOf("a.kt", code, TokenKind.KEYWORD))
        assertEquals(listOf("Point", "Int", "Double"), kindsOf("a.kt", code, TokenKind.TYPE))
        assertEquals(listOf("0x1F", "1.5e3"), kindsOf("a.kt", code, TokenKind.NUMBER))
        assertEquals(listOf("\"x\"", "\"\"\"raw \"quoted\" \"\"\"", "'a'"), kindsOf("a.kt", code, TokenKind.STRING))
        assertEquals(listOf("// point", "/* block\n   comment */"), kindsOf("a.kt", code, TokenKind.COMMENT))
    }

    @Test
    fun stringsStopAtLineEndAndEscapes() {
        assertEquals(listOf("\"a\\\"b\"", "\"open"), kindsOf("a.java", "x = \"a\\\"b\"; y = \"open\nint z;", TokenKind.STRING))
        assertEquals(listOf("int"), kindsOf("a.java", "x = \"a\\\"b\"; y = \"open\nint z;", TokenKind.TYPE))
    }

    @Test
    fun rustLifetimesAreNotStrings() {
        val code = "fn f<'a>(x: &'a str) -> char { 'z' }"
        assertEquals(listOf("'z'"), kindsOf("a.rs", code, TokenKind.STRING))
        assertEquals(listOf("str", "char"), kindsOf("a.rs", code, TokenKind.TYPE))
    }

    @Test
    fun cPreprocessorAndPython() {
        assertEquals(listOf("#include <stdio.h>"), kindsOf("a.c", "#include <stdio.h>\nint main() { return 0; }", TokenKind.ANNOTATION))
        val py = "def f(x):  # note\n    return \"\"\"doc\n\"\"\" if x else None\n@decorator\nclass A: pass"
        assertEquals(listOf("def", "return", "if", "else", "None", "class", "pass"), kindsOf("a.py", py, TokenKind.KEYWORD))
        assertEquals(listOf("# note"), kindsOf("a.py", py, TokenKind.COMMENT))
        assertEquals(listOf("@decorator"), kindsOf("a.py", py, TokenKind.ANNOTATION))
    }

    @Test
    fun shellVariablesAndHashes() {
        val sh = "echo \"\$HOME\" \${#arr[@]} \$1 # comment\nif [ -f a#b ]; then exit 1; fi"
        assertEquals(listOf("# comment"), kindsOf("a.sh", sh, TokenKind.COMMENT))
        assertEquals(listOf("\${#arr[@]}", "\$1"), kindsOf("a.sh", sh, TokenKind.TYPE))
        assertEquals(listOf("echo", "if", "then", "exit", "fi"), kindsOf("a.sh", sh, TokenKind.KEYWORD))
    }

    @Test
    fun sqlIgnoresCase() {
        val sql = "SELECT name FROM users WHERE id = 3 -- one\n  and Note = 'it''s'"
        assertEquals(listOf("SELECT", "FROM", "WHERE", "and"), kindsOf("q.sql", sql, TokenKind.KEYWORD))
        assertEquals(listOf("-- one"), kindsOf("q.sql", sql, TokenKind.COMMENT))
    }

    @Test
    fun css() {
        val css = "@media screen { a:hover { color: #fff; margin: -2px .5em !important } }"
        assertEquals(listOf("color", "margin"), kindsOf("s.css", css, TokenKind.KEY))
        assertEquals(listOf("#fff", "2px", ".5em"), kindsOf("s.css", css, TokenKind.NUMBER))
        assertEquals(listOf("@media"), kindsOf("s.css", css, TokenKind.ANNOTATION))
    }

    @Test
    fun xmlAndHtml() {
        val xml = "<?xml version=\"1.0\"?>\n<!-- c --><a href='x' n=1 disabled>&amp; <![CDATA[<raw>]]></a><br/>"
        assertEquals(
            listOf(
                "annotation:<?xml version=\"1.0\"?>", "comment:<!-- c -->", "tag:<a", "attribute:href", "string:'x'",
                "attribute:n", "string:1", "attribute:disabled", "tag:>", "number:&amp;", "string:<![CDATA[<raw>]]>",
                "tag:</a", "tag:>", "tag:<br", "tag:/>",
            ),
            spans("a.xml", xml),
        )
        val html = "<script>let x = 1; // hi\n</script><style>p { color: red }</style><p>if</p>"
        assertEquals(listOf("let"), kindsOf("a.html", html, TokenKind.KEYWORD))
        assertEquals(listOf("// hi"), kindsOf("a.html", html, TokenKind.COMMENT))
        assertEquals(listOf("color"), kindsOf("a.html", html, TokenKind.KEY))
        assertEquals(listOf("<script", ">", "</script", ">", "<style", ">", "</style", ">", "<p", ">", "</p", ">"), kindsOf("a.html", html, TokenKind.TAG))
    }

    @Test
    fun json() {
        val json = """{"name": "Strata", "n": -1.5e2, "ok": true, "list": [null, "x\"y"]} // c"""
        assertEquals(
            listOf(
                "key:\"name\"", "string:\"Strata\"", "key:\"n\"", "number:-1.5e2", "key:\"ok\"", "keyword:true",
                "key:\"list\"", "keyword:null", "string:\"x\\\"y\"", "comment:// c",
            ),
            spans("a.json", json),
        )
    }

    @Test
    fun yaml() {
        val yaml = "---\nname: \"app\" # the name\nport: 8080\nlist:\n  - enabled: yes\n  - &anchor value\nurl: http://x#y\n"
        assertEquals(listOf("name", "port", "list", "enabled", "url"), kindsOf("a.yml", yaml, TokenKind.KEY))
        assertEquals(listOf("# the name"), kindsOf("a.yml", yaml, TokenKind.COMMENT))
        assertEquals(listOf("8080"), kindsOf("a.yml", yaml, TokenKind.NUMBER))
        assertEquals(listOf("yes"), kindsOf("a.yml", yaml, TokenKind.KEYWORD))
        assertEquals(listOf("---", "&anchor"), kindsOf("a.yml", yaml, TokenKind.ANNOTATION))
    }

    @Test
    fun iniAndToml() {
        val ini = "; comment\n[server]\nhost = example.org ; trailing\nport=21\nsecure: true\n# hash"
        assertEquals(
            listOf("comment:; comment", "heading:[server]", "key:host", "comment:; trailing", "key:port", "number:21", "key:secure", "keyword:true", "comment:# hash"),
            spans("a.ini", ini),
        )
    }

    @Test
    fun markdown() {
        val md = "# Title\nSome `code` and [link](http://x) **bold**\n> quote\n- item\n1. first\n```kotlin\nval x = 1\n```\n"
        assertEquals(
            listOf(
                "heading:# Title", "string:`code`", "attribute:(http://x)", "keyword:**", "keyword:**", "comment:> quote",
                "keyword:-", "keyword:1.", "string:```kotlin\nval x = 1\n```",
            ),
            spans("a.md", md),
        )
    }

    @Test
    fun bigInputIsLinear() {
        val line = "val x = \"text\" + 42 // c\n"
        val big = buildString { repeat(20_000) { append(line) } }
        val start = System.nanoTime()
        val tokens = Languages.forFileName("a.kt")!!.lexer.tokenize(big)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(80_000, tokens.size)
        assertTrue("took $ms ms", ms < 2_000)
    }
}
