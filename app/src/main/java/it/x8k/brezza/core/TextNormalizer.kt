package it.x8k.brezza.core

import java.text.Normalizer
import java.util.Locale

object TextNormalizer {
    fun normalize(value: String): String = Normalizer.normalize(
        value.lowercase(Locale.ITALIAN),
        Normalizer.Form.NFD,
    ).replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^a-z0-9+]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")
}
