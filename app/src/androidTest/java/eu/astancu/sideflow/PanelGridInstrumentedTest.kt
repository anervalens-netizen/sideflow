package eu.astancu.sideflow

import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PanelGridInstrumentedTest {
    @Test fun unchangedShelfDoesNotRebindOrDiscardPendingIcons() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val grid = PanelGrid(context, LauncherRepository(context)) { }
        try {
            val shelf = Shelf(listOf(ShelfSection("one", "One", listOf(ShelfItem("a", "test.example.alpha")))))
            var changes = 0
            grid.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onChanged() { changes++ }
            })
            grid.show(shelf)
            grid.show(shelf.copy(sections = shelf.sections.toList()))
            assertEquals(1, changes)
            grid.show(shelf.copy(sections = listOf(shelf.sections.single().copy(title = "Renamed"))))
            assertEquals(2, changes)
        } finally { grid.destroy() }
    }

    @Test fun sectionHeaderSpansBothColumnsAndUsesOneCardDecoration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val grid = PanelGrid(context, LauncherRepository(context)) { }
        try {
            grid.show(Shelf(listOf(
                ShelfSection("one", "One", listOf(ShelfItem("a", "test.example.alpha"))),
                ShelfSection("two", "Two", emptyList())
            )))
            val layout = grid.layoutManager as GridLayoutManager
            assertEquals(2, layout.spanCount)
            assertEquals(2, layout.spanSizeLookup.getSpanSize(0))
            assertEquals(1, layout.spanSizeLookup.getSpanSize(1))
            assertEquals(2, layout.spanSizeLookup.getSpanSize(2))
            assertEquals(1, grid.itemDecorationCount)
            assertEquals(3, grid.adapter?.itemCount)
        } finally { grid.destroy() }
    }
    @Test fun currentFifteenAppsFitWithoutScrolling() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val grid = PanelGrid(context, LauncherRepository(context)) { }
            try {
                fun dp(n: Int) = SidebarStyle.dp(context, n)
                val counts = listOf(2, 1, 6, 6)
                val shelf = Shelf(counts.mapIndexed { group, count ->
                    ShelfSection("group$group", "Group $group", (0 until count).map { item ->
                        ShelfItem("item${group}_$item", "test.example.app${group}_$item", "App $item")
                    })
                })
                grid.show(shelf)
                val width = dp(200)
                val height = grid.fitToHeight(dp(880), width)
                val exact = android.view.View.MeasureSpec.EXACTLY
                grid.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, exact),
                    android.view.View.MeasureSpec.makeMeasureSpec(height, exact))
                grid.layout(0, 0, width, height)
                val manager = grid.layoutManager as GridLayoutManager
                assertEquals(0, manager.findFirstCompletelyVisibleItemPosition())
                assertEquals(18, manager.findLastCompletelyVisibleItemPosition())
                assertFalse(grid.canScrollVertically(1))
                assertFalse(grid.canScrollVertically(-1))
            } finally { grid.destroy() }
        }
    }
}
