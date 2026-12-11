package dev.strata.files.syntax

class Language(val name: String, val extensions: Set<String>, val lexer: Lexer, val fileNames: Set<String> = emptySet())

/** The languages the editor highlights, found by file extension or by well-known file names. */
object Languages {
    private fun words(s: String) = s.trim().split(Regex("\\s+")).toSet()

    private val C_FAMILY_TYPES = words("void bool char short int long float double signed unsigned size_t auto")

    private val KOTLIN = CodeSpec(
        keywords = words(
            """as break class continue do else for fun if in interface is object package return super this throw try
            typealias typeof val var when while by catch constructor delegate dynamic field file finally get import init
            param property receiver set setparam where actual abstract annotation companion const crossinline data enum
            expect external final infix inline inner internal lateinit noinline open operator out override private
            protected public reified sealed suspend tailrec vararg value""",
        ),
        strings = listOf(StringRule("\"\"\"", multiline = true, escape = null), StringRule("\""), StringRule("'", shortOnly = true)),
        annotationPrefix = '@',
        capitalizedTypes = true,
    )

    private val JAVA = CodeSpec(
        keywords = words(
            """abstract assert break case catch class const continue default do else enum extends final finally for goto if
            implements import instanceof interface native new package private protected public return static strictfp
            super switch synchronized this throw throws transient try volatile while var record sealed permits yield non-sealed""",
        ),
        types = words("boolean byte char short int long float double void"),
        strings = listOf(StringRule("\"\"\"", multiline = true), StringRule("\""), StringRule("'")),
        annotationPrefix = '@',
        capitalizedTypes = true,
    )

    private val GROOVY = JAVA.copy(
        keywords = JAVA.keywords + words("def in as trait it"),
        strings = listOf(StringRule("'''", multiline = true), StringRule("\"\"\"", multiline = true), StringRule("\""), StringRule("'")),
    )

    private val C = CodeSpec(
        keywords = words(
            """break case const continue default do else enum extern for goto if inline register restrict return sizeof
            static struct switch typedef union volatile while class namespace template typename public private protected
            virtual override final new delete this throw try catch using operator friend explicit constexpr noexcept
            static_cast dynamic_cast reinterpret_cast const_cast nullptr decltype mutable""",
        ),
        types = C_FAMILY_TYPES + words("int8_t int16_t int32_t int64_t uint8_t uint16_t uint32_t uint64_t wchar_t std string"),
        literals = words("true false NULL nullptr"),
        preprocessor = true,
    )

    private val CSHARP = CodeSpec(
        keywords = words(
            """abstract as base break case catch checked class const continue default delegate do else enum event explicit
            extern finally fixed for foreach goto if implicit in interface internal is lock namespace new operator out
            override params private protected public readonly ref return sealed sizeof stackalloc static struct switch this
            throw try typeof unchecked unsafe using virtual volatile while var async await get set init record where yield""",
        ),
        types = words("bool byte sbyte char decimal double float int uint long ulong object short ushort string void dynamic"),
        strings = listOf(StringRule("@\"", escape = null, multiline = true), StringRule("\""), StringRule("'")),
        preprocessor = true,
        capitalizedTypes = true,
    )

    private val JAVASCRIPT = CodeSpec(
        keywords = words(
            """async await break case catch class const continue debugger default delete do else export extends finally for
            from function get if import in instanceof let new of return set static super switch this throw try typeof var
            void while with yield""",
        ),
        literals = words("true false null undefined NaN Infinity"),
        strings = listOf(StringRule("`", multiline = true), StringRule("\""), StringRule("'")),
        annotationPrefix = '@',
    )

    private val TYPESCRIPT = JAVASCRIPT.copy(
        keywords = JAVASCRIPT.keywords + words(
            "abstract as declare enum implements interface keyof namespace private protected public readonly type infer is satisfies",
        ),
        types = words("any boolean never number object string symbol unknown bigint void"),
        capitalizedTypes = true,
    )

    private val GO = CodeSpec(
        keywords = words(
            """break case chan const continue default defer else fallthrough for func go goto if import interface map package
            range return select struct switch type var""",
        ),
        types = words("bool byte complex64 complex128 error float32 float64 int int8 int16 int32 int64 rune string uint uint8 uint16 uint32 uint64 uintptr any"),
        literals = words("true false nil iota"),
        strings = listOf(StringRule("`", escape = null, multiline = true), StringRule("\""), StringRule("'")),
    )

    private val RUST = CodeSpec(
        keywords = words(
            """as async await break const continue crate dyn else enum extern fn for if impl in let loop match mod move mut
            pub ref return self Self static struct super trait type unsafe use where while macro_rules""",
        ),
        types = words("bool char f32 f64 i8 i16 i32 i64 i128 isize str u8 u16 u32 u64 u128 usize String Vec Option Result Box"),
        literals = words("true false None Some Ok Err"),
        strings = listOf(StringRule("\""), StringRule("'", shortOnly = true)),
        preprocessor = false,
        capitalizedTypes = true,
    )

    private val SWIFT = CodeSpec(
        keywords = words(
            """associatedtype class deinit enum extension fileprivate func import init inout internal let open operator private
            protocol public rethrows static struct subscript typealias var break case continue default defer do else
            fallthrough for guard if in repeat return switch where while as catch is super self Self throw throws try async
            await some any final override mutating lazy weak unowned""",
        ),
        literals = words("true false nil"),
        strings = listOf(StringRule("\"\"\"", multiline = true), StringRule("\"")),
        annotationPrefix = '@',
        capitalizedTypes = true,
    )

    private val DART = CodeSpec(
        keywords = words(
            """abstract as assert async await break case catch class const continue covariant default deferred do dynamic else
            enum export extends extension external factory final finally for get hide if implements import in interface is
            late library mixin new on operator part required rethrow return sealed set show static super switch sync this
            throw try typedef var void while with yield base""",
        ),
        types = words("int double num bool String List Map Set Future Stream Object dynamic"),
        strings = listOf(StringRule("'''", multiline = true), StringRule("\"\"\"", multiline = true), StringRule("\""), StringRule("'")),
        annotationPrefix = '@',
        capitalizedTypes = true,
    )

    private val PYTHON = CodeSpec(
        keywords = words(
            """and as assert async await break class continue def del elif else except finally for from global if import in
            is lambda nonlocal not or pass raise return try while with yield match case self""",
        ),
        literals = words("True False None"),
        types = words("int float str bool list dict set tuple bytes object type"),
        lineComments = listOf("#"),
        blockComments = emptyList(),
        strings = listOf(StringRule("\"\"\"", multiline = true), StringRule("'''", multiline = true), StringRule("\""), StringRule("'")),
        annotationPrefix = '@',
    )

    private val RUBY = CodeSpec(
        keywords = words(
            """alias and begin break case class def defined? do else elsif end ensure for if in module next not or redo rescue
            retry return self super then undef unless until when while yield require attr_accessor attr_reader puts""",
        ),
        literals = words("true false nil"),
        lineComments = listOf("#"),
        blockComments = listOf("=begin" to "=end"),
        capitalizedTypes = true,
    )

    private val PHP = CodeSpec(
        keywords = words(
            """abstract and array as break callable case catch class clone const continue declare default do echo else elseif
            empty enddeclare endfor endforeach endif endswitch endwhile extends final finally fn for foreach function global
            goto if implements include include_once instanceof insteadof interface isset list match namespace new or print
            private protected public readonly require require_once return static switch throw trait try unset use var while
            xor yield""",
        ),
        literals = words("true false null TRUE FALSE NULL"),
        lineComments = listOf("//", "#"),
        variables = true,
        ignoreCase = false,
    )

    private val SHELL = CodeSpec(
        keywords = words(
            """if then else elif fi case esac for select while until do done in function time return exit break continue local
            export readonly declare unset shift source alias echo printf read cd test eval exec set trap""",
        ),
        literals = emptySet(),
        lineComments = listOf("#"),
        blockComments = emptyList(),
        strings = listOf(StringRule("\"", multiline = true), StringRule("'", escape = null, multiline = true)),
        variables = true,
    )

    private val POWERSHELL = CodeSpec(
        keywords = words(
            """begin break catch class continue data define do dynamicparam else elseif end enum exit filter finally for foreach
            from function hidden if in param process return static switch throw trap try until using var while""",
        ),
        literals = words("\$true \$false \$null"),
        lineComments = listOf("#"),
        blockComments = listOf("<#" to "#>"),
        strings = listOf(StringRule("\"", escape = '`', multiline = true), StringRule("'", escape = null, multiline = true)),
        variables = true,
        ignoreCase = true,
    )

    private val SQL = CodeSpec(
        keywords = words(
            """select from where and or not insert into values update set delete create table view index drop alter add column
            primary key foreign references join inner left right outer full cross on as group by order having limit offset
            union all distinct case when then else end is null like in between exists default constraint unique check
            begin commit rollback transaction with recursive returning if replace trigger database schema asc desc""",
        ),
        types = words("int integer bigint smallint real double float numeric decimal char varchar text blob boolean date time timestamp"),
        literals = words("true false null"),
        lineComments = listOf("--"),
        strings = listOf(StringRule("'", escape = null), StringRule("\"", escape = null), StringRule("`", escape = null)),
        ignoreCase = true,
    )

    private val LUA = CodeSpec(
        keywords = words("and break do else elseif end for function goto if in local not or repeat return then until while"),
        literals = words("true false nil"),
        lineComments = listOf("--"),
        blockComments = listOf("--[[" to "]]"),
        strings = listOf(StringRule("[[", "]]", escape = null, multiline = true), StringRule("\""), StringRule("'")),
    )

    private val CSS = CodeSpec(
        keywords = words("!important important inherit initial unset auto none and not only"),
        literals = emptySet(),
        lineComments = emptyList(),
        annotationPrefix = '@',
        css = true,
    )

    private val SCSS = CSS.copy(lineComments = listOf("//"), variables = true)

    private val DOCKERFILE = CodeSpec(
        keywords = words("FROM AS RUN CMD LABEL EXPOSE ENV ADD COPY ENTRYPOINT VOLUME USER WORKDIR ARG ONBUILD STOPSIGNAL HEALTHCHECK SHELL MAINTAINER"),
        literals = emptySet(),
        lineComments = listOf("#"),
        blockComments = emptyList(),
        variables = true,
        ignoreCase = true,
    )

    private val MAKEFILE = SHELL.copy(keywords = SHELL.keywords + words("ifeq ifneq ifdef ifndef endif include override define endef .PHONY"))

    internal val JAVASCRIPT_LEXER = CodeLexer(JAVASCRIPT)
    internal val CSS_LEXER = CodeLexer(CSS)

    val all: List<Language> = listOf(
        Language("Kotlin", setOf("kt", "kts"), CodeLexer(KOTLIN)),
        Language("Java", setOf("java"), CodeLexer(JAVA)),
        Language("Groovy", setOf("groovy", "gradle"), CodeLexer(GROOVY)),
        Language("C/C++", setOf("c", "h", "cpp", "cc", "cxx", "hpp", "hh", "hxx", "ino", "m", "mm"), CodeLexer(C)),
        Language("C#", setOf("cs"), CodeLexer(CSHARP)),
        Language("JavaScript", setOf("js", "mjs", "cjs", "jsx"), JAVASCRIPT_LEXER),
        Language("TypeScript", setOf("ts", "tsx", "mts", "cts"), CodeLexer(TYPESCRIPT)),
        Language("Go", setOf("go"), CodeLexer(GO)),
        Language("Rust", setOf("rs"), CodeLexer(RUST)),
        Language("Swift", setOf("swift"), CodeLexer(SWIFT)),
        Language("Dart", setOf("dart"), CodeLexer(DART)),
        Language("Python", setOf("py", "pyw", "pyi"), CodeLexer(PYTHON)),
        Language("Ruby", setOf("rb", "rake", "gemspec"), CodeLexer(RUBY), fileNames = setOf("Gemfile", "Rakefile")),
        Language("PHP", setOf("php"), CodeLexer(PHP)),
        Language("Shell", setOf("sh", "bash", "zsh", "ksh"), CodeLexer(SHELL), fileNames = setOf(".bashrc", ".zshrc", ".profile", ".bash_profile")),
        Language("PowerShell", setOf("ps1", "psm1", "psd1"), CodeLexer(POWERSHELL)),
        Language("SQL", setOf("sql"), CodeLexer(SQL)),
        Language("Lua", setOf("lua"), CodeLexer(LUA)),
        Language("CSS", setOf("css"), CSS_LEXER),
        Language("SCSS", setOf("scss", "less"), CodeLexer(SCSS)),
        Language("HTML", setOf("html", "htm", "xhtml", "vue"), MarkupLexer(html = true)),
        Language("XML", setOf("xml", "svg", "xsd", "xsl", "xslt", "plist", "rss", "atom", "kml", "gpx", "csproj", "iml", "xaml"), MarkupLexer(html = false)),
        Language("JSON", setOf("json", "jsonc", "json5", "geojson", "webmanifest", "har", "ipynb"), JsonLexer),
        Language("YAML", setOf("yml", "yaml"), YamlLexer),
        Language("INI", setOf("ini", "cfg", "conf", "properties", "toml", "env", "editorconfig", "gitconfig", "desktop", "inf", "reg"), IniLexer,
            fileNames = setOf(".env", ".gitconfig", ".editorconfig", ".npmrc", ".gitattributes", ".gitignore")),
        Language("Markdown", setOf("md", "markdown", "mdown", "mkd"), MarkdownLexer),
        Language("Dockerfile", setOf("dockerfile"), CodeLexer(DOCKERFILE), fileNames = setOf("Dockerfile", "Containerfile")),
        Language("Makefile", setOf("mk", "mak"), CodeLexer(MAKEFILE), fileNames = setOf("Makefile", "makefile", "GNUmakefile")),
    )

    private val byExtension = all.flatMap { l -> l.extensions.map { it to l } }.toMap()
    private val byFileName = all.flatMap { l -> l.fileNames.map { it to l } }.toMap()

    /** The language of a file name, or null for plain text. */
    fun forFileName(name: String): Language? {
        byFileName[name]?.let { return it }
        if (name.startsWith("Dockerfile")) return byExtension["dockerfile"]
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext.isEmpty()) null else byExtension[ext]
    }
}
