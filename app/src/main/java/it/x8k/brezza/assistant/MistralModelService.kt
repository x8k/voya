package it.x8k.brezza.assistant

class MistralModelService(
    endpoint: String,
    private val apiKey: String,
) {
    private val endpoint = MistralEndpoint.validate(endpoint)

    fun list(): List<MistralModelOption> {
        val response = MistralHttp.request(
            MistralEndpoint.modelsEndpoint(endpoint),
            apiKey,
            method = "GET",
        )
        return MistralModelCatalog.parse(response)
    }
}
