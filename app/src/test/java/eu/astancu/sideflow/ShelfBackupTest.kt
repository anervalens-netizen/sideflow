package eu.astancu.sideflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class ShelfBackupTest {
    private fun fixture() = ConfigurationBackup(
        Shelf(listOf(ShelfSection("work", "Aplicațiile tale", listOf(ShelfItem("one", "test.example.alpha", "Știri"))), ShelfSection("empty", "Gol", emptyList()))),
        UiSettings("oled", 224, 56, compact = true, haptics = false),
        HandleSettings(87, 83, 28, 6, "left", true),
    )

    @Test fun backupRoundTripPreservesWholeConfigurationAndUnicode() {
        val original = fixture()
        val encoded = ShelfBackupCodec.encode(original)
        assertEquals(original, ShelfBackupCodec.decode(encoded))
        assertEquals(original, ShelfBackupCodec.decode(ShelfBackupCodec.read(ByteArrayInputStream(encoded.toByteArray(Charsets.UTF_8)))))
        assertEquals(2, JSONObject(encoded).getJSONObject("shelf").getInt("version"))
    }

    @Test fun unknownFieldsFutureVersionsAndWrongTypesFailBeforeInstall() {
        for (mutation in listOf<(JSONObject) -> Unit>(
            { it.put("version", 2) },
            { it.put("version", "1") },
            { it.put("version", 1.5) },
            { it.put("unknown", true) },
            { it.remove("handle") },
            { it.getJSONObject("appearance").put("compact", "true") },
            { it.getJSONObject("appearance").put("haptics", JSONObject.NULL) },
            { it.getJSONObject("handle").put("heightDp", 87.5) },
            { it.getJSONObject("handle").put("heightDp", 2147483648L) },
            { it.getJSONObject("handle").put("extra", 1) },
        )) {
            val document = JSONObject(ShelfBackupCodec.encode(fixture()))
            mutation(document)
            rejects { ShelfBackupCodec.decode(document.toString()) }
        }
    }

    @Test fun invalidGeometryAndShelfFailAsOneDocument() {
        for (mutation in listOf<(JSONObject) -> Unit>(
            { it.getJSONObject("appearance").put("themeMode", "future") },
            { it.getJSONObject("appearance").put("iconSizeDp", 65) },
            { it.getJSONObject("appearance").put("panelWidthDp", 1000) },
            { it.getJSONObject("handle").put("widthDp", 0) },
            { it.getJSONObject("handle").put("insetDp", -1) },
            { it.getJSONObject("handle").put("side", "top") },
            { it.getJSONObject("handle").put("offsetDp", 501) },
            { it.getJSONObject("shelf").getJSONArray("sections").getJSONObject(0).getJSONArray("items").getJSONObject(0).put("reference", "https://example.test") },
        )) {
            val document = JSONObject(ShelfBackupCodec.encode(fixture()))
            mutation(document)
            rejects { ShelfBackupCodec.decode(document.toString()) }
        }
    }

    @Test fun boundsAndMalformedUtf8AreRejectedWhileReading() {
        rejects { ShelfBackupCodec.decode(" ".repeat(ShelfBackupCodec.MAX_BYTES + 1)) }
        rejects { ShelfBackupCodec.read(ByteArrayInputStream(ByteArray(ShelfBackupCodec.MAX_BYTES + 1))) }
        rejects { ShelfBackupCodec.read(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28))) }
        rejects { ShelfBackupCodec.decode("{broken") }
        rejects { ShelfBackupCodec.decode("[]") }
        rejects { ShelfBackupCodec.decode(ShelfBackupCodec.encode(fixture()) + " trailing") }
        rejects { ShelfBackupCodec.decode(ShelfBackupCodec.encode(fixture()) + "\u0000 trailing") }
    }

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Invalid backup must be rejected") } catch (_: Exception) { }
    }
}
