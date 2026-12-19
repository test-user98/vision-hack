package dev.vision.meet.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.vision.meet.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Fictional, in-memory data. No permissions, models or recordings required. */
@RunWith(AndroidJUnit4::class)
class MinutesAppTest {
    @get:Rule val compose = createComposeRule()
    private val actions = UiActions()
    private val turn = Turn(8, 14_000, 16_200, "I'll send the file Friday.", "A")
    private val task = Fact(5, FactType.ACTION, "Send file", listOf(8), "Speaker A", "Friday", review = true)
    private val meeting = Meeting("example", "Launch review", 1_000, 50_000, Stage.READY)
    private val detail = Detail(meeting, listOf(turn), listOf(task))
    private val state = Screen(current = detail, models = mapOf("Speech" to true))

    private fun show(screen: Screen = state) {
        compose.setContent { MinutesApp(screen, actions) }
    }

    @Test fun emptyHomeStartsMeetingAndShowsSelectedProfile() {
        show(state.copy(current = null, calendarAllowed = true))
        val library = compose.onNode(hasScrollToIndexAction())
        library.performScrollToNode(hasText("Your library is empty"))
        compose.onNodeWithText("Your library is empty").assertIsDisplayed()
        library.performScrollToIndex(0)
        compose.onNodeWithContentDescription("On-device models and diagnostics").performClick()
        compose.onNodeWithText("Live captions · 160 ms").assertDoesNotExist()
        compose.onNodeWithText("GPU with CPU fallback").assertIsSelected()
        compose.onNodeWithText("Distant voices · beta").performScrollTo().assertIsNotSelected().performClick()
        compose.runOnIdle { assertEquals("recall", actions.selectedProfile) }
        compose.onNodeWithText("CPU only").performScrollTo().assertIsNotSelected().performClick()
        compose.onNodeWithText("Done").performClick()
        library.performScrollToNode(hasText("Start recording"))
        compose.onNodeWithText("Start recording").performClick()
        compose.runOnIdle {
            assertEquals("cpu", actions.selectedProfile)
            assertEquals(1, actions.starts)
        }
    }

    @Test fun installedFastProfileCanBeSelectedOnHome() {
        show(state.copy(current = null, fastInstalled = true))
        compose.onNodeWithContentDescription("On-device models and diagnostics").performClick()
        compose.onNodeWithText("Live captions · 160 ms").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("fast", actions.selectedProfile) }
    }

    @Test fun autoIsTheDefaultAndTheLanguageCanBeChanged() {
        show(state.copy(current = null))
        compose.onNodeWithContentDescription("On-device models and diagnostics").performClick()
        compose.onNodeWithTag("speech-hints").performScrollTo()
        compose.onNodeWithText("Auto").performScrollTo().assertIsSelected()
        compose.onNodeWithText("English").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SpeechHint.ENGLISH, actions.chosenHint) }
    }

    @Test fun evidenceTapOpensTranscriptAndPlaysExactTurn() {
        val complete = turn.copy(text = "कल हम पूरी रिपोर्ट देखेंगे।\nI'll send the file Friday.\nफिर हम तय करेंगे।",
            overlap = true)
        show(state.copy(current = detail.copy(turns = listOf(complete))))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("00:14"))
        compose.onNodeWithText("00:14").performClick()
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.onNodeWithContentDescription("Speaker A").assertHasClickAction()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Play source at 00:14").assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Overlapping voices").assertExists()
        val layout = mutableListOf<TextLayoutResult>()
        val formatted = complete.text.replace("रिपोर्ट", "report")
        compose.onNodeWithText(formatted).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertTrue(layout.single().lineCount >= 3 && !layout.single().hasVisualOverflow)
        compose.runOnIdle { assertEquals(turn.id, actions.played) }
        compose.onNodeWithContentDescription("Meeting options").performClick()
        compose.onNodeWithText("Show original text").performClick()
        compose.onNodeWithText(complete.text).assertExists()
        compose.onNodeWithContentDescription("Meeting options").performClick()
        compose.onNodeWithText("Show formatted text").performClick()
        compose.onNodeWithText(formatted).assertExists()
    }

    @Test fun correctionPreservesSourceAndClearsUncertainty() {
        val updated = Turn(9, 18_000, 19_800, "Actually, make it Monday.", "A")
        val linked = task.copy(evidence = listOf(turn.id, updated.id))
        val current = detail.copy(turns = listOf(turn, updated), facts = listOf(linked))
        val playing = mutableStateOf<Long?>(null)
        compose.setContent { MinutesApp(state.copy(current = current, playingTurn = playing.value), actions) }
        val prompt = "Is this the final due date?"
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(prompt))
        compose.onNodeWithText(prompt).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Review"))
        compose.onNodeWithText("Review").performClick()
        compose.onNode(hasText(prompt) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText(turn.text).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("Friday")).performScrollTo().performTextReplacement("Monday")
        compose.onNodeWithText("Play · 00:14").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(turn.id, actions.played)
            assertNull(actions.corrected)
            playing.value = actions.played
        }
        compose.onNodeWithText("Stop · 00:14").assertExists()
        compose.onNodeWithText("Play · 00:18").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(updated.id, actions.played)
            playing.value = actions.played
        }
        compose.onNodeWithText("Stop · 00:18").assertExists()
        compose.runOnIdle { playing.value = null }
        compose.onNodeWithText("Source · 00:18").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(updated.text).assertExists()
        compose.onNodeWithText(turn.text).assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Monday")).assertExists()
        compose.onNodeWithText("Confirm").performClick()
        compose.runOnIdle { assertEquals(linked.copy(due = "Monday", review = false), actions.corrected) }
    }

    @Test fun unsupportedClaimRequiresConfirmationToRemove() {
        val undated = task.copy(due = null)
        show(state.copy(current = detail.copy(facts = listOf(undated))))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Review"))
        compose.onNodeWithText("Date unverified", substring = true).assertExists()
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Play · 00:14").performScrollTo().performClick()
        compose.onNodeWithText("Decide later").performClick()
        compose.runOnIdle {
            assertEquals(1, actions.playbackStops)
            assertNull(actions.corrected)
        }
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Play · 00:14").performScrollTo().performClick()
        compose.onNodeWithText("Remove from notes").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(2, actions.playbackStops) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertNull(actions.rejected) }
        compose.onNodeWithText("Remove from notes").performScrollTo().performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.runOnIdle { assertEquals(undated, actions.rejected) }
    }

    @Test fun namedSpeakerCanBecomeAnonymousAgain() {
        show(state.copy(current = detail.copy(names = mapOf("A" to "Mira"))))
        compose.onNodeWithText("Transcript").performClick()
        compose.onNodeWithContentDescription("Mira, speaker A").assertHasClickAction()
        compose.onNodeWithText("Mira").performClick()
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNodeWithText("Remove name").performClick()
        compose.runOnIdle { assertEquals("A" to "", actions.renamed) }
    }

    @Test fun interruptedMeetingRetainsPlaybackAndRetry() {
        val interrupted = Detail(meeting.copy(stage = Stage.INTERRUPTED), emptyList(), emptyList())
        show(state.copy(current = interrupted))
        compose.onNodeWithText("Recording interrupted").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play full recording").performClick()
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("Auto").assertIsSelected()
        compose.runOnIdle { assertEquals(0, actions.retries) }
        compose.onNodeWithText("Regenerate").performClick()
        compose.runOnIdle {
            assertEquals(0L, actions.played)
            assertEquals(1, actions.retries)
            assertNull(actions.retrySpeakers)
        }
    }

    @Test fun speakerCountNeedsConfirmationAndResetsWhenCancelled() {
        show()
        fun openRetry() {
            compose.onNodeWithContentDescription("Meeting options").performClick()
            compose.onNodeWithText("Regenerate notes").performClick()
        }
        openRetry()
        compose.onNodeWithText("6").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, actions.retries) }
        openRetry()
        compose.onNodeWithText("Auto").assertIsSelected()
        compose.onNodeWithText("3").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Regenerate").performClick()
        compose.runOnIdle {
            assertEquals(1, actions.retries)
            assertEquals(3, actions.retrySpeakers)
        }
    }

    @Test fun suggestionIsOptionalAndClipCanBeRatedOrCorrected() {
        val flagged = turn.copy(text = "हाय देयर, और क्या बात हो रही है?", overlap = true)
        val uncertain = detail.copy(turns = listOf(flagged))
        val card = ReviewPolicy.suggest(uncertain)!!
        val earlier = card.copy(turn = flagged.copy(id = 7, startMs = 1000, endMs = 2000))
        val screen = mutableStateOf(state.copy(current = null, recent = listOf(meeting), suggestion = earlier))
        compose.setContent { MinutesApp(screen.value, actions) }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Skip"))
        compose.onNodeWithText("Skip").performClick()
        compose.runOnIdle {
            assertTrue(actions.skipped)
            assertEquals(-1L, actions.played)
            screen.value = screen.value.copy(suggestion = null)
        }
        compose.onNodeWithText("Review clip").assertDoesNotExist()
        compose.runOnIdle { screen.value = screen.value.copy(suggestion = card) }
        list.performScrollToNode(hasText("Review clip"))
        compose.onNodeWithText("Review clip").performClick()
        compose.runOnIdle {
            assertTrue(actions.opened)
            screen.value = state.copy(current = uncertain, reviewTurnId = flagged.id)
        }
        compose.onNodeWithText("Hi there, और क्या बात हो रही है?").assertExists()
        compose.runOnIdle { assertEquals(-1L, actions.played) }
        val transcript = compose.onNode(hasScrollToIndexAction())
        transcript.performScrollToNode(hasContentDescription("Transcript is accurate"))
        compose.onNodeWithText("Edit transcript").assertDoesNotExist()
        compose.onNodeWithContentDescription("Transcript is accurate").performClick()
        fun bind(expected: TranscriptFeedback) = compose.runOnIdle {
            assertEquals(flagged.id to expected, actions.rated)
            screen.value = state.copy(current = uncertain.copy(feedback = mapOf(flagged.id to expected)))
        }
        bind(TranscriptFeedback(TranscriptVote.UP))
        compose.onNodeWithContentDescription("Transcript is accurate").assertIsSelected()
        compose.onNodeWithText("Marked accurate").assertExists()
        compose.onNodeWithText("Correct").assertDoesNotExist()
        compose.onNodeWithText("Edit transcript").assertDoesNotExist()
        compose.onNodeWithContentDescription("Transcript is inaccurate").performClick()
        bind(TranscriptFeedback(TranscriptVote.DOWN))
        compose.onNodeWithContentDescription("Transcript is inaccurate").assertIsSelected()
        transcript.performScrollToNode(hasText("Edit transcript"))
        compose.onNodeWithText("Edit transcript").performClick()
        compose.onNodeWithText("Play through end").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(flagged.id, actions.playedForEdit)
            screen.value = screen.value.copy(playingTurn = flagged.id)
        }
        compose.onNodeWithText("Stop playback").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(actions.playbackStops >= 2)
            screen.value = screen.value.copy(playingTurn = null)
        }
        compose.onNodeWithTag("transcript-correction").performScrollTo().performTextInput(" Right.")
        compose.onNodeWithText("Save correction").performClick()
        bind(TranscriptFeedback(TranscriptVote.CORRECTED, "Hi there, और क्या बात हो रही है? Right."))
        compose.onNodeWithText("Hi there, और क्या बात हो रही है? Right.").assertExists()
        compose.onNodeWithContentDescription("Meeting options").performClick()
        compose.onNodeWithText("Show original text").performClick()
        compose.onNodeWithText(flagged.text).assertExists()
    }

    @Test fun busyMeetingDisablesMutatingMenuActions() {
        show(state.copy(busy = true))
        compose.onNodeWithContentDescription("Meeting options").performClick()
        compose.onNodeWithText("Delete meeting").assertIsNotEnabled()
        compose.onNodeWithText("Regenerate notes").assertIsNotEnabled()
    }
}

private class UiActions : Actions {
    var starts = 0
    var retries = 0
    var retrySpeakers: Int? = null
    var selectedProfile = ""
    var chosenHint: SpeechHint? = null
    var played = -1L
    var playedForEdit = -1L
    var playbackStops = 0
    var renamed: Pair<String, String>? = null
    var corrected: Fact? = null
    var rejected: Fact? = null

    override fun record(title: String?) { starts++ }
    override fun retry(speakerCount: Int?) { retries++; retrySpeakers = speakerCount }
    override fun profile(value: String) { selectedProfile = value }
    override fun hint(value: SpeechHint) { chosenHint = value }
    override fun play(turnId: Long) { played = turnId }
    override fun playForEdit(turnId: Long) { playedForEdit = turnId }
    override fun stopPlayback() { playbackStops++ }
    override fun playAll() { played = 0L }
    override fun rename(speaker: String, name: String) { renamed = speaker to name }
    override fun correct(fact: Fact) { corrected = fact }
    override fun reject(fact: Fact) { rejected = fact }
    var rated: Pair<Long, TranscriptFeedback>? = null
    var skipped = false
    var opened = false
    override fun rateTurn(turnId: Long, feedback: TranscriptFeedback) { rated = turnId to feedback }
    override fun openSuggestion() { opened = true }
    override fun dismissSuggestion() { skipped = true }
    override fun stop() = Unit
    override fun open(id: String) = Unit
    override fun home() = Unit
    override fun calendar() = Unit
    override fun delete() = Unit
    override fun dismiss() = Unit
}
