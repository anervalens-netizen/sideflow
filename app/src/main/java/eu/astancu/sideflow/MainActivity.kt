package eu.astancu.sideflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** A native editor with independent load, edit, and document states. */
class MainActivity : Activity() {
    private val catalogWorker = Executors.newSingleThreadExecutor()
    private val fileWorker = Executors.newSingleThreadExecutor()
    private lateinit var shell: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var palette: ThemePalette
    private lateinit var launchers: LauncherRepository
    private var shelf: Shelf? = null
    private var loadError: String? = null
    private var editError: String? = null
    private var recoveryMessage: String? = null
    private var notice: String? = null
    @Volatile private var alive = true
    private var loadRequest = 0
    private var busy = false
    private var loaded = false
    private var page = PAGE_APPS
    private var pendingAdd = false
    private var pendingItem: String? = null
    private var exportKind = "current"
    private var documentSignal: CancellationSignal? = null
    @Volatile private var documentDescriptor: ParcelFileDescriptor? = null
    private val dialogs = mutableSetOf<AlertDialog>()
    private val iconWaiters = mutableMapOf<String, MutableList<WeakReference<ImageView>>>()
    private val scrollPositions = mutableMapOf<String, Int>()
    private val runtimeObserver: () -> Unit = { if (alive && ::shell.isInitialized) render() }
    private val shelfObserver: (Shelf) -> Unit = { updated ->
        shelf = updated
        loadError = null
        if (alive && ::shell.isInitialized) render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(ThemePalette.activityTheme(this))
        super.onCreate(savedInstanceState)
        palette = ThemePalette.resolve(this)
        palette.applyTo(window)
        launchers = LauncherRepository(applicationContext)
        if (savedInstanceState == null) receiveIntent(intent) else {
            page = savedInstanceState.getString("selected_page")?.takeIf { it in setOf(PAGE_APPS, PAGE_APPEARANCE, PAGE_HANDLE) } ?: PAGE_APPS
            pendingAdd = savedInstanceState.getBoolean("pending_add")
            pendingItem = savedInstanceState.getString("pending_item")
            exportKind = savedInstanceState.getString("export_kind")?.takeIf { it in setOf("current", "initial", "previous", "recovery") } ?: "current"
            notice = savedInstanceState.getString("notice")
        }
        shell = column().apply { setBackgroundColor(palette.background) }
        setContentView(shell)
        render()
        load()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dialogs.toList().forEach { it.dismiss() }
        setIntent(intent)
        receiveIntent(intent)
        render()
        consumePendingAction()
    }

    private fun receiveIntent(value: Intent) {
        value.getStringExtra(EXTRA_PAGE)?.takeIf { it in setOf(PAGE_APPS, PAGE_APPEARANCE, PAGE_HANDLE) }?.let { page = it }
        pendingAdd = pendingAdd || value.getBooleanExtra(EXTRA_ADD_APP, false)
        value.getStringExtra(EXTRA_ITEM_ID)?.let { pendingItem = it }
        value.removeExtra(EXTRA_ADD_APP)
        value.removeExtra(EXTRA_ITEM_ID)
        value.removeExtra(EXTRA_PAGE)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selected_page", page)
        outState.putBoolean("pending_add", pendingAdd)
        outState.putString("pending_item", pendingItem)
        outState.putString("export_kind", exportKind)
        outState.putString("notice", notice)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        (application as SideFlowApp).observeRuntime(runtimeObserver)
        ShelfRuntime.observe(this, shelfObserver)
        ShelfRuntime.peek(this)?.let { shelf = it; loadError = null }
        if (::shell.isInitialized) render()
    }

    override fun onPause() {
        (application as SideFlowApp).removeRuntimeObserver(runtimeObserver)
        ShelfRuntime.removeObserver(this, shelfObserver)
        super.onPause()
    }

    private fun load() {
        val current = ++loadRequest
        loadError = null
        ShelfRuntime.load(this) { result, recovery ->
            if (!alive || current != loadRequest) return@load
            recoveryMessage = recovery
            result.fold(onSuccess = { shelf = it; loadError = null; loaded = true; refreshService() }, onFailure = { loadError = errorText(it); loaded = false })
            render()
            consumePendingAction()
        }
    }

    private fun consumePendingAction() {
        if (!alive || !loaded || shelf == null || loadError != null || busy) return
        val item = pendingItem
        pendingItem = null
        if (item != null) {
            pendingAdd = false
            showItemMenu(item)
        } else if (pendingAdd) {
            pendingAdd = false
            chooseApp()
        }
    }

    private fun render() {
        if (::scroll.isInitialized) scrollPositions[scroll.tag as? String ?: page] = scroll.scrollY
        palette = ThemePalette.resolve(this)
        palette.applyTo(window)
        shell.removeAllViews()
        shell.setBackgroundColor(palette.background)
        val header = column().apply { setPadding(dp(20), dp(12), dp(20), dp(8)) }
        val titleRow = row()
        titleRow.addView(label(getString(R.string.app_name), 26f, bold = true), weighted())
        val runtime = RuntimeState(this)
        titleRow.addView(action(if (runtime.enabled) getString(R.string.stop) else getString(R.string.start_sidebar), primary = false) {
            if (runtime.enabled) {
                if (!ServiceControl.stop(this)) editError = getString(R.string.stop_failed)
            } else if (runtime.setEnabled(true)) ServiceControl.start(this)
            render()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(titleRow)
        header.addView(label(when {
            FloatingPanelService.isRunning -> getString(R.string.sidebar_running)
            runtime.enabled -> getString(R.string.sidebar_waiting)
            else -> getString(R.string.sidebar_stopped)
        }, 13f, muted = true))
        shell.addView(header)
        val navigation = row().apply { setPadding(dp(12), 0, dp(12), dp(8)) }
        for ((key, title) in listOf(PAGE_APPS to R.string.sf_apps, PAGE_APPEARANCE to R.string.sf_appearance, PAGE_HANDLE to R.string.sf_handle)) {
            navigation.addView(action(getString(title), primary = page == key) {
                page = key
                render()
            }.apply { tag = "page_$key"; textSize = 13f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        shell.addView(navigation)
        body = column().apply { setPadding(dp(16), dp(4), dp(16), dp(24)) }
        scroll = ScrollView(this).apply {
            tag = page
            isFillViewport = true
            addView(body)
        }
        shell.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (!Settings.canDrawOverlays(this)) {
            paragraph(body, getString(R.string.sf_overlay_explanation))
            addAction(body, getString(R.string.allow_overlay)) { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        }
        runtime.error?.let { paragraph(body, it) }
        if (runtime.enabled && !FloatingPanelService.isRunning && Settings.canDrawOverlays(this)) addAction(body, getString(R.string.retry_sidebar)) { ServiceControl.start(this); render() }
        recoveryMessage?.let { paragraph(body, it) }
        editError?.let { paragraph(body, it, strong = true) }
        notice?.let { paragraph(body, it) }
        if (busy) paragraph(body, getString(R.string.sf_saving))
        val current = shelf.takeIf { loaded }
        if (loadError != null) {
            paragraph(body, getString(R.string.shelf_needs_attention, loadError))
            addAction(body, getString(R.string.retry_load)) { load(); render() }
            addAction(body, getString(R.string.sf_recovery_archive)) { startExport("recovery") }
        } else if (current == null) paragraph(body, getString(R.string.loading_shelf))
        else when (page) {
            PAGE_APPEARANCE -> renderAppearance()
            PAGE_HANDLE -> renderHandle()
            else -> renderApps(current)
        }
        val position = scrollPositions[page] ?: 0
        scroll.post { if (alive) scroll.scrollTo(0, position) }
    }

    private fun renderApps(current: Shelf) {
        paragraph(body, getString(R.string.sf_apps_summary, current.sections.sumOf { it.items.size }, current.sections.size))
        val buttons = row()
        buttons.addView(action(getString(R.string.add_app), true) { chooseApp() }.apply { tag = "add_app" }, weighted())
        buttons.addView(action(getString(R.string.sf_new_group)) { editName(getString(R.string.sf_new_group), "", 128) { name -> edit { it.createSection(name) } } }, weighted())
        body.addView(buttons)
        if (current.sections.isEmpty()) paragraph(body, getString(R.string.sf_no_groups))
        current.sections.forEach { section ->
            val card = card(body)
            val titleRow = row()
            titleRow.addView(label(section.title, 18f, bold = true), weighted())
            titleRow.addView(menuButton(getString(R.string.sf_group_options, section.title)) { showSectionMenu(section.id) })
            card.addView(titleRow)
            if (section.items.isEmpty()) {
                paragraph(card, getString(R.string.empty_section))
                addAction(card, getString(R.string.add_app)) { chooseApp(section.id) }
            }
            section.items.forEach { item ->
                val itemRow = row().apply { minimumHeight = dp(64) }
                val image = ImageView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                itemRow.addView(image, LinearLayout.LayoutParams(dp(42), dp(42)).apply { setMargins(0, dp(8), dp(12), dp(8)) })
                loadIcon(item.reference, image)
                itemRow.addView(label(displayName(item), 16f).apply { maxLines = 2 }, weighted())
                itemRow.addView(menuButton(getString(R.string.sf_app_options, displayName(item))) { showItemMenu(item.id) })
                card.addView(itemRow)
            }
        }
    }

    private fun renderAppearance() {
        paragraph(body, getString(R.string.sf_appearance_note))
        val preferences = UiPreferences(this)
        val theme = card(body)
        sectionTitle(theme, getString(R.string.sf_theme))
        val themeNames = listOf("system" to R.string.sf_theme_system, "light" to R.string.sf_theme_light, "dark" to R.string.sf_theme_dark, "oled" to R.string.sf_theme_oled)
        themeNames.chunked(2).forEach { options ->
            val line = row()
            options.forEach { (key, title) -> line.addView(action(getString(title), primary = preferences.themeMode == key) {
                preferences.themeMode = key
                refreshService()
                recreate()
            }, weighted()) }
            theme.addView(line)
        }
        val sizing = card(body)
        slider(sizing, getString(R.string.sf_panel_width), 160, 280, preferences.panelWidthDp) { preferences.panelWidthDp = it; refreshService() }
        slider(sizing, getString(R.string.sf_icon_size), 40, 64, preferences.iconSizeDp) { preferences.iconSizeDp = it; refreshService() }
        toggle(sizing, getString(R.string.sf_compact), preferences.compact) { preferences.compact = it; refreshService() }
        toggle(sizing, getString(R.string.sf_haptics), preferences.haptics) { preferences.haptics = it; refreshService() }
        renderBackups()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            addAction(body, getString(R.string.allow_notification)) { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        }
    }

    private fun renderHandle() {
        val preferences = HandlePreferences(this)
        paragraph(body, getString(R.string.sf_handle_note))
        val geometry = card(body)
        sectionTitle(geometry, getString(R.string.sf_handle_side))
        val sides = row()
        for ((key, title) in listOf("left" to R.string.sf_left, "right" to R.string.sf_right)) {
            sides.addView(action(getString(title), primary = preferences.side == key) { preferences.side = key; refreshService(); render() }, weighted())
        }
        geometry.addView(sides)
        slider(geometry, getString(R.string.sf_touch_width), 16, 40, preferences.widthDp) { preferences.widthDp = it; refreshService() }
        slider(geometry, getString(R.string.sf_handle_transparency), HandleSettings.TRANSPARENCY_MIN, HandleSettings.TRANSPARENCY_MAX,
            preferences.transparencyPercent, percentage = true) { preferences.transparencyPercent = it; refreshService() }
        slider(geometry, getString(R.string.handle_size), 48, 200, preferences.heightDp) { preferences.heightDp = it; refreshService() }
        slider(geometry, getString(R.string.handle_position), -500, 500, preferences.offsetDp) { preferences.offsetDp = it; refreshService() }
        val keyboard = card(body)
        toggle(keyboard, getString(R.string.sf_avoid_keyboard), preferences.avoidKeyboard) { preferences.avoidKeyboard = it; refreshService() }
        paragraph(keyboard, getString(R.string.sf_keyboard_note))
        addAction(body, getString(R.string.sf_comfort_defaults)) {
            preferences.widthDp = 28
            preferences.avoidKeyboard = true
            refreshService()
            render()
        }
    }

    private fun renderBackups() {
        val backups = card(body)
        sectionTitle(backups, getString(R.string.sf_backup_title))
        paragraph(backups, getString(R.string.sf_backup_note))
        addAction(backups, getString(R.string.sf_export)) { startExport("current") }
        addAction(backups, getString(R.string.sf_import)) {
            runCatching {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
                }, REQUEST_IMPORT)
            }.onFailure { showFailure(it) }
        }
        addAction(backups, getString(R.string.sf_saved_copies)) {
            show(AlertDialog.Builder(this).setTitle(R.string.sf_saved_copies)
                .setItems(arrayOf(getString(R.string.sf_initial_copy), getString(R.string.sf_previous_copy), getString(R.string.sf_recovery_archive))) { _, choice ->
                    startExport(listOf("initial", "previous", "recovery")[choice])
                }.setNegativeButton(android.R.string.cancel, null).create())
        }
    }

    private fun startExport(kind: String) {
        exportKind = kind
        if (kind == "recovery") {
            confirm(getString(R.string.sf_recovery_archive), getString(R.string.sf_recovery_note), getString(R.string.sf_export)) { openExportPicker() }
        } else openExportPicker()
    }

    private fun openExportPicker() {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "SideFlow-$exportKind-$date.json")
            }, REQUEST_EXPORT)
        }.onFailure { showFailure(it) }
    }

    @Deprecated("Uses the platform document picker without an additional activity dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQUEST_EXPORT) exportTo(uri)
        if (requestCode == REQUEST_IMPORT) readImport(uri)
    }

    private fun exportTo(uri: Uri) {
        busy = true
        editError = null
        notice = null
        render()
        ShelfRuntime.export(this, exportKind) { result ->
            if (!alive) return@export
            result.fold(onSuccess = { content ->
                val signal = CancellationSignal().also { documentSignal = it }
                fileWorker.execute {
                    val written = runCatching {
                        val descriptor = contentResolver.openFileDescriptor(uri, "wt", signal)
                            ?: error(getString(R.string.sf_document_unavailable))
                        documentDescriptor = descriptor
                        try {
                            check(alive) { getString(R.string.sf_operation_cancelled) }
                            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { it.write(content.toByteArray(Charsets.UTF_8)); it.flush() }
                        } finally {
                            runCatching { descriptor.close() }
                            documentDescriptor = null
                        }
                    }
                    runOnUiThread {
                        if (!alive) return@runOnUiThread
                        busy = false
                        documentSignal = null
                        written.fold(onSuccess = { notice = getString(R.string.sf_export_done) }, onFailure = { editError = getString(R.string.sf_export_failed, errorText(it)) })
                        render()
                    }
                }
            }, onFailure = { busy = false; showFailure(it) })
        }
    }

    private fun readImport(uri: Uri) {
        busy = true
        editError = null
        notice = null
        render()
        val signal = CancellationSignal().also { documentSignal = it }
        fileWorker.execute {
            val result = runCatching {
                val descriptor = contentResolver.openFileDescriptor(uri, "r", signal)
                    ?: error(getString(R.string.sf_document_unavailable))
                documentDescriptor = descriptor
                try {
                    check(alive) { getString(R.string.sf_operation_cancelled) }
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { ShelfBackupCodec.decode(ShelfBackupCodec.read(it)) }
                } finally {
                    runCatching { descriptor.close() }
                    documentDescriptor = null
                }
            }
            runOnUiThread {
                if (!alive) return@runOnUiThread
                busy = false
                documentSignal = null
                result.fold(onSuccess = { backup ->
                    render()
                    val count = backup.shelf.sections.sumOf { it.items.size }
                    confirm(getString(R.string.sf_restore_title), getString(R.string.sf_restore_preview, count, backup.shelf.sections.size), getString(R.string.sf_restore)) {
                        busy = true
                        render()
                        ShelfRuntime.restore(this, backup) { restored ->
                            if (!alive) return@restore
                            busy = false
                            restored.fold(onSuccess = {
                                shelf = it
                                loadError = null
                                editError = null
                                recoveryMessage = null
                                notice = getString(R.string.sf_restore_done)
                                refreshService()
                                recreate()
                            }, onFailure = {
                                editError = errorText(it)
                                loaded = false
                                render()
                                load()
                            })
                        }
                    }
                }, onFailure = { editError = getString(R.string.sf_import_failed, errorText(it)); render() })
            }
        }
    }

    private fun showSectionMenu(sectionId: String) {
        val current = shelf ?: return
        val index = current.sections.indexOfFirst { it.id == sectionId }
        if (index < 0) return
        val section = current.sections[index]
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        choices += getString(R.string.add_app) to { chooseApp(sectionId) }
        choices += getString(R.string.sf_rename) to { editName(getString(R.string.sf_group_name), section.title, 128) { name -> edit { it.renameSection(sectionId, name) } } }
        if (index > 0) choices += getString(R.string.sf_move_up) to { edit { it.moveSection(sectionId, index - 1) } }
        if (index < current.sections.lastIndex) choices += getString(R.string.sf_move_down) to { edit { it.moveSection(sectionId, index + 1) } }
        choices += getString(R.string.sf_delete_group) to {
            confirm(getString(R.string.sf_delete_group), getString(R.string.sf_delete_group_confirm, section.title, section.items.size), getString(R.string.sf_delete)) { edit { it.removeSection(sectionId) } }
        }
        showMenu(section.title, choices)
    }

    private fun showItemMenu(itemId: String) {
        val current = shelf ?: return
        val section = current.sections.firstOrNull { group -> group.items.any { it.id == itemId } } ?: return
        val index = section.items.indexOfFirst { it.id == itemId }
        val item = section.items[index]
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        choices += getString(R.string.sf_move_group) to {
            val targets = shelf?.sections?.filter { it.id != section.id }.orEmpty()
            if (targets.isEmpty()) {
                editName(getString(R.string.sf_new_group), "", 128) { name ->
                    edit { before -> before.createSection(name).let { added -> added.moveItem(itemId, added.sections.last().id) } }
                }
            } else show(AlertDialog.Builder(this).setTitle(R.string.sf_move_group).setItems(targets.map { it.title }.toTypedArray()) { _, choice ->
                edit { it.moveItem(itemId, targets[choice].id) }
            }.setNegativeButton(android.R.string.cancel, null).create())
        }
        if (index > 0) choices += getString(R.string.sf_move_up) to { edit { it.moveItem(itemId, section.id, index - 1) } }
        if (index < section.items.lastIndex) choices += getString(R.string.sf_move_down) to { edit { it.moveItem(itemId, section.id, index + 1) } }
        choices += getString(R.string.sf_rename) to { editName(getString(R.string.sf_app_name), displayName(item), 256) { name -> edit { it.renameItem(itemId, name) } } }
        choices += getString(R.string.remove) to {
            confirm(getString(R.string.remove), getString(R.string.sf_remove_confirm, displayName(item)), getString(R.string.remove)) { edit { it.remove(itemId) } }
        }
        showMenu(displayName(item), choices)
    }

    private fun showMenu(title: String, choices: List<Pair<String, () -> Unit>>) {
        show(AlertDialog.Builder(this).setTitle(title).setItems(choices.map { it.first }.toTypedArray()) { _, selected ->
            if (!busy) choices[selected].second()
        }.setNegativeButton(android.R.string.cancel, null).create())
    }

    private fun chooseApp(targetSection: String? = null) {
        if (busy || !loaded || shelf == null) return
        val box = column().apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val search = EditText(this).apply {
            hint = getString(R.string.search_apps)
            setSingleLine(true)
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            tag = "app_search"
        }
        val status = label(getString(R.string.loading_shelf), 13f, muted = true)
        val list = ListView(this).apply { dividerHeight = 0 }
        box.addView(search)
        box.addView(status)
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)))
        val dialog = AlertDialog.Builder(this).setTitle(R.string.add_app).setView(box)
            .setNegativeButton(android.R.string.cancel, null).create()
        val visible = mutableListOf<LauncherRepository.App>()
        var discovered: List<LauncherRepository.App> = emptyList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = visible[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val app = visible[position]
                val appRow = row().apply { minimumHeight = dp(64); setPadding(dp(4), dp(6), dp(4), dp(6)) }
                val icon = ImageView(this@MainActivity).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                appRow.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
                loadIcon(app.packageName, icon)
                val text = column()
                text.addView(label(app.label, 16f))
                val existing = shelf?.sections?.any { section -> section.items.any { it.reference == app.packageName } } == true
                text.addView(label(if (existing) getString(R.string.sf_already_added) else app.packageName, 12f, muted = true).apply { maxLines = 1 })
                appRow.addView(text, weighted())
                return appRow
            }
        }
        list.adapter = adapter
        fun filter(query: String) {
            visible.clear()
            visible.addAll(discovered.filter { it.label.contains(query, true) || it.packageName.contains(query, true) })
            adapter.notifyDataSetChanged()
            status.text = if (visible.isEmpty()) getString(R.string.sf_no_results) else getString(R.string.sf_catalog_count, visible.size)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = filter(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        show(dialog)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        catalogWorker.execute {
            val result = runCatching { launchers.list() }
            runOnUiThread {
                if (!alive || !dialog.isShowing) return@runOnUiThread
                result.fold(onSuccess = { discovered = it; filter(search.text.toString()) }, onFailure = { status.text = getString(R.string.catalog_failed, errorText(it)) })
            }
        }
        list.setOnItemClickListener { _, _, index, _ ->
            val selected = visible.getOrNull(index) ?: return@setOnItemClickListener
            dialog.dismiss()
            val existing = shelf?.sections?.flatMap { it.items }?.firstOrNull { it.reference == selected.packageName }
            if (existing != null) { showItemMenu(existing.id); return@setOnItemClickListener }
            if (targetSection != null) { edit { it.add(targetSection, selected.packageName, selected.label) }; return@setOnItemClickListener }
            val sections = shelf?.sections?.takeIf { it.isNotEmpty() } ?: Shelf.empty().sections
            if (sections.size == 1) edit { it.add(sections.single().id, selected.packageName, selected.label) }
            else show(AlertDialog.Builder(this).setTitle(getString(R.string.section_for_app, selected.label))
                .setItems(sections.map { it.title }.toTypedArray()) { _, which -> edit { it.add(sections[which].id, selected.packageName, selected.label) } }
                .setNegativeButton(android.R.string.cancel, null).create())
        }
    }

    private fun edit(change: (Shelf) -> Shelf) {
        if (busy) return
        busy = true
        editError = null
        notice = null
        render()
        ShelfRuntime.update(this, change) { result ->
            if (!alive) return@update
            busy = false
            result.fold(onSuccess = { shelf = it; loadError = null }, onFailure = { editError = getString(R.string.edit_failed, errorText(it)) })
            render()
            consumePendingAction()
        }
    }

    private fun editName(title: String, value: String, limit: Int, saved: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(value)
            selectAll()
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(limit))
            setTextColor(palette.text)
            contentDescription = title
        }
        val box = column().apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton(R.string.sf_save, null).setNegativeButton(android.R.string.cancel, null).create()
        show(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isBlank()) input.error = getString(R.string.sf_name_required)
            else { dialog.dismiss(); saved(name) }
        }
    }

    private fun confirm(title: String, message: String, positive: String, confirmed: () -> Unit) {
        show(AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(positive) { _, _ -> if (!busy) confirmed() }
            .setNegativeButton(android.R.string.cancel, null).create())
    }

    private fun show(dialog: AlertDialog) {
        dialogs.add(dialog)
        dialog.setOnDismissListener { dialogs.remove(dialog) }
        dialog.show()
        for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.apply { isAllCaps = false; setTextColor(palette.accent); minHeight = dp(48) }
        }
    }

    private fun loadIcon(packageName: String, view: ImageView) {
        view.setImageResource(android.R.drawable.sym_def_app_icon)
        launchers.cachedIcon(packageName)?.let { view.setImageBitmap(it); return }
        if (launchers.isMissing(packageName)) return
        val waiters = iconWaiters[packageName]
        if (waiters != null) { waiters.add(WeakReference(view)); return }
        iconWaiters[packageName] = mutableListOf(WeakReference(view))
        catalogWorker.execute {
            val icon = runCatching { launchers.loadIcon(packageName, dp(52)) }.getOrNull()
            if (icon != null) launchers.cacheIcon(packageName, icon) else launchers.markMissing(packageName)
            runOnUiThread {
                if (!alive) return@runOnUiThread
                iconWaiters.remove(packageName)?.forEach { it.get()?.let { image -> if (icon != null) image.setImageBitmap(icon) } }
            }
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    private fun label(value: String, size: Float = 15f, bold: Boolean = false, muted: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(if (muted) palette.muted else palette.text)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun paragraph(parent: LinearLayout, value: String, strong: Boolean = false) {
        parent.addView(label(value, 14f, bold = strong, muted = !strong).apply { setPadding(0, dp(6), 0, dp(8)) })
    }
    private fun sectionTitle(parent: LinearLayout, value: String) { parent.addView(label(value, 18f, bold = true).apply { setPadding(0, 0, 0, dp(8)) }) }
    private fun rounded(color: Int, radius: Int = 20) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun card(parent: LinearLayout) = column().apply {
        background = rounded(palette.card)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
    }
    private fun action(value: String, primary: Boolean = false, clicked: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 14f
        minHeight = dp(48)
        minimumHeight = dp(48)
        minimumWidth = 0
        minWidth = 0
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(if (primary) palette.onAccent else palette.text)
        background = RippleDrawable(ColorStateList.valueOf(palette.border), rounded(if (primary) palette.accent else palette.input), null)
        isEnabled = !busy
        alpha = if (busy) 0.55f else 1f
        setOnClickListener { if (!busy) clicked() }
    }
    private fun addAction(parent: LinearLayout, value: String, clicked: () -> Unit) {
        parent.addView(action(value, clicked = clicked), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }
    private fun menuButton(description: String, clicked: () -> Unit) = action("⋮", clicked = clicked).apply {
        textSize = 24f
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }
    private fun toggle(parent: LinearLayout, title: String, value: Boolean, changed: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            text = title
            textSize = 15f
            setTextColor(palette.text)
            minimumHeight = dp(56)
            setPadding(0, dp(8), 0, dp(8))
            isChecked = value
            isEnabled = !busy
            setOnCheckedChangeListener { _, checked -> changed(checked) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private fun slider(parent: LinearLayout, title: String, min: Int, max: Int, value: Int, percentage: Boolean = false, changed: (Int) -> Unit) {
        fun formatted(number: Int) = getString(if (percentage) R.string.sf_percentage_dimension else R.string.sf_dimension, title, number)
        val valueLabel = label(formatted(value), 14f).apply { setPadding(0, dp(10), 0, 0) }
        parent.addView(valueLabel)
        parent.addView(SeekBar(this).apply {
            contentDescription = title
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            minimumHeight = dp(48)
            isEnabled = !busy
            progressTintList = ColorStateList.valueOf(palette.accent)
            thumbTintList = ColorStateList.valueOf(palette.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var pending = value
                private var tracking = false
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    pending = min + progress
                    valueLabel.text = formatted(pending)
                    if (fromUser && !tracking) changed(pending)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) { tracking = true }
                override fun onStopTrackingTouch(seekBar: SeekBar?) { tracking = false; changed(pending) }
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private fun displayName(item: ShelfItem) = item.label ?: item.reference.substringAfterLast('.')
    private fun errorText(error: Throwable) = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.sf_unknown_error)
    private fun showFailure(error: Throwable) { editError = errorText(error); render() }
    private fun refreshService() {
        if (!FloatingPanelService.isRunning) return
        runCatching { startService(Intent(this, FloatingPanelService::class.java).setAction(FloatingPanelService.ACTION_REFRESH)) }
            .onFailure { editError = getString(R.string.sf_refresh_failed) }
    }
    private fun dp(value: Int) = SidebarStyle.dp(this, value)

    override fun onDestroy() {
        alive = false
        loadRequest++
        documentSignal?.cancel()
        documentDescriptor?.let { runCatching { it.close() } }
        dialogs.toList().forEach { it.dismiss() }
        iconWaiters.clear()
        catalogWorker.shutdownNow()
        fileWorker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PAGE = "page"
        const val EXTRA_ADD_APP = "add_app"
        const val EXTRA_ITEM_ID = "item_id"
        const val PAGE_APPS = "apps"
        const val PAGE_APPEARANCE = "appearance"
        const val PAGE_HANDLE = "handle"
        private const val REQUEST_EXPORT = 400
        private const val REQUEST_IMPORT = 401
    }
}
