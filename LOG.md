# Minutes · engineering log

| Time IST · 19 Dec 2026 | Stage | Evidence |
| --- | --- | --- |
| 12:30 | Repository checked | Empty local main, origin test-user98/vision-hack, remote reported size zero. Native Samsung visible via MTP. No working local JDK, SDK or ADB found. |
| 12:31 | Access | DNS blocked for Google, Maven and GitHub in shell. Escalation rejected by policy. Connected GitHub integration exposes read-only access. |
| 12:33 | Parallel implementation | Five authors own capture, speech, notes, storage and UI. Coordinator owns shared contracts, build, integration and rollout. Reviewers independent of authors. |
| 12:34 | Git recovery | The checkout denied index.lock. The coordinator created a separate staging repository under ignored .local/changes.git and preserved the initial commit. No local branch was overwritten. |
| 12:36 | Build setup | Verified wrapper and model pins. Corrected the command-line tools checksum using JetBrains metadata and a second reference after an OCR error in an archived source. |
| 12:39 | Adapter review | Reviewed speech and capture. Removed false assignment on mixed or poorly timed turns. Tightened negative, quantity and correction checks in notes. |
| 12:41 | UI and persistence | Added speaker alias removal, rejected fact handling, edit confirmation and accessible profile selection. Review found reorder and speaker-merge retry hazards. |
| 12:42 | Owner update | USB debugging interface detected. Mac setup started in the user's Terminal. Adopted current status, historical log and an owner summary. No change to app permissions or publication target. |
| 12:45 | Coordinator review | Separated native inference into a bound process. Kept recorder active until Stop or cap. Addressed late mic callbacks, interrupted save state, failed replay and changed owner risks. Added four retry regressions. |
| 12:48 | Delivery tooling | An intermediate test run caught seven failures during a migration to a pinned Git tip. Updated the isolated fixtures and audited historical paths to guard against deleted private files. |
| 12:49 | Integration checkpoint | Eight incremental snapshots. 28 host tests passed in 7.224 s. 44 JVM and 18 device tests authored. The Kotlin suites are pending the Mac toolchain. On-device performance remains unmeasured. |
| 12:54 | Profiles and verification | 29 host tests passed in 7.240 s. All seven standard models and the sherpa-onnx AAR passed SHA-256. Added optional 160 ms encoder selection and a device test. Independent review identified a cold start race, now addressed before enabling capture. |
| 12:55 | Git staging | Kept work email out of public commit metadata. Preserved all nine earlier source trees and kept their local originals in the private staging repository. Remote confirmed public and read-only via the connector. |
| 12:56 | Mac setup recovery | Homebrew rejected a partial JDK download. Use pinned Corretto 21 with SHA-256 verification and the Android command line SDK in parallel. Reuse the verified model pack. Run the Android builds and log results to ignored .local/build.log. |
| 12:58 | First GitHub build | Push confirmed at 921c2d9. Host tests passed on Actions. The runner could not find sdkmanager, so no Kotlin tasks ran. Pin the Android setup action before installing packages. |
| 12:58 | Evaluation inputs | Five user-supplied local WAV files have the capture format. Keep them outside the repo. Add a private device replay check with numeric results only. |
| 13:01 | Runner recovery | Main at f432e7a. GitHub reports both Android SDK installation steps passed and Kotlin build tasks are running. Mac downloads for the new setup are active. |
| 13:01 | Local input checks | Five PCM16 WAVs, 18 minutes total, all mono at 16 kHz. No full-scale samples or digital silence spans of at least 100 ms. The 5-minute sample is 30 dB quieter in whole-file RMS than the bilingual sample. No recognition or attribution score inferred from this. |
| 13:03 | Replay harness | 38 host tests passed in 6.894 s. Reviewed the numeric protocol and both UUID cleanup paths. The SDK, Java and ADB binaries are now present. This shell cannot connect to the Mac ADB socket. The user-initiated deployment remains the install path. |
| 13:04 | First complete CI build | [Run 50460124312](https://github.com/test-user98/vision-hack/actions/runs/50460124312) passed at f432e7a. 29 Python tests, JVM test task, debug APK and Android test APK compiled, merged app requests the microphone and has no Internet permission. |
| 13:06 | Speech smoke | 18 minutes processed on Mac in 80.26 s excluding startup. The mixed clip produced Devanagari only. English forcing lost emitting frames. Keep Auto for mixed meetings and add an explicit single-language hint for future runs. |
| 13:09 | Provenance fix | Snapshot model profile together with original evidence on retry. Keep the prior profile during processing. The device test covers rollback and successful replacement. |
| 13:12 | Installer and speaker tests | Signed and re-signed two disposable synthetic APKs with test keys. Staged speaker models produced 369 finite embeddings on the Mac. Neither test touched live recordings. |
| 13:14 | Mixed language and replay | 50 host tests passed under both Python installations. 42 JVM tests passed in a direct Kotlin run including Hindi date corrections. A previous direct compile omitted the class providing readPcm. Including the checked AAR fixed that test invocation. Full Gradle build pending. |
| 13:16 | Ambiguous deadlines | A suggested Friday or Monday is now an unresolved date. Independent recheck of all 19 note tests passed. |
| 13:17 | Mac build passed | 53 JVM tests with no skips or failures and 50 Python tests passed. The signed APK has microphone permission. App and test APKs have no Internet permission. The writer test hashes 57,600,000 bytes and recovers from a torn sample after five minutes. |
| 13:18 | USB deployment | Local installer confirmed launch at 13:18:01 IST after verifying seven model files on the phone. This confirms installation and process startup only. Real inference and an unplugged meeting still require checking. |
