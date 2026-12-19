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
}
