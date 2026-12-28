package mini.read

import java.text.Collator
import java.util.Locale

internal enum class DocumentSortMode(val prefValue: String) {
    NAME("name"),
    LAST_OPENED("last_opened"),
    LAST_MODIFIED("last_modified"),
    SIZE("size");

    fun next(): DocumentSortMode {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromPref(value: String?): DocumentSortMode =
            values().firstOrNull { it.prefValue == value } ?: NAME
    }
}

internal data class SortableDocument(
    val name: String,
    val length: Long,
    val lastModified: Long,
    val lastOpened: Long,
    val pinnedAt: Long,
    val isFolder: Boolean = false,
) {
    val isPinned: Boolean get() = pinnedAt > 0L
}

internal object DocumentSorting {
    fun <T> sort(
        items: List<T>,
        mode: DocumentSortMode,
        locale: Locale = Locale.getDefault(),
        selector: (T) -> SortableDocument,
    ): List<T> {
        if (items.size <= 1) return items
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
        val nameComparator = Comparator<SortableDocument> { a, b ->
            val primary = collator.compare(a.name, b.name)
            if (primary != 0) primary else a.name.compareTo(b.name)
        }
        return items.map { it to selector(it) }
            .sortedWith { (_, a), (_, b) ->
                val aPinned = a.isPinned
                val bPinned = b.isPinned
                if (aPinned != bPinned) return@sortedWith if (aPinned) -1 else 1
                if (aPinned && bPinned) {
                    val pinOrder = b.pinnedAt.compareTo(a.pinnedAt)
                    if (pinOrder != 0) return@sortedWith pinOrder
                    return@sortedWith nameComparator.compare(a, b)
                }
                // Folders follow recently opened sorting, and stay at the bottom otherwise.
                if (mode != DocumentSortMode.LAST_OPENED && a.isFolder != b.isFolder) {
                    return@sortedWith if (a.isFolder) 1 else -1
                }
                val primary = when (mode) {
                    DocumentSortMode.NAME -> 0
                    DocumentSortMode.LAST_OPENED -> b.lastOpened.compareTo(a.lastOpened)
                    DocumentSortMode.LAST_MODIFIED -> b.lastModified.compareTo(a.lastModified)
                    DocumentSortMode.SIZE -> b.length.compareTo(a.length)
                }
                if (primary != 0) primary else nameComparator.compare(a, b)
            }
            .map { it.first }
    }
}
