package eu.astancu.sideflow

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ShelfItem(val id: String, val reference: String, val label: String? = null)
data class ShelfSection(val id: String, val title: String, val items: List<ShelfItem>)
data class Shelf(val sections: List<ShelfSection>) {
    fun add(sectionId: String, packageName: String, label: String?): Shelf {
        require(PACKAGE.matches(packageName) && packageName.length <= 255) { "Aplicația nu este validă." }
        val source = if (sections.isEmpty() && sectionId == "apps") empty().sections else sections
        require(source.any { it.id == sectionId }) { "Grupul nu mai există." }
        require(source.none { section -> section.items.any { it.reference == packageName } }) {
            "Aplicația există deja în bară. O poți muta din meniul ei."
        }
        require(source.sumOf { it.items.size } < MAX_ITEMS) { "Poți păstra cel mult 256 de aplicații." }
        val item = ShelfItem(UUID.randomUUID().toString(), packageName, label?.let { checkedText(it, 256) })
        return copy(sections = source.map { section ->
            if (section.id == sectionId) section.copy(items = section.items + item) else section
        })
    }

    fun remove(itemId: String): Shelf {
        require(sections.any { section -> section.items.any { it.id == itemId } }) { "Aplicația nu mai este în bară." }
        return copy(sections = sections.map { section -> section.copy(items = section.items.filterNot { it.id == itemId }) })
    }

    fun createSection(title: String): Shelf {
        require(sections.size < MAX_SECTIONS) { "Poți crea cel mult 32 de grupuri." }
        return copy(sections = sections + ShelfSection(UUID.randomUUID().toString(), checkedText(title, 128), emptyList()))
    }

    fun renameSection(sectionId: String, title: String): Shelf {
        require(sections.any { it.id == sectionId }) { "Grupul nu mai există." }
        val checked = checkedText(title, 128)
        return copy(sections = sections.map { if (it.id == sectionId) it.copy(title = checked) else it })
    }

    /** The editor asks for explicit confirmation before deleting a populated group. */
    fun removeSection(sectionId: String): Shelf {
        require(sections.any { it.id == sectionId }) { "Grupul nu mai există." }
        return copy(sections = sections.filterNot { it.id == sectionId })
    }

    fun moveSection(sectionId: String, toIndex: Int): Shelf {
        val section = sections.firstOrNull { it.id == sectionId } ?: error("Grupul nu mai există.")
        require(toIndex in sections.indices) { "Poziția grupului nu este validă." }
        val reordered = sections.filterNot { it.id == sectionId }.toMutableList()
        reordered.add(toIndex, section)
        return copy(sections = reordered)
    }

    /** Target indices refer to the final order, after removing the source item. */
    fun moveItem(itemId: String, targetSectionId: String, targetIndex: Int? = null): Shelf {
        val item = sections.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.id == itemId }
            ?: error("Aplicația nu mai este în bară.")
        require(sections.any { it.id == targetSectionId }) { "Grupul nu mai există." }
        return copy(sections = sections.map { section ->
            val remaining = section.items.filterNot { it.id == itemId }.toMutableList()
            if (section.id == targetSectionId) {
                val position = targetIndex ?: remaining.size
                require(position in 0..remaining.size) { "Poziția aplicației nu este validă." }
                remaining.add(position, item)
            }
            section.copy(items = remaining)
        })
    }

    fun renameItem(itemId: String, label: String): Shelf {
        require(sections.any { section -> section.items.any { it.id == itemId } }) { "Aplicația nu mai este în bară." }
        val checked = checkedText(label, 256)
        return copy(sections = sections.map { section -> section.copy(items = section.items.map {
            if (it.id == itemId) it.copy(label = checked) else it
        }) })
    }

    companion object {
        val PACKAGE = Regex("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)+")
        const val MAX_SECTIONS = 32
        const val MAX_ITEMS = 256
        fun empty() = Shelf(listOf(ShelfSection("apps", "Aplicații", emptyList())))
        private fun checkedText(value: String, max: Int): String = value.trim().also {
            require(it.isNotBlank() && it.length <= max) { "Introdu un nume între 1 și $max de caractere." }
        }
    }
}

/** Both formats are validated as complete documents before any store write. */
object ShelfCodec {
    const val MAX_BYTES = 256 * 1024
    private val rootKeys = setOf("version", "sections")
    private val legacySectionKeys = setOf("id", "title", "columns", "showTitle", "items")
    private val legacyItemKeys = setOf("id", "type", "reference", "label", "iconPackage", "children")
    private val newSectionKeys = setOf("id", "title", "items")
    private val newItemKeys = setOf("id", "reference", "label")

    fun legacy(json: String): Shelf = decode(json, 1)
    fun current(json: String): Shelf = decode(json, 2)

    private fun decode(json: String, version: Int): Shelf {
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Shelf exceeds size limit" }
        val root = JSONObject(json)
        keys(root, rootKeys)
        require(integer(root, "version") == version) { "Unsupported shelf version" }
        val sections = array(root, "sections")
        require(sections.length() <= 32) { "Too many sections" }
        val ids = HashSet<String>()
        var total = 0
        return Shelf((0 until sections.length()).map { index ->
            val section = objectAt(sections, index)
            keys(section, if (version == 1) legacySectionKeys else newSectionKeys)
            val id = bounded(string(section, "id"), 128)
            require(ids.add(id)) { "Duplicate ID" }
            val title = bounded(string(section, "title"), 128)
            if (version == 1) {
                require(integer(section, "columns") in 1..10) { "Invalid legacy columns" }
                require(section.get("showTitle") is Boolean) { "Invalid legacy title visibility" }
            }
            val items = array(section, "items")
            total += items.length()
            require(total <= 256) { "Too many shortcuts" }
            ShelfSection(id, title, (0 until items.length()).map { itemIndex ->
                val item = objectAt(items, itemIndex)
                keys(item, if (version == 1) legacyItemKeys else newItemKeys)
                val itemId = bounded(string(item, "id"), 128)
                require(ids.add(itemId)) { "Duplicate ID" }
                if (version == 1) {
                    require(string(item, "type") == "APP") { "Unsupported shortcut type" }
                    if (item.has("children")) require(array(item, "children").length() == 0) { "Nested shortcut" }
                    require(!item.has("iconPackage")) { "Custom icon needs legacy editor" }
                }
                val target = bounded(string(item, "reference"), 255)
                require(Shelf.PACKAGE.matches(target)) { "Invalid app package" }
                val label = if (item.has("label")) bounded(string(item, "label"), 256) else null
                ShelfItem(itemId, target, label)
            })
        })
    }

    fun encode(shelf: Shelf): String {
        val sections = JSONArray()
        shelf.sections.forEach { section ->
            val items = JSONArray()
            section.items.forEach { item ->
                val obj = JSONObject().put("id", item.id).put("reference", item.reference)
                item.label?.let { obj.put("label", it) }
                items.put(obj)
            }
            sections.put(JSONObject().put("id", section.id).put("title", section.title).put("items", items))
        }
        return JSONObject().put("version", 2).put("sections", sections).toString().also { current(it) }
    }

    private fun objectAt(array: JSONArray, index: Int): JSONObject {
        val value = array.get(index)
        require(value is JSONObject) { "Expected object" }
        return value
    }

    private fun array(obj: JSONObject, key: String): JSONArray {
        val value = obj.get(key)
        require(value is JSONArray) { "Expected array: $key" }
        return value
    }

    private fun string(obj: JSONObject, key: String): String {
        val value = obj.get(key)
        require(value is String) { "Expected string: $key" }
        return value
    }

    private fun integer(obj: JSONObject, key: String): Int {
        val value = obj.get(key)
        require(value is Int || value is Long) { "Expected integer: $key" }
        val number = (value as Number).toLong()
        require(number in Int.MIN_VALUE..Int.MAX_VALUE) { "Integer out of range: $key" }
        return number.toInt()
    }

    private fun bounded(value: String, max: Int): String {
        require(value.isNotBlank() && value.length <= max && value == value.trim()) { "Invalid shelf text" }
        return value
    }

    private fun keys(obj: JSONObject, allowed: Set<String>) {
        require(obj.keys().asSequence().all { it in allowed }) { "Unknown shelf field" }
    }
}
