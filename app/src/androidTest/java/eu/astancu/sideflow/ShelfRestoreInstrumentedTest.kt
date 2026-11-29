package eu.astancu.sideflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Never reads or changes the owner's production shelf. */
@RunWith(AndroidJUnit4::class)
class ShelfRestoreInstrumentedTest {
    private lateinit var context: Context
    private val primary = "minimal-shelf-v2.json"
    private val journal = "minimal-config-restore-pending.json"

    @Before fun setup() {
        context = IsolatedContext(InstrumentationRegistry.getInstrumentation().targetContext)
        clear()
    }
    @After fun teardown() { clear() }
    private fun clear() {
        context.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        for (name in listOf("side_panel_prefs", "minimal_handle", "minimal_appearance")) {
            assertTrue(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
        }
    }
    private fun file(name: String) = File(context.filesDir, name)
    private fun initial() = ConfigurationBackup(
        Shelf.empty().add("apps", "test.example.original", "Original"),
        UiSettings("system", 200, 52, false, true),
        HandleSettings(87, 83, 28, 6, "right", true),
    )
    private fun incoming() = ConfigurationBackup(
        Shelf(listOf(ShelfSection("new-group", "Nou", listOf(ShelfItem("new-item", "test.example.newapp", "Nouă"))))),
        UiSettings("oled", 224, 56, true, false),
        HandleSettings(120, -40, 30, 8, "left", false),
    )
    private fun seed(value: ConfigurationBackup) {
        file(primary).writeText(ShelfCodec.encode(value.shelf))
        assertTrue(UiPreferences(context).apply(value.appearance))
        assertTrue(HandlePreferences(context).apply(value.handle))
    }

    @Test fun restorePersistsWholeConfigurationAndRetainsBothOldCopies() {
        val before = initial()
        seed(before)
        val store = ShelfStore(context)
        assertEquals(before.shelf, store.load())
        val after = incoming()
        assertEquals(after.shelf, store.restoreConfiguration(after))
        assertEquals(after, ShelfStore(context).exportConfiguration())
        assertEquals(before, ShelfBackupCodec.decode(store.exportArchive("initial")))
        assertEquals(before, ShelfBackupCodec.decode(store.exportArchive("previous")))
        val raw = JSONObject(store.exportArchive("recovery"))
        assertTrue(raw.getJSONObject("filesBase64").has(primary))
        assertEquals(87, raw.getJSONObject("preferences").getJSONObject("minimal_handle").getJSONObject("height_dp").getInt("value"))
        assertFalse(file(journal).exists())
    }

    @Test fun interruptedImportRollsBackPreferencesAndShelfOnNextLoad() {
        val before = initial()
        seed(before)
        ShelfStore(context).load()
        file(journal).writeText(ShelfBackupCodec.encode(before))
        seed(incoming()) // Simulate process death after preferences and primary changed.
        val fresh = ShelfStore(context)
        assertEquals(before, fresh.exportConfiguration())
        assertTrue(fresh.recoveryMessage.orEmpty().contains("restaurare"))
        assertFalse(file(journal).exists())
        assertEquals(before, ShelfBackupCodec.decode(fresh.exportArchive("initial")))
    }

    @Test fun failedFinalRenameCannotReportSuccessAndRecoveryRemainsAvailable() {
        val before = initial()
        seed(before)
        val store = ShelfStore(context)
        store.load()
        assertTrue(file(primary).delete())
        assertTrue(file(primary).mkdir())
        File(file(primary), "block-rename").writeText("Synthetic obstruction")
        try { store.restoreConfiguration(incoming()); fail("A failed committed write must not report success") }
        catch (_: IllegalStateException) { }
        assertTrue(file(journal).exists())
        assertTrue(file(primary).deleteRecursively())
        assertEquals(before, ShelfStore(context).exportConfiguration())
        assertFalse(file(journal).exists())
    }

    @Test fun invalidImportChangesNeitherDiskNorPreferences() {
        val before = initial()
        seed(before)
        val store = ShelfStore(context)
        store.load()
        val invalid = incoming().copy(handle = incoming().handle.copy(widthDp = 0))
        try { store.restoreConfiguration(invalid); fail("Invalid geometry must fail before writing") }
        catch (_: IllegalArgumentException) { }
        assertEquals(before, store.exportConfiguration())
        assertFalse(file(journal).exists())
        assertFalse(file("minimal-config-before-import.json").exists())
    }

    @Test fun oversizedPrimaryAndStalePendingFilesDoNotBlockGoodCopyRecovery() {
        val good = initial()
        file(primary).writeText("x".repeat(ShelfCodec.MAX_BYTES + 1))
        file("$primary.new").writeText("x".repeat(ShelfCodec.MAX_BYTES + 1))
        file("minimal-shelf-v2-good.json").writeText(ShelfCodec.encode(good.shelf))
        val store = ShelfStore(context)
        assertEquals(good.shelf, store.load())
        val raw = JSONObject(store.exportArchive("recovery"))
        assertTrue(raw.getBoolean("incomplete"))
        assertEquals(2, raw.getJSONArray("omitted").length())
        assertTrue(store.recoveryMessage.orEmpty().contains("parțială"))
        assertEquals(ShelfCodec.MAX_BYTES + 1L, file(primary).length())
    }

    @Test fun recoveryArchiveExportsEvenWhenBothShelfCopiesCannotDecode() {
        file(primary).writeText("broken primary")
        file("minimal-shelf-v2-good.json").writeText("broken good")
        val store = ShelfStore(context)
        try { store.load(); fail("Invalid shelf must remain unavailable") } catch (_: IllegalStateException) { }
        val raw = JSONObject(store.exportArchive("recovery"))
        assertEquals(2, raw.getJSONObject("filesBase64").length())
        assertFalse(raw.getBoolean("incomplete"))
    }

    @Test fun serialQueuePublishesRestoredShelfBeforeSuccessCallback() {
        seed(initial())
        val queue = ShelfQueue(ShelfStore(context))
        val done = CountDownLatch(1)
        val observed = AtomicReference<Shelf?>()
        val failure = AtomicReference<Throwable?>()
        val expected = incoming()
        queue.observe { observed.set(it) }
        queue.restore(expected) { result ->
            try {
                assertTrue(result.isSuccess)
                assertEquals(expected.shelf, observed.get())
                assertEquals(expected.shelf, result.getOrThrow())
            } catch (error: Throwable) { failure.set(error) }
            finally { done.countDown() }
        }
        try {
            assertTrue("Restore callback timed out", done.await(10, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Restore callback failed", it) }
            assertEquals(expected, ShelfStore(context).exportConfiguration())
        } finally { queue.close() }
    }

    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(baseContext.filesDir, "synthetic-restore-tests").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = baseContext.getSharedPreferences("synthetic_restore_$name", mode)
    }
}
