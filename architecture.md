# Minutes architecture

## Truth and ownership

The canonical input is 16 kHz mono signed 16-bit little-endian PCM, 32 bytes per millisecond. Minutes requests an unprocessed source where available. Hardware may still process input. Audio offsets use sample positions, while calendar time is in epoch milliseconds. Calendar events are optional hints. Meeting evidence always comes from the recording.

| Boundary | Responsibility | Failure behaviour |
| --- | --- | --- |
| MainActivity and Controller | Runtime permissions, event suggestions, source taps and UI state | Manual recording remains available without calendar access |
| MeetingService and MicRecorder | Microphone foreground service, queued disk writer and durable sync roughly each second | Stop gracefully on storage failure and mark interruption |
| InferenceService | Non-exported service in a separate process. Reads only the private recording and local packs | Worker failure does not ask the recorder to stop |
| Pipeline | Read complete samples from a moving file cursor, then label turns and extract notes | A growing backlog consumes disk rather than accumulating raw audio in RAM |
| RoomStore | Current fact snapshot, turn links, speaker aliases, edits, rejections and bounded operating metrics | Validate evidence before replacing a snapshot, cascade meeting deletion |
| Model adapters | Bind domain interfaces to native APIs | Retain audio for retry, switch from GPU to CPU when possible |

## Callback order

1. Start the foreground service, write the meeting record and open the PCM file. Start the worker after the writer has opened it.
2. The worker reads the original file incrementally. Provisional captions affect the screen. Each committed turn has an ID and timestamps. A connection owns only one processing run.
3. Stop drains the audio writer before sealing the stream. The worker consumes the final samples, flushes the transducer and releases it. Segment boundaries never close a meeting.
4. A speaker pass uses time overlap, embeddings and local clustering. It can split a turn with reliable word times. Uncertain ownership needs review. Current segmentation represents at most two simultaneous speakers. A single mixed channel cannot guarantee exact recovery of several people speaking together.
5. The language model receives bounded batches with numbered turns, a meeting date and a limited history. Outputs must cite existing turns. Lexical, numeric, ownership, withdrawal and overlap checks reduce mistakes but do not prove semantic truth. The model has no tools to execute spoken instructions.
6. The coordinator accepts a complete labelled batch before replacing previous results. Failed retries protect existing evidence. UI playback seeks to a cited interval with a little context. A user may name a speaker, correct a claim or reject it. Local feedback is tied to that meeting. It does not train weights or create a persistent voice profile.

## Privacy and resilience

The merged APK must have no Internet permission. Calendar access is read-only. The Room database, recordings and model files live in no-backup app-private storage. Notifications contain no meeting name. Diagnostic events contain allowlisted names and numbers only. The app records user edits separately as private data. It never exports recordings in a bug report. Developer tooling only installs verified model inputs.

A hard power loss can lose a final unsynced block. Room and the PCM file are separate resources. At startup, incomplete sessions are recovered from file length. Verify interrupted recordings before treating notes as complete. Avoid assigning speaker identities from the invitation or adjacency alone.

## Extension points and limits

Change model selection in Models.create, the SherpaSpeech, SherpaSpeakers or LocalNotes adapter, and the manifests in tools/speech_models.py or tools/notes_models.py. Each adapter implements a narrow contract in Contracts.kt. CPU preference applies to new processing runs. Recognition is streamed. Speaker labelling currently runs after Stop and needs one float array, about 19.2 MB for five minutes and 115.2 MB for 30 minutes before native copies. The approach to validate next is overlapping local windows with stable speaker matching. Production benchmarks, independent model grading and persistent vocabulary learning remain open.
