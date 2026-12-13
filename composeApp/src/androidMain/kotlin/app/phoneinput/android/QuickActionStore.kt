package app.phoneinput.android

import android.content.SharedPreferences
import app.phoneinput.protocol.QuickKind
import app.phoneinput.secure.accepts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class QuickAction(val name: String, val icon: String, val kind: QuickKind, val argument: String) {
    fun encode() = buildJsonObject {
        put("name", name)
        put("icon", icon)
        put("kind", kind.name)
        put("argument", argument)
    }.toString()

    companion object {
        fun decode(raw: String): QuickAction? {
            val data = try {
                Json.parseToJsonElement(raw) as? JsonObject ?: return null
            } catch (_: SerializationException) {
                return null
            }
            fun field(key: String) = (data[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val name = field("name")?.takeIf { it.isNotBlank() } ?: return null
            val kind = QuickKind.entries.firstOrNull { it.name == field("kind") } ?: return null
            val argument = field("argument")?.takeIf(kind::accepts) ?: return null
            return QuickAction(name, field("icon").orEmpty(), kind, argument)
        }
    }
}

/** 只保存改过的格子，未改的标题随系统语言切换。 */
internal class QuickActionStore(private val prefs: SharedPreferences) {
    private val slots = MutableStateFlow(List(6) { i -> prefs.getString("quick.$i", null)?.let(QuickAction::decode) })
    val state = slots.asStateFlow()

    fun save(index: Int, action: QuickAction) {
        val updated = slots.value.toMutableList()
        updated[index] = action
        prefs.edit().putString("quick.$index", action.encode()).apply()
        slots.value = updated
    }
}
