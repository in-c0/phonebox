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

## Gates
P1: compare foreground service and VoiceInteractionService on physical Android, screen off, reboot, battery, mute. P2: existing-client new conversation/model selection/response retrieval feasibility. P3: draft editing, wake/command ambiguity, idempotent sends and privacy tests. P4: multi-assistant and device handoff. P5: real-world pilot. No claim of implementation or device validation until evidence exists.
