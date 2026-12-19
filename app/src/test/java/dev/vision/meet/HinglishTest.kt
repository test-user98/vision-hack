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
}
