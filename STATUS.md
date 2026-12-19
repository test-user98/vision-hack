# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 Dec 2026, 12:58 IST. The seven default models and runtime passed file verification on the Mac. Homebrew stopped with a checksum mismatch. The revised setup installs a verified Corretto JDK and SDK into .tools. Check .local/speech-setup.log, .local/notes-setup.log and .tools/sdk. External PIDs are unavailable from the restricted shell. No user measurement is available from the phone yet.

## Queued

1. Verify Java and the SDK. Android build and tests are required before deployment.
2. Install privately via tools/deploy.py after authorising the connected phone. Rehearse cold restart, speaker overlap, review, replay and deletion offline.
3. First public push confirmed at 921c2d9. Publish the fixes and confirm GitHub CI. Never force push. Follow [acceptance criteria](rollout.md) before calling the product ready.

## Evidence

Eleven initial commits on GitHub. The first CI run passed host checks but lacked sdkmanager. CI setup and local Java recovery changes are staged separately. The optional extra speech encoder is excluded from the first installation. Samsung exposes MTP and an ADB interface. Independent reviews covered the adapters, coordinator, UX, Room and host utilities. 29 host tests passed, including mock deployment and isolated Git handoff. 44 JVM and 19 Android tests are written and awaiting a toolchain.

## Blockers

The shell denies external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The user has already started setup from the Mac.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
