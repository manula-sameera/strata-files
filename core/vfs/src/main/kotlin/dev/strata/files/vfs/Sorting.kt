package dev.strata.files.vfs

enum class SortKey { NAME, SIZE, DATE, TYPE }

data class SortOrder(
    val key: SortKey = SortKey.NAME,
    val descending: Boolean = false,
    val foldersFirst: Boolean = true,
)

private val naturalName: Comparator<VfsEntry> = Comparator { a, b -> naturalCompare(a.name, b.name) }

fun List<VfsEntry>.sortedBy(order: SortOrder): List<VfsEntry> {
    val byKey: Comparator<VfsEntry> = when (order.key) {
        SortKey.NAME -> naturalName
        SortKey.SIZE -> compareBy<VfsEntry> { it.size }.then(naturalName)
        SortKey.DATE -> compareBy<VfsEntry> { it.lastModified }.then(naturalName)
        SortKey.TYPE -> compareBy<VfsEntry> { it.extension }.then(naturalName)
    }
    val directed = if (order.descending) byKey.reversed() else byKey
    val full = if (order.foldersFirst) compareBy<VfsEntry> { !it.isDirectory }.then(directed) else directed
    return sortedWith(full)
}

/** Case-insensitive compare that orders "file2" before "file10". */
fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            val si = i
            val sj = j
            while (i < a.length && a[i].isDigit()) i++
            while (j < b.length && b[j].isDigit()) j++
            val na = a.substring(si, i).trimStart('0')
            val nb = b.substring(sj, j).trimStart('0')
            if (na.length != nb.length) return na.length - nb.length
            val c = na.compareTo(nb)
            if (c != 0) return c
        } else {
            val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (c != 0) return c
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}
