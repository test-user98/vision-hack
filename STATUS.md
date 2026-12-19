# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 Dec 2026, 13:18 IST. The seven default models and runtime passed file verification on the Mac. Corretto, SDK 36, build tools and ADB are installed. The local build passed. The Mac installer reported launched and 7/7 model files verified on the phone at 13:18:01 IST. GitHub run 50460124312 passed compilation, JVM tests and the merged APK permission gate on f432e7a. Check .local/speech-setup.log, .local/notes-setup.log and .tools/sdk. External PIDs are unavailable from the restricted shell. Runtime measurements on the phone are outstanding.

## Queued

1. Verify .local/deployment.json and review .local/rehearsal.log for numeric-only results. The shell cannot access the ADB socket directly.
2. Rehearse cold restart, speaker overlap, review, replay and deletion offline.
3. Publish the follow-up changes, then verify the new CI run. Never force push. Follow [acceptance criteria](rollout.md) before calling the product ready.

## Evidence

The first 14 commits reached GitHub. Check local main and origin for subsequent commits. All five supplied WAV files passed the offline container and signal checks. The additional device replay test has passed independent source review. The optional extra speech encoder is excluded from the first installation. Samsung exposes MTP and an ADB interface. Independent reviews covered the adapters, coordinator, UX, Room and host utilities. 50 host tests passed, including mock deployment and isolated Git handoff. 53 JVM tests passed in the full local Android build. 22 instrumentation tests compiled, including an opt-in model replay. No Android test execution is implied. The Mac-only speech and speaker measurements are in tools/evaluation.md.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal has completed the initial installation.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
