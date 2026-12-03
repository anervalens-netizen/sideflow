package eu.astancu.sideflow

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run only on a disposable Android emulator: this starts the real service and its storage lifecycle.
 * Exercises real windows and system input dispatch without production hooks or reflection.
 */
@RunWith(AndroidJUnit4::class)
class OverlayBehaviorInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private lateinit var context: Context
    private var host: OverlayTestActivity? = null
    private var originalPreferences: Map<String, Map<String, *>> = emptyMap()
    private var originalAppOp = AppOpsManager.MODE_DEFAULT
    private var originalAccessibilityFlags: Int? = null
    private var hardwareImeSettingCaptured = false
    private var originalHardwareImeSetting: String? = null
    private var originallyRunning = false

    @Before fun startRealOverlay() {
        assumeTrue("Modern window-inset behavior requires API 30+", Build.VERSION.SDK_INT >= 30)
        assumeTrue("Real overlay tests run only on disposable emulators", Build.HARDWARE in setOf("ranchu", "goldfish"))
        context = instrumentation.targetContext
        originalPreferences = listOf("minimal_handle", "minimal_appearance", "minimal_runtime")
            .associateWith { name -> HashMap(context.getSharedPreferences(name, Context.MODE_PRIVATE).all) }
        originalAppOp = context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), context.packageName)
        originallyRunning = FloatingPanelService.isRunning
        originalHardwareImeSetting = Settings.Secure.getString(context.contentResolver, "show_ime_with_hard_keyboard")
        hardwareImeSettingCaptured = true
        shell("settings put secure show_ime_with_hard_keyboard 1")
        onMain { ServiceControl.stop(context) }
        await("Previous overlay stops") { !FloatingPanelService.isRunning }
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        await("Overlay permission is granted") { Settings.canDrawOverlays(context) }
        assertTrue(HandlePreferences(context).apply(HandleSettings()))
        assertTrue(UiPreferences(context).apply(UiSettings()))

        val info = automation.serviceInfo
        originalAccessibilityFlags = info.flags
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        // The disposable CI emulator may start its tests behind keyguard or with the
        // display asleep. Make the test host visible before exercising real input.
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        host = instrumentation.startActivitySync(Intent(context, OverlayTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as OverlayTestActivity
        onMain {
            host!!.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            host!!.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        shell("wm dismiss-keyguard")
        try {
            await("Debug host has focus in portrait", timeoutMs = 20_000) {
                onMain {
                    val bounds = host!!.windowManager.currentWindowMetrics.bounds
                    host!!.hasWindowFocus() && bounds.height() > bounds.width()
                }
            }
        } catch (failure: AssertionError) {
            val windows = shell("dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp|mObscuringWindow'").take(2000)
            val state = onMain {
                val bounds = host!!.windowManager.currentWindowMetrics.bounds
                "focus=${host!!.hasWindowFocus()} bounds=$bounds"
            }
            throw AssertionError("${failure.message}; $state; $windows", failure)
        }
        onMain { host!!.window.insetsController?.hide(WindowInsets.Type.ime()) }
        await("Previous keyboard is hidden") { keyboardTop() == null && imeLayer() == null }
        assertTrue(onMain { RuntimeState(context).setEnabled(true) && ServiceControl.start(host!!) })
        await("Tap bar is visible") { FloatingPanelService.isRunning && handleWindow() != null }
    }

    @After fun restoreEnvironment() {
        if (!::context.isInitialized) return
        try {
            onMain { ServiceControl.stop(context) }
            await("Test overlay is removed") { !FloatingPanelService.isRunning && handleWindow() == null && panelWindow() == null }
        } finally {
            try {
                for ((name, values) in originalPreferences) restore(context.getSharedPreferences(name, Context.MODE_PRIVATE), values)
                val mode = when (originalAppOp) {
                    AppOpsManager.MODE_ALLOWED -> "allow"
                    AppOpsManager.MODE_IGNORED -> "ignore"
                    AppOpsManager.MODE_ERRORED -> "deny"
                    AppOpsManager.MODE_FOREGROUND -> "foreground"
                    else -> "default"
                }
                shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW $mode")
                if (originallyRunning && host != null) {
                    assertTrue(onMain { ServiceControl.start(host!!) })
                    await("Original running state is restored") { FloatingPanelService.isRunning }
                }
            } finally {
                try {
                    if (hardwareImeSettingCaptured) {
                        val old = originalHardwareImeSetting
                        if (old == null) shell("settings delete secure show_ime_with_hard_keyboard")
                        else shell("settings put secure show_ime_with_hard_keyboard ${shellQuote(old)}")
                    }
                } finally {
                    onMain { host?.finish() }
                    originalAccessibilityFlags?.let { flags ->
                        automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
                    }
                }
            }
        }
    }

    @Test fun expandedTapTargetOpensAndOutsideAndBackDismiss() {
        val bar = awaitHandle()
        assertTrue("The touch target is wider than the visible stripe", kotlin.math.abs(dp(28) - bar.bounds.width()) <= 2)
        // This point is outside the narrow stripe on the right edge but inside the 28 dp touch target.
        tap(bar.bounds.left + dp(3), bar.bounds.centerY())
        val first = awaitPanel("Expanded area opens panel")
        assertNull("No close button in the clean panel", findWindow(context.getString(R.string.sf_panel_close)))
        tap(first.bounds.left / 2, first.bounds.centerY())
        await("Outside touch removes panel") { !windowPresent(first.id) }

        tap(awaitHandle().bounds)
        val second = awaitPanel("Panel reopens for outside touch")
        tap(second.bounds.left / 2, second.bounds.centerY())
        await("Outside touch removes panel") { !windowPresent(second.id) }

        tap(awaitHandle().bounds)
        val third = awaitPanel("Panel reopens for Back")
        assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        await("Back removes panel") { !windowPresent(third.id) }
        assertFalse("Back must not finish the host activity", onMain { host!!.isFinishing })
    }

    @Test fun openingAboveKeyboardPreservesImeAndTyping() {
        val originalBar = Rect(awaitHandle().bounds)
        onMain {
            host!!.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            host!!.editor.requestFocus()
            host!!.getSystemService(InputMethodManager::class.java).showSoftInput(host!!.editor, InputMethodManager.SHOW_IMPLICIT)
        }
        await("Host keyboard appears") { keyboardTop() != null && imeLayer() != null }
        await("Bar moves above keyboard") {
            val top = keyboardTop()
            val bar = handleWindow()
            top != null && bar != null && bar.bounds.bottom <= top + 2
        }
        tap(awaitHandle().bounds)
        val aboveKeyboard = awaitPanel("Panel opens above keys with IME visible and stays below its window") { panel ->
            val top = keyboardTop()
            top != null && panel.bounds.bottom <= top + 2 && panel.imeLayer != null && panel.layer < panel.imeLayer
        }
        assertTrue("Overlay must remain below IME in window order", aboveKeyboard.layer < requireNotNull(aboveKeyboard.imeLayer))
        assertTrue("Host input keeps focus", onMain { host!!.hasWindowFocus() && host!!.editor.hasFocus() })
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_A)
        await("Typing still reaches the original app") { onMain { host!!.editor.text.toString().contains('a', ignoreCase = true) } }
        assertNotNull("IME remains visible after an actual input event", keyboardTop())
        val opened = awaitPanel("Panel remains available for close after typing")
        tap(opened.bounds.left / 2, opened.bounds.centerY())
        await("Panel closes while keyboard remains") { !windowPresent(opened.id) && keyboardTop() != null }
        assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        await("Keyboard hides and bar returns to its position") {
            keyboardTop() == null && handleWindow()?.bounds == originalBar
        }
    }

    @Test fun rotationRepositionsOpenWindowsWithinDisplay() {
        val originalBar = awaitHandle()
        tap(originalBar.bounds)
        awaitPanel("Panel opens before rotation")
        onMain { host!!.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        val rotated = awaitPanel("Open windows fit landscape bounds") { panel ->
            val display = usableDisplayBounds()
            // The panel can cover the bar's accessibility node. Track its existing window instead.
            val bar = windowBounds(originalBar.id)
            display.width() > display.height() && bar != null && display.contains(bar) && display.contains(panel.bounds)
        }
        tap(rotated.bounds.left / 2, rotated.bounds.centerY())
        await("Close still works after rotation") { !windowPresent(rotated.id) }
        awaitHandle("Tap bar is visible within landscape bounds after closing") { bar ->
            val display = usableDisplayBounds()
            display.width() > display.height() && display.contains(bar.bounds)
        }
    }

    private data class LocatedWindow(val id: Int, val bounds: Rect, val nodeBounds: Rect, val layer: Int, val imeLayer: Int?)

    private fun handleWindow() = findWindow(context.getString(R.string.open_sidebar))
    private fun panelWindow() = findWindow(context.getString(R.string.app_name))

    private fun awaitHandle(message: String = "Tap bar is visible again", predicate: (LocatedWindow) -> Boolean = { true }): LocatedWindow {
        var observed: LocatedWindow? = null
        // Removing a covering window and updating the handle's accessibility visibility are asynchronous.
        // Return the successful observation instead of doing another, unguarded accessibility lookup.
        await(message) {
            val candidate = handleWindow()
            if (candidate != null && predicate(candidate)) {
                observed = candidate
                true
            } else false
        }
        return requireNotNull(observed)
    }

    private fun awaitPanel(message: String, predicate: (LocatedWindow) -> Boolean = { true }): LocatedWindow {
        var observed: LocatedWindow? = null
        await(message) {
            val candidate = panelWindow()
            if (candidate != null && predicate(candidate)) {
                observed = candidate
                true
            } else false
        }
        return requireNotNull(observed)
    }

    @Suppress("DEPRECATION")
    private fun findWindow(description: String): LocatedWindow? {
        val windows = automation.windows
        try {
            // Compare panel and IME layers from the same accessibility window snapshot.
            val imeLayer = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.layer
            for (window in windows) {
                val root = window.root ?: continue
                try {
                    val node = findBounds(root, description) ?: continue
                    val bounds = Rect().also { window.getBoundsInScreen(it) }
                    return LocatedWindow(window.id, bounds, node, window.layer, imeLayer)
                } finally { root.recycle() }
            }
            return null
        } finally { windows.forEach { it.recycle() } }
    }

    @Suppress("DEPRECATION")
    private fun findBounds(node: AccessibilityNodeInfo, description: String): Rect? {
        if (node.contentDescription?.toString() == description && node.isVisibleToUser) {
            return Rect().also { node.getBoundsInScreen(it) }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try { findBounds(child, description)?.let { return it } }
            finally { child.recycle() }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun imeLayer(): Int? {
        val windows = automation.windows
        return try { windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.layer }
        finally { windows.forEach { it.recycle() } }
    }

    @Suppress("DEPRECATION")
    private fun windowPresent(id: Int): Boolean {
        val windows = automation.windows
        return try { windows.any { it.id == id } }
        finally { windows.forEach { it.recycle() } }
    }

    @Suppress("DEPRECATION")
    private fun windowBounds(id: Int): Rect? {
        val windows = automation.windows
        return try { windows.firstOrNull { it.id == id }?.let { window -> Rect().also { window.getBoundsInScreen(it) } } }
        finally { windows.forEach { it.recycle() } }
    }

    private fun usableDisplayBounds(): Rect = onMain {
        val metrics = host!!.windowManager.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        Rect(bounds.left + insets.left, bounds.top + insets.top,
            bounds.right - insets.right, bounds.bottom - insets.bottom)
    }

    private fun keyboardTop(): Int? = onMain {
        val activity = host ?: return@onMain null
        val insets = activity.window.decorView.rootWindowInsets ?: return@onMain null
        if (!insets.isVisible(WindowInsets.Type.ime())) null
        else activity.windowManager.currentWindowMetrics.bounds.bottom - insets.getInsets(WindowInsets.Type.ime()).bottom
    }

    private fun dp(value: Int) = (context.resources.displayMetrics.density * value + .5f).toInt()
    private fun tap(bounds: Rect) = tap(bounds.centerX(), bounds.centerY())

    private fun tap(x: Int, y: Int) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        try { assertTrue("Touch down is injected", automation.injectInputEvent(down, true)) }
        finally { down.recycle() }
        SystemClock.sleep(40)
        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        try { assertTrue("Touch up is injected", automation.injectInputEvent(up, true)) }
        finally { up.recycle() }
    }

    private fun await(message: String, timeoutMs: Long = 8_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("$message (runtime error: ${RuntimeState(context).error ?: "none"})")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun restore(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        for ((key, value) in values) when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        }
        assertTrue("Original preferences are restored", editor.commit())
    }
}
