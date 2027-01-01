package mini.read

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentSortingTest {
    private val docs = listOf(
        SortableDocument("zeta.txt", length = 100L, lastModified = 10L, lastOpened = 0L, pinnedAt = 0L),
        SortableDocument("Alpha.md", length = 500L, lastModified = 30L, lastOpened = 200L, pinnedAt = 0L),
        SortableDocument("beta.txt", length = 300L, lastModified = 20L, lastOpened = 500L, pinnedAt = 0L),
        SortableDocument("gamma.txt", length = 200L, lastModified = 40L, lastOpened = 0L, pinnedAt = 0L),
    )

    @Test
    fun sortsByNameCaseInsensitively() {
        val names = DocumentSorting.sort(docs, DocumentSortMode.NAME, Locale.US) { it }.map { it.name }
        assertEquals(listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt"), names)
    }

    @Test
    fun sortsByLastOpenedWithUnopenedFallingBackToName() {
        val names = DocumentSorting.sort(docs, DocumentSortMode.LAST_OPENED, Locale.US) { it }.map { it.name }
        assertEquals(listOf("beta.txt", "Alpha.md", "gamma.txt", "zeta.txt"), names)
    }

    @Test
    fun sortsByLastModifiedDescending() {
        val names = DocumentSorting.sort(docs, DocumentSortMode.LAST_MODIFIED, Locale.US) { it }.map { it.name }
        assertEquals(listOf("gamma.txt", "Alpha.md", "beta.txt", "zeta.txt"), names)
    }

    @Test
    fun sortsBySizeDescending() {
        val names = DocumentSorting.sort(docs, DocumentSortMode.SIZE, Locale.US) { it }.map { it.name }
        assertEquals(listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt"), names)
    }

    private fun SortableDocument.withPin(pin: Long) =
        SortableDocument(name, length, lastModified, lastOpened, pin, isFolder)

    @Test
    fun pinnedItemsStayFirstInNewestPinOrderRegardlessOfSortMode() {
        val withPins = docs.map {
            when (it.name) {
                "zeta.txt" -> it.withPin(100L)
                "gamma.txt" -> it.withPin(200L)
                else -> it
            }
        }
        val names = DocumentSorting.sort(withPins, DocumentSortMode.SIZE, Locale.US) { it }.map { it.name }
        assertEquals(listOf("gamma.txt", "zeta.txt", "Alpha.md", "beta.txt"), names)

        val unpinned = withPins.map { if (it.name == "gamma.txt") it.withPin(0L) else it }
        val afterUnpin = DocumentSorting.sort(unpinned, DocumentSortMode.SIZE, Locale.US) { it }.map { it.name }
        assertEquals(listOf("zeta.txt", "Alpha.md", "beta.txt", "gamma.txt"), afterUnpin)
    }

    @Test
    fun folderFollowsRecentOrderStaysBottomOtherwiseAndSupportsPinning() {
        val folder = SortableDocument(
            name = "BookShelf",
            length = 0L,
            lastModified = 999L,
            lastOpened = 350L,
            pinnedAt = 0L,
            isFolder = true,
        )
        val combined = docs + folder

        assertEquals(
            listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt", "BookShelf"),
            DocumentSorting.sort(combined, DocumentSortMode.NAME, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("gamma.txt", "Alpha.md", "beta.txt", "zeta.txt", "BookShelf"),
            DocumentSorting.sort(combined, DocumentSortMode.LAST_MODIFIED, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt", "BookShelf"),
            DocumentSorting.sort(combined, DocumentSortMode.SIZE, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("beta.txt", "BookShelf", "Alpha.md", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(combined, DocumentSortMode.LAST_OPENED, Locale.US) { it }.map { it.name },
        )

        val pinnedCombined = docs + folder.withPin(500L)
        assertEquals(
            listOf("BookShelf", "Alpha.md", "beta.txt", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(pinnedCombined, DocumentSortMode.SIZE, Locale.US) { it }.map { it.name },
        )
    }

    @Test
    fun chineseLocaleSortsByPinyinAndParsesUnknownPrefToName() {
        val chinese = listOf(
            SortableDocument("云边有个小卖部.txt", 1L, 1L, 0L, 0L),
            SortableDocument("取件码.txt", 1L, 1L, 0L, 0L),
            SortableDocument("每周待办.txt", 1L, 1L, 0L, 0L),
        )
        val sorted = DocumentSorting.sort(chinese, DocumentSortMode.NAME, Locale.CHINA) { it }.map { it.name }
        assertEquals(listOf("每周待办.txt", "取件码.txt", "云边有个小卖部.txt"), sorted)
        assertEquals(DocumentSortMode.NAME, DocumentSortMode.fromPref("unknown"))
        assertEquals(DocumentSortMode.LAST_OPENED, DocumentSortMode.fromPref("last_opened"))
        assertEquals(DocumentSortMode.LAST_OPENED, DocumentSortMode.NAME.next())
        assertEquals(DocumentSortMode.LAST_MODIFIED, DocumentSortMode.LAST_OPENED.next())
        assertEquals(DocumentSortMode.SIZE, DocumentSortMode.LAST_MODIFIED.next())
        assertEquals(DocumentSortMode.NAME, DocumentSortMode.SIZE.next())
    }
}
