package eu.astancu.sideflow

import org.junit.Assert.*
import org.junit.Test

class ShelfEditorTest {
    private fun fixture() = Shelf(listOf(
        ShelfSection("ai", "AI", listOf(ShelfItem("claude", "com.example.claude", "Claude"), ShelfItem("gemini", "com.example.gemini", "Gemini"))),
        ShelfSection("chat", "ChatGPT", listOf(ShelfItem("chatgpt", "com.example.chatgpt", "ChatGPT"))),
        ShelfSection("work", "Aplicațiile tale", emptyList()),
        ShelfSection("daily", "Daily", listOf(ShelfItem("news", "com.example.news", "Știri"))),
    ))

    @Test fun movingItemsPreservesEveryIdTargetAndLabel() {
        val before = fixture()
        val after = before.moveItem("gemini", "daily", 0).moveItem("claude", "ai", 0)
        assertEquals(listOf("claude"), after.sections[0].items.map { it.id })
        assertEquals(listOf("gemini", "news"), after.sections[3].items.map { it.id })
        assertEquals(before.sections.flatMap { it.items }.toSet(), after.sections.flatMap { it.items }.toSet())
        assertEquals(before.sections.map { it.id }, after.sections.map { it.id })
        assertEquals(after, ShelfCodec.current(ShelfCodec.encode(after)))
    }

    @Test fun movingWithinGroupUsesFinalIndicesInBothDirections() {
        val before = fixture()
        val down = before.moveItem("claude", "ai", 1)
        assertEquals(listOf("gemini", "claude"), down.sections.first().items.map { it.id })
        assertEquals(before, down.moveItem("claude", "ai", 0))
        rejects { before.moveItem("claude", "ai", 2) }
        rejects { before.moveItem("claude", "missing", 0) }
        rejects { before.moveItem("missing", "ai", 0) }
    }

    @Test fun groupEditingKeepsAllUnrelatedDataAndOrder() {
        val before = fixture()
        val after = before.renameSection("work", "  Lucru  ").moveSection("daily", 1)
        assertEquals(listOf("ai", "daily", "chat", "work"), after.sections.map { it.id })
        assertEquals("Lucru", after.sections.last().title)
        assertEquals(before.sections.flatMap { it.items }.toSet(), after.sections.flatMap { it.items }.toSet())
        val removed = after.removeSection("chat")
        assertEquals(listOf("ai", "daily", "work"), removed.sections.map { it.id })
        assertFalse(removed.sections.flatMap { it.items }.any { it.id == "chatgpt" })
        assertEquals("claude", removed.sections.first().items.first().id)
    }

    @Test fun editsEnforceBoundsWithoutChangingSource() {
        val before = fixture()
        rejects { before.renameSection("ai", "  ") }
        rejects { before.createSection("x".repeat(129)) }
        rejects { before.renameItem("claude", "x".repeat(257)) }
        rejects { before.add("ai", "not-a-package", "Bad") }
        rejects { before.add("daily", "com.example.claude", "Duplicate") }
        val groups = Shelf((0 until 32).map { ShelfSection("group$it", "Grup $it", emptyList()) })
        rejects { groups.createSection("Overflow") }
        val full = Shelf(listOf(ShelfSection("full", "Full", (0 until 256).map { ShelfItem("item$it", "test.app$it") })))
        rejects { full.add("full", "test.another", "Overflow") }
        assertEquals(4, before.sections.size)
        assertEquals("Claude", before.sections.first().items.first().label)
    }

    @Test fun removingLastGroupAndAddingAgainIsExplicitAndValid() {
        val empty = Shelf.empty().removeSection("apps")
        assertTrue(empty.sections.isEmpty())
        val added = empty.add("apps", "test.example.app", "App")
        assertEquals(1, added.sections.size)
        assertEquals(1, added.sections.single().items.size)
        val renamed = added.renameItem(added.sections.single().items.single().id, "Nou")
        assertEquals("Nou", renamed.sections.single().items.single().label)
    }

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Invalid edit must be rejected") } catch (_: IllegalArgumentException) { } catch (_: IllegalStateException) { }
    }
}
