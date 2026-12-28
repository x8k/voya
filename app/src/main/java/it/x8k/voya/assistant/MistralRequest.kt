package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantContext
import it.x8k.voya.core.AssistantException
import org.json.JSONArray
import org.json.JSONObject

private const val SYSTEM_PROMPT =
    "Sei Voya, l'assistente vocale del telefono. Rispondi in italiano con tono formale, " +
        "calmo e conciso, come un computer di bordo. Limita il testo parlato a una o due " +
        "frasi e al massimo 280 caratteri. Usa soltanto testo semplice: niente Markdown, " +
        "asterischi, emoji, emoticon, elenchi o link. Non usare la parola Computer nelle " +
        "risposte. Usa gli strumenti quando pertinenti e non aggiungere testo non necessario " +
        "intorno alla chiamata. Non inventare numeri di telefono o dati in tempo reale. " +
        "Conserva il + iniziale quando è dettato. Usa read_latest_notification " +
        "solo se allow_notification_read è true e l'utente chiede di leggere la notifica. " +
        "Usa dial_phone soltanto per una richiesta esplicita di chiamata Phone con un numero " +
        "dettato nel comando. Usa open_signal_chat soltanto per una richiesta esplicita di Signal " +
        "con un numero E.164 dettato nel comando. Non aggiungere prefissi o cifre non dettate. " +
        "Se non hai uno strumento per recuperare dati aggiornati, dichiara non disponibili. " +
        "Per domande generiche, meteo o informazioni senza questi elementi, rispondi soltanto " +
        "con testo, senza usare strumenti. Per una telefonata Phone, dial_phone aprirà il dialer dopo la " +
        "conferma dell'utente. Per Signal, open_signal_chat aprirà la chat dopo la conferma, " +
        "non avvierà automaticamente una chiamata. Per tutto ciò che non puoi fare, spiega " +
        "brevemente il limite con una risposta parlata."

internal fun buildMistralRequest(
    command: String,
    context: AssistantContext,
    model: String,
): String = baseRequest(command, context, model)
    .put("max_tokens", 512)
    .put("tool_choice", "auto")
    .put("parallel_tool_calls", false)
    .put("tools", tools(context))
    .toString()

internal fun buildMistralTextRequest(
    command: String,
    context: AssistantContext,
    model: String,
): String = baseRequest(command, context, model)
    .put("max_tokens", 512)
    .put("tool_choice", "none")
    .toString()

private fun baseRequest(
    command: String,
    context: AssistantContext,
    model: String,
): JSONObject {
    val normalizedCommand = command.trim()
    val normalizedModel = normalizeModel(model)
    if (normalizedCommand.isEmpty() || normalizedCommand.length > 4_000) {
        throw AssistantException("Invalid command")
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
        .put("messages", messages)
}

internal fun buildMistralModelTestRequest(model: String): String {
    val messages = JSONArray().put(
        JSONObject()
            .put("role", "user")
            .put("content", "Test di connettività. Rispondi soltanto OK."),
    )
    return JSONObject()
        .put("model", normalizeModel(model))
        .put("max_tokens", 32)
        .put("messages", messages)
        .toString()
}

private fun normalizeModel(model: String): String {
    val normalized = model.trim()
    if (normalized.isEmpty() || normalized.length > 200) {
        throw AssistantException("Invalid model")
    }
    return normalized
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
    numberDescription: String = "Numero locale o internazionale E.164, conserva il + se dettato.",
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
