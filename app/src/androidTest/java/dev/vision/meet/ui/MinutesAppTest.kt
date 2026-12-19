package dev.vision.meet.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.mutableStateOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.vision.meet.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        show()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("00:14"))
        compose.onNodeWithText("00:14").performClick()
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.onNodeWithText(turn.text).assertIsDisplayed()
        compose.runOnIdle { assertEquals(turn.id, actions.played) }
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
    var playbackStops = 0
    var renamed: Pair<String, String>? = null
    var corrected: Fact? = null
    var rejected: Fact? = null

    override fun record(title: String?) { starts++ }
    override fun retry(speakerCount: Int?) { retries++; retrySpeakers = speakerCount }
    override fun profile(value: String) { selectedProfile = value }
    override fun hint(value: SpeechHint) { chosenHint = value }
    override fun play(turnId: Long) { played = turnId }
    override fun stopPlayback() { playbackStops++ }
    override fun playAll() { played = 0L }
    override fun rename(speaker: String, name: String) { renamed = speaker to name }
    override fun correct(fact: Fact) { corrected = fact }
    override fun reject(fact: Fact) { rejected = fact }
    override fun stop() = Unit
    override fun open(id: String) = Unit
    override fun home() = Unit
    override fun calendar() = Unit
    override fun delete() = Unit
    override fun dismiss() = Unit
}
