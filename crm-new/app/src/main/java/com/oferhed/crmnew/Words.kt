package com.oferhed.crmnew

/**
 * The rules on the words of a message, before any AI: what is hidden, what is only a greeting or a
 * reaction, and what must never be thrown away. Plain text in, plain text out, so it can be tested alone.
 */
object Words {
    private val MARKS = Regex("[\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]")
    private fun clean(s: String) = MARKS.replace(s, "").trim()

    // ---------- hiding ----------

    /** Nine digits, or the check digit after a dash ("12345678-9"). */
    private val ID = Regex("(?<![\\d\\-])(\\d{9}|\\d{7,8}\\s?[-–־]\\s?\\d)(?![\\d\\-])")
    private val PHONE = Regex("(?<!\\d)(\\+?972[- ]?|0)(5\\d|[2-489]|7\\d)[- ]?\\d{3}[- ]?\\d{4}(?!\\d)")
    private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
    private val UNIT = Regex("(?<![א-ת])([ובלמה]{0,2})(דירה|דירת|קומה|כניסה|בניין|בנין|מספר בית|ת\\.?ד\\.?)\\s*[א-ת]?\\d{1,4}[א-ת]?(?![א-ת\\d])")

    /** A written ID number, or something that looks like one. */
    fun hasId(s: String) = ID.containsMatchIn(s)

    const val HIDDEN_ID = "[מספר מזהה]"
    const val HIDDEN_ADDRESS = "[כתובת]"

    /** Before anything goes to the AI: ID numbers, phone numbers, e-mails and addresses are hidden. Only them, not the words around. */
    fun mask(s: String): String {
        var x = PHONE.replace(s) { if (ID.matches(it.value)) it.value else "[טלפון]" }
        x = ID.replace(x, HIDDEN_ID)
        x = EMAIL.replace(x, "[מייל]")
        x = streets(x)
        x = numbered(x)
        return UNIT.replace(x) { it.groupValues[1] + HIDDEN_ADDRESS }
    }

    private const val HEB = "[א-ת][א-ת\"'׳״\\-־]*"
    private val PREFIX = Regex("(?<![א-ת])[ושכמלב]{0,3}(רחוב|רח['׳]|רח\\.|שדרות|שדרת|שדר['׳]|שד['׳]|שד\\.|סמטת|סמ['׳]|כיכר|ככר|שכונת|שכ['׳]|דרך)\\s+")
    private val WORD = Regex("($HEB)(\\s+|(?=[^א-ת]|$))")
    /** A house number; not a date, an hour or a longer number. */
    private val HOUSE = Regex(",?\\s*(?:מס['׳]\\s*|מספר\\s+)?(\\d{1,4}[א-ת]?(?:\\s*/\\s*\\d{1,4})?)(?![\\dא-ת:%₪]|[./]\\d)")
    /** What follows a number that counts things: "4 ימים", "3 פעמים", "2 תשובות". */
    private val COUNTED = Regex("\\s+(${HEB}(ים|ות|יים)|יום|שנה|ש\"ח|שח|שקל|מטר|ק\"מ|קמ|אחוז|איש|אלף|מיליון|ס\"מ|מ\"ר|לילדים?)(?![א-ת])")

    private fun counted(s: String, at: Int) = COUNTED.find(s, at)?.range?.first == at
    private fun house(s: String, at: Int): Int? = HOUSE.find(s, at)?.takeIf { it.range.first == at && !counted(s, it.range.last + 1) }?.let { it.range.last + 1 }

    /** Words that are not part of a street's name, with or without one of the letters ובכלמשה before them. */
    private val PLAIN = setOf(
        "יש", "אין", "לא", "כן", "כבר", "גם", "רק", "עם", "בלי", "של", "שלי", "שלנו", "שלו", "שלה", "שלהם", "שלכם", "את", "אתם", "אנחנו", "אני", "הוא", "היא", "הם",
        "זה", "זו", "זאת", "הזה", "הזו", "הזאת", "כל", "כלל", "אגב", "מאוד", "מאד", "עד", "מתי", "איפה", "למה", "מה", "מי", "אם", "כי", "או", "על", "אל", "ליד", "מול", "מעל", "מתחת",
        "לי", "לו", "לה", "לנו", "להם", "לכם", "בו", "בה", "היה", "היו", "הייתה", "יהיה", "צריך", "צריכים", "אפשר", "רוצה", "רוצים", "מבקש", "מבקשת", "מבקשים",
        "פנס", "פנסים", "תאורה", "חשמל", "עמוד", "עמודי", "עץ", "עצים", "בור", "בורות", "פח", "פחים", "אשפה", "זבל", "גזם", "כביש", "מדרכה", "מדרכות", "מזגן", "מים", "ביוב", "נזילה",
        "הצפה", "רכב", "רכבים", "חניה", "חנייה", "ספסל", "תמרור", "רמזור", "מעבר", "חציה", "חצייה", "צואה", "כלב", "כלבים", "חתול", "חתולים", "עכברים", "ריח", "רעש", "מפגע", "סכנה", "אופניים",
        "חשוך", "חשוכה", "שבור", "שבורה", "מסוכן", "מסוכנת", "מלוכלך", "מלוכלכת", "חסום", "חסומה", "סגור", "סגורה", "פתוח", "עובד", "עובדת", "עובדים", "נפל", "נפלה", "תקוע", "תקועה", "כולו", "כולה", "ללא", "שבו",
        "בשעה", "שעה", "שעות", "גיל", "בן", "בת", "תוך", "אחרי", "לפני", "בערך", "כמעט", "שילמתי", "שילמנו", "מחיר", "סכום", "כיתה", "כיתת", "מתוך", "פי", "שבוע", "שבועיים", "יום", "יומיים", "חודש", "חודשיים",
        "שנה", "שנת", "שנתיים", "תאריך", "קו", "אוטובוס", "סעיף", "מספר", "מס", "טופס", "תיק", "פנייה", "פניה", "קריאה", "בקשה", "חשבון", "קוד", "עמודים", "גן", "גנים", "ועוד", "עוד", "פעם", "פעמיים", "פעמים",
        "התקשרתי", "חיכיתי", "פניתי", "דיברתי", "שלחתי", "קיבלתי", "מחכה", "מחכים", "ממתין", "ממתינה", "ממתינים", "פינו", "ענו", "אחד", "אחת", "שניים", "שתיים", "שלוש", "שלושה", "ארבע", "טלפון", "שלב", "רמה", "קבוצה", "ילד", "ילדה", "ילדים",
        "דירה", "דירת", "קומה", "כניסה", "בניין", "בנין", "בית")
    /** Words that begin a two-word name, so the next one is hidden too: "בן גוריון", "דוד רזיאל". */
    private val STARTS = setOf("בן", "בר", "אבן", "אבי", "אבא", "הרב", "רב", "רבי", "ר'", "ר׳", "רבנו", "ד\"ר", "דר'", "פרופ'", "פרופ׳", "האדמו\"ר", "הנשיא", "הגאון", "קרן", "גבעת", "רמת", "קרית", "קריית", "נווה", "נוה", "כפר", "עין", "תל", "גוש",
        "דוד", "משה", "יוסף", "יצחק", "יעקב", "אברהם", "שלמה", "שמעון", "מנחם", "חיים", "זאב", "אליהו", "אליעזר", "אלי", "ישראל", "יהודה", "יהושע", "נחום", "מרדכי", "גולדה", "חנה", "רחל", "שמואל", "אהרון", "אהרן", "יגאל", "ברל", "לוי", "צבי", "נתן", "עמוס", "מאיר", "יונתן", "הנרייטה", "פנחס")
    /** After "דרך", which mostly means "through" or "a way", only these are a road's name without a house number. */
    private val ROADS = setOf("השלום", "העצמאות", "הים", "יפו", "חברון", "בגין", "מנחם", "בן", "בר", "נמיר", "אילון", "יצחק", "משה", "אלוף", "הטייסים", "ההגנה", "המכבים", "לוד", "הניצחון", "האחים", "הבנים", "עכו", "חיפה", "רבין", "הרב", "אבא", "שלמה", "פתח", "ארץ", "החי\"ל", "ז'בוטינסקי", "קיבוץ")

    private fun plain(w: String): Boolean {
        val x = w.trim('"', '\'', '׳', '״', '-', '־')
        if (x in PLAIN) return true
        var y = x
        for (i in 1..2) { if (y.length > 2 && y[0] in "ובכלמשה") y = y.drop(1) else break; if (y in PLAIN) return true }
        return false
    }
    private fun verb(w: String) = w.length > 3 && w.endsWith("תי")

    /** "רחוב הרצל 10": the word street, the name and the house number. What comes after stays. */
    private fun streets(s: String, found: MutableList<String>? = null): String {
        val out = StringBuilder()
        var pos = 0
        while (pos < s.length) {
            val m = PREFIX.find(s, pos) ?: break
            val names = ArrayList<Pair<String, Int>>() // the word, and where it ends
            var at = m.range.last + 1
            while (names.size < 3) {
                val w = WORD.find(s, at)?.takeIf { it.range.first == at } ?: break
                val x = w.groupValues[1]
                // "בן" and the like stand in both lists: at the start of a name they are a name
                if (plain(x) && !(names.isEmpty() && x in STARTS)) break
                names.add(x to at + x.length); at = w.range.last + 1
                if (w.groupValues[2].isEmpty()) break
            }
            var end = -1
            for (n in names.indices) { val h = house(s, names[n].second); if (h != null) { end = h; break } }
            val road = m.groupValues[1] == "דרך"
            if (end < 0 && names.isNotEmpty() && (!road || names[0].first in ROADS)) {
                var n = 0
                while (n < names.size - 1 && names[n].first in STARTS) n++
                end = names[n].second
            }
            if (end < 0) { out.append(s, pos, m.range.last + 1); pos = m.range.last + 1; continue }
            found?.add(names.filter { it.second <= end }.joinToString(" ") { it.first })
            out.append(s, pos, m.range.first).append(HIDDEN_ADDRESS); pos = end
        }
        return out.append(s, pos, s.length).toString()
    }

    /** The names of the streets written in the text (without house numbers), by the same rules that hide them from the AI. */
    fun streetsIn(s: String): Set<String> {
        val l = ArrayList<String>(); numbered(streets(s, l), l)
        return l.map { it.replace(Regex("[\"'׳״.,]"), "").trim() }.filter { it.length > 1 }.toSet()
    }
    /** The same street, also with one of the letters before it ("בהרצל"). */
    fun sameStreet(a: String, b: String): Boolean {
        fun f(x: String) = x.replace('־', ' ').replace('-', ' ').trim()
        val x = f(a); val y = f(b)
        return x == y || (x.length == y.length + 1 && x[0] in "בלמוה" && x.drop(1) == y) || (y.length == x.length + 1 && y[0] in "בלמוה" && y.drop(1) == x)
    }
    /** An everyday word, that is not a name. */
    fun common(w: String) = plain(w) || verb(w)

    private val BARE = Regex("(?<![א-ת\\[])($HEB)(?=\\s+\\d)")

    /** "הרצל 10", "בן גוריון 5/3": a name followed by a house number, without the word street. */
    private fun numbered(s: String, found: MutableList<String>? = null): String {
        val out = StringBuilder()
        var pos = 0
        for (m in BARE.findAll(s)) {
            if (m.range.first < pos) continue
            val w = m.value
            if (w.length < 2 || plain(w) || verb(w)) continue
            val end = house(s, m.range.last + 1) ?: continue
            // the first half of a two-word name
            var from = m.range.first
            val before = Regex("($HEB)\\s+$").find(s.substring(pos, from))
            if (before != null) before.groupValues[1].let { b -> if (b in STARTS || (b.length > 2 && b[0] in "בלמו" && b.drop(1) in STARTS)) from = pos + before.range.first }
            found?.add(s.substring(from, m.range.last + 1).trim())
            out.append(s, pos, from).append(HIDDEN_ADDRESS); pos = end
        }
        return out.append(s, pos, s.length).toString()
    }

    // ---------- nothing to read in it ----------

    private val NOISE_LINE = Regex(
        "^(תודה( רבה)?|תודה לך|תודות|אוקי+|אוקיי|אוקי תודה|סבבה|בסדר|מעולה|יופי|אחלה|שבת שלום|בוקר טוב|ערב טוב|לילה טוב|שבוע טוב|חג שמח|" +
        "שנה טובה|מזל טוב|בהצלחה|כן|לא|👍|🙏|❤️|ok|okay|thanks|thank you|thx)[!. ]*$", RegexOption.IGNORE_CASE)
    private val MEDIA_ONLY = Regex("^(📷|🎥|🎤|📄|🎵|👾)?\\s*(תמונה|סרטון|וידאו|סטיקר|GIF|קובץ|מסמך|הודעה קולית|Photo|Video|Sticker|GIF|Audio|Voice message|Document)\\s*$", RegexOption.IGNORE_CASE)
    /** "הגיב 👍 להודעה שלך". There is always a sign and never a word between the two, so "לא הגיב לי לפנייה" is not one. */
    private val REACTION = Regex("(הגיב/ה|הגיבה|הגיב|Reacted)\\s+[^\\p{L}\\p{N}\\s]{1,12}\\s+(ל|to)", RegexOption.IGNORE_CASE)
    private val ONLY_EMOJI = Regex("^[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+$")
    /** "נשלחה תמונה", "נשלחו 4 תמונות" and the like, as the reader and some phones write a picture. */
    private val SENT_MEDIA = Regex("^(נשלח|נשלחה|נשלחו)\\s+(\\d+\\s+)?(תמונה|תמונות|סרטון|סרטונים|קובץ|קבצים|סטיקר|הודעה קולית|הקלטה)$")
    private val EDGE_EMOJI = Regex("^[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+|[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+$")

    /** A greeting, a thanks, a reaction, or a picture with nothing else (also "📷 שבת שלום 🍷"). */
    fun isNoise(t: String): Boolean {
        val x = clean(t)
        if (x.isEmpty() || REACTION.containsMatchIn(x) || ONLY_EMOJI.matches(x) || MEDIA_ONLY.matches(x)) return true
        val core = EDGE_EMOJI.replace(x, "").trim()
        return core.isEmpty() || NOISE_LINE.matches(core) || MEDIA_ONLY.matches(core) || SENT_MEDIA.matches(core)
    }

    private val PICTURE = Regex("תמונה|תמונות|סרטון|סרטונים|וידאו|קובץ|קבצים|מסמך|Photo|Video|Document", RegexOption.IGNORE_CASE)
    /** A picture, a film or a file without words: may be an ID card or a photo of the problem. Not a sticker. */
    fun isPicture(t: String) = isNoise(t) && PICTURE.containsMatchIn(t)

    private val VOICE_ONLY = Regex("^[^\\p{L}\\p{N}]*(הודעה קולית|voice message|הקלטה)\\s*(\\(\\d{1,2}:\\d{2}\\))?\\s*(\\(לא תומללה[^)]*\\))?[^\\p{L}\\p{N}]*$", RegexOption.IGNORE_CASE)
    private val NO_SPEECH = Regex("(הודעה קולית|voice message)[^:]*(\\(\\d{1,2}:\\d{2}\\))\\s*:\\s*$", RegexOption.IGNORE_CASE)
    /** A voice message whose words the app does not have. Nobody can tell what is in it, so it is never judged. */
    fun voiceNoWords(t: String): Boolean { val x = clean(t); return VOICE_ONLY.matches(x) || NO_SPEECH.containsMatchIn(x) }
}
