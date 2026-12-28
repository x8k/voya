package it.x8k.brezza.core

class PhoneNumber private constructor(val value: String) {
    companion object {
        fun parse(raw: String): PhoneNumber? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.indexOf('+') > 0 || trimmed.count { it == '+' } > 1) {
                return null
            }
            if (trimmed.any { !it.isAsciiDigit() && it !in " +()-." }) {
                return null
            }
            val international = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isAsciiDigit() }
            if (digits.length !in 8..15) {
                return null
            }
            if (international && digits.first() == '0') {
                return null
            }
            val normalized = (if (international) "+" else "") + digits
            return PhoneNumber(normalized)
        }

        private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'
    }
}
