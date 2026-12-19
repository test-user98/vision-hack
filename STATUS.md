# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 Dec 2026, 13:03 IST. The seven default models and runtime passed file verification on the Mac. Corretto, SDK 36, build tools and ADB are installed. The Gradle download is in progress. GitHub's second run has passed SDK setup. Check .local/speech-setup.log, .local/notes-setup.log and .tools/sdk. External PIDs are unavailable from the restricted shell. No user measurement is available from the phone yet.

## Queued

1. Follow .local/gradle-setup.log and .local/build.log. Confirm build and tests before deployment.
2. Install privately via tools/deploy.py after authorising the connected phone. Rehearse cold restart, speaker overlap, review, replay and deletion offline.
3. Inspect CI for f432e7a and publish verified changes. Never force push. Follow [acceptance criteria](rollout.md) before calling the product ready.

## Evidence

14 commits on GitHub. All five supplied WAV files passed the offline container and signal checks. The additional device replay test has passed independent source review. The optional extra speech encoder is excluded from the first installation. Samsung exposes MTP and an ADB interface. Independent reviews covered the adapters, coordinator, UX, Room and host utilities. 38 host tests passed, including mock deployment and isolated Git handoff. 44 JVM and 20 Android tests are written and awaiting a toolchain.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The user has already started setup from the Mac.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
