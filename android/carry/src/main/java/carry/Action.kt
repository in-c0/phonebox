package carry

import org.json.JSONObject

/** One model action. Coordinates are 0..1000 of the screenshot, as Sico-GUI is trained to give them. */
data class Action(val kind: String, val x: Int = -1, val y: Int = -1, val x2: Int = -1, val y2: Int = -1, val text: String = "", val summary: String = "") {
    companion object {
        private val NEEDS_POINT = setOf("click", "double_tap", "long_press")
        private val PLAIN = setOf("navigate_home", "navigate_back", "wait", "keyboard_enter")
        /** Null for anything malformed, unknown or off the screen: a bad reply ends the task instead of guessing. */
        fun parse(reply: String): Action? = runCatching {
            val body = Regex("<tool_call>(.*?)</tool_call>", RegexOption.DOT_MATCHES_ALL).find(reply)?.groupValues?.get(1) ?: return null
            val sum = Regex("<summary>(.*?)</summary>", RegexOption.DOT_MATCHES_ALL).find(reply)?.groupValues?.get(1)?.trim().orEmpty()
            val j = JSONObject(body.trim())
            fun pt(k: String): Pair<Int, Int>? { val a = j.optJSONArray(k) ?: return null; if (a.length() != 2) return null
                val x = a.getDouble(0).toInt(); val y = a.getDouble(1).toInt(); return if (x in 0..1000 && y in 0..1000) x to y else null }
            when (val k = j.getString("action_type")) {
                in NEEDS_POINT -> pt("coordinate")?.let { Action(k, it.first, it.second, summary = sum) }
                "drag" -> { val a = pt("start_coordinate"); val b = pt("end_coordinate"); if (a == null || b == null) null else Action(k, a.first, a.second, b.first, b.second, summary = sum) }
                "input_text", "answer" -> Action(k, text = j.getString("text"), summary = sum)
                "scroll" -> j.optString("direction", "down").takeIf { it in setOf("up", "down", "left", "right") }?.let { Action(k, text = it, summary = sum) }
                "status" -> Action(k, text = j.optString("goal_status"), summary = sum)
                in PLAIN -> Action(k, summary = sum)
                else -> null
            }
        }.getOrNull()
    }
}
