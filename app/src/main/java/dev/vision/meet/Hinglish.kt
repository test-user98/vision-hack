package dev.vision.meet

import java.text.Normalizer

/**
 * The multilingual recogniser sometimes writes English sounds in Devanagari.
 * Only render known spellings, without changing stored turns, token times, evidence or ASR scores.
 * Prefer a phrase over a single word so हाय, हाई, देर and other ambiguous words can stay in Hindi.
 */
internal object Hinglish {
    private val token = Regex("""[\p{L}\p{M}\p{N}_\u200c\u200d]+""")
    private fun normal(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)

    private val pairs = buildMap {
        fun pair(first: String, second: String, result: String) {
            for (a in first.split(' ')) for (b in second.split(' ')) put(normal("$a $b"), result)
        }
        pair("हाय हाई हाइ", "देयर देअर देयर् there", "Hi there")
        pair("Hi hi", "देयर देअर", "Hi there")
        pair("हाय हाई हाइ", "एवरीवन एवरिवन", "Hi everyone")
        pair("हाय हाई हाइ", "एवरीबडी", "Hi everybody")
        pair("गुड", "मॉर्निंग मार्निंग", "Good morning")
        pair("गुड", "ईवनिंग इवनिंग", "Good evening")
        pair("गुड", "आफ्टरनून आफ़्टरनून", "Good afternoon")
        pair("थैंक थेंक", "यू यूं", "Thank you")
        pair("थैंक्स", "एवरीवन एवरिवन", "Thanks everyone")
        pair("फॉलो फालो फ़ॉलो", "अप", "follow up")
        pair("एक्शन ऐक्शन", "आइटम", "action item")
        pair("एक्शन ऐक्शन", "आइटम्स", "action items")
        pair("नेक्स्ट", "वीक", "next week")
        pair("नेक्स्ट", "स्टेप", "next step")
        pair("नेक्स्ट", "स्टेप्स", "next steps")
        pair("ड्यू", "डेट", "due date")
        pair("कॉल", "बैक", "call back")
        pair("डेड", "लाइन", "deadline")
        pair("लास्ट", "वीक", "last week")
        pair("लेट्स", "स्टार्ट", "Let's start")
        pair("ऑल", "राइट", "all right")
        pair("एनी", "क्वेश्चन्स क्वेश्चंस", "Any questions")
        pair("नो", "प्रॉब्लम प्राब्लम", "No problem")
        pair("आई आइ", "विल will", "I will")
        pair("I i", "विल", "I will")
        pair("आई आइ", "हैव have", "I have")
        pair("आई आइ", "नीड need", "I need")
        pair("I i", "हैव", "I have")
        pair("I i", "नीड", "I need")
        pair("वी", "हैव have", "we have")
        pair("वी", "विल will", "we will")
        pair("वी", "नीड need", "we need")
        pair("We we", "विल", "we will")
        pair("We we", "हैव", "we have")
        pair("We we", "नीड", "we need")
        pair("कैन", "वी", "can we")
        pair("दिस", "इज इज़", "this is")
        pair("लेट", "मी", "let me")
        pair("आई", "थिंक", "I think")
        pair("आई", "एम", "I am")
        pair("इट", "इज़ इज", "it is")
        pair("यू", "नो", "you know")
        pair("ऐज ऐज़ एज एज़", "वेल", "as well")
        pair("मेक", "इट", "make it")
        pair("मेक", "दैट", "make that")
        pair("फॉर फ़ॉर", "एन", "for an")
    }

    // Use whole tokens only. Do not guess names, amounts, numbers or ambiguous Hindi homophones.
    private val words = buildMap {
        fun add(english: String, forms: String) {
            for (form in forms.split(' ')) put(normal(form), english)
        }
        add("Hello", "हैलो हेलो हैल्लो")
        add("everyone", "एवरीवन एवरिवन")
        add("everybody", "एवरीबडी")
        add("thanks", "थैंक्स थेंक्स")
        add("thank you", "थैंक्यू थैंकयु")
        add("please", "प्लीज प्लीज़ प्लीज़")
        add("welcome", "वेलकम")
        add("sure", "श्योर")
        add("sorry", "सॉरी")
        add("actually", "एक्चुअली ऐक्चुअली एक्चुली")
        add("basically", "बेसिकली बेसिक्ली")
        add("probably", "प्रॉबेबली")
        add("exactly", "एग्जैक्टली एग्ज़ैक्टली")
        add("okay", "ओके ओकेय")
        add("meeting", "मीटिंग मीटिंग्")
        add("meetings", "मीटिंग्स")
        add("agenda", "एजेंडा एजेण्डा")
        add("team", "टीम")
        add("teams", "टीम्स")
        add("project", "प्रोजेक्ट प्रॉजेक्ट")
        add("product", "प्रोडक्ट प्रॉडक्ट")
        add("problem", "प्रॉब्लम प्राब्लम")
        add("solution", "सोल्यूशन सलूशन")
        add("update", "अपडेट")
        add("updates", "अपडेट्स")
        add("plan", "प्लान")
        add("planning", "प्लानिंग")
        add("review", "रिव्यू")
        add("feedback", "फीडबैक फ़ीडबैक")
        add("summary", "समरी")
        add("notes", "नोट्स")
        add("decision", "डिसीजन डिसीज़न डिसिजन")
        add("action", "एक्शन ऐक्शन")
        add("task", "टास्क")
        add("tasks", "टास्क्स")
        add("owner", "ओनर")
        add("deadline", "डेडलाइन")
        add("timeline", "टाइमलाइन")
        add("schedule", "शेड्यूल शेड्युल स्केड्यूल")
        add("calendar", "कैलेंडर कैलेण्डर")
        add("call", "कॉल")
        add("email", "ईमेल इमेल")
        add("message", "मैसेज मेसेज मैसेज़")
        add("send", "सेंड सेन्ड सैन्ड")
        add("submit", "सबमिट")
        add("post", "पोस्ट")
        add("upload", "अपलोड")
        add("publish", "पब्लिश")
        add("interview", "इंटरव्यू इन्टरव्यू")
        add("prepare", "प्रिपेयर प्रीपेयर")
        add("verify", "वेरिफाई वेरिफ़ाई")
        add("attendees", "अटेंडीज अटेंडीज़")
        add("minutes", "मिनट्स")
        add("recap", "रीकैप रीकैप्")
        add("contract", "कॉन्ट्रैक्ट कांट्रैक्ट")
        add("share", "शेयर शेअर")
        add("file", "फाइल फ़ाइल फाईल")
        add("files", "फाइल्स फ़ाइल्स")
        add("link", "लिंक")
        add("report", "रिपोर्ट")
        add("reports", "रिपोर्ट्स")
        add("document", "डॉक्यूमेंट डॉक्युमेंट")
        add("proposal", "प्रपोजल प्रपोज़ल प्रोपोजल प्रोपोज़ल")
        add("presentation", "प्रेजेंटेशन प्रेज़ेंटेशन")
        add("slides", "स्लाइड्स")
        add("draft", "ड्राफ्ट ड्राफ़्ट")
        add("budget", "बजट")
        add("invoice", "इनवॉइस इनवॉइस्")
        add("payment", "पेमेंट")
        add("price", "प्राइस")
        add("cost", "कॉस्ट")
        add("customer", "कस्टमर")
        add("client", "क्लाइंट क्लायंट")
        add("marketing", "मार्केटिंग")
        add("sales", "सेल्स")
        add("support", "सपोर्ट")
        add("data", "डेटा डाटा")
        add("design", "डिजाइन डिज़ाइन")
        add("demo", "डेमो")
        add("launch", "लॉन्च लांच")
        add("release", "रिलीज रिलीज़")
        add("feature", "फीचर फ़ीचर")
        add("features", "फीचर्स फ़ीचर्स")
        add("production", "प्रोडक्शन प्रॉडक्शन")
        add("quality", "क्वालिटी क्वॉलिटी")
        add("test", "टेस्ट")
        add("testing", "टेस्टिंग")
        add("bug", "बग")
        add("issue", "इश्यू")
        add("issues", "इश्यूज इश्यूज़")
        add("fix", "फिक्स फ़िक्स")
        add("code", "कोड")
        add("model", "मॉडल माडल")
        add("AI", "एआई")
        add("API", "एपीआई")
        add("UI", "यूआई")
        add("app", "ऐप एप")
        add("phone", "फोन फ़ोन")
        add("audio", "ऑडियो")
        add("video", "वीडियो विडियो")
        add("videos", "वीडियोज वीडियोज़ वीडियोस विडियोज विडियोज़ विडियोस")
        add("recording", "रिकॉर्डिंग रेकॉर्डिंग")
        add("transcript", "ट्रांसक्रिप्ट")
        add("transcription", "ट्रांसक्रिप्शन")
        add("online", "ऑनलाइन")
        add("offline", "ऑफलाइन ऑफ़लाइन")
        add("discuss", "डिस्कस")
        add("discussion", "डिस्कशन")
        add("confirm", "कन्फर्म कंफर्म कन्फ़र्म")
        add("final", "फाइनल फ़ाइनल")
        add("check", "चेक")
        add("complete", "कम्प्लीट कंप्लीट")
        add("pending", "पेंडिंग")
        add("start", "स्टार्ट")
        add("status", "स्टेटस")
        add("today", "टुडे")
        add("tomorrow", "टुमॉरो टुमारो")
        add("Monday", "मंडे")
        add("Tuesday", "ट्यूसडे ट्यूज़डे ट्यूस्डे")
        add("Wednesday", "वेडनेसडे वेनसडे वेडनसडे")
        add("Thursday", "थर्सडे थर्स्डे")
        add("Friday", "फ्राइडे फ़्राइडे")
        add("Saturday", "सैटरडे सैटर्डे")
        add("Sunday", "संडे")
    }

    // Short sounds are ambiguous in isolation. Require local English context on
    // both sides, without crossing punctuation or a turn boundary.
    private val beforeArticle = setOf("send", "share", "check", "email", "review", "submit",
        "update", "confirm", "prepare", "verify", "complete", "fix", "start", "discuss", "schedule",
        "post", "upload", "publish")
    private val days = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday",
        "sunday", "today", "tomorrow")
    private fun inContext(value: String, text: String, pieces: List<MatchResult>, i: Int): String? {
        if (value !in connectors || i == pieces.lastIndex) return null
        fun contiguous(at: Int) = text.substring(pieces[at].range.last + 1, pieces[at + 1].range.first)
            .all { it == ' ' || it == '\t' }
        if (!contiguous(i)) return null
        if (value == "बाय" && canonicalClock.matchesAt(text, pieces[i + 1].range.first)) return "by"
        if (i == 0 || !contiguous(i - 1)) return null
        fun english(at: Int): String {
            val raw = normal(pieces[at].value)
            return when (raw) {
                "विल" -> "will"
                "नीड" -> "need"
                "हैव" -> "have"
                else -> (words[raw] ?: raw).lowercase()
            }
        }
        val left = english(i - 1)
        val right = english(i + 1)
        if (!left.all { it in 'a'..'z' } || !right.all { it in 'a'..'z' }) return null
        return when (value) {
            "द" -> "the".takeIf { left in beforeArticle }
            "बाय" -> "by".takeIf { right in days }
            // A noun here could mean a quantity. Only restore the infinitive before a known verb.
            "टू", "टु" -> "to".takeIf { (left == "need" || left == "have") && right in beforeArticle }
            "नॉट", "नाट" -> "not".takeIf { left == "will" }
            "इफ", "इफ़" -> "if"
            else -> null
        }
    }
    private val connectors = setOf("द", "बाय", "टू", "टु", "नॉट", "नाट", "इफ", "इफ़")

    private val canonicalClock = Regex("""(?:1[0-2]|[1-9])(?::[0-5]\d)? [AP]M\b""")

    fun formatClock(text: String): String = SpokenClock.render(text)

    fun display(text: String): String = renderWords(formatClock(text))

    private fun renderWords(text: String): String {
        if (text.none { it in '\u0900'..'\u097f' }) return text
        val pieces = token.findAll(text).toList()
        val out = StringBuilder(text.length)
        var pos = 0
        var i = 0
        while (i < pieces.size) {
            val part = pieces[i]
            val value = normal(part.value)
            val next = pieces.getOrNull(i + 1)
            val space = next?.let { text.substring(part.range.last + 1, it.range.first) }
            val phrase = if (next != null && space != null && space.all { it == ' ' || it == '\t' })
                pairs["$value ${normal(next.value)}"] else null
            val rendered = phrase ?: words[value] ?: inContext(value, text, pieces, i)
            if (rendered != null) {
                out.append(text, pos, part.range.first)
                val sentenceStart = i == 0 || text.substring(pieces[i-1].range.last + 1, part.range.first)
                    .any { it in "?!।.\n" }
                out.append(if (sentenceStart) rendered.replaceFirstChar { it.uppercaseChar() } else rendered)
                if (phrase != null) i++
                pos = pieces[i].range.last + 1
            }
            i++
        }
        return if (pos == 0) text else out.append(text, pos, text.length).toString()
    }

    // Make a temporary reading for an English commitment written in Hindi letters.
    // Never translate Hindi content, strip conditions, or change the evidence interval.
    private val commitment = Regex(
        """(?:(?:ठीक है|हाँ|हां|okay)[,।.! ]+)?(?:(?:today|tomorrow) )?""" +
            """(?:(?:i|we) (?:will|need to|have to)|(?:please )?(?:post|upload|publish|send|share|submit)) """ +
            """(?:[A-Za-z0-9 ,.?!:’'।]|टू|टु)+""", RegexOption.IGNORE_CASE)
    private val correction = Regex(
        """(?:(?:actually|no|instead|correction|नहीं|नही)[, ]+)?(?:(?:make (?:it|that)|change (?:it|that) to|submit(?: it)? by) )?""" +
            """(?:by )?${canonicalClock.pattern}[.!।]*""", RegexOption.IGNORE_CASE)
    fun forNotes(turn: Turn): Turn {
        if (turn.text.length > 600) return turn
        val text = display(turn.text)
        if (text == turn.text) return turn
        val line = text.trim()
        return if (commitment.matches(line) || correction.matches(line)) turn.copy(text = text) else turn
    }

    fun reading(turn: Turn, hint: SpeechHint, feedback: TranscriptFeedback?): String =
        feedback?.correction ?: if (hint == SpeechHint.MIXED) display(turn.text) else turn.text
}

/** Format a clock only when this caption actually supplies an hour and AM or PM. */
private object SpokenClock {
    private val numbers = buildMap {
        fun add(n: Int, spellings: String) {
            for (s in spellings.split(' ')) put(s, n)
        }
        add(1, "one वन एक")
        add(2, "two टू टु दो")
        add(3, "three थ्री तीन")
        add(4, "four फोर फ़ोर चार")
        add(5, "five फाइव फ़ाइव पाँच पांच")
        add(6, "six सिक्स छह छः छे")
        add(7, "seven सेवन सात")
        add(8, "eight एट आठ")
        add(9, "nine नाइन नौ")
        add(10, "ten टेन दस")
        add(11, "eleven इलेवन ग्यारह")
        add(12, "twelve ट्वेल्व बारह")
        add(13, "thirteen थर्टीन तेरह")
        add(14, "fourteen फोर्टीन चौदह")
        add(15, "fifteen फिफ्टीन फ़िफ़्टीन पंद्रह पन्द्रह")
        add(16, "sixteen सिक्सटीन सोलह")
        add(17, "seventeen सेवेंटीन सत्रह")
        add(18, "eighteen एटीन अठारह")
        add(19, "nineteen नाइनटीन उन्नीस")
        add(20, "twenty ट्वेंटी बीस")
        add(25, "पच्चीस")
        add(30, "thirty थर्टी तीस")
        add(35, "पैंतीस")
        add(40, "forty फोर्टी चालीस")
        add(45, "पैंतालीस")
        add(50, "fifty फिफ्टी पचास")
        add(55, "पचपन")
    }
    private fun spellings(range: IntRange) = numbers.filterValues { it in range }.keys.joinToString("|")

    private const val DIGIT = "[0-9०-९]"
    private const val TOKEN = """\p{L}\p{M}\p{N}_"""
    private const val MARKER = """([ap]|ए|पी)\.?[ \t]*(?:m|एम)(?![$TOKEN])"""
    private val markerPattern = Regex(MARKER, RegexOption.IGNORE_CASE)
    private val clock = Regex(
        """(?<![$TOKEN.:/+-])($DIGIT{1,2}|${spellings(1..12)})""" +
            """(?::($DIGIT{2})|[ \t]+(${spellings(10..59)})(?:[ \t-]+(${spellings(1..9)}))?)?""" +
            """[ \t]*$MARKER""", RegexOption.IGNORE_CASE)
    // Do not consume the tail of a larger number, malformed clock or unhandled relative time.
    private val prefix = Regex("""([$TOKEN]+)[ \t]+$""")
    private val emphasis = Regex("""\bi[ \t]+for[ \t]+$""", RegexOption.IGNORE_CASE)
    private val possiblePrepositions = setOf("टू", "टु", "एट", "फोर", "फ़ोर")
    private val unsupported = setOf("zero", "oh", "half", "quarter", "past", "hundred", "thousand",
        "सवा", "पौने", "साढ़े", "साढे", "शून्य", "सौ", "बजकर")

    fun render(text: String): String {
        if (!markerPattern.containsMatchIn(text)) return text
        return clock.replace(text) { match ->
            val start = match.range.first
            val context = text.substring(maxOf(0, start - 32), start)
            val prior = prefix.find(context)?.groupValues?.get(1)?.lowercase()
            if (prior != null && (prior in numbers || prior in unsupported || prior.last().isDigit()))
                return@replace match.value
            val (h, numeric, spoken, unit, marker) = match.destructured
            val hour = h.toIntOrNull() ?: numbers[h.lowercase()] ?: return@replace match.value
            if (hour !in 1..12) return@replace match.value
            if (match.value.equals("one am", true) && emphasis.containsMatchIn(context)) return@replace match.value
            // एट टेन and टू टेन could also mean "at ten" and "to ten".
            if (h in possiblePrepositions && numbers[spoken.lowercase()] in 10..12 &&
                prior != "by" && prior != "बाय" && prior != "at") return@replace match.value
            val markerStart = match.groups[5]!!.range.first
            if (!text[markerStart - 1].isDigit() && !text[markerStart - 1].isWhitespace()) return@replace match.value
            val minute = when {
                numeric.isNotEmpty() -> numeric.toInt()
                spoken.isNotEmpty() -> {
                    val base = numbers[spoken.lowercase()] ?: return@replace match.value
                    if (unit.isEmpty()) base else {
                        if (base < 20 || base % 10 != 0) return@replace match.value
                        base + (numbers[unit.lowercase()] ?: return@replace match.value)
                    }
                }
                else -> null
            }
            if (minute != null && minute !in 0..59) return@replace match.value
            val suffix = if (marker.equals("p", true) || marker == "पी") "PM" else "AM"
            val minutes = minute?.let { ":" + it.toString().padStart(2, '0') }.orEmpty()
            "$hour$minutes $suffix"
        }
    }
}
