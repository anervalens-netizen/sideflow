package eu.astancu.sideflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentCallbacks
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.hardware.display.DisplayManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.graphics.ColorUtils
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class FloatingPanelService : Service() {
    companion object {
        const val ACTION_STOP = "eu.astancu.sideflow.STOP"
        const val ACTION_REFRESH = "eu.astancu.sideflow.REFRESH"
        private const val CHANNEL = "sideflow_sidebar"
        private const val NOTIFICATION_ID = 12
        @Volatile var isRunning = false
            private set
    }

    private lateinit var windows: WindowManager
    private lateinit var overlayContext: Context
    private lateinit var apps: LauncherRepository
    private lateinit var grid: PanelGrid
    private lateinit var handle: FrameLayout
    private lateinit var panel: FrameLayout
    private lateinit var panelTitle: TextView
    private lateinit var toolbar: LinearLayout
    private lateinit var closeButton: TextView
    private var palette: ThemePalette? = null
    private var appliedDensity = 0f
    private var appliedFontScale = 0f
    private var appliedHandleTransparency = -1
    private var appliedHandleSide = ""
    private var panelPreservesIme = false
    private val visualConfiguration = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (::handle.isInitialized) handle.post {
                if (handleAttached) {
                    applyAppearance()
                    refreshGeometry(force = true)
                }
            }
        }
        override fun onLowMemory() { if (::apps.isInitialized) apps.trim() }
    }
    private var permissionWatcher: OverlayPermissionWatcher? = null
    private var receiverRegistered = false
    private var handleAttached = false
    private var panelAttached = false
    private var backHandler: BackHandlerApi33? = null
    private val transition = AtomicInteger()
    private var loadGeneration = 0
    private var shelf = Shelf.empty()
    private val shelfObserver: (Shelf) -> Unit = { updated ->
        shelf = updated
        if (isRunning && ::grid.isInitialized) {
            grid.show(updated)
            // A restore may finish after its editor Activity was destroyed. Publish all committed settings here.
            applyAppearance()
            refreshGeometry(force = true)
        }
    }
    private var lastSpace: OverlayGeometry.Space? = null

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val target = intent.data?.schemeSpecificPart ?: return
            if (::grid.isInitialized && shelf.sections.any { section -> section.items.any { it.reference == target } }) {
                grid.packageChanged(target)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        overlayContext = if (Build.VERSION.SDK_INT >= 30) {
            val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else this
        windows = overlayContext.getSystemService(WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= 31) overlayContext.registerComponentCallbacks(visualConfiguration)
        apps = LauncherRepository(this)
        ShelfRuntime.observe(this, shelfObserver)
        permissionWatcher = OverlayPermissionWatcher(this) {
            RuntimeState(this).setError(getString(R.string.overlay_revoked))
            stopSelf()
        }.also { watcher ->
            try { watcher.start() } catch (_: RuntimeException) {
                // Start/open paths also check permission; never poll or request more access.
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(packages, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(packages, filter)
            receiverRegistered = true
        } catch (failure: RuntimeException) {
            RuntimeState(this).setError("Package updates unavailable: ${failure.javaClass.simpleName}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = RuntimeState(this)
        if (intent?.action == ACTION_STOP) {
            if (state.setEnabled(false)) stopSelf()
            return START_NOT_STICKY
        }
        if (!state.enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            state.setError("Overlay permission was revoked. Open SideFlow to grant it again.")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION_ID, notification())
        } catch (failure: RuntimeException) {
            state.setError("Foreground start failed: ${failure.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (isRunning) {
            if (intent?.action == ACTION_REFRESH) {
                ShelfRuntime.peek(this)?.let {
                    shelf = it
                    grid.show(it)
                }
                applyAppearance()
                refreshGeometry(force = true)
            }
            return START_STICKY
        }
        val request = ++loadGeneration
        ShelfRuntime.load(this) { result, recovery ->
            if (request != loadGeneration || !RuntimeState(this).enabled) return@load
            result.fold(onSuccess = { loaded ->
                try {
                    shelf = ShelfRuntime.peek(this) ?: loaded
                    createOverlay()
                    isRunning = true
                    state.markBoot()
                    if (recovery != null) state.setError(recovery) else state.clearError()
                    (application as SideFlowApp).notifyRuntimeChanged()
                } catch (failure: RuntimeException) {
                    state.setError("Overlay failed: ${failure.javaClass.simpleName}")
                    stopSelf()
                }
            }, onFailure = { failure ->
                state.setError("Shelf needs attention: ${failure.message ?: failure.javaClass.simpleName}")
                stopSelf()
            })
        }
        return START_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1,
            Intent(this, FloatingPanelService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val editor = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.sidebar_running))
            .setContentText(getString(R.string.sidebar_notification_body))
            .setContentIntent(editor)
            .setOngoing(true)
            .addAction(0, getString(R.string.stop), stop)
            .build()
    }

    private fun createOverlay() {
        grid = PanelGrid(overlayContext, apps) { item ->
            if (apps.launch(item.reference)) closePanel()
            else Toast.makeText(this, R.string.app_unavailable, Toast.LENGTH_SHORT).show()
        }
        grid.onEdit = { item -> openEditor("apps", itemId = item.id) }
        grid.show(shelf)
        panel = object : FrameLayout(overlayContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    closePanel()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            override fun performClick(): Boolean = super.performClick()

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    closePanel()
                    return true
                }
                if (event.action == MotionEvent.ACTION_UP) {
                    performClick()
                    return true
                }
                return super.onTouchEvent(event)
            }
        }.apply {
            isFocusableInTouchMode = true
            clipToOutline = true
            elevation = dp(8).toFloat()
        }
        val content = LinearLayout(overlayContext).apply { orientation = LinearLayout.VERTICAL }
        val heading = LinearLayout(overlayContext).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(4), 0)
        }
        panelTitle = TextView(overlayContext).apply { text = getString(R.string.app_name); textSize = 14f }
        closeButton = TextView(overlayContext).apply {
            text = "×"; textSize = 26f; gravity = Gravity.CENTER
            contentDescription = getString(R.string.sf_panel_close)
            setOnClickListener { closePanel() }
        }
        heading.addView(panelTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        heading.addView(closeButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(heading)
        content.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        toolbar = LinearLayout(overlayContext).apply { setPadding(dp(4), dp(4), dp(4), dp(6)) }
        fun action(label: Int, onClick: () -> Unit) {
            toolbar.addView(TextView(overlayContext).apply {
                text = getString(label); textSize = 12f; gravity = Gravity.CENTER; maxLines = 2
                minimumHeight = dp(48)
                setPadding(dp(2), dp(8), dp(2), dp(8))
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        action(R.string.sf_panel_add) { openEditor("apps", addApp = true) }
        action(R.string.sf_panel_edit) { openEditor("apps") }
        action(R.string.sf_panel_settings) { openEditor("appearance") }
        content.addView(toolbar)
        panel.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val handlePrefs = HandlePreferences(this)
        handle = FrameLayout(overlayContext).apply {
            contentDescription = getString(R.string.open_sidebar)
            addView(View(overlayContext), FrameLayout.LayoutParams(dp(SidebarStyle.HANDLE_STRIPE_WIDTH_DP),
                dp(handlePrefs.heightDp), handleGravity(handlePrefs.side)))
            setOnClickListener { openPanel() }
            setOnTouchListener(object : View.OnTouchListener {
                var downX = 0f
                var downY = 0f
                var tracking = false
                val slop = ViewConfiguration.get(overlayContext).scaledTouchSlop
                override fun onTouch(view: View, event: MotionEvent): Boolean {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.rawX
                            downY = event.rawY
                            tracking = true
                            return true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (tracking) {
                                val dx = event.rawX - downX
                                val dy = event.rawY - downY
                                val inward = if (HandlePreferences(this@FloatingPanelService).side == "left") dx else -dx
                                if (abs(dx) <= slop && abs(dy) <= slop) view.performClick()
                                else if (inward > dp(20) && abs(dx) > abs(dy)) openPanel()
                            }
                            tracking = false
                            return true
                        }
                        MotionEvent.ACTION_CANCEL -> tracking = false
                    }
                    return true
                }
            })
        }
        applyAppearance()
        handle.setOnApplyWindowInsetsListener { view, insets ->
            view.post { refreshGeometry() }
            insets
        }
        panel.setOnApplyWindowInsetsListener { view, insets ->
            view.post { refreshGeometry() }
            insets
        }
        windows.addView(handle, handleParams())
        handleAttached = true
        if (Build.VERSION.SDK_INT >= 29) {
            handle.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
            }
        }
        lastSpace = space()
    }

    private fun dp(value: Int) = SidebarStyle.dp(overlayContext, value)

    private fun shape(color: Int, radius: Int = SidebarStyle.RADIUS_DP) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun handleGravity(side: String) = Gravity.CENTER_VERTICAL or
        if (side == "left") Gravity.LEFT else Gravity.RIGHT

    private fun handleShape(color: Int, side: String) = GradientDrawable().apply {
        setColor(color)
        val radius = dp(3).toFloat()
        // The outer edge stays flat against the screen; only the inner corners are rounded.
        cornerRadii = if (side == "left") floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
            else floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
    }

    private fun applyAppearance() {
        val colors = ThemePalette.resolve(overlayContext)
        val settings = UiPreferences(this).snapshot()
        grid.applyAppearance(settings, colors)
        handle.isHapticFeedbackEnabled = settings.haptics
        val density = overlayContext.resources.displayMetrics.density
        val fontScale = overlayContext.resources.configuration.fontScale
        val handleSettings = HandlePreferences(this).snapshot()
        if (palette != colors || appliedDensity != density ||
            appliedHandleTransparency != handleSettings.transparencyPercent || appliedHandleSide != handleSettings.side) {
            val alpha = ((100 - handleSettings.transparencyPercent) * 255 + 50) / 100
            handle.getChildAt(0).background = handleShape(ColorUtils.setAlphaComponent(colors.accent, alpha), handleSettings.side)
            appliedHandleTransparency = handleSettings.transparencyPercent
            appliedHandleSide = handleSettings.side
        }
        if (palette == colors && appliedDensity == density && appliedFontScale == fontScale) return
        palette = colors
        appliedDensity = density
        appliedFontScale = fontScale
        panel.background = shape(colors.panel)
        panel.elevation = dp(8).toFloat()
        panelTitle.textSize = 14f
        panelTitle.setTextColor(colors.muted)
        (panelTitle.parent as LinearLayout).setPadding(dp(16), 0, dp(4), 0)
        closeButton.textSize = 26f
        closeButton.layoutParams = closeButton.layoutParams.apply { width = dp(48); height = dp(48) }
        toolbar.setPadding(dp(4), dp(4), dp(4), dp(6))
        fun styleAction(view: TextView) {
            view.setTextColor(colors.accent)
            view.background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(colors.accent, 48)),
                null, shape(Color.WHITE, 16))
        }
        styleAction(closeButton)
        for (index in 0 until toolbar.childCount) (toolbar.getChildAt(index) as TextView).let {
            styleAction(it)
            it.textSize = 12f
            it.minimumHeight = dp(48)
            it.setPadding(dp(2), dp(8), dp(2), dp(8))
        }
    }

    private fun openEditor(page: String, addApp: Boolean = false, itemId: String? = null) {
        closePanel()
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_PAGE, page)
            .putExtra(MainActivity.EXTRA_ADD_APP, addApp)
        itemId?.let { intent.putExtra(MainActivity.EXTRA_ITEM_ID, it) }
        try { startActivity(intent) }
        catch (_: RuntimeException) { Toast.makeText(this, R.string.app_unavailable, Toast.LENGTH_SHORT).show() }
    }

    private fun space(): OverlayGeometry.Space {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windows.currentWindowMetrics
            val insets = metrics.windowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = metrics.windowInsets.getInsets(WindowInsets.Type.ime())
            return OverlayGeometry.Space(metrics.bounds.width(), metrics.bounds.height(),
                insets.left, insets.top, insets.right, insets.bottom, ime.bottom,
                metrics.windowInsets.isVisible(WindowInsets.Type.ime()))
        }
        val size = Point()
        @Suppress("DEPRECATION")
        windows.defaultDisplay.getRealSize(size)
        val visible = Rect()
        if (handleAttached) handle.getWindowVisibleDisplayFrame(visible)
        @Suppress("DEPRECATION")
        val insets = if (handleAttached) handle.rootWindowInsets else null
        @Suppress("DEPRECATION")
        val bottom = insets?.stableInsetBottom ?: 0
        val imeBottom = if (visible.bottom > 0) (size.y - visible.bottom).coerceAtLeast(0) else bottom
        @Suppress("DEPRECATION")
        return OverlayGeometry.Space(size.x, size.y, insets?.stableInsetLeft ?: 0,
            insets?.stableInsetTop ?: 0, insets?.stableInsetRight ?: 0, bottom,
            imeBottom, imeBottom > bottom + dp(80))
    }

    private fun positioned(placement: OverlayGeometry.Placement, windowFlags: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(placement.width, placement.height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            windowFlags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = placement.x
            y = placement.y
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

    private fun handleParams(available: OverlayGeometry.Space = space()): WindowManager.LayoutParams {
        val prefs = HandlePreferences(this)
        // Legacy backups may retain insetDp, but the visible stripe now always hugs the selected edge.
        val placement = OverlayGeometry.handle(available, dp(prefs.widthDp), dp(prefs.heightDp), 0,
            dp(prefs.offsetDp), prefs.side == "left", prefs.avoidKeyboard)
        return positioned(placement, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            if (prefs.avoidKeyboard) WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM else 0)
    }

    private fun panelParams(available: OverlayGeometry.Space = space()): WindowManager.LayoutParams {
        val placement = OverlayGeometry.panel(available, dp(UiPreferences(this).panelWidthDp), dp(SidebarStyle.MAX_HEIGHT_DP),
            dp(SidebarStyle.RIGHT_MARGIN_DP), HandlePreferences(this).side == "left")
        val focusFlags = if (panelPreservesIme) WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM else 0
        return positioned(placement, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or focusFlags)
    }

    private fun animationsEnabled(): Boolean =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    private fun travel(): Float = dp(UiPreferences(this).panelWidthDp).toFloat() *
        if (HandlePreferences(this).side == "left") -1f else 1f

    private fun configureBack() {
        if (Build.VERSION.SDK_INT < 33) return
        if (panelPreservesIme) {
            backHandler?.unregister()
            backHandler = null
        } else panel.post {
            if (panelAttached && !panelPreservesIme && backHandler == null) backHandler = BackHandlerApi33.attach(panel) { closePanel() }
        }
    }

    private fun openPanel() {
        if (!Settings.canDrawOverlays(this)) {
            RuntimeState(this).setError("Overlay permission was revoked.")
            stopSelf()
            return
        }
        transition.incrementAndGet()
        try {
            val newlyAttached = !panelAttached
            val travel = travel()
            panelPreservesIme = space().imeVisible
            panel.animate().cancel()
            if (newlyAttached) {
                // Prime the reused root before attaching it so neither a stale transparent
                // close state nor the first unshifted frame can flash on screen.
                panel.translationX = travel
                panel.alpha = 1f
                windows.addView(panel, panelParams())
                panelAttached = true
            } else {
                panel.alpha = 1f
                windows.updateViewLayout(panel, panelParams())
            }
            if (!panelPreservesIme) panel.requestFocus()
            configureBack()
            if (newlyAttached) handle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            panel.animate().translationX(0f).alpha(1f)
                .setDuration(if (animationsEnabled()) SidebarStyle.ANIMATION_MS else 0L).start()
        } catch (failure: RuntimeException) {
            RuntimeState(this).setError("Overlay failed: ${failure.javaClass.simpleName}")
            stopSelf()
        }
    }

    private fun closePanel() {
        if (!panelAttached) return
        val request = transition.incrementAndGet()
        val travel = travel()
        panel.animate().cancel()
        panel.animate().translationX(travel).alpha(0f)
            .setDuration(if (animationsEnabled()) SidebarStyle.ANIMATION_MS else 0L)
            .withEndAction {
                if (request == transition.get() && panelAttached) {
                    // Commit one fully transparent frame before destroying the overlay surface.
                    // OxygenOS can otherwise briefly composite the root at its old transform while
                    // WindowManager tears the surface down, producing a visible close flicker.
                    panel.alpha = 0f
                    panel.postOnAnimation {
                        if (request == transition.get() && panelAttached) {
                            if (Build.VERSION.SDK_INT >= 33) backHandler?.unregister()
                            backHandler = null
                            try { windows.removeView(panel) } catch (_: RuntimeException) { }
                            panelAttached = false
                        }
                    }
                }
            }.start()
    }

    private fun refreshGeometry(force: Boolean = false) {
        val now = space()
        if (!force && now == lastSpace) return
        lastSpace = now
        try {
            if (handleAttached) {
                val visual = handle.getChildAt(0)
                if (visual != null) {
                    visual.layoutParams = (visual.layoutParams as FrameLayout.LayoutParams).apply {
                        width = dp(SidebarStyle.HANDLE_STRIPE_WIDTH_DP)
                        height = handleParams(now).height
                        gravity = handleGravity(HandlePreferences(this@FloatingPanelService).side)
                    }
                }
                windows.updateViewLayout(handle, handleParams(now))
            }
            if (panelAttached) {
                panelPreservesIme = now.imeVisible
                windows.updateViewLayout(panel, panelParams(now))
                if (!panelPreservesIme) panel.requestFocus()
                configureBack()
            }
        } catch (failure: RuntimeException) {
            RuntimeState(this).setError("Overlay geometry failed: ${failure.javaClass.simpleName}")
            stopSelf()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::grid.isInitialized) applyAppearance()
        refreshGeometry(force = true)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::apps.isInitialized) apps.trim()
    }

    override fun onDestroy() {
        loadGeneration++
        transition.incrementAndGet()
        if (Build.VERSION.SDK_INT >= 31 && ::overlayContext.isInitialized) overlayContext.unregisterComponentCallbacks(visualConfiguration)
        permissionWatcher?.close()
        permissionWatcher = null
        ShelfRuntime.removeObserver(this, shelfObserver)
        if (receiverRegistered) {
            try { unregisterReceiver(packages) } catch (_: RuntimeException) { /* already unregistered */ }
        }
        if (Build.VERSION.SDK_INT >= 33) backHandler?.unregister()
        backHandler = null
        if (::panel.isInitialized) {
            panel.animate().cancel()
            if (panelAttached) try { windows.removeView(panel) } catch (_: RuntimeException) { }
        }
        if (::handle.isInitialized && handleAttached) {
            try { windows.removeView(handle) } catch (_: RuntimeException) { }
        }
        if (::grid.isInitialized) grid.destroy()
        handleAttached = false
        panelAttached = false
        isRunning = false
        (application as SideFlowApp).notifyRuntimeChanged()
        super.onDestroy()
    }
}
