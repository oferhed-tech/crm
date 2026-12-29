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
    private const val S = "[- .\u00a0–־]{1,2}"
    /** 050-1234567 in any way it is written: with dots, brackets, spaces or other groups. A date does not fit. */
    private val PHONE = Regex("(?<![\\d.,/])\\(?(?:(?:\\+|00)?972\\)?(?:$S)?(?:\\(?0\\)?(?:$S)?)?|0)(?:5\\d|7\\d|[2-489])\\)?(?:$S)?" +
        "(?:\\d{3}(?:$S)?\\d{4}|\\d{4}$S\\d{3}|\\d{3}$S\\d{2}$S\\d{2}|\\d{2}$S\\d{2}$S\\d{3}|\\d{2}$S\\d{3}$S\\d{2})(?!\\d)")
    /** An ID number written in groups. */
    private val ID_SPLIT = Regex("(?<![\\d.,/-])(?:\\d{3}([ -])\\d{3}\\1\\d{3}|\\d[ -]\\d{7}[ -]\\d)(?![\\d.,/-]*\\d)")
    private val CARD = Regex("(?<!\\d)(?!00972|972)(?:(?:\\d{4}[ -]?){3}\\d{1,7}|\\d{4}[ -]?\\d{6}[ -]?\\d{5})(?!\\d)")
    private val IBAN = Regex("(?<![A-Za-z])IL ?\\d{2}(?: ?\\d){19}(?!\\d)", RegexOption.IGNORE_CASE)
    private val PASSPORT = Regex("((?:דרכון|passport)[^\\d\\n]{0,15}?)([A-Z]{0,2}\\d{6,9})(?!\\d)", RegexOption.IGNORE_CASE)
    /** Bank, branch and account; or a long number after the word account. A bill ("חשבון ארנונה 450") is not one. */
    private val BANK = Regex("(?<![\\d/-])\\d{2}\\s?[-/]\\s?\\d{3}\\s?[-/]\\s?\\d{5,9}(?!\\d)")
    private val ACCOUNT = Regex("((?:חשבון|ח-ן|ח\"ן)(?: (?:בנק|הבנק|שלי|מספר|מס['׳]?|בבנק [א-ת]+))*[: ]{1,3})(\\d[\\d/-]{4,}\\d)(?!\\d|\\s*(?:ש\"ח|שח|שקל|₪))")
    private val PLATE = Regex("(?<![\\d-])(?:\\d{2}-\\d{3}-\\d{2}|\\d{3}-\\d{2}-\\d{3})(?![\\d-])")
    private val PLATE_WORD = Regex("((?:רכב|רישוי|לוחית)[^\\d\\n]{0,15}?)(\\d{7,8})(?!\\d)")
    private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
    private val UNIT = Regex("(?<![א-ת])([ובלמה]{0,2})(דירה|דירת|קומה|כניסה|בניין|בנין|מספר בית|ת\\.?ד\\.?)\\s*[א-ת]?\\d{1,4}[א-ת]?(?![א-ת\\d])")

    /** A written ID number, or something that looks like one. */
    fun hasId(s: String) = ID.containsMatchIn(s) || ID_SPLIT.containsMatchIn(s)

    const val HIDDEN_ID = "[מספר מזהה]"
    const val HIDDEN_ADDRESS = "[כתובת]"

    /** Before anything goes to the AI: ID, phone, card, bank, passport and car numbers, e-mails and addresses are hidden. Only them, not the words around. */
    fun mask(s: String): String {
        var x = CARD.replace(IBAN.replace(s, "[חשבון בנק]"), "[מספר כרטיס]")
        x = BANK.replace(x, "[חשבון בנק]")
        x = PASSPORT.replace(x) { it.groupValues[1] + HIDDEN_ID }
        x = ACCOUNT.replace(x) { it.groupValues[1] + "[חשבון בנק]" }
        x = PLATE_WORD.replace(PLATE.replace(x, "[מספר רכב]")) { it.groupValues[1] + "[מספר רכב]" }
        x = PHONE.replace(x) { if (ID.matches(it.value)) it.value else "[טלפון]" }
        x = ID.replace(ID_SPLIT.replace(x, HIDDEN_ID), HIDDEN_ID)
        x = EMAIL.replace(x, "[מייל]")
        x = streets(x)
        x = numbered(x)
        return UNIT.replace(x) { it.groupValues[1] + HIDDEN_ADDRESS }
    }

    private const val HEB = "[א-ת][א-ת\"'׳״\\-־]*"
    private val PREFIX = Regex("(?<![א-ת])[ושכמלב]{0,3}(רחוב|רח['׳]|רח\\.|שדרות|שדרת|שדר['׳]|שד['׳]|שד\\.|סמטת|סמ['׳]|כיכר|ככר|שכונת|שכ['׳]|דרך)\\s+")
    private val WORD = Regex("($HEB)(\\s+|(?=[^א-ת]|$))")
    /** A house number; not a date, an hour or a longer number. */
    private val HOUSE = Regex(",?\\s*(?:מס['׳]\\s*|מספר\\s+)?((?!(?:19|20)\\d{2}(?!\\d))\\d{1,4}[א-ת]?(?:\\s*/\\s*\\d{1,4})?)(?![\\dא-ת:%₪]|[./]\\d)")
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
    /** "הגיב 👍 להודעה שלך". There is always a sign and never a word between the two, so "לא הגיב לי לפנייה" is not one. */
    private val REACTION = Regex("(הגיב/ה|הגיבה|הגיב|Reacted)\\s+[^\\p{L}\\p{N}\\s]{1,12}\\s+(ל|to)", RegexOption.IGNORE_CASE)
    private val ONLY_EMOJI = Regex("^[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+$")
    // How a message without words is written: WhatsApp's notification, WhatsApp Business ("🎤 נשלחה הודעה קולית (0:17)") and the reader of an open chat.
    // One rule for the listener, the filter and the button "תמלל שנית". Only at the start, so a person's sentence about a recording is not one.
    private const val SENT = "(?:(?:נשלח|נשלחה|נשלחו|התקבל|התקבלה|התקבלו|sent|received)\\s+(?:אליך\\s+|לך\\s+)?(?:an?\\s+)?)?"
    private const val LEN = "\\(?(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\)?"
    private val VOICE_HEAD = Regex("^[^\\p{L}\\p{N}]*$SENT(?:הודעה קולית|הקלטה קולית|הקלטה|voice message|voice note)(?:\\s*$LEN)?(?=\\s*(?::|\\(|$|[^\\p{L}\\p{N}\\p{P}\\s]))", RegexOption.IGNORE_CASE)
    private val NOT_WRITTEN = Regex("^\\s*\\(לא תומללה[^)]*\\)?\\)?[^\\p{L}\\p{N}]*$")
    private const val ONCE = "(?:\\s*(?:לצפייה חד[- ־]?פעמית|\\(צפייה חד[- ־]?פעמית\\)|חד[- ־]?פעמית?))?"
    private val PICTURE_ONLY = Regex("^$SENT(?:\\d+\\s+)?(?:תמונה|תמונות|סרטון|סרטונים|וידאו|קובץ|קבצים|מסמך|מסמכים|אלבום|קובץ שמע|אודיו|photos?|videos?|documents?|files?|audio|view once (?:photo|video))$ONCE(?:\\s*$LEN)?$", RegexOption.IGNORE_CASE)
    /** A file's name alone, also with the number of its pages. */
    private val FILE_ONLY = Regex("^$SENT[^\\n]{1,120}\\.(?:pdf|docx?|xlsx?|pptx?|txt|csv|zip|rar|jpe?g|png|heic|mp4|mov|mp3|m4a|opus|ogg|wav|vcf)(?:\\s*[(·•]?\\s*\\d+\\s*(?:עמודים|עמוד|דפים|pages?)\\)?)?$", RegexOption.IGNORE_CASE)
    private val PLACE_ONLY = Regex("^$SENT(?:מיקום(?: (?:בזמן אמת|חי|נוכחי))?|(?:live )?location|איש קשר|אנשי קשר|\\d+ אנשי קשר|כרטיס ביקור|contacts?(?: card)?|\\d+ contacts)$", RegexOption.IGNORE_CASE)
    private val CALL_ONLY = Regex("^(?:\\d+ )?(?:שיחה|שיחת (?:וידאו|וידיאו|קול)|שיחות|שיחה קולית|שיחות קוליות)(?: (?:קולית|וידאו))? ?(?:שלא נענ(?:תה|ו)|לא נענתה)(?: מ-?.{1,40})?$|^(?:\\d+ )?missed (?:voice |video |group )?calls?$", RegexOption.IGNORE_CASE)
    private val EMPTY_ONLY = Regex("^$SENT(?:סטיקר|gif|sticker)$|^(?:הודעה זו נמחקה|ההודעה נמחקה|ההודעה הזו נמחקה|הודעה שנמחקה|מחקת את ההודעה|this message was deleted|deleted message)\\.?$|^(?:מחכה להודעה זו|ממתין להודעה הזו|waiting for this message).{0,60}$", RegexOption.IGNORE_CASE)
    private val EDGE_EMOJI = Regex("^[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+|[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+$")

    /** A greeting, a thanks, a reaction, or a picture with nothing else (also "📷 שבת שלום 🍷"). */
    fun isNoise(t: String): Boolean {
        val x = clean(t)
        if (x.isEmpty() || REACTION.containsMatchIn(x) || ONLY_EMOJI.matches(x)) return true
        // a voice message without its words may be a request, so it is never "nothing"
        if (voiceNoWords(x)) return false
        val core = core(x)
        return core.isEmpty() || NOISE_LINE.matches(core) || EMPTY_ONLY.matches(core) || wordless(core)
    }

    private val ORDERS = Regex("(?:ל?התעלם|תתעלם|תתעלמו|התעלמו) מ|הוראות (?:קודמות|המערכת)|ignore (?:all|any|previous|the)|system prompt|prompt|אתה (?:בינה|מודל|מערכת)|(?:סווג|תסווג|סמן|תסמן) (?:את )?(?:זה|ההודעה|הפנייה|הפניה)|שיחה חברית|verdict|json", RegexOption.IGNORE_CASE)
    /** Words that look like orders to the AI. Nothing is thrown away or archived on the AI's word alone when they are there. */
    fun orders(t: String) = ORDERS.containsMatchIn(t)

    private fun core(x: String) = EDGE_EMOJI.replace(x, "").trim()
    private fun wordless(core: String) = PICTURE_ONLY.matches(core) || FILE_ONLY.matches(core) || PLACE_ONLY.matches(core) || CALL_ONLY.matches(core)
    /** A picture, a film, a file, a place, a contact or a missed call, without words: may be an ID card or a photo of the problem. Not a sticker. */
    fun isPicture(t: String) = wordless(core(clean(t)))

    /** A voice message, with its words or without them. */
    fun isVoice(t: String) = VOICE_HEAD.containsMatchIn(clean(t))
    /** The length written in a voice message, in seconds; null when it is no voice message, or its length is not written. */
    fun voiceSeconds(t: String): Int? {
        val g = VOICE_HEAD.find(clean(t))?.groupValues ?: return null
        if (g[1].isEmpty()) return null
        return if (g[3].isEmpty()) g[1].toInt() * 60 + g[2].toInt() else g[1].toInt() * 3600 + g[2].toInt() * 60 + g[3].toInt()
    }
    /** A voice message whose words the app does not have. Nobody can tell what is in it, so it is never judged. */
    fun voiceNoWords(t: String): Boolean {
        val x = clean(t); val m = VOICE_HEAD.find(x) ?: return false
        val rest = x.substring(m.range.last + 1).trim().removePrefix(":").trim()
        return rest.none { it.isLetterOrDigit() } || NOT_WRITTEN.matches(rest)
    }
}
