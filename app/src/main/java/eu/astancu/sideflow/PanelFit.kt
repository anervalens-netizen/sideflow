package eu.astancu.sideflow

/** Pixel-space sizing for a two-column shelf. Never shrink beyond the supplied minimum. */
internal object PanelFit {
    data class Size(val icon: Int, val row: Int, val height: Int, val scroll: Boolean)

    fun calculate(maxHeight: Int, groups: List<Int>, sectionHeight: Int, padding: Int,
                  cellChrome: Int, preferredIcon: Int, minimumIcon: Int): Size {
        val available = maxHeight.coerceAtLeast(1)
        val rows = groups.sumOf { (it + 1) / 2 }
        val fixed = groups.size * sectionHeight + padding
        val icon = if (rows == 0) preferredIcon else
            ((available - fixed) / rows - cellChrome).coerceIn(minimumIcon, preferredIcon)
        val row = icon + cellChrome
        val content = fixed + rows * row
        return Size(icon, row, content.coerceIn(1, available), content > available)
    }
}
