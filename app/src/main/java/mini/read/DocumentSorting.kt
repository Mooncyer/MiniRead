package mini.read

import java.text.Collator
import java.util.Locale

internal enum class DocumentSortField {
    NAME,
    LAST_OPENED,
    LAST_MODIFIED,
    SIZE,
}

internal enum class DocumentSortMode(
    val prefValue: String,
    val field: DocumentSortField,
    val ascending: Boolean,
) {
    NAME_ASC("name_asc", DocumentSortField.NAME, true),
    NAME_DESC("name_desc", DocumentSortField.NAME, false),
    LAST_OPENED_DESC("last_opened_desc", DocumentSortField.LAST_OPENED, false),
    LAST_OPENED_ASC("last_opened_asc", DocumentSortField.LAST_OPENED, true),
    LAST_MODIFIED_DESC("last_modified_desc", DocumentSortField.LAST_MODIFIED, false),
    LAST_MODIFIED_ASC("last_modified_asc", DocumentSortField.LAST_MODIFIED, true),
    SIZE_DESC("size_desc", DocumentSortField.SIZE, false),
    SIZE_ASC("size_asc", DocumentSortField.SIZE, true);

    fun next(): DocumentSortMode {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    fun nextField(): DocumentSortMode {
        val fields = DocumentSortField.values()
        return of(fields[(field.ordinal + 1) % fields.size], ascending)
    }

    fun withAscending(asc: Boolean): DocumentSortMode =
        if (ascending == asc) this else of(field, asc)

    fun toggleOrder(): DocumentSortMode = of(field, !ascending)

    companion object {
        fun of(field: DocumentSortField, ascending: Boolean): DocumentSortMode = when (field) {
            DocumentSortField.NAME -> if (ascending) NAME_ASC else NAME_DESC
            DocumentSortField.LAST_OPENED -> if (ascending) LAST_OPENED_ASC else LAST_OPENED_DESC
            DocumentSortField.LAST_MODIFIED -> if (ascending) LAST_MODIFIED_ASC else LAST_MODIFIED_DESC
            DocumentSortField.SIZE -> if (ascending) SIZE_ASC else SIZE_DESC
        }

        fun fromPref(value: String?): DocumentSortMode = when (value) {
            "name" -> NAME_ASC
            "last_opened" -> LAST_OPENED_DESC
            "last_modified" -> LAST_MODIFIED_DESC
            "size" -> SIZE_DESC
            else -> values().firstOrNull { it.prefValue == value } ?: NAME_ASC
        }
    }
}

internal class SortableDocument(
    val name: String,
    val length: Long,
    val lastModified: Long,
    val lastOpened: Long,
    val pinnedAt: Long,
    val isFolder: Boolean = false,
) {
    val isPinned: Boolean get() = pinnedAt > 0L
}

private class SortEntry<T>(val item: T, val doc: SortableDocument)

internal object DocumentSorting {
    fun <T> sort(
        items: List<T>,
        mode: DocumentSortMode,
        locale: Locale = Locale.getDefault(),
        selector: (T) -> SortableDocument,
    ): List<T> {
        if (items.size <= 1) return items
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
        val entries = ArrayList<SortEntry<T>>(items.size)
        for (i in items.indices) {
            val item = items[i]
            entries.add(SortEntry(item, selector(item)))
        }
        entries.sortWith(Comparator { x, y ->
            val a = x.doc
            val b = y.doc
            val aPinned = a.isPinned
            val bPinned = b.isPinned
            if (aPinned != bPinned) return@Comparator if (aPinned) -1 else 1
            if (aPinned && bPinned) {
                val pinOrder = b.pinnedAt.compareTo(a.pinnedAt)
                if (pinOrder != 0) return@Comparator pinOrder
                val primary = collator.compare(a.name, b.name)
                return@Comparator if (primary != 0) primary else a.name.compareTo(b.name)
            }
            // Folders follow recently opened sorting, and stay at the bottom otherwise.
            if (mode.field != DocumentSortField.LAST_OPENED && a.isFolder != b.isFolder) {
                return@Comparator if (a.isFolder) 1 else -1
            }
            if (mode.field == DocumentSortField.LAST_OPENED) {
                val aOpened = a.lastOpened > 0L
                val bOpened = b.lastOpened > 0L
                if (aOpened != bOpened) return@Comparator if (aOpened) -1 else 1
            }
            val primary = when (mode.field) {
                DocumentSortField.NAME -> {
                    val cmp = collator.compare(a.name, b.name)
                    val resolved = if (cmp != 0) cmp else a.name.compareTo(b.name)
                    if (mode.ascending) resolved else -resolved
                }
                DocumentSortField.LAST_OPENED -> {
                    if (a.lastOpened <= 0L && b.lastOpened <= 0L) 0
                    else if (mode.ascending) a.lastOpened.compareTo(b.lastOpened)
                    else b.lastOpened.compareTo(a.lastOpened)
                }
                DocumentSortField.LAST_MODIFIED ->
                    if (mode.ascending) a.lastModified.compareTo(b.lastModified)
                    else b.lastModified.compareTo(a.lastModified)
                DocumentSortField.SIZE ->
                    if (mode.ascending) a.length.compareTo(b.length)
                    else b.length.compareTo(a.length)
            }
            if (primary != 0) primary else {
                val nameCmp = collator.compare(a.name, b.name)
                if (nameCmp != 0) nameCmp else a.name.compareTo(b.name)
            }
        })
        val out = ArrayList<T>(entries.size)
        for (i in entries.indices) out.add(entries[i].item)
        return out
    }
}
