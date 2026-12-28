package com.oferhed.crmnew

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules before the AI, on invented sentences. */
class WordsTest {
    private fun mask(from: String, to: String) = assertEquals(to, Words.mask(from))

    @Test fun onlyTheAddressIsHidden() {
        mask("ברחוב הדוגמה יש בור מסוכן ליד הגן", "[כתובת] יש בור מסוכן ליד הגן")
        mask("שלום, ברחוב הדוגמה הפנס לא עובד", "שלום, [כתובת] הפנס לא עובד")
        mask("ברחוב הדוגמה 12 הפנס לא עובד", "[כתובת] הפנס לא עובד")
        mask("רחוב בן דוגמה 5/3, הפח מלא", "[כתובת], הפח מלא")
        mask("רח' דוד לדוגמה יש ריח", "[כתובת] יש ריח")
        mask("הפנס כבוי בהדוגמה 10 כבר שבוע", "הפנס כבוי [כתובת] כבר שבוע")
        mask("גר בבן דוגמה 5", "גר [כתובת]")
        mask("דרך השלום 40 יש הצפה", "[כתובת] יש הצפה")
        mask("הדוגמה 10 דירה 4 קומה 2", "[כתובת] [כתובת] [כתובת]")
    }

    @Test fun aComplaintIsNotAnAddress() {
        for (s in listOf("בדרך כלל מפנים את הפח ולא פינו", "דרך אגב, המדרכה שבורה", "אין דרך לעבור עם עגלה במדרכה",
            "המזגן בכיתה לא עובד כבר שבוע 2", "התקשרתי 3 פעמים ולא ענו", "לא פינו אשפה 4 ימים", "לא פינו אשפה כבר 5 ימים", "ברחוב שלי יש בור",
            "הרחוב חשוך ומסוכן", "מחכה 2 תשובות", "קו 10 לא הגיע", "בשעה 10 בבוקר", "הבן שלי בכיתה 3 בלי מורה", "לפני 3 שבועות", "כמה ילדים 30 בכיתה"))
            mask(s, s)
    }

    @Test fun numbersThatIdentify() {
        mask("תז 123456789", "תז [מספר מזהה]")
        mask("תז 12345678-9 תודה", "תז [מספר מזהה] תודה")
        mask("הטלפון שלי 050-1234567", "הטלפון שלי [טלפון]")
        mask("03-1234567", "[טלפון]")
        mask("a.b@example.com", "[מייל]")
        assertTrue(Words.hasId("12345678-9")); assertTrue(Words.hasId("123456789"))
        assertFalse(Words.hasId("050-1234567")); assertFalse(Words.hasId("0501234567")); assertFalse(Words.hasId("פניתי 3 פעמים"))
    }

    @Test fun reactions() {
        assertTrue(Words.isNoise("הגיב 👍 להודעה שלך")); assertTrue(Words.isNoise("הגיבה ❤️ להודעה: \"תודה\"")); assertTrue(Words.isNoise("Reacted 🙏 to \"ok\""))
        assertFalse(Words.isNoise("פניתי למוקד ואף אחד לא הגיב לי לפנייה")); assertFalse(Words.isNoise("אף אחד לא הגיב לנו למרות שפנינו"))
    }

    @Test fun picturesAndVoice() {
        assertTrue(Words.isNoise("תודה רבה!")); assertTrue(Words.isNoise("📷 שבת שלום 🍷")); assertFalse(Words.isNoise("📷 בור ליד הבית"))
        assertTrue(Words.isPicture("📷 תמונה")); assertTrue(Words.isPicture("נשלחו 4 תמונות")); assertFalse(Words.isPicture("👾 סטיקר")); assertFalse(Words.isPicture("תודה"))
        assertTrue(Words.voiceNoWords("🎤 הודעה קולית (0:13)")); assertTrue(Words.voiceNoWords("🎤 הודעה קולית"))
        assertTrue(Words.voiceNoWords("🎤 הודעה קולית (0:13)\n(לא תומללה: ג'מיני עמוס כרגע. אפשר להאזין להודעה בוואטסאפ)"))
        assertFalse(Words.voiceNoWords("🎤 הודעה קולית (0:13): שלום, יש בור בכביש"))
    }
}
