package it.x8k.brezza.core

class PhoneNumber private constructor(val value: String) {
    companion object {
        fun parse(raw: String): PhoneNumber? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.any { !it.isDigit() && it !in " +()-." }) {
                return null
            }
            val international = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isDigit() }
            if (digits.length !in 8..15) {
                return null
            }
            if (international && digits.first() == '0') {
                return null
            }
            val normalized = (if (international) "+" else "") + digits
            return PhoneNumber(normalized)
        }
    }
}
