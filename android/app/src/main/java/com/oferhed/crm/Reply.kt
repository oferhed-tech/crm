package com.oferhed.crm

/** Decides whether the intake script accepted an event. */
object Reply {
    /** null = accepted (also when the script filtered it on purpose); otherwise why it must be sent again. */
    fun problem(code: Int, body: String): String? {
        val b = body.trim().trimStart('\uFEFF')
        return when {
            code !in 200..299 -> "שגיאת שרת $code"
            b.isEmpty() -> "תשובה ריקה"
            b.startsWith("<") -> "השרת החזיר דף שגיאה"
            b.startsWith("unauthorized", ignoreCase = true) -> "קוד הגישה נדחה"
            b.startsWith("error", ignoreCase = true) -> "שגיאה במנוע"
            Regex("\"ok\"\\s*:\\s*false").containsMatchIn(b) -> "המנוע דחה את ההודעה"
            else -> null
        }
    }
}
