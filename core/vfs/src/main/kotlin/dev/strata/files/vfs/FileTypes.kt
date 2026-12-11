package dev.strata.files.vfs

enum class FileCategory { FOLDER, IMAGE, AUDIO, VIDEO, TEXT, CODE, DOCUMENT, PDF, ARCHIVE, APK, OTHER }

/** Extension-based type detection. Kept in pure Kotlin so icons, filters and search share one table. */
object FileTypes {
    private val table: Map<String, Pair<FileCategory, String>> = buildMap {
        fun reg(cat: FileCategory, mime: String, vararg exts: String) = exts.forEach { put(it, cat to mime) }

        reg(FileCategory.IMAGE, "image/jpeg", "jpg", "jpeg", "jfif")
        reg(FileCategory.IMAGE, "image/png", "png")
        reg(FileCategory.IMAGE, "image/gif", "gif")
        reg(FileCategory.IMAGE, "image/webp", "webp")
        reg(FileCategory.IMAGE, "image/bmp", "bmp")
        reg(FileCategory.IMAGE, "image/heic", "heic", "heif")
        reg(FileCategory.IMAGE, "image/avif", "avif")
        reg(FileCategory.IMAGE, "image/svg+xml", "svg")
        reg(FileCategory.IMAGE, "image/x-icon", "ico")

        reg(FileCategory.AUDIO, "audio/mpeg", "mp3")
        reg(FileCategory.AUDIO, "audio/mp4", "m4a", "aac")
        reg(FileCategory.AUDIO, "audio/ogg", "ogg", "oga", "opus")
        reg(FileCategory.AUDIO, "audio/flac", "flac")
        reg(FileCategory.AUDIO, "audio/x-wav", "wav")
        reg(FileCategory.AUDIO, "audio/amr", "amr")
        reg(FileCategory.AUDIO, "audio/midi", "mid", "midi")
        reg(FileCategory.AUDIO, "audio/x-mpegurl", "m3u", "m3u8")

        reg(FileCategory.VIDEO, "video/mp4", "mp4", "m4v")
        reg(FileCategory.VIDEO, "video/x-matroska", "mkv")
        reg(FileCategory.VIDEO, "video/webm", "webm")
        reg(FileCategory.VIDEO, "video/3gpp", "3gp")
        reg(FileCategory.VIDEO, "video/x-msvideo", "avi")
        reg(FileCategory.VIDEO, "video/quicktime", "mov")
        reg(FileCategory.VIDEO, "video/x-flv", "flv")
        reg(FileCategory.VIDEO, "video/mp2t", "ts")
        reg(FileCategory.VIDEO, "video/x-ms-wmv", "wmv")

        reg(FileCategory.TEXT, "text/plain", "txt", "log", "ini", "cfg", "conf", "properties", "nfo", "srt", "vtt", "csv", "tsv")
        reg(FileCategory.TEXT, "text/markdown", "md", "markdown")
        reg(FileCategory.CODE, "text/x-java", "java")
        reg(FileCategory.CODE, "text/x-kotlin", "kt", "kts")
        reg(FileCategory.CODE, "text/x-c", "c", "h", "cpp", "hpp", "cc")
        reg(FileCategory.CODE, "text/x-python", "py")
        reg(FileCategory.CODE, "text/javascript", "js", "mjs", "ts", "tsx", "jsx")
        reg(FileCategory.CODE, "application/json", "json")
        reg(FileCategory.CODE, "text/xml", "xml")
        reg(FileCategory.CODE, "text/html", "html", "htm")
        reg(FileCategory.CODE, "text/css", "css")
        reg(FileCategory.CODE, "text/x-sh", "sh", "bash")
        reg(FileCategory.CODE, "text/x-yaml", "yml", "yaml")
        reg(FileCategory.CODE, "text/x-toml", "toml")
        reg(FileCategory.CODE, "text/x-sql", "sql")
        reg(FileCategory.CODE, "text/x-go", "go")
        reg(FileCategory.CODE, "text/x-rust", "rs")
        reg(FileCategory.CODE, "text/x-php", "php")
        reg(FileCategory.CODE, "text/x-groovy", "gradle", "groovy")
        reg(FileCategory.CODE, "text/x-csharp", "cs")
        reg(FileCategory.CODE, "text/x-swift", "swift")
        reg(FileCategory.CODE, "text/x-dart", "dart")
        reg(FileCategory.CODE, "text/x-ruby", "rb")
        reg(FileCategory.CODE, "text/x-lua", "lua")
        reg(FileCategory.CODE, "text/x-powershell", "ps1")
        reg(FileCategory.CODE, "text/x-scss", "scss", "less")
        reg(FileCategory.CODE, "text/x-c", "cxx", "hh", "hxx", "ino")
        reg(FileCategory.CODE, "text/x-sh", "zsh")
        reg(FileCategory.CODE, "application/json", "jsonc", "geojson")

        reg(FileCategory.PDF, "application/pdf", "pdf")
        reg(FileCategory.DOCUMENT, "application/msword", "doc")
        reg(FileCategory.DOCUMENT, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx")
        reg(FileCategory.DOCUMENT, "application/vnd.ms-excel", "xls")
        reg(FileCategory.DOCUMENT, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx")
        reg(FileCategory.DOCUMENT, "application/vnd.ms-powerpoint", "ppt")
        reg(FileCategory.DOCUMENT, "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx")
        reg(FileCategory.DOCUMENT, "application/vnd.oasis.opendocument.text", "odt")
        reg(FileCategory.DOCUMENT, "application/vnd.oasis.opendocument.spreadsheet", "ods")
        reg(FileCategory.DOCUMENT, "application/rtf", "rtf")
        reg(FileCategory.DOCUMENT, "application/epub+zip", "epub")

        reg(FileCategory.ARCHIVE, "application/zip", "zip", "zipx", "jar")
        reg(FileCategory.ARCHIVE, "application/x-7z-compressed", "7z")
        reg(FileCategory.ARCHIVE, "application/vnd.rar", "rar")
        reg(FileCategory.ARCHIVE, "application/x-tar", "tar")
        reg(FileCategory.ARCHIVE, "application/gzip", "gz", "tgz")
        reg(FileCategory.ARCHIVE, "application/x-bzip2", "bz2", "tbz2")
        reg(FileCategory.ARCHIVE, "application/x-xz", "xz", "txz")

        reg(FileCategory.APK, "application/vnd.android.package-archive", "apk", "apks", "xapk")
    }

    fun category(entry: VfsEntry): FileCategory =
        if (entry.isDirectory) FileCategory.FOLDER else categoryOf(entry.name)

    fun categoryOf(name: String): FileCategory = table[ext(name)]?.first ?: FileCategory.OTHER

    fun mimeOf(name: String): String = table[ext(name)]?.second ?: "application/octet-stream"

    fun isTextLike(name: String): Boolean = categoryOf(name).let { it == FileCategory.TEXT || it == FileCategory.CODE }

    private fun ext(name: String): String {
        val lower = name.lowercase()
        // Double extensions that matter for archives.
        for (d in listOf("tar.gz", "tar.bz2", "tar.xz")) if (lower.endsWith(".$d")) return d.substringAfter('.')
        return lower.substringAfterLast('.', "")
    }
}
