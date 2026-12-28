package it.x8k.voya.assistant

import org.json.JSONArray
import org.json.JSONObject

internal object MistralMessageContent {
    fun text(message: JSONObject): String = when (val content = message.opt("content")) {
        is String -> content.trim()
        is JSONArray -> content.textChunks()
        else -> ""
    }

    fun hasThinking(message: JSONObject): Boolean {
        val content = message.opt("content") as? JSONArray ?: return false
        return (0 until content.length()).any { index ->
            val chunk = content.optJSONObject(index)
            if (chunk == null) {
                false
            } else if (!chunk.optString("type").equals("thinking", ignoreCase = true)) {
                false
            } else {
                when (val thinking = chunk.opt("thinking")) {
                    is JSONArray -> thinking.length() > 0
                    is String -> thinking.isNotBlank()
                    else -> false
                }
            }
        }
    }

    private fun JSONArray.textChunks(): String = buildString {
        for (index in 0 until length()) {
            val chunk = optJSONObject(index) ?: continue
            val type = chunk.optString("type", "text")
            if (!type.equals("text", ignoreCase = true)) {
                continue
            }
            val text = (chunk.opt("text") as? String)?.trim().orEmpty()
            if (text.isEmpty()) {
                continue
            }
            if (isNotEmpty()) {
                append(' ')
            }
            append(text)
        }
    }.trim()
}
