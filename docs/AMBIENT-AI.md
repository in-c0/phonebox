# Ambient AI

Extend PhoneBox without changing existing behavior. Tracking: in-c0/combinatory-venture-farming#1195 (original intent: in-c0/personalos#49).

## Architecture
Native Android listener with bounded local audio ring buffer; provisional wake followed by +/-3 second intent verification; discard rejected audio. Separate explicit send from silence detection. Drafts remain local until explicit authorized commitment; command ambiguity fails closed. Distinct assistant profiles and voices; one active input recipient. Use authenticated AgentLink transport and agent events, not generic widget microphone access. No OpenAI or Anthropic API. Provider capabilities must be verified individually; unsupported controls fail visibly.

## Session state (`android/app/src/main/java/ambient/`)
One state machine, `SessionBook` (the unused duplicate `Commitment` was removed). Per assistant: draft, conversation mode (`New` by default, `Resume(lastConversation)` only when asked), at most one submission.

Delivery lifecycle — receipt by the desktop agent is **not** provider acceptance:

| State | Meaning | After a crash |
|---|---|---|
| `AUTHORIZED` | explicit owner send, persisted, never handed to a transport | stays; dispatch needs a fresh live authorization (same id) or the owner cancels |
| `IN_FLIGHT` | written *before* the transport call (write-ahead) | uncertain: never resent, never silently cancelled |
| `RECEIVED` | agent acknowledged the id; provider outcome unknown | uncertain, as above |
| `ACCEPTED` | agent verified provider acceptance → session cleared, provider conversation id kept for resume | terminal, not stored |
| `REJECTED` | definitive refusal → text back in the draft, editable | terminal, not stored |

Uncertain submissions leave only through `reconcile` with a *verified* provider lookup (`ACCEPTED`, or `NOT_FOUND` → back to `AUTHORIZED`, still needing live re-authorization; `UNKNOWN` changes nothing) or `abandonUncertain(ownerConfirmed = true)`. The submission id is stable across re-authorization so the agent can dedupe. Microphone ownership is never restored from disk. Any storage write failure fails the book closed until reopened.

Contract for the agent side (not implemented yet, P2/P4): dedupe by submission id; report `received` on receipt and `accepted` only with provider evidence; answer reconciliation queries with `UNKNOWN` unless verified.

## Storage
`AndroidSessionStore.create(context)`: AES-256-GCM with a non-exportable AndroidKeyStore key, authenticated header, fresh IV per write, `android.util.AtomicFile` in `noBackupFilesDir`. Tampered, truncated or wrong-key files fail to open (fail closed). Snapshot v2; v1 snapshots migrate with pending submissions treated as uncertain.

**Supported devices decision:** Ambient AI requires Android 6.0 (API 23)+, because AndroidKeyStore AES keys do not exist on API 21–22 and plaintext voice drafts are not acceptable. `create` throws there; PhoneBox itself keeps minSdk 21.

## Evidence (2026-12-02, cloud Linux, JDK 21, Android SDK 35)
- REPRODUCED: `./gradlew testDebugUnitTest assembleDebug lintDebug` — 50 JVM tests pass (13 in `ambient.SessionBookTest`), no lint findings in `ambient/`. A mutation that allowed dispatch without live authorization made 2 tests fail.
- REPRODUCED: `dotnet test agent/PhoneBox.Agent.Tests` — 4298 pass (agent unchanged).
- Earlier `tools/ambient/*.kt` checks were never wired into any build; they are ported into the Gradle test source set and removed.
- NOT RUN: `AndroidSessionStore` on a device/emulator (AndroidKeyStore, AtomicFile), Playwright, physical-device anything. No claim of device validation.

## Stage 1 — voice loop (2026-12-02, standalone app `android/ambient`)
Owner spec: CVF #1195 comments of 2026-12-02 (wake by name, ±3 s false-wake check, sounds for wake/sleep/thinking, ETA first for slow work, "이렇게요?" voice tweaks, "Speak in English" → "Right away, Ji", send only on "메시지 전송"/"Trigger Send"). Reflexes on the phone, brain on the always-on Mac.

| Piece | Where | What |
|---|---|---|
| Wake | `ambient/.../voice/android/Ears.kt` | One on-device Vosk recogniser (`vosk-model-small-ko-0.22`, downloaded once, ≈87 MB). A name in a *partial* result → provisional wake + wake sound at once. |
| ±3 s check | `voice/WakeVerifier.kt` | Words from 3 s before to 3 s after: rejects own TTS, the name inside a longer word (메타버스), the name mentioned with a particle (클로드가…), the name inside running speech, unheard/low-confidence hits. Rejected → sleep sound, window dropped, nothing stored or sent. "지 피 티" is glued back (the model has no "지피티"). |
| Reflexes | `voice/Commands.kt`, `voice/Conductor.kt` | Send word must *end* the utterance (quoting it doesn't send). Settings (pitch/speed/voice/language) act at once and ask "이렇게요?"; yes saves, "원래대로" reverts, moving on keeps. Language switches answer "Right away, Ji." Time and weather answered locally (Open-Meteo, no key). "취소" discards and sleeps; 30 s silence sleeps and keeps the draft. |
| Sounds | `voice/Eta.kt` (`EarconSynth`) | Synthesised: rising = awake, falling = asleep, soft pulse loop = thinking, chime = sent. |
| ETA | `voice/Eta.kt` | Median of the last 20 runs per route; routes over 4 s are announced first ("보낼게요. 예상 10초."). |
| Dictation | `voice/android/Mouth.kt` | Phone recogniser (offline preferred) while awake; Vosk only for names. One mic owner at a time; paused while the assistant talks. |
| Brain | `bridge/mac/ambient-bridge.mjs` | Node, no deps, on the Mac: Bonjour `_ambient._tcp`, one-shot pairing window (token stored hashed), write-ahead log, dedupe by submission id, `received` then `accepted` with the answer; `claude -p --output-format json` (Claude Code signed in with the owner's plan — not the API), `--resume` within one wake, new conversation on every new wake. GPT only if `AMBIENT_GPT_CMD` is set, otherwise refused out loud. |

Profiles (stage 1 defaults): 자비스 → Claude brain, low calm voice; 클로드 → Claude; 지피티 → Mac GPT runner if configured; 메타 → not wired (says so).

Install on the Mac: `curl -fsSL https://raw.githubusercontent.com/in-c0/phonebox/main/bridge/mac/install.sh | bash` (pairing window 10 min; `PAIR=1` re-opens it). Phone: `ambient-release.apk` → **Ambient** icon → 켜기.

**Why a separate app (2026-12-02):** the first build lived in PhoneBox's debug APK, and Play Protect blocked the sideload: PhoneBox declares a notification listener and contacts access, which enhanced fraud protection blocks for apps installed from a browser/messenger/file manager. Ambient is now its own app (`net.oxog.phonebox.ambient`, minSdk 26) asking only for microphone, notifications, coarse location and network; it compiles PhoneBox's `ambient/` sources (SessionBook, sealed store) instead of copying them. Release key: private R2 `in-c0-signing-keys/ambient/android/` (env `AMBIENT_STORE_FILE` etc.); without it the build falls back to the debug key, which can't update an installed copy.

**Updates and diagnostics (0.1.2+):** the app installs its own updates from Ji Line (`/ambient/latest` + `/ambient/apk`, KV-backed — cloud sessions can't create GitHub releases; sha256 verified on the phone; Android 12+ allows a silent self-update once "install from this app" is switched on, which the app asks for once). Release: `CVF=… bash android/ambient/release.sh`. Silent self-update needs `UPDATE_PACKAGES_WITHOUT_USER_ACTION` in the *installed* version (declared from 0.2.10) and Ambient as its own installer; one install session per version per 30 min (0.2.8 → 0.2.9 started five in 8 s and Android aborted four). Diagnostics go to Ji Line `/ambient/report` (write-only, 30/h, KV `ambient:reports` + Bus): events, reasons, confidences; Korean words other than wake names are masked on the phone, audio and dictated text never leave it.

Stage-1 limits (stated, not hidden): no speaker verification (any voice near the phone counts as the owner after a valid wake + send word); echo detection = "our TTS was playing" + AcousticEchoCanceler; bridge traffic is plain HTTP + bearer token on the home network (AgentLink-style pinned TLS is next); a foreground mic service must be started from the screen, so after a reboot Ambient is opened once; S10-class CPU latency of Vosk not measured yet; the reflex layer is rules, not Gemma (the 50-command Gemma 4 E2B test decides whether to swap it in).

### Stage 1 evidence (cloud Linux, JDK 21, SDK 35)
- REPRODUCED: `./gradlew :ambient:testDebugUnitTest :ambient:lintDebug :ambient:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` — 32 Ambient + 50 PhoneBox JVM tests pass, 0 lint errors. Mutations (send word anywhere in the utterance; own-voice check removed) each fail a test.
- REPRODUCED: Ambient APK permissions (aapt2): RECORD_AUDIO, FOREGROUND_SERVICE(+_MICROPHONE), POST_NOTIFICATIONS, INTERNET, ACCESS_NETWORK_STATE, ACCESS_COARSE_LOCATION — no notification listener, contacts, SMS or accessibility. PhoneBox debug/release manifests no longer contain any Ambient component. APK 20 MB (arm64-v8a + armeabi-v7a).
- REPRODUCED: `node --test bridge/mac/test/bridge.test.mjs` — 6 pass (pairing one-shot, token hashed at rest, dedupe = engine runs once, resume id passed, verified not_found, restart never reruns).
- MEASURED_UNREPRODUCED: `vosk-model-small-ko-0.22` on Zeroth-Korean test (120 utterances, 20.7 min): CER 0.177, RTF 0.21 on one cloud CPU core. Good enough to spot names, too weak for dictation → the phone recogniser does dictation.
- NOT RUN: anything on a phone (mic service, Vosk on ARM, TTS voices, SpeechRecognizer on S10), the bridge on macOS with the real `claude` CLI and `dns-sd`.

## Wake loop after /iterate (2026-12-02, device-bench, engine PASSED at iteration 9 — proxy)
Two stages: Vosk grammar spotter (names + 250 vocabulary fillers + openers) and a loudness-onset trigger find candidates on the phone; whisper.cpp (base-q5_1, JNI, ~60 MB, sha256-pinned) transcribes ~4 s around the candidate and `TextVerifier` decides address vs mention (jamo-fuzzy names, glued/misheard openers, particles, words before the name) and supplies the draft seed; when the transcript misses or hears the room, the spotter's timing/loudness evidence decides.

Bench (`android/ambient-bench`, corpus `incubation/ambient-wake/corpus.json`: 3 Korean TTS voices × 2 rates, half over TV speech at −12 dB, 60 Zeroth-Korean clips as TV noise), same code and models as the phone:

| iter | address accept | mention reject | false wakes/h | change |
|---|---|---|---|---|
| 0 | 0.01 | 0.96 | 0 | free recogniser (what 0.1.x shipped) |
| 1 | 0.54 | 0.40 | 0 | grammar spotting |
| 2 | 0.61 | 0.54 | 0 | loudness-aware running speech, openers |
| 3 | 0.71 | 0.92 | 0 | whisper confirmer |
| 4 | 0.76 | 0.94 | 0 | confirmer picks the profile, 250 fillers |
| 5 | 0.82 | 0.94 | 0 | fuzzy spotting |
| 6 | 0.85 | 0.94 | 0 | wide-window retry |
| 7 | 0.85 | 0.94 | 0 | slop-gate fixes (3 critical → 0) |
| 8 | 0.86 | 0.94 | 0 | loudness-onset trigger |
| 9 | 0.90 | 0.94 | 0 | onset pause fix, misheard openers, dotted acronyms |
| 10 | 0.93 | 0.96 | 0 | binary-level speed (0.2.6): encoder sized to the clip, no temperature fallback; 2.4× faster per call (5250 → 2213 ms, desktop whisper-cli, same corpus; control = old settings, `bench-full30s-control.json`). On the phone: ggml built per CPU generation (dotprod/fp16/i8mm/SVE2/SME) with the best picked at start, -O3, R8, arm64 only — APK 24.9 → 7.6 MB. Phone timings arrive in diagnostics (`whisper Nms/Ns`). |
| 11 | 0.90 | 0.94 | 0 | dictation fixes from Ji's phone (0.2.8): audio_ctx floor 512 (256 looped and echoed the name prompt on short commands/noise), non-speech tokens suppressed, token cap, prompt-leak/loop cleaner; 1505 ms/call desktop. Phone (Z Flip7, 0.2.7): 844 ms for a 4.7 s utterance, ggml picked SVE/i8mm/dotprod. |
| 12 | 0.90 | 0.94 | 0 | 0.2.9 after 0.2.8 turned music into "아이콘, 아이콘, …" on Ji's phone: Silero VAD gate before dictation, non-speech labels kept for dictation (dropped by clean), any word looped 3+ times dropped; wake settings unchanged. |
| 13 | not re-run | not re-run | not re-run | 0.2.10 from Ji's 0.2.9 diagnostics ("skipped (no speech: 0.67s of 4.6s)" on her own sentence, then asleep): the loudness cutter's room estimate sank in a gated-quiet room and froze inside a cut, so room noise ran cuts to 15 s and speech was judged as a share of a noisy cut. Now: floor (−62 dBFS) and a moving estimate inside a cut; Silero VAD frame probabilities trim each cut to its spoken spans before Whisper (no whole-cut ratio). Desktop, same models (`sim.py` in the PR): "뭐야?" written 1.5 s after it was said instead of 10.6 s; noise-only cut skipped. Wake path untouched, but whisper.cpp is now pinned at v1.9.6 (0.2.9 shipped an unrecorded 1.9.6-dev checkout), so the wake bench numbers above are for the earlier build. Diagnostics now carry cut length, rms/peak/room dB and seconds of speech per cut. |
| 14 | not re-run | not re-run | not re-run | 0.2.11 from Ji's 0.2.10 test ("안 된다고"): two sessions of about a minute each with no wake attempt at all, and nothing in the diagnostics to tell "no name said" from "no sound reached us". Cause unknown; the wake path source is identical to 0.2.9. `MicWatch`: level summary at 10/30/60 s after start (numbers only), exact-zero runs, read errors, and the system's own "silenced" flag (another app holds the microphone) shown on screen. No behaviour change on the wake or dictation path. |
| 15 | not re-run | not re-run | not re-run | Journey replay (`android/ambient-bench/journey`, no app behaviour change, not released): ten user journeys end to end through the app's own pipeline; `release.sh` stops on a new failure. On the 0.2.11 code: 6 pass, 4 known failures (short sentence after the app's answer misheard or dropped because dictation carries the wake-name prompt; speech during "네?" cut off; quiet sentence misheard). Awake comes 3.2 s after the name in every case. Replay, not a device. |
| 16 | not re-run | not re-run | not re-run | 0.2.12: opt-in test recording (`TestTape`, switch on the screen, off by default; Ji agreed 2026-12-03). The first 90 s after start and each wake attempt (8 s before it until asleep again) are uploaded as the exact samples the pipeline was fed, to a write-only Ji Line route (14 days), and replayed with `ambient-bench/journey -Ptape=`. No change to wake or dictation decisions; journey replay 6 pass, 4 known. |

Evidence grade: SYNTHETIC (TTS voices, mixed noise) and REPRODUCED in-session; not Ji's voice, not the S10's microphone or CPU. Whisper latency on an S10 is unmeasured (desktop ~1.3 s per call with 4 threads). Real lane: Ji Line `/ambient/report` diagnostics once Ji runs 0.2.x.

## Gates

### Independent Android user pass

For a wake/dictation change, use the [Ambient journey in Project Harness](https://github.com/in-c0/Project-harness/tree/main/harness/journeys) on the exact candidate APK. Start from the task, not the patch description. Try waking once, saying a short Korean sentence over music, and playing the same music without speech. Record the actual on-screen outcome and any retry or workaround before handing the result back to the builder. Unit tests, desktop benchmarks, and a successful build do not substitute for this run. If a suitable Android device is unavailable, mark the actual user path unverified; do not call it fixed on-device.

P1: compare foreground service and VoiceInteractionService on physical Android, screen off, reboot, battery, mute. P2: existing-client new conversation/model selection/response retrieval feasibility. P3: draft editing, wake/command ambiguity, idempotent sends and privacy tests. P4: multi-assistant and device handoff. P5: real-world pilot. No claim of implementation or device validation until evidence exists.


### Same-wake conversation handoff (development branch)

A spoken switch between configured Mac bridge profiles does not transmit anything by itself. After a switch announces that recent chat will be included, the next explicit send starts a fresh provider chat with up to three completed user/assistant exchanges as quoted text. Follow-ups use the new provider's conversation ID. Unsent drafts stay with their original profile. Older turns, prior wakes, raw audio and unwired/future local models are not forwarded. No summary generation or new device/tool permissions are added. Once explicitly sent, a pending handoff uses the existing sealed submission store so verified retries preserve the original content and ID. The destination provider and Mac bridge receive the attached text just like the rest of a sent message.

Device check: tell configured Claude “회의는 11시야. 아니, 12시로 바뀌었어. 아직 예약하지 마. 메시지 전송.” After the answer, say “지피티로 바꿔줘,” then “그래서 몇 시였지? 메시지 전송.” Verify GPT actually answers 12 and no calendar action occurs. Repeat across a new wake and check the old correction is not supplied. This check requires a physical phone with both bridge engines configured.
