package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantContext
import it.x8k.voya.core.AssistantException
import org.json.JSONArray
import org.json.JSONObject

private const val SYSTEM_PROMPT =
    "Sei Voya, l'assistente vocale del telefono. Rispondi in italiano e usa gli strumenti " +
        "quando pertinenti. Non inventare numeri di telefono. Usa read_latest_notification " +
        "solo se allow_notification_read è true e l'utente chiede di leggere la notifica. " +
        "Per una telefonata usa dial_phone: aprirà il dialer dopo la conferma dell'utente. " +
        "Per Signal usa open_signal_chat con un numero E.164 che inizia con +: aprirà la chat " +
        "dopo la conferma, non avvierà automaticamente una chiamata. Per tutto ciò che non " +
        "puoi fare, spiega brevemente " +
        "il limite con una risposta parlata."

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
        .put("allow_notification_read", context.allowNotificationRead)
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
        .put("tools", tools(context))
        .toString()
}

private fun tools(context: AssistantContext): JSONArray {
    val tools = JSONArray()
    if (context.allowNotificationRead && context.hasPendingNotification) {
        tools.put(
            tool(
                "read_latest_notification",
                "Legge ad alta voce l'ultima notifica non letta.",
                JSONObject().put("type", "object").put("properties", JSONObject()),
            ),
        )
    }
    return tools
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
                phoneParameters("Numero internazionale E.164 con prefisso +."),
            ),
        )
}

private fun phoneParameters(
    numberDescription: String = "Numero locale o internazionale E.164.",
): JSONObject = JSONObject()
    .put("type", "object")
    .put(
        "properties",
        JSONObject().put(
            "number",
            JSONObject()
                .put("type", "string")
                .put("description", numberDescription),
        ),
    )
    .put("required", JSONArray().put("number"))

private fun tool(name: String, description: String, parameters: JSONObject): JSONObject {
    val function = JSONObject()
        .put("name", name)
        .put("description", description)
        .put("parameters", parameters)
    return JSONObject().put("type", "function").put("function", function)
}
