package it.x8k.voya.assistant

import java.io.Closeable
import java.io.Reader

internal interface MistralCall {
    fun execute(): MistralCallResponse
    fun cancel()
}

internal interface MistralCallResponse : Closeable {
    val code: Int
    val body: Reader
}
