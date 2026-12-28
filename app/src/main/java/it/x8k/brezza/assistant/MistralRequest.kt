package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantContext
import it.x8k.brezza.core.AssistantException
import org.json.JSONArray
import org.json.JSONObject

private const val SYSTEM_PROMPT =
    "Sei Compute, l'assistente vocale Brezza. Rispondi in italiano e usa gli strumenti " +
        "quando pertinenti. Non inventare numeri di telefono. Per leggere una notifica usa " +
        "read_latest_notification solo se has_pending_notification è true. Per Signal usa " +
        "open_signal_chat: aprirà una chat, non avvierà automaticamente una chiamata. " +
        "Per tutto ciò che non puoi fare, spiega brevemente il limite con una risposta parlata."

internal fun buildMistralRequest(
    command: String,
    context: AssistantContext,
    model: String,
): String {
    val normalizedCommand = command.trim()
    val normalizedModel = model.trim()
    if (normalizedCommand.isEmpty() || normalizedCommand.length > 4_000) {
        throw AssistantException("Invalid command")
    }
    if (normalizedModel.isEmpty() || normalizedModel.length > 200) {
        throw AssistantException("Invalid model")
    }
    val userContext = JSONObject()
        .put("command", normalizedCommand)
        .put("has_pending_notification", context.hasPendingNotification)
        .put("locale", context.locale)
    val messages = JSONArray()
        .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
        .put(
            JSONObject()
                .put("role", "user")
                .put("content", userContext.toString()),
        )
    return JSONObject()
        .put("model", normalizedModel)
        .put("temperature", 0)
        .put("max_tokens", 512)
        .put("tool_choice", "auto")
        .put("parallel_tool_calls", false)
        .put("messages", messages)
        .put("tools", tools())
        .toString()
}

private fun tools(): JSONArray = JSONArray()
    .put(tool("read_latest_notification", "Legge ad alta voce l'ultima notifica non letta.", JSONObject()))
    .put(
        tool(
            "dial_phone",
            "Prepara l'apertura del dialer Phone con conferma utente.",
            phoneParameters(),
        ),
    )
    .put(
        tool(
            "open_signal_chat",
            "Prepara l'apertura della chat Signal con conferma utente.",
            phoneParameters(),
        ),
    )

private fun phoneParameters(): JSONObject = JSONObject()
    .put("type", "object")
    .put(
        "properties",
        JSONObject().put(
            "number",
            JSONObject()
                .put("type", "string")
                .put("description", "Numero locale o internazionale E.164."),
        ),
    )
    .put("required", JSONArray().put("number"))

private fun tool(name: String, description: String, parameters: JSONObject): JSONObject {
    val function = JSONObject()
        .put("name", name)
        .put("description", description)
    if (name != "read_latest_notification") {
        function.put("parameters", parameters)
    } else {
        function.put(
            "parameters",
            JSONObject().put("type", "object").put("properties", JSONObject()),
        )
    }
    return JSONObject().put("type", "function").put("function", function)
}
