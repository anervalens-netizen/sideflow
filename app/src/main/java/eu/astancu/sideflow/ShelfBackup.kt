package eu.astancu.sideflow

import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** A portable document; installing it never changes runtime permissions or starts the sidebar. */
data class ConfigurationBackup(val shelf: Shelf, val appearance: UiSettings, val handle: HandleSettings)

object ShelfBackupCodec {
    const val MAX_BYTES = 512 * 1024
    private val rootKeys = setOf("format", "version", "shelf", "appearance", "handle")
    private val appearanceKeys = setOf("themeMode", "panelWidthDp", "iconSizeDp", "compact", "haptics")
    private val handleKeys = setOf("heightDp", "offsetDp", "widthDp", "insetDp", "side", "avoidKeyboard", "transparencyPercent")

    fun encode(value: ConfigurationBackup): String {
        value.appearance.checked()
        value.handle.checked()
        val appearance = value.appearance
        val handle = value.handle
        return JSONObject().put("format", "sideflow-backup").put("version", 1)
            .put("shelf", JSONObject(ShelfCodec.encode(value.shelf)))
            .put("appearance", JSONObject()
                .put("themeMode", appearance.themeMode).put("panelWidthDp", appearance.panelWidthDp)
                .put("iconSizeDp", appearance.iconSizeDp).put("compact", appearance.compact).put("haptics", appearance.haptics))
            .put("handle", JSONObject()
                .put("heightDp", handle.heightDp).put("offsetDp", handle.offsetDp)
                .put("widthDp", handle.widthDp).put("insetDp", handle.insetDp)
                .put("side", handle.side).put("avoidKeyboard", handle.avoidKeyboard)
                .put("transparencyPercent", handle.transparencyPercent))
            .toString(2).also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Copia este prea mare." } }
    }

    fun decode(json: String): ConfigurationBackup {
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Fișierul depășește limita de 512 KB." }
        // Both parsers use NUL as their EOF sentinel; a literal NUL must not hide trailing input.
        require('\u0000' !in json) { "Copia conține un caracter nepermis." }
        val parser = JSONTokener(json)
        val root = parser.nextValue()
        require(root is JSONObject && parser.nextClean() == '\u0000') { "Copia nu este un document JSON complet." }
        exactKeys(root, rootKeys)
        require(string(root, "format") == "sideflow-backup" && integer(root, "version") == 1) { "Formatul copiei nu este acceptat." }
        val appearance = obj(root, "appearance").also { exactKeys(it, appearanceKeys) }
        // Earlier version 1 backups predate transparency. Their saved geometry still round-trips.
        val handle = obj(root, "handle").also {
            exactKeys(it, if (it.has("transparencyPercent")) handleKeys else handleKeys - "transparencyPercent")
        }
        return ConfigurationBackup(
            ShelfCodec.current(obj(root, "shelf").toString()),
            UiSettings(string(appearance, "themeMode"), integer(appearance, "panelWidthDp"), integer(appearance, "iconSizeDp"),
                boolean(appearance, "compact"), boolean(appearance, "haptics")).checked(),
            HandleSettings(integer(handle, "heightDp"), integer(handle, "offsetDp"), integer(handle, "widthDp"),
                integer(handle, "insetDp"), string(handle, "side"), boolean(handle, "avoidKeyboard"),
                if (handle.has("transparencyPercent")) integer(handle, "transparencyPercent") else HandleSettings.DEFAULT_TRANSPARENCY).checked(),
        )
    }

    /** Read no more than the bound, including input from a remote document provider. */
    fun read(input: InputStream, limit: Int = MAX_BYTES): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Citirea a fost anulată.")
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit) { "Fișierul depășește limita permisă." }
            output.write(buffer, 0, count)
        }
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(output.toByteArray())).toString()
    }

    private fun exactKeys(value: JSONObject, expected: Set<String>) {
        require(value.keys().asSequence().toSet() == expected) { "Copia are câmpuri lipsă sau necunoscute." }
    }
    private fun obj(value: JSONObject, key: String) = value.get(key).also { require(it is JSONObject) { "Structură invalidă: $key" } } as JSONObject
    private fun string(value: JSONObject, key: String) = value.get(key).also { require(it is String) { "Text invalid: $key" } } as String
    private fun boolean(value: JSONObject, key: String) = value.get(key).also { require(it is Boolean) { "Valoare invalidă: $key" } } as Boolean
    private fun integer(value: JSONObject, key: String): Int {
        val number = value.get(key)
        require(number is Int || number is Long) { "Număr întreg invalid: $key" }
        val checked = (number as Number).toLong()
        require(checked in Int.MIN_VALUE..Int.MAX_VALUE) { "Număr în afara limitelor: $key" }
        return checked.toInt()
    }
}
