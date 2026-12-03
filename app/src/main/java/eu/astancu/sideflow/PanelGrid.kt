package eu.astancu.sideflow

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.core.graphics.ColorUtils
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Reused grid. Section cards are drawn behind a full-width header and two-column items. */
class PanelGrid(context: Context, private val apps: LauncherRepository, private val onLaunch: (ShelfItem) -> Unit) : RecyclerView(context) {
    private sealed interface Row {
        data class Header(val title: String) : Row
        data class Shortcut(val item: ShelfItem) : Row
    }
    private val rows = mutableListOf<Row>()
    private val sections = mutableListOf<IntRange>()
    private val worker = Executors.newSingleThreadExecutor()
    private val requests = IconRequestPolicy()
    private val grid = GridLayoutManager(context, 2)
    private var appearance = UiPreferences(context).snapshot()
    private var palette = ThemePalette.resolve(context)
    private var displayedShelf: Shelf? = null
    private var density = resources.displayMetrics.density
    private var fontScale = resources.configuration.fontScale
    private var iconSize = SidebarStyle.dp(context, appearance.iconSizeDp)
    private val cellGap get() = SidebarStyle.dp(context, SidebarStyle.CELL_GAP_DP)
    private var fittedIconSize = iconSize
    private var rowHeight = SidebarStyle.dp(context, 88)
    private var headerHeight = SidebarStyle.dp(context, 24)
    private var labelHeight = SidebarStyle.dp(context, 30)
    private val sectionGap get() = SidebarStyle.dp(context, 4)
    private val labelSize get() = if (appearance.compact) 11f else 12f
    private val verticalPadding get() = SidebarStyle.dp(context, 2)

    init {
        contentDescription = context.getString(R.string.app_name)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        layoutManager = grid
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (rows.getOrNull(position) is Row.Header) 2 else 1
        }
        adapter = Cells()
        itemAnimator = null
        addItemDecoration(SectionCards())
        setPadding(SidebarStyle.dp(context, 8), SidebarStyle.dp(context, 4), SidebarStyle.dp(context, 8), SidebarStyle.dp(context, 4))
        clipToPadding = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
    }

    fun show(shelf: Shelf) {
        if (shelf == displayedShelf) return
        displayedShelf = shelf
        requests.newData()
        rows.clear()
        sections.clear()
        shelf.sections.forEach { section ->
            val first = rows.size
            rows.add(Row.Header(section.title))
            rows.addAll(section.items.map(Row::Shortcut))
            sections.add(first..rows.lastIndex)
        }
        adapter?.notifyDataSetChanged()
    }

    fun applyAppearance(settings: UiSettings, colors: ThemePalette) {
        val nextDensity = resources.displayMetrics.density
        val nextFontScale = resources.configuration.fontScale
        if (appearance == settings && palette == colors && density == nextDensity && fontScale == nextFontScale) return
        if (appearance.iconSizeDp != settings.iconSizeDp || density != nextDensity) {
            requests.newData()
            apps.trim()
        }
        density = nextDensity
        fontScale = nextFontScale
        appearance = settings
        palette = colors
        iconSize = SidebarStyle.dp(context, settings.iconSizeDp)
        setPadding(SidebarStyle.dp(context, 8), SidebarStyle.dp(context, 4), SidebarStyle.dp(context, 8), SidebarStyle.dp(context, 4))
        adapter?.notifyDataSetChanged()
        invalidateItemDecorations()
    }

    /** Fit the current groups without changing saved icon preferences. If there is not
     * enough room even at minimum icon size (e.g. IME or landscape), keep scrolling. */
    fun fitToHeight(maxHeight: Int, panelWidth: Int): Int {
        val shelf = displayedShelf ?: Shelf.empty()
        val titleProbe = TextView(context).apply { textSize = 13f; includeFontPadding = false }
        val labelProbe = TextView(context).apply { textSize = labelSize; includeFontPadding = false }
        val nextHeader = maxOf(SidebarStyle.dp(context, 24), titleProbe.lineHeight + SidebarStyle.dp(context, 4))
        val nextLabel = labelProbe.lineHeight * 2 + 2
        val widthLimit = ((panelWidth - paddingLeft - paddingRight) / 2 - 2 * cellGap).coerceAtLeast(1)
        val preferred = minOf(iconSize, widthLimit)
        val minimum = minOf(preferred, SidebarStyle.dp(context, UiSettings.ICON_SIZE_MIN))
        val fit = PanelFit.calculate(maxHeight, shelf.sections.map { it.items.size },
            nextHeader + sectionGap, paddingTop + paddingBottom,
            nextLabel + 2 * verticalPadding, preferred, minimum)
        if (fittedIconSize != fit.icon || rowHeight != fit.row || headerHeight != nextHeader || labelHeight != nextLabel) {
            fittedIconSize = fit.icon
            rowHeight = fit.row
            headerHeight = nextHeader
            labelHeight = nextLabel
            adapter?.notifyDataSetChanged()
            invalidateItemDecorations()
        }
        return maxOf(fit.height, SidebarStyle.dp(context, 48).coerceAtMost(maxHeight))
    }

    fun packageChanged(packageName: String) {
        requests.invalidate(packageName)
        apps.invalidate(packageName)
        rows.forEachIndexed { index, row ->
            if (row is Row.Shortcut && row.item.reference == packageName) adapter?.notifyItemChanged(index)
        }
    }

    fun destroy() {
        requests.destroy()
        worker.shutdownNow()
    }

    private inner class SectionCards : ItemDecoration() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bounds = Rect()
        private val radius get() = SidebarStyle.dp(context, 18).toFloat()
        override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: State) {
            val position = parent.getChildAdapterPosition(view)
            if (position >= 0 && rows.getOrNull(position) is Row.Header) outRect.top = sectionGap
        }
        override fun onDraw(canvas: Canvas, parent: RecyclerView, state: State) {
            paint.color = palette.card
            sections.forEach { section ->
                var top = Int.MAX_VALUE
                var bottom = Int.MIN_VALUE
                for (index in 0 until parent.childCount) {
                    val child = parent.getChildAt(index)
                    val position = parent.getChildAdapterPosition(child)
                    if (position in section) {
                        parent.getDecoratedBoundsWithMargins(child, bounds)
                        val visibleTop = if (position == section.first) child.top else bounds.top
                        top = minOf(top, visibleTop)
                        bottom = maxOf(bottom, bounds.bottom)
                    }
                }
                if (top <= bottom) {
                    canvas.drawRoundRect(parent.paddingLeft.toFloat(), top.toFloat(),
                        (parent.width - parent.paddingRight).toFloat(), bottom.toFloat(), radius, radius, paint)
                }
            }
        }
    }

    private inner class Cells : Adapter<Cell>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Cell {
            if (type == 0) {
                val title = TextView(context).apply {
                    textSize = 13f
                    minHeight = headerHeight
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(SidebarStyle.dp(context, 12), 0, SidebarStyle.dp(context, 8), 0)
                }
                title.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerHeight)
                return Cell(title)
            }
            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(cellGap, verticalPadding, cellGap, verticalPadding)
            }
            column.addView(ImageView(context).apply { id = android.R.id.icon }, LinearLayout.LayoutParams(fittedIconSize, fittedIconSize))
            column.addView(TextView(context).apply {
                id = android.R.id.text1
                textSize = 12f
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, labelHeight))
            column.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight)
            return Cell(column)
        }

        override fun onBindViewHolder(holder: Cell, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).apply {
                    text = row.title
                    textSize = 13f
                    setTextColor(palette.muted)
                    minHeight = headerHeight
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = layoutParams.apply { height = headerHeight }
                    setPadding(SidebarStyle.dp(context, 12), 0, SidebarStyle.dp(context, 8), 0)
                }
                is Row.Shortcut -> bindShortcut(holder, row.item)
            }
        }

        private fun bindShortcut(holder: Cell, item: ShelfItem) {
            val name = item.label ?: item.reference.substringAfterLast('.')
            val icon = holder.itemView.findViewById<ImageView>(android.R.id.icon)
            val label = holder.itemView.findViewById<TextView>(android.R.id.text1)
            holder.itemView.layoutParams = holder.itemView.layoutParams.apply { height = rowHeight }
            holder.itemView.minimumHeight = rowHeight
            holder.itemView.setPadding(cellGap, verticalPadding, cellGap, verticalPadding)
            holder.itemView.background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.accent, 48)),
                null, ColorDrawable(Color.WHITE))
            holder.itemView.isHapticFeedbackEnabled = appearance.haptics
            icon.layoutParams = icon.layoutParams.apply { width = fittedIconSize; height = fittedIconSize }
            label.layoutParams = label.layoutParams.apply { height = labelHeight }
            label.setTextColor(palette.text)
            label.textSize = labelSize
            label.text = name
            holder.itemView.contentDescription = context.getString(R.string.open_app, name)
            holder.itemView.setOnClickListener { onLaunch(item) }
            icon.setImageResource(android.R.drawable.sym_def_app_icon)
            icon.alpha = 0.7f
            if (apps.isMissing(item.reference)) {
                holder.itemView.contentDescription = context.getString(R.string.unavailable_app, name)
                return
            }
            val cached = apps.cachedIcon(item.reference)
            if (cached != null) {
                icon.setImageBitmap(cached)
                icon.alpha = 1f
                return
            }
            val ticket = requests.ticket(item.reference)
            val requestedSize = iconSize
            try {
                worker.execute {
                    if (!requests.current(ticket)) return@execute
                    val bitmap: Bitmap? = try { apps.loadIcon(item.reference, requestedSize) } catch (_: RuntimeException) { null }
                    post {
                        if (!requests.current(ticket)) return@post
                        if (bitmap != null) apps.cacheIcon(item.reference, bitmap)
                        else apps.markMissing(item.reference)
                        val adapterPosition = holder.bindingAdapterPosition
                        val bound = rows.getOrNull(adapterPosition) as? Row.Shortcut
                        if (bound?.item?.id == item.id) {
                            if (bitmap != null) {
                                icon.setImageBitmap(bitmap)
                                icon.alpha = 1f
                            } else {
                                holder.itemView.contentDescription = context.getString(R.string.unavailable_app, name)
                            }
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Destroy can race with RecyclerView's last bind.
            }
        }
    }
    private class Cell(view: View) : ViewHolder(view)
}
