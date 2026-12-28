package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.MistralSettings
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class MistralModelOption(
    val id: String,
    val label: String,
)

object MistralModelCatalog {
    val defaults = listOf(
        MistralModelOption(
            MistralSettings.DEFAULT_MODEL_ID,
            "Ministral 3 (3B) · più economico · 0,10 USD/M input e output",
        ),
        MistralModelOption(
            "mistral-5-nano",
            "Mistral 5 Nano · 0,105 USD/M input · 0,30 USD/M output",
        ),
        MistralModelOption(
            "mistral-5-flash",
            "Mistral 5 Flash · 0,21 USD/M input · 0,60 USD/M output",
        ),
    )

    fun parse(payload: String): List<MistralModelOption> {
        val root = try {
            JSONTokener(payload).nextValue()
        } catch (_: Exception) {
            throw invalidCatalog()
        }
        val array = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("data")
            else -> null
        } ?: throw invalidCatalog()
        val models = mutableListOf<MistralModelOption>()
        for (index in 0 until array.length()) {
            val model = array.optJSONObject(index) ?: continue
            val capabilities = model.optJSONObject("capabilities") ?: continue
            if (!capabilities.optBoolean("completion_chat") || !capabilities.optBoolean("function_calling")) {
                continue
            }
            val id = model.optString("id").trim()
            if (id.isEmpty() || id.length > 200) {
                continue
            }
            val label = defaults.firstOrNull { it.id == id }?.label ?: id
            models.add(MistralModelOption(id, label))
        }
        val distinct = models.distinctBy { it.id }.sortedBy { it.id }
        if (distinct.isEmpty()) {
            throw invalidCatalog()
        }
        return distinct
    }

    private fun invalidCatalog(): AssistantException = AssistantException(
        "Invalid Mistral model catalog",
        "Nessun modello compatibile con chat e function calling è disponibile.",
    )
}
