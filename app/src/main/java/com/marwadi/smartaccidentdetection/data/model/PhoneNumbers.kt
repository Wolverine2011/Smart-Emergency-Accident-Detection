package com.marwadi.smartaccidentdetection.data.model

/** Local Indian mobile numbers default to +91; explicit international prefixes are preserved. */
object PhoneNumbers {
    fun normalize(raw: String): String? {
        val compact = raw.trim().replace(Regex("[\\s()\\-]"), "")
        if (compact.isEmpty() || !compact.matches(Regex("\\+?[0-9]+"))) return null
        val international = when {
            compact.startsWith("+") -> compact
            compact.startsWith("00") -> "+" + compact.drop(2)
            compact.length == 12 && compact.startsWith("91") -> "+$compact"
            compact.length == 11 && compact.startsWith("0") -> "+91${compact.drop(1)}"
            compact.length == 10 -> "+91$compact"
            else -> return null
        }
        if (!international.matches(Regex("\\+[1-9][0-9]{7,14}"))) return null
        if (international.startsWith("+91") && !international.matches(Regex("\\+91[6-9][0-9]{9}"))) return null
        return international
    }
}
