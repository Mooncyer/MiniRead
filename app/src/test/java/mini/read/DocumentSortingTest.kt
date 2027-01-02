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
    fun sortsByNameAscAndDescCaseInsensitively() {
        assertEquals(
            listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(docs, DocumentSortMode.NAME_ASC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("zeta.txt", "gamma.txt", "beta.txt", "Alpha.md"),
            DocumentSorting.sort(docs, DocumentSortMode.NAME_DESC, Locale.US) { it }.map { it.name },
        )
    }

    @Test
    fun sortsByLastOpenedDescAndAscWithUnopenedTrailing() {
        assertEquals(
            listOf("beta.txt", "Alpha.md", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(docs, DocumentSortMode.LAST_OPENED_DESC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(docs, DocumentSortMode.LAST_OPENED_ASC, Locale.US) { it }.map { it.name },
        )
    }

    @Test
    fun sortsByLastModifiedDescAndAsc() {
        assertEquals(
            listOf("gamma.txt", "Alpha.md", "beta.txt", "zeta.txt"),
            DocumentSorting.sort(docs, DocumentSortMode.LAST_MODIFIED_DESC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("zeta.txt", "beta.txt", "Alpha.md", "gamma.txt"),
            DocumentSorting.sort(docs, DocumentSortMode.LAST_MODIFIED_ASC, Locale.US) { it }.map { it.name },
        )
    }

    @Test
    fun sortsBySizeDescAndAsc() {
        assertEquals(
            listOf("Alpha.md", "beta.txt", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(docs, DocumentSortMode.SIZE_DESC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("zeta.txt", "gamma.txt", "beta.txt", "Alpha.md"),
            DocumentSorting.sort(docs, DocumentSortMode.SIZE_ASC, Locale.US) { it }.map { it.name },
        )
    }

    private fun SortableDocument.withPin(pin: Long) =
        SortableDocument(name, length, lastModified, lastOpened, pin, isFolder)

    @Test
    fun pinnedItemsStayFirstInNewestPinOrderRegardlessOfSortModeOrDirection() {
        val withPins = docs.map {
            when (it.name) {
                "zeta.txt" -> it.withPin(100L)
                "gamma.txt" -> it.withPin(200L)
                else -> it
            }
        }
        assertEquals(
            listOf("gamma.txt", "zeta.txt", "Alpha.md", "beta.txt"),
            DocumentSorting.sort(withPins, DocumentSortMode.SIZE_DESC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("gamma.txt", "zeta.txt", "beta.txt", "Alpha.md"),
            DocumentSorting.sort(withPins, DocumentSortMode.SIZE_ASC, Locale.US) { it }.map { it.name },
        )

        val unpinned = withPins.map { if (it.name == "gamma.txt") it.withPin(0L) else it }
        assertEquals(
            listOf("zeta.txt", "Alpha.md", "beta.txt", "gamma.txt"),
            DocumentSorting.sort(unpinned, DocumentSortMode.SIZE_DESC, Locale.US) { it }.map { it.name },
        )
    }

    @Test
    fun folderFollowsRecentOrderBothDirectionsAndStaysBottomOtherwise() {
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
            DocumentSorting.sort(combined, DocumentSortMode.NAME_ASC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("zeta.txt", "gamma.txt", "beta.txt", "Alpha.md", "BookShelf"),
            DocumentSorting.sort(combined, DocumentSortMode.NAME_DESC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("zeta.txt", "beta.txt", "Alpha.md", "gamma.txt", "BookShelf"),
            DocumentSorting.sort(combined, DocumentSortMode.LAST_MODIFIED_ASC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("zeta.txt", "gamma.txt", "beta.txt", "Alpha.md", "BookShelf"),
            DocumentSorting.sort(combined, DocumentSortMode.SIZE_ASC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("beta.txt", "BookShelf", "Alpha.md", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(combined, DocumentSortMode.LAST_OPENED_DESC, Locale.US) { it }.map { it.name },
        )
        assertEquals(
            listOf("Alpha.md", "BookShelf", "beta.txt", "gamma.txt", "zeta.txt"),
            DocumentSorting.sort(combined, DocumentSortMode.LAST_OPENED_ASC, Locale.US) { it }.map { it.name },
        )

        val pinnedCombined = docs + folder.withPin(500L)
        assertEquals(
            listOf("BookShelf", "zeta.txt", "gamma.txt", "beta.txt", "Alpha.md"),
            DocumentSorting.sort(pinnedCombined, DocumentSortMode.SIZE_ASC, Locale.US) { it }.map { it.name },
        )
    }

    @Test
    fun chineseLocalePinyinAndPrefCompatibilityAndTransitions() {
        val chinese = listOf(
            SortableDocument("云边有个小卖部.txt", 1L, 1L, 0L, 0L),
            SortableDocument("取件码.txt", 1L, 1L, 0L, 0L),
            SortableDocument("每周待办.txt", 1L, 1L, 0L, 0L),
        )
        assertEquals(
            listOf("每周待办.txt", "取件码.txt", "云边有个小卖部.txt"),
            DocumentSorting.sort(chinese, DocumentSortMode.NAME_ASC, Locale.CHINA) { it }.map { it.name },
        )
        assertEquals(
            listOf("云边有个小卖部.txt", "取件码.txt", "每周待办.txt"),
            DocumentSorting.sort(chinese, DocumentSortMode.NAME_DESC, Locale.CHINA) { it }.map { it.name },
        )

        // Legacy preference strings map to previous effective directions.
        assertEquals(DocumentSortMode.NAME_ASC, DocumentSortMode.fromPref("unknown"))
        assertEquals(DocumentSortMode.NAME_ASC, DocumentSortMode.fromPref("name"))
        assertEquals(DocumentSortMode.LAST_OPENED_DESC, DocumentSortMode.fromPref("last_opened"))
        assertEquals(DocumentSortMode.LAST_MODIFIED_DESC, DocumentSortMode.fromPref("last_modified"))
        assertEquals(DocumentSortMode.SIZE_DESC, DocumentSortMode.fromPref("size"))

        // Explicit 8-variant preference round-trip.
        for (mode in DocumentSortMode.values()) {
            assertEquals(mode, DocumentSortMode.fromPref(mode.prefValue))
        }

        // Field cycling preserves order; toggleOrder flips only direction.
        assertEquals(DocumentSortMode.LAST_OPENED_ASC, DocumentSortMode.NAME_ASC.nextField())
        assertEquals(DocumentSortMode.LAST_MODIFIED_ASC, DocumentSortMode.LAST_OPENED_ASC.nextField())
        assertEquals(DocumentSortMode.SIZE_ASC, DocumentSortMode.LAST_MODIFIED_ASC.nextField())
        assertEquals(DocumentSortMode.NAME_ASC, DocumentSortMode.SIZE_ASC.nextField())
        assertEquals(DocumentSortMode.SIZE_DESC, DocumentSortMode.SIZE_ASC.toggleOrder())
        assertEquals(DocumentSortMode.SIZE_ASC, DocumentSortMode.SIZE_DESC.withAscending(true))
    }
}
