package eu.astancu.sideflow

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.CopyOnWriteArraySet

/** One serialized writer with an atomic current copy and a last-known-good copy. */
class ShelfStore(context: Context) {
    private val app = context.applicationContext
    private val primary = AtomicFile(File(app.filesDir, "minimal-shelf-v2.json"))
    private val good = AtomicFile(File(app.filesDir, "minimal-shelf-v2-good.json"))
    private val restoreJournal = AtomicFile(File(app.filesDir, "minimal-config-restore-pending.json"))
    private val beforeImport = AtomicFile(File(app.filesDir, "minimal-config-before-import.json"))
    private val original = AtomicFile(File(app.filesDir, "minimal-config-original.json"))
    private val originalRaw = AtomicFile(File(app.filesDir, "minimal-config-original-raw.json"))
    @Volatile private var snapshot: Shelf? = null
    private var captureNotice: String? = null
    @Volatile var recoveryMessage: String? = null
        private set

    fun peek(): Shelf? = snapshot

    @Synchronized fun load(): Shelf {
        preserveOriginalRaw()
        recoverInterruptedRestore()
        snapshot?.let { return it }
        val currentExists = exists(primary)
        val goodExists = exists(good)
        val value = when {
            currentExists -> {
                try {
                    ShelfCodec.current(read(primary))
                } catch (failure: Exception) {
                    if (!goodExists) throw IllegalStateException("Shelf is damaged: ${failure.message}", failure)
                    val recovered = try { ShelfCodec.current(read(good)) }
                        catch (other: Exception) { throw IllegalStateException("Both shelf copies are damaged", other) }
                    recoveryMessage = "Am recuperat ultima copie validă. Verifică modificările recente."
                    recovered
                }
            }
            goodExists -> {
                recoveryMessage = "Am recuperat configurația după o salvare întreruptă."
                try { ShelfCodec.current(read(good)) }
                catch (failure: Exception) { throw IllegalStateException("Recovery shelf is damaged", failure) }
            }
            hasPending(primary) || hasPending(good) -> throw IllegalStateException("Interrupted shelf write has no valid recovery copy")
            else -> migrate()
        }
        if (!exists(original)) write(original, ShelfBackupCodec.encode(configuration(value)))
        snapshot = value
        captureNotice?.let { notice -> recoveryMessage = listOfNotNull(recoveryMessage, notice).distinct().joinToString(" ") }
        return value
    }

    @Synchronized fun update(change: (Shelf) -> Shelf): Shelf {
        val before = load()
        val after = change(before)
        val encoded = ShelfCodec.encode(after)
        if (after == before) return before
        write(good, ShelfCodec.encode(before))
        write(primary, encoded)
        snapshot = after
        return after
    }

    @Synchronized fun exportConfiguration(): ConfigurationBackup = configuration(load())

    /** Keeps raw first-run evidence private and offers explicit SAF export for recovery. */
    @Synchronized fun exportArchive(kind: String): String {
        if (kind == "recovery") preserveOriginalRaw() else load()
        val archive = when (kind) {
            "initial" -> original
            "previous" -> beforeImport
            "recovery" -> originalRaw
            else -> error("Copia cerută nu există.")
        }
        require(exists(archive)) { "Nu există încă o copie pentru această opțiune." }
        return archive.openRead().use { ShelfBackupCodec.read(it, if (kind == "recovery") RAW_LIMIT else ShelfBackupCodec.MAX_BYTES) }
    }

    /** The journal is durable before any mutable preference or shelf write. */
    @Synchronized fun restoreConfiguration(incoming: ConfigurationBackup): Shelf {
        val encoded = ShelfBackupCodec.encode(incoming)
        val validated = ShelfBackupCodec.decode(encoded)
        val before = exportConfiguration()
        val encodedBefore = ShelfBackupCodec.encode(before)
        write(restoreJournal, encodedBefore)
        try {
            write(beforeImport, encodedBefore)
            install(validated)
            removeJournal()
            snapshot = validated.shelf
            recoveryMessage = null
            return validated.shelf
        } catch (failure: Exception) {
            snapshot = null
            val rollback = runCatching {
                install(before)
                removeJournal()
                snapshot = before.shelf
            }
            if (rollback.isFailure) throw IllegalStateException(
                "Restaurarea nu s-a încheiat. Copia anterioară este păstrată pentru recuperare; reîncearcă încărcarea.", failure)
            throw IllegalStateException("Restaurarea nu a fost salvată. Configurația anterioară a fost păstrată.", failure)
        }
    }

    private fun configuration(value: Shelf) = ConfigurationBackup(value, UiPreferences(app).snapshot(), HandlePreferences(app).snapshot())

    private fun install(value: ConfigurationBackup) {
        check(UiPreferences(app).apply(value.appearance)) { "Nu am putut salva aspectul." }
        check(HandlePreferences(app).apply(value.handle)) { "Nu am putut salva bara." }
        val encoded = ShelfCodec.encode(value.shelf)
        write(good, encoded)
        write(primary, encoded)
    }

    private fun recoverInterruptedRestore() {
        if (!exists(restoreJournal)) {
            // A pending journal has not committed, so the import has not changed current data.
            if (hasPending(restoreJournal)) File(restoreJournal.baseFile.path + ".new").delete()
            return
        }
        snapshot = null
        val previous = restoreJournal.openRead().use { ShelfBackupCodec.decode(ShelfBackupCodec.read(it)) }
        install(previous)
        removeJournal()
        recoveryMessage = "O restaurare a fost întreruptă. Am revenit la configurația anterioară."
    }

    private fun removeJournal() {
        restoreJournal.delete()
        check(!exists(restoreJournal) && !hasPending(restoreJournal)) { "Nu am putut încheia restaurarea." }
    }

    /** Capture bytes before AtomicFile can recover .bak files or migrate the old shelf. */
    private fun preserveOriginalRaw() {
        if (exists(originalRaw)) return
        val files = JSONObject()
        val omitted = JSONArray()
        var capturedBytes = 0
        for (atomic in listOf(primary, good)) {
            for (suffix in listOf("", ".bak", ".new")) {
                val file = File(atomic.baseFile.path + suffix)
                if (!file.isFile) continue
                if (file.length() > ShelfCodec.MAX_BYTES) {
                    omitted.put(JSONObject().put("name", file.name).put("bytes", file.length()).put("reason", "oversized"))
                    continue
                }
                val bytes = file.inputStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= ShelfCodec.MAX_BYTES) { "Copia inițială este prea mare." }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                if (capturedBytes + encoded.length > CAPTURE_BUDGET) {
                    omitted.put(JSONObject().put("name", file.name).put("bytes", file.length()).put("reason", "archive-budget"))
                } else {
                    files.put(file.name, encoded)
                    capturedBytes += encoded.length
                }
            }
        }
        val prefs = JSONObject()
        for (name in listOf("side_panel_prefs", "minimal_handle", "minimal_appearance")) {
            val values = JSONObject()
            app.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                val allowed = when (name) {
                    "side_panel_prefs" -> setOf("shelf_config_v1", "panel_apps")
                    "minimal_handle" -> setOf("height_dp", "offset_dp", "width_dp", "inset_dp", "side", "avoid_keyboard", "transparency_percent")
                    else -> setOf("theme_mode", "panel_width_dp", "icon_size_dp", "compact", "haptics")
                }
                if (key in allowed) {
                    val saved = JSONObject().put("type", value?.javaClass?.simpleName ?: "null")
                        .put("value", if (value is Set<*>) JSONArray(value.toList()) else value ?: JSONObject.NULL)
                    val savedBytes = saved.toString().toByteArray(Charsets.UTF_8).size
                    if (savedBytes <= ShelfCodec.MAX_BYTES && capturedBytes + savedBytes <= CAPTURE_BUDGET) {
                        values.put(key, saved)
                        capturedBytes += savedBytes
                    } else omitted.put(JSONObject().put("name", "$name/$key").put("reason", "archive-budget"))
                }
            }
            prefs.put(name, values)
        }
        val raw = JSONObject().put("format", "sideflow-recovery-archive").put("version", 1)
            .put("filesBase64", files).put("preferences", prefs).put("omitted", omitted)
            .put("incomplete", omitted.length() > 0).toString(2)
        require(raw.toByteArray(Charsets.UTF_8).size <= RAW_LIMIT) { "Arhiva inițială este prea mare." }
        write(originalRaw, raw)
        if (omitted.length() > 0) captureNotice = "Arhiva inițială este parțială: unele date depășesc limita arhivei. Configurația validă este păstrată separat."
    }

    private fun migrate(): Shelf {
        val legacy = app.getSharedPreferences("side_panel_prefs", Context.MODE_PRIVATE)
        val value = when {
            legacy.contains("shelf_config_v1") -> ShelfCodec.legacy(
                legacy.getString("shelf_config_v1", null) ?: throw IllegalStateException("Missing legacy shelf"))
            legacy.contains("panel_apps") -> {
                val raw = legacy.getString("panel_apps", null) ?: throw IllegalStateException("Invalid legacy apps")
                val packages = if (raw.isEmpty()) emptyList() else raw.split(',')
                require(packages.size <= 256 && packages.all(Shelf.PACKAGE::matches) && packages.distinct().size == packages.size) { "Invalid legacy apps" }
                Shelf(listOf(ShelfSection("apps", "Aplicații", packages.map { packageName ->
                    ShelfItem(UUID.nameUUIDFromBytes(packageName.toByteArray()).toString(), packageName)
                })))
            }
            else -> Shelf.empty()
        }
        val encoded = ShelfCodec.encode(value)
        // The good copy is created first, so a failed first primary write cannot reseed legacy data.
        write(good, encoded)
        write(primary, encoded)
        return value
    }

    private fun exists(file: AtomicFile): Boolean = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
    private fun hasPending(file: AtomicFile): Boolean = File(file.baseFile.path + ".new").exists()

    private fun read(file: AtomicFile): String = file.openRead().use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= ShelfCodec.MAX_BYTES) { "Shelf exceeds size limit" }
            output.write(buffer, 0, count)
        }
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(output.toByteArray())).toString()
    }

    private fun write(file: AtomicFile, value: String) {
        val output = file.startWrite()
        var finished = false
        try {
            output.write(value.toByteArray(StandardCharsets.UTF_8))
            file.finishWrite(output)
            finished = true
            // AtomicFile can log a failed final rename instead of throwing. Verify the committed bytes.
            check(file.baseFile.isFile) { "Fișierul nu a putut fi salvat." }
            val stored = file.openRead().use { ShelfBackupCodec.read(it, RAW_LIMIT) }
            check(stored == value) { "Configurația salvată nu a trecut verificarea." }
        } catch (failure: Exception) {
            if (!finished) file.failWrite(output)
            throw failure
        }
    }

    companion object {
        private const val CAPTURE_BUDGET = 2 * 1024 * 1024
        private const val RAW_LIMIT = 3 * 1024 * 1024
    }
}

/** A serial queue publishes committed snapshots before any editor UI callback. */
class ShelfQueue(private val target: ShelfStore, private val afterLoad: () -> Unit = {}) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val observers = CopyOnWriteArraySet<(Shelf) -> Unit>()

    fun peek(): Shelf? = target.peek()
    fun observe(observer: (Shelf) -> Unit) { observers.add(observer) }
    fun removeObserver(observer: (Shelf) -> Unit) { observers.remove(observer) }

    fun load(callback: (Result<Shelf>, String?) -> Unit) {
        worker.execute {
            val result = runCatching { target.load() }
            if (result.isSuccess) runCatching { afterLoad() }
            main.post { callback(result, target.recoveryMessage) }
        }
    }

    fun update(change: (Shelf) -> Shelf, callback: (Result<Shelf>) -> Unit) {
        worker.execute {
            val result = runCatching { target.update(change) }
            main.post {
                result.getOrNull()?.let { shelf -> observers.forEach { it(shelf) } }
                callback(result)
            }
        }
    }

    fun export(kind: String, callback: (Result<String>) -> Unit) {
        worker.execute {
            val result = runCatching {
                if (kind == "current") ShelfBackupCodec.encode(target.exportConfiguration()) else target.exportArchive(kind)
            }
            main.post { callback(result) }
        }
    }

    fun restore(backup: ConfigurationBackup, callback: (Result<Shelf>) -> Unit) {
        worker.execute {
            val result = runCatching { target.restoreConfiguration(backup) }
            main.post {
                result.getOrNull()?.let { shelf -> observers.forEach { it(shelf) } }
                callback(result)
            }
        }
    }

    fun close() {
        worker.shutdownNow()
        observers.clear()
    }
}

object ShelfRuntime {
    private fun queue(context: Context): ShelfQueue = (context.applicationContext as SideFlowApp).shelfQueue
    fun peek(context: Context): Shelf? = queue(context).peek()
    fun observe(context: Context, observer: (Shelf) -> Unit) { queue(context).observe(observer) }
    fun removeObserver(context: Context, observer: (Shelf) -> Unit) { queue(context).removeObserver(observer) }
    fun load(context: Context, callback: (Result<Shelf>, String?) -> Unit) = queue(context).load(callback)
    fun update(context: Context, change: (Shelf) -> Shelf, callback: (Result<Shelf>) -> Unit) =
        queue(context).update(change, callback)
    fun export(context: Context, kind: String, callback: (Result<String>) -> Unit) = queue(context).export(kind, callback)
    fun restore(context: Context, backup: ConfigurationBackup, callback: (Result<Shelf>) -> Unit) = queue(context).restore(backup, callback)
}
