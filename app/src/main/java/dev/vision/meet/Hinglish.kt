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
        pair("आई", "विल", "I will")
        pair("आई", "थिंक", "I think")
        pair("वी", "विल", "we will")
        pair("वी", "नीड", "we need")
        pair("आई", "एम", "I am")
        pair("इट", "इज़ इज", "it is")
        pair("यू", "नो", "you know")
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
        add("send", "सेंड सेन्ड")
        add("share", "शेयर शेअर")
        add("file", "फाइल फ़ाइल फाईल")
        add("files", "फाइल्स फ़ाइल्स")
        add("link", "लिंक")
        add("report", "रिपोर्ट")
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

    fun display(text: String): String {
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
            val rendered = phrase ?: words[value]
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

    fun reading(turn: Turn, hint: SpeechHint, feedback: TranscriptFeedback?): String =
        feedback?.correction ?: if (hint == SpeechHint.MIXED) display(turn.text) else turn.text
}
