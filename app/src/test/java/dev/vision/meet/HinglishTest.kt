package dev.vision.meet

import org.junit.Assert.*
import org.junit.Test

class HinglishTest {
    private val raw = "हाय देयर, और क्या बात हो रही है?"
    private val turn = Turn(12, 800, 3400, raw, "B", wordTimesMs = listOf(810, 1000))

    @Test fun englishGreetingAndHindiQuestionKeepTheirScripts() {
        for (spelling in listOf("हाय देयर", "हाई देयर", "हाइ देअर", "Hi देयर", "हाय there", "Hi there")) {
            assertEquals("Hi there, और क्या बात हो रही है?", Hinglish.display("$spelling, और क्या बात हो रही है?"))
        }
    }

    @Test fun retainsBreaksPunctuationDigitsUnknownNamesAndWordBoundaries() {
        val mixed = "कल टीम को अपडेट भेजो।\nप्रशांत, Friday ३:३० तक प्रोजेक्ट की रिपोर्ट ईमेल कर देना!"
        val rendered = "कल team को update भेजो।\nप्रशांत, Friday ३:३० तक project की report email कर देना!"
        assertEquals(rendered, Hinglish.display(mixed))
        assertEquals(rendered, Hinglish.display(rendered))
        for (s in listOf("", "Hi there, can we discuss costs?", "हाय राम! देर हो गयी।",
            "हाई कोर्ट", "देयर", "टीमवर्क", "फाइलों", "मैं आज दिल्ली जा रहा हूँ।", "२,४०० और १४.५")) {
            assertEquals(s, Hinglish.display(s))
        }
    }

    @Test fun explicitLanguageOrUserCorrectionAlwaysWins() {
        assertEquals("Hi there, और क्या बात हो रही है?", Hinglish.reading(turn, SpeechHint.MIXED, null))
        assertEquals(raw, Hinglish.reading(turn, SpeechHint.HINDI, null))
        assertEquals(raw, Hinglish.reading(turn, SpeechHint.ENGLISH, null))
        val manual = TranscriptFeedback(TranscriptVote.CORRECTED, "हाय, कैसी हो?")
        assertEquals(manual.correction, Hinglish.reading(turn, SpeechHint.MIXED, manual))
        assertEquals(raw, turn.text)
        assertEquals(listOf(810L, 1000L), turn.wordTimesMs)
    }

    @Test fun phrasesStayDistinctFromTheirSingularOrPluralForms() {
        assertEquals("Good morning! दो action items हैं।", Hinglish.display("गुड मॉर्निंग! दो एक्शन आइटम्स हैं।"))
        assertEquals("एक action item है", Hinglish.display("एक एक्शन आइटम है"))
    }

    @Test fun englishAfterHindiRestoresTheWholePhraseIncludingFunctionWords() {
        val samples = mapOf(
            "आई विल सेंड द फाइल" to "I will send the file",
            "ठीक है, आई विल सेंड द फ़ाइल बाय फ्राइडे।" to "ठीक है, I will send the file by Friday।",
            "हाँ, I विल शेयर द report by Friday!" to "हाँ, I will share the report by Friday!",
            "ऐसा नहीं है। आई will चेक द बजट। फिर बात करेंगे।" to "ऐसा नहीं है। I will check the budget। फिर बात करेंगे।",
            "आई विल नॉट सेंड द फाइल।" to "I will not send the file।",
            "मैंने द लिखा, फाइल दी और बाय बोला।" to "मैंने द लिखा, file दी और बाय बोला।",
            "सेंड द. फाइल" to "Send द. File",
            "अभी आई, कल बाई आएगी।" to "अभी आई, कल बाई आएगी।",
        )
        for ((raw, expected) in samples) {
            val source = turn.copy(text = raw)
            assertEquals(expected, Hinglish.reading(source, SpeechHint.MIXED, null))
            assertEquals(expected, Hinglish.display(expected))
            assertEquals(raw, Hinglish.reading(source, SpeechHint.HINDI, null))
            assertEquals(raw, source.text)
            assertEquals(turn.wordTimesMs, source.wordTimesMs)
        }
    }

    @Test fun preservesUncertainCountsAndFormatsOnlyExplicitClocks() {
        val examples = mapOf(
            "आई विल पोस्ट टू डेमो वीडियोज बाय सिक्स थर्टी पी एम" to "I will post टू demo videos by 6:30 PM",
            "पोस्ट टू डेमो वीडियोज़" to "Post टू demo videos",
            "पोस्ट टु डेमो वीडियोज़ ऐज़ वेल बाय टेन पी.एम." to "Post टु demo videos as well by 10 PM.",
            "I will post two demo videos by ten PM." to "I will post two demo videos by 10 PM.",
            "I will post to demo videos by one PM." to "I will post to demo videos by 1 PM.",
            "वी नीड टू अपलोड द डेमो वीडियो बाय सिक्स पी एम।" to "We need to upload the demo video by 6 PM।",
            "आई नीड टू प्रिपेयर फॉर एन इंटरव्यू टुमॉरो" to "I need to prepare for an interview tomorrow",
            "एक्चुअली, मेक इट वन पी एम।" to "Actually, make it 1 PM।",
            "Actually, make it १:०० पीएम." to "Actually, make it 1:00 PM.",
            "No, make it ten p.m." to "No, make it 10 PM.",
            "No, change that to one p.m." to "No, change that to 1 PM.",
            "नहीं, वन पी एम।" to "नहीं, 1 PM।",
            "बाय सिक्स थर्टी पी एम।" to "By 6:30 PM।",
            "सिक्स थर्टी पीएम" to "6:30 PM",
        )
        for ((input, expected) in examples) {
            val source = turn.copy(text = input)
            assertEquals(input, expected, Hinglish.display(input))
            assertEquals(input, expected, Hinglish.display(expected))
            assertEquals(input, source.copy(text = expected), Hinglish.forNotes(source))
            assertEquals(input, source.text)
        }
    }

    @Test fun oneAndTenKeepTheirOwnHourInAllSupportedScripts() {
        for ((hour, forms) in listOf(
            1 to listOf("1", "01", "१", "one", "ONE", "वन", "एक"),
            10 to listOf("10", "१०", "ten", "Ten", "टेन", "दस")
        )) for (form in forms) for ((marker, suffix) in listOf(
            "pm" to "PM", "p.m" to "PM", "P M" to "PM", "पी एम" to "PM",
            "a.m" to "AM", "ए.एम" to "AM", "एएम" to "AM"
        )) {
            assertEquals("$hour $suffix", Hinglish.display("$form $marker"))
        }
        assertEquals("10 PM, not 1:00 PM!", Hinglish.display("ten p.m, not 1:00 pm!"))
        assertEquals("कल 10:30 PM तक, सुबह 1:15 AM पर।", Hinglish.display("कल दस तीस पी एम तक, सुबह एक पंद्रह ए एम पर।"))
        assertEquals("Call at 9:45 AM.", Hinglish.display("Call at nine forty-five a.m."))
        assertEquals("11:05 PM", Hinglish.display("११:०५पीएम"))
        assertEquals("12 AM – 12 PM", Hinglish.display("twelve AM – बारह पी एम"))
    }

    @Test fun refusesInvalidClocksNamesAndUnspokenMeridiems() {
        for (input in listOf("दस बजे", "शाम साढ़े छह बजे", "दस मिनट", "पौने छह पी एम", "साढ़े छह पी एम",
            "रवि, अभी आई।", "वन में एक हिरण है।", "दस एकड़", "one", "at ten", "one zero pm",
            "ten\npm", "ten minutes", "six thirty", "टू", "पी एम", "ten people", "I for one am ready.",
            "एट टेन पी एम", "change it टू टेन पी एम", "one-ten pm",
            "00:30 pm", "25:10pm", "ten one PM", "6:66 pm", "ten:90 pm", "6:3 pm",
            "someone pm", "A1pm", "Oneam", "10 pmx", "twenty one pm", "quarter past one pm", "version 1.10 pm")) {
            assertEquals(input, input, Hinglish.display(input))
        }
    }

    @Test fun explicitDigitalTimesNeverDriftEvenOnASecondPass() {
        for (hour in 1..12) for (minutes in 0..59) for (suffix in listOf("AM", "PM")) {
            val digits = "$hour:" + minutes.toString().padStart(2, '0')
            val expected = "$digits $suffix"
            val devanagari = digits.map { if (it.isDigit()) '०' + it.digitToInt() else it }.joinToString("")
            assertEquals(expected, Hinglish.formatClock(devanagari + suffix.lowercase()))
            assertEquals(expected, Hinglish.formatClock(expected))
        }
    }

    @Test fun humanEditsRemainLiteralAndNoEvidenceMoves() {
        val original = turn.copy(text = "आई विल पोस्ट टू डेमो वीडियोज़ बाय टेन पी एम।")
        val manual = TranscriptFeedback(TranscriptVote.CORRECTED, "Post two videos by one p.m.")
        assertEquals(manual.correction, Hinglish.reading(original, SpeechHint.MIXED, manual))
        assertEquals(original.text, Hinglish.reading(original, SpeechHint.HINDI, null))
        assertEquals(original.text, Hinglish.reading(original, SpeechHint.ENGLISH, null))
        assertEquals(original.copy(text = "I will post टू demo videos by 10 PM।"), Hinglish.forNotes(original))
        for (text in listOf("अगर आई विल पोस्ट द वीडियो बाय टेन पी एम।", "शायद आई विल पोस्ट द वीडियो।",
            "आई विल पोस्ट द वीडियो नहीं।", "प्रशांत, सुना आपने?", "अभी नहीं।")) {
            val uncertain = turn.copy(text = text)
            assertSame(uncertain, Hinglish.forNotes(uncertain))
        }
        assertEquals("I will not post the video by 10 PM.", Hinglish.display("आई विल नॉट पोस्ट द वीडियो बाय टेन पी एम."))
    }
}
