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
        // A legacy shared line may carry a stale single label. Don't assign or rename it.
        compose.onNodeWithContentDescription("Speaker A").assertDoesNotExist()
        compose.onNodeWithText("Voices").assertHasNoClickAction()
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
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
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
        compose.onNodeWithText("If only two people spoke, choose 2.", substring = true).assertExists()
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
        val uncertain = detail.copy(turns = listOf(flagged), facts = emptyList())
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
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Note is accurate"))
        compose.onNodeWithContentDescription("Note is accurate").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Note is inaccurate").assertIsNotEnabled()
        compose.onNodeWithText("Review").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Meeting options").performClick()
        compose.onNodeWithText("Delete meeting").assertIsNotEnabled()
        compose.onNodeWithText("Regenerate notes").assertIsNotEnabled()
    }

    @Test fun approvingANoteFinishesReviewAndKeepsConfirmationVisible() {
        val screen = mutableStateOf(state)
        compose.setContent { MinutesApp(screen.value, actions) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Unverified"))
        compose.onNodeWithText("Unverified").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Note is accurate"))
        compose.onNodeWithContentDescription("Note is accurate").assertHeightIsAtLeast(48.dp)
            .assertIsNotSelected().performClick()
        val accepted = task.copy(review = false)
        compose.runOnIdle {
            assertEquals(accepted, actions.corrected)
            assertNull(actions.rejected)
            assertEquals(-1L, actions.played)
            screen.value = state.copy(current = detail.copy(
                facts = listOf(accepted), confirmedFactIds = setOf(task.id),
            ))
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Unverified").assertDoesNotExist()
        compose.onNodeWithText("Confirmed by you").assertIsDisplayed()
        compose.onNodeWithText("Transcript").performClick()
        compose.onNodeWithText("Notes & tasks").performClick()
        compose.onNodeWithContentDescription("Note is accurate").assertIsSelected()
        compose.onNodeWithText("Confirmed by you").assertIsDisplayed()
        compose.onNodeWithText("Edit").assertIsEnabled()
    }

    @Test fun disputingASummaryOffersSourceEditAndExplicitRemoval() {
        val summary = Fact(5, FactType.POINT, "The file was sent", listOf(turn.id))
        show(state.copy(current = detail.copy(facts = listOf(summary)), playingTurn = 0L))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Note is inaccurate"))
        compose.onNodeWithContentDescription("Note is inaccurate").performClick()
        compose.runOnIdle { assertEquals(1, actions.playbackStops) }
        compose.onNodeWithText("Edit or remove this note").assertIsDisplayed()
        compose.onNodeWithText("Save changes").assertIsNotEnabled()
        compose.onNodeWithText("Play · 00:14").performScrollTo().assertHasClickAction()
        compose.onNodeWithText(turn.text).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remove from notes").performScrollTo().performClick()
        compose.onNodeWithText("Remove this item?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(-1L, actions.played)
            assertNull(actions.corrected)
            assertNull(actions.rejected)
        }
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("File due Friday")
        compose.onNodeWithText("Save changes").performClick()
        compose.runOnIdle {
            assertEquals(summary.copy(text = "File due Friday"), actions.corrected)
            assertNull(actions.rejected)
        }
    }

    @Test fun homeNoteSuggestionOpensTheRightEvidenceOnlyOnce() {
        val update = turn.copy(id = 9, startMs = 18_000, endMs = 19_000, text = "Make it Monday.")
        val linked = task.copy(evidence = listOf(turn.id, update.id))
        val current = detail.copy(turns = listOf(turn, update), facts = listOf(linked))
        val card = ReviewSuggestion(meeting.id, update, "Check the deadline.", linked.id)
        val screen = mutableStateOf(state.copy(current = null, recent = listOf(meeting), suggestion = card))
        compose.setContent { MinutesApp(screen.value, actions) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Review note"))
        compose.onNodeWithText("Review note").performClick()
        compose.runOnIdle {
            assertTrue(actions.opened)
            screen.value = state.copy(current = current, reviewFactId = linked.id, reviewTurnId = update.id)
        }
        compose.onNodeWithText("Source · 00:18").assertIsDisplayed()
        compose.onNodeWithText(update.text).assertIsDisplayed()
        compose.onNodeWithText("Decide later").performClick()
        compose.runOnIdle {
            assertEquals(-1L, actions.played)
            assertNull(actions.corrected)
            screen.value = screen.value.copy(status = "Saved")
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
    }

    @Test fun emptyNotesLeadToTranscriptAndTappingSharedTextRatesSilently() {
        val unclear = turn.copy(speaker = null)
        val shared = Turn(9, 18_000, 20_000, "We spoke together.", overlap = true, overlapVoices = "A,B")
        show(state.copy(current = detail.copy(turns = listOf(unclear, shared), facts = emptyList())))
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
        compose.onNodeWithText("Summary").assertIsDisplayed()
        compose.onNodeWithText("To-dos · 0").assertHasClickAction()
        compose.onNodeWithText("No verified notes").assertDoesNotExist()
        compose.onNodeWithText("Highlights to check").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertDoesNotExist()
        compose.onNodeWithText("Generate notes").assertDoesNotExist()
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Action items"))
        compose.onNodeWithText("Action items").assertIsDisplayed()
        list.performScrollToNode(hasText("Review transcript"))
        compose.onNodeWithText("Review transcript").performClick()
        compose.onNodeWithText("Unclear").assertHasNoClickAction()
        compose.onNodeWithText("A + B").assertHasNoClickAction()
        compose.onNodeWithText("?").assertDoesNotExist()
        compose.onNodeWithText(shared.text).assertHasClickAction().performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Transcript is accurate"))
        compose.onNodeWithContentDescription("Transcript is accurate").performClick()
        compose.runOnIdle {
            assertEquals(shared.id to TranscriptFeedback(TranscriptVote.UP), actions.rated)
            assertEquals(-1L, actions.played)
            assertEquals(0, actions.retries)
            assertNull(actions.renamed)
        }
    }

    @Test fun missingActionStartsOpenAndAppearsOnlyAfterSave() {
        val summary = Fact(7, FactType.POINT, "File handover", listOf(turn.id))
        val correctedText = "I'll send the final file."
        val corrected = TranscriptFeedback(TranscriptVote.CORRECTED, correctedText)
        val current = detail.copy(facts = listOf(summary), names = mapOf("A" to "Mira"),
            feedback = mapOf(turn.id to corrected))
        val screen = mutableStateOf(state.copy(current = current))
        compose.setContent { MinutesApp(screen.value, actions) }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("No tasks yet.", substring = true))
        compose.onNodeWithText("Action items").assertExists()
        compose.onNodeWithText("No tasks yet.", substring = true).performClick()
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.onNodeWithText(correctedText).performClick()
        list.performScrollToNode(hasText("Add action"))
        compose.onNodeWithText("Add action").performClick()
        compose.onNodeWithText("Source · 00:14").assertIsDisplayed()
        compose.onNode(hasText(correctedText) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Remove from notes").assertDoesNotExist()
        compose.onNodeWithText("Save action").assertIsNotEnabled()
        compose.onNodeWithTag("note-text").performScrollTo().performTextReplacement("x".repeat(2_001))
        compose.onNodeWithText("Save action").assertIsNotEnabled()
        compose.onNodeWithTag("note-text").performScrollTo().performTextReplacement("Send final file")
        for (tag in listOf("note-owner", "note-due")) {
            compose.onNodeWithTag(tag).performScrollTo().performTextReplacement("x".repeat(201))
            compose.onNodeWithText("Save action").assertIsNotEnabled()
            compose.onNodeWithTag(tag).performScrollTo().performTextClearance()
        }
        compose.runOnIdle { assertNull(actions.added) }
        compose.onNodeWithText("Save action").performClick()
        val submitted = Fact(0L, FactType.ACTION, "Send final file", listOf(turn.id))
        compose.runOnIdle {
            assertEquals(turn to submitted, actions.added)
            assertNull(actions.corrected)
            assertEquals(-1L, actions.played)
            screen.value = screen.value.copy(busy = true)
        }
        compose.onNodeWithText("Transcript").assertIsSelected()
        // Neither an existing prediction nor a disputed item proves a successful manual save.
        compose.runOnIdle {
            screen.value = state.copy(current = current.copy(facts = listOf(
                summary, submitted.copy(id = 12L), submitted.copy(id = -2L, review = true),
            )))
        }
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.runOnIdle {
            screen.value = state.copy(current = current.copy(
                facts = listOf(summary, submitted.copy(id = -1L)), confirmedFactIds = setOf(-1L),
            ))
        }
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
        compose.onNodeWithText("Send final file").assertIsDisplayed()
        compose.onNodeWithText("Open  ·  No due date").assertIsDisplayed()
        compose.onNodeWithText("No tasks yet.", substring = true).assertDoesNotExist()
    }

    @Test fun addingAnActionFromOverlapUsesOnlyTypedDetailsAndScrollsToIt() {
        val shared = turn.copy(speaker = null, overlap = true, overlapVoices = "A,B")
        val existing = (1L..12L).map { task.copy(id = it, text = "Other task $it") }
        val current = detail.copy(turns = listOf(shared), facts = existing)
        val screen = mutableStateOf(state.copy(current = current))
        compose.setContent { MinutesApp(screen.value, actions) }
        compose.onNodeWithText("Transcript").performClick()
        compose.onNodeWithText(shared.text).performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Add action"))
        compose.onNodeWithText("Add action").performClick()
        compose.onNodeWithText("Play · 00:14").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(shared.id, actions.played)
            assertNull(actions.added)
        }
        compose.onNodeWithText("Add action").performClick()
        compose.onNodeWithTag("note-text").performScrollTo().performTextInput(" Send file ")
        compose.onNodeWithTag("note-owner").performScrollTo().performTextInput(" Mira ")
        compose.onNodeWithTag("note-due").performScrollTo().performTextInput(" Friday ")
        compose.onNodeWithText("Save action").performClick()
        val saved = Fact(0L, FactType.ACTION, "Send file", listOf(shared.id), owner = "Mira", due = "Friday")
        compose.runOnIdle {
            assertEquals(shared to saved, actions.added)
            screen.value = state.copy(current = current.copy(facts = existing + saved.copy(id = -1L)))
        }
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
        compose.onNodeWithText("Send file").assertIsDisplayed()
        compose.onNodeWithText("Mira  ·  Due Friday").assertIsDisplayed()

        // A failed write must win over a matching older manual action, even after dismissal.
        compose.onNodeWithText("Transcript").performClick()
        compose.onNodeWithText(shared.text).performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Add action"))
        compose.onNodeWithText("Add action").performClick()
        compose.onNodeWithTag("note-text").performScrollTo().performTextInput("Send file")
        compose.onNodeWithTag("note-owner").performScrollTo().performTextInput("Mira")
        compose.onNodeWithTag("note-due").performScrollTo().performTextInput("Friday")
        compose.runOnIdle { actions.onSubmit = { screen.value = screen.value.copy(status = "Save failed") } }
        compose.onNodeWithText("Save action").performClick()
        compose.onNodeWithText("Save failed").assertExists()
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.runOnIdle { screen.value = screen.value.copy(status = null) }
        compose.onNodeWithText("Transcript").assertIsSelected()
    }

    @Test fun calendarRecordingRequiresATapAndCarriesTheEventTitle() {
        val event = Event("Prototype review", 100_000L, 400_000L)
        show(state.copy(current = null, calendarAllowed = true, events = listOf(event)))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Record"))
        compose.onNodeWithText(event.title).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, actions.starts) }
        compose.onNodeWithText("Record").performClick()
        compose.runOnIdle {
            assertEquals(1, actions.starts)
            assertEquals(event.title, actions.title)
        }
    }

    @Test fun switchedPromiseAppearsInNotesAutomaticallyWithLinkedAudioAndSharedSpeakers() {
        val voice = turn.copy(text = "ठीक है, आई विल सेंड द फाइल बाय फ्राइडे।")
        val shared = Turn(9L, 17_000, 19_000, "One more point", overlap = true, overlapVoices = "A,B")
        val clips = listOf(voice, shared)
        val automatic = dev.vision.meet.notes.ExplicitCommitments.supplement(clips, emptyList())
        val saved = Detail(meeting, clips, automatic, names = mapOf("A" to "Mira"))
        show(state.copy(current = saved))
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
        compose.onNodeWithText("Summary").assertIsDisplayed()
        compose.onNodeWithText(requireNotNull(saved.outcomeSummary())).assertIsDisplayed()
        compose.onNodeWithText("From the decisions and tasks below").assertIsDisplayed()
        compose.onNodeWithText("To-dos · 1").performClick()
        compose.onNodeWithText("Send the file").assertIsDisplayed()
        compose.onNodeWithText("Mira  ·  Due Friday").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play source at 00:14").performClick()
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.onNodeWithText("ठीक है, I will send the file by Friday।").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("A + B"))
        compose.onNodeWithContentDescription("Mira, Speaker B").assertHasNoClickAction()
        compose.runOnIdle {
            assertEquals(voice.id, actions.played)
            assertNull(actions.added)
            assertEquals(0, actions.retries)
        }
    }

    @Test fun finishedAndReopenedMeetingsLandOnSummaryAndTasks() {
        val preparing = detail.copy(meeting = meeting.copy(stage = Stage.PROCESSING), facts = emptyList())
        val screen = mutableStateOf(state.copy(current = preparing, busy = true))
        compose.setContent { MinutesApp(screen.value, actions) }
        compose.onNodeWithText("Preparing notes & tasks").assertIsDisplayed()
        compose.onNodeWithText("Your summary and action items", substring = true).assertExists()
        compose.runOnIdle { screen.value = state.copy(current = detail.copy(facts = emptyList())) }
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
        compose.onNodeWithText("Summary").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Action items"))
        compose.onNodeWithText("Action items").assertIsDisplayed()
        compose.onNodeWithText("Transcript").performClick()
        compose.onNodeWithContentDescription("Back to meetings").performClick()
        compose.runOnIdle { screen.value = state.copy(current = null, recent = listOf(meeting)) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(meeting.title))
        compose.onNodeWithText("Notes & tasks · Transcript").performClick()
        val points = (1L..10L).map { Fact(it, FactType.POINT, "Discussion item $it", listOf(turn.id)) }
        compose.runOnIdle {
            assertEquals(meeting.id, actions.openedMeeting)
            screen.value = state.copy(current = detail.copy(facts = points + task.copy(id = 11, review = false)))
        }
        compose.onNodeWithText("Notes & tasks").assertIsSelected()
        compose.onNodeWithText("Discussion item 1").assertIsDisplayed()
        compose.onNodeWithText("To-dos · 1").performClick()
        compose.onNodeWithText("Action items").assertIsDisplayed()
        compose.onNodeWithText(task.text).assertIsDisplayed()
    }

    @Test fun audioOnlyOverlapIsPlayableWithoutRatingsAndKeepsTheLastSpokenLineEditable() {
        val spoken = turn.copy(text = "हाय देयर, और क्या बात हो रही है?")
        val marker = Turn(9, 49_600, 50_000, "", overlap = true, overlapVoices = "A,B")
        val saved = detail.copy(turns = listOf(spoken, marker), facts = emptyList(),
            feedback = mapOf(spoken.id to TranscriptFeedback(TranscriptVote.DOWN)))
        val suggestion = requireNotNull(ReviewPolicy.suggest(saved))
        assertEquals(marker, suggestion.turn)
        val screen = mutableStateOf(state.copy(current = null, recent = listOf(meeting), suggestion = suggestion))
        compose.setContent { MinutesApp(screen.value, actions) }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("400 ms", substring = true))
        compose.onNodeWithText("Did we hear this correctly?").assertDoesNotExist()
        list.performScrollToNode(hasText("Review clip"))
        compose.onNodeWithText("Review clip").performClick()
        compose.runOnIdle {
            assertTrue(actions.opened)
            screen.value = state.copy(current = saved, reviewTurnId = marker.id)
        }
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.onNodeWithText("A + B").assertHasNoClickAction()
        compose.onNodeWithContentDescription("Transcript is accurate").assertDoesNotExist()
        compose.onNodeWithContentDescription("Transcript is inaccurate").assertDoesNotExist()
        compose.onNodeWithText("Edit transcript").assertDoesNotExist()
        compose.onNodeWithContentDescription("Play source at 00:49").assertHasClickAction()
        compose.onNodeWithText("Voices overlap · listen").assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle {
            assertEquals(marker.id, actions.played)
            assertNull(actions.rated)
            screen.value = screen.value.copy(playingTurn = marker.id)
        }
        compose.onNodeWithContentDescription("Stop playback at 00:49").assertHasClickAction()
        compose.onNodeWithContentDescription("Meeting options").performClick()
        compose.onNodeWithText("Show original text").performClick()
        compose.onNodeWithText("Voices overlap · listen").assertHasClickAction()
        compose.onNodeWithContentDescription("Transcript is accurate").assertDoesNotExist()
        list.performScrollToNode(hasText("Add action"))
        compose.onNodeWithText("Add action").performClick()
        compose.onNode(hasText("Voices overlap · listen") and hasAnyAncestor(isDialog())).assertHasClickAction()
        compose.onNodeWithText("Save action").assertIsNotEnabled()
        compose.onNodeWithTag("note-text").performScrollTo().performTextInput("Check the handover")
        compose.onNodeWithText("Save action").performClick()
        compose.runOnIdle {
            assertEquals(marker to Fact(0, FactType.ACTION, "Check the handover", listOf(marker.id)), actions.added)
            assertNull(actions.rated)
            screen.value = screen.value.copy(playingTurn = null, status = "Save failed")
        }
        list.performScrollToNode(hasText(spoken.text))
        compose.onNodeWithText(spoken.text).performClick()
        list.performScrollToNode(hasText("Edit transcript"))
        compose.onNodeWithText("Edit transcript").performClick()
        compose.onNodeWithText("Play through end").performScrollTo().assertHasClickAction()
    }

    @Test fun missingSummaryOffersCorrectedReplayWithoutCreatingFacts() {
        val corrected = "Customer support needs more training."
        val rejected = Turn(10, 18_000, 20_000, "Production orders doubled yesterday.", "A")
        val saved = detail.copy(meeting = meeting.copy(stage = Stage.PARTIAL),
            turns = listOf(turn, rejected), facts = emptyList(),
            feedback = mapOf(turn.id to TranscriptFeedback(TranscriptVote.CORRECTED, corrected),
                rejected.id to TranscriptFeedback(TranscriptVote.DOWN)))
        show(state.copy(current = saved))
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Highlights to check"))
        compose.onNodeWithText("Transcript excerpts", substring = true).assertExists()
        compose.onNodeWithText("“$corrected”").assertExists()
        compose.onNodeWithText(rejected.text, substring = true).assertDoesNotExist()
        compose.onNodeWithText(turn.text, substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Note is accurate").assertDoesNotExist()
        list.performScrollToNode(hasContentDescription("Play highlight at 00:14"))
        compose.onNodeWithContentDescription("Play highlight at 00:14")
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Transcript").assertIsSelected()
        compose.onNodeWithText(corrected).assertIsDisplayed()
        compose.onNodeWithText("Corrected").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(turn.id, actions.played)
            assertNull(actions.added)
            assertNull(actions.corrected)
            assertEquals(0, actions.retries)
        }
    }

    @Test fun highlightsKeepTheTaskShortcutAndDisappearWhenOutcomesAreConfirmed() {
        val tasks = (1L..8L).map { task.copy(id = it, text = "Task $it") }
        val screen = mutableStateOf(state.copy(current = detail.copy(facts = tasks)))
        compose.setContent { MinutesApp(screen.value, actions) }
        compose.onNodeWithText("Highlights to check").assertIsDisplayed()
        compose.onNodeWithText("To-dos · 8").performClick()
        compose.onNodeWithText("Action items").assertIsDisplayed()
        compose.onNodeWithText("Task 1").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Note is accurate").onFirst().assertHasClickAction()
        val confirmed = detail.copy(facts = listOf(task.copy(review = false)))
        compose.runOnIdle { screen.value = state.copy(current = confirmed) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText(requireNotNull(confirmed.outcomeSummary())).assertIsDisplayed()
        compose.onNodeWithText("Highlights to check").assertDoesNotExist()
        compose.onNodeWithContentDescription("Play highlight at 00:14").assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Play source at 00:14"))
        compose.onNodeWithContentDescription("Play source at 00:14").assertHasClickAction()
        compose.runOnIdle { assertEquals(-1L, actions.played) }
    }

    @Test fun savedTextSummaryKeepsTasksVisibleAndNeverStartsRecordingOrRecognition() {
        val saved = detail.copy(facts = listOf(task.copy(review = false)))
        val screen = mutableStateOf(state.copy(current = saved))
        compose.setContent { MinutesApp(screen.value, actions) }
        val list = compose.onNode(hasScrollToIndexAction())
        val button = compose.onNodeWithText("Summarise transcript")
        compose.onNodeWithText(requireNotNull(saved.outcomeSummary())).assertExists()
        button.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, actions.summaries)
            assertEquals(0, actions.starts)
            assertEquals(0, actions.retries)
            assertEquals(-1L, actions.played)
            screen.value = screen.value.copy(busy = true, summarising = true)
        }
        val progress = compose.onNodeWithText("Writing an English summary from saved text…")
        progress.assertIsDisplayed()
        button.assertIsNotEnabled()
        compose.onNodeWithText("To-dos · 1").performClick()
        compose.onNodeWithText(task.text).assertIsDisplayed()
        progress.assertIsDisplayed()
        val point = Fact(6, FactType.POINT, "The file is due Friday.", listOf(turn.id))
        compose.runOnIdle { screen.value = state.copy(current = saved.copy(facts = listOf(point) + saved.facts)) }
        list.performScrollToIndex(0)
        compose.onNodeWithText(point.text).assertIsDisplayed()
        progress.assertDoesNotExist()
        button.assertDoesNotExist()
        compose.onNodeWithText("To-dos · 1").performClick()
        compose.onNodeWithText(task.text).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, actions.summaries)
            assertEquals(0, actions.retries)
            assertNull(actions.corrected)
        }
    }

    @Test fun partialHighlightsAllowSummaryButInvalidOrDisputedTextDoesNot() {
        val partial = detail.copy(meeting = meeting.copy(stage = Stage.PARTIAL), facts = emptyList())
        val screen = mutableStateOf(state.copy(current = partial, busy = true))
        compose.setContent { MinutesApp(screen.value, actions) }
        val list = compose.onNode(hasScrollToIndexAction())
        val button = compose.onNodeWithText("Summarise transcript")
        list.performScrollToNode(hasText("Summarise transcript"))
        button.assertIsNotEnabled()
        compose.onNodeWithText("Highlights to check").assertExists()
        compose.runOnIdle { screen.value = screen.value.copy(busy = false) }
        button.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, actions.summaries)
            assertEquals(0, actions.retries)
            assertEquals(0, actions.starts)
        }
        for (ineligible in listOf(
            partial.copy(turns = emptyList()),
            partial.copy(turns = listOf(turn.copy(overlap = true, text = "", speaker = null))),
            partial.copy(feedback = mapOf(turn.id to TranscriptFeedback(TranscriptVote.DOWN))),
            partial.copy(meeting = meeting.copy(stage = Stage.INTERRUPTED)),
        )) {
            compose.runOnIdle { screen.value = state.copy(current = ineligible) }
            list.performScrollToNode(hasText("Summary"))
            button.assertDoesNotExist()
        }
    }
}

private class UiActions : Actions {
    var starts = 0
    var summaries = 0
    var retries = 0
    var retrySpeakers: Int? = null
    var selectedProfile = ""
    var chosenHint: SpeechHint? = null
    var played = -1L
    var playedForEdit = -1L
    var playbackStops = 0
    var renamed: Pair<String, String>? = null
    var corrected: Fact? = null
    var added: Pair<Turn, Fact>? = null
    var onSubmit: () -> Unit = {}
    var rejected: Fact? = null

    var title: String? = null
    override fun record(title: String?) { this.title = title; starts++ }
    override fun summariseTranscript() { summaries++ }
    override fun retry(speakerCount: Int?) { retries++; retrySpeakers = speakerCount }
    override fun profile(value: String) { selectedProfile = value }
    override fun hint(value: SpeechHint) { chosenHint = value }
    override fun play(turnId: Long) { played = turnId }
    override fun playForEdit(turnId: Long) { playedForEdit = turnId }
    override fun stopPlayback() { playbackStops++ }
    override fun playAll() { played = 0L }
    override fun rename(speaker: String, name: String) { renamed = speaker to name }
    override fun correct(fact: Fact) { corrected = fact }
    override fun addAction(turn: Turn, fact: Fact) { added = turn to fact; onSubmit() }
    override fun reject(fact: Fact) { rejected = fact }
    var rated: Pair<Long, TranscriptFeedback>? = null
    var skipped = false
    var opened = false
    override fun rateTurn(turnId: Long, feedback: TranscriptFeedback) { rated = turnId to feedback }
    override fun openSuggestion() { opened = true }
    override fun dismissSuggestion() { skipped = true }
    override fun stop() = Unit
    var openedMeeting: String? = null
    override fun open(id: String) { openedMeeting = id }
    override fun home() = Unit
    override fun calendar() = Unit
    override fun delete() = Unit
    override fun dismiss() = Unit
}
