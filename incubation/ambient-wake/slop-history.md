# Slop history

## 2026-12-02 - Ambient Android voice app (code-only judge, no device/preview)

Scope: AmbientActivity.kt, Eta.kt (Phrases, EarconSynth), AmbientService.kt and Upkeep.kt notices, Mouth.kt, AndroidManifest icon.
Method limits: judged from code only. The skill's screenshot, real-usage and 5-reference steps were not run (no preview, no read access to usage data). Verdict is provisional until a real-device walk on the S10.
Result: slop_pass = false, 3 Critical, 7 minor.

### Critical

C1. Privacy claim is stronger than the code can back.
- Where: AmbientService.kt (status "듣는 중 (기기 안에서만)", notification "소리는 기기 안에서만 처리"); Mouth.kt Dictation.
- Mechanism: wake word is on-device (Vosk), but dictation after wake uses the system SpeechRecognizer with EXTRA_PREFER_OFFLINE = true. That is a preference, not a guarantee. On a Galaxy S10 it can fall back to the Google cloud recogniser. The final draft is also sent to the Mac bridge and on to the brain. A "기기 안에서만" label shown in a permanent notification is a claim, not a measured fact (rule: every sentence is a concrete claim the product can back). If it is wrong, it misleads the owner about an always-on microphone.
- Fix direction: say what is true ("깨우는 소리는 기기 안에서만"), or enforce offline (EXTRA_PREFER_OFFLINE plus check the offline model exists and refuse otherwise).

C2. Generic assets, against the owner's explicit rule.
- Where: AndroidManifest.xml launcher icon and both notification small icons use android.R.drawable.ic_btn_speak_now (the stock Android microphone glyph); all text uses stock "sans-serif-medium" (Roboto); spoken voices are the system TTS voices picked by `voices.sortedBy{name}[voiceIndex]`.
- Mechanism: the build took the zero-effort default for every identity surface. The icon is the first and most-seen thing (launcher, status bar, notification), and it looks like every unfinished Android demo. Per-assistant voice identity depends on whatever voices happen to be installed, and the index shifts if a voice pack is added.
- Fix direction: a drawn adaptive icon plus monochrome notification glyph that matches the orb; a deliberate font or none claimed; pin TTS voices by name with fallback.

C3. Debug output on the only screen (the "이게 뭐여" surface).
- Where: AmbientActivity status line, log TextView, and strings it receives from AmbientService/Upkeep/Mouth.
- Mechanism: the log view is the raw AmbientState log, never filtered for the owner. It shows "창: 자비스(0.3) …" wake-window dumps, "들은 것: …" transcripts, "받아쓰기 오류 7", "음성 모델 실패: ${e.message}", "업데이트 확인 실패: ${it.message}", "⚠ 암호화 저장소 실패 → 메모리만 사용: ${e.message}" (exception text, mixed English, unlabeled). The status line shows "Mac 연결 안 됨 (http://192.168.x.x…)", "듣는 중 · 확인 모델 없음", "Mac 페어링 대기". The class doc still says "Debug launcher". None of these tell her what to do. In particular "확인 모델 없음" and "Mac 페어링 대기" read as errors with no action. This is a developer diagnostics panel shipped as the product screen. Failures should be spoken or shown as one human line with one action, with diagnostics behind the long-press that already exists for the Mac address.

### Minor

M1. Orb states are color-only (amber, cyan, violet, green, grey). The label under the orb shows the assistant name or "Ambient", not the state. Color-blind users and a glance in daylight cannot tell "checking wake" from "listening". The VERIFYING flicker is an 8 Hz pulse, close to a strobe.
M2. The draft card always appends "“메시지 전송” 하면 보냄" under every draft. The owner already knows this; repeated instruction text on every use is filler. Show it only for the first N drafts or drop it.
M3. Permission flow asks for coarse location together with the microphone at first start, with no reason shown (it exists for weather). Onboarding rule: minimal text, but an unexplained location prompt on a voice app reads as suspicious. Ask when weather is first requested, or drop the request.
M4. The amber "업데이트 자동 설치 허용 (한 번만)" card is hard-coded 14sp black on amber, the loudest element on screen, and it has no explanation. It is correctly hidden once allowed, so only a first-run issue. It sends her to the Android settings page with no context text.
M5. Earcons are plain sine beeps (660/990 Hz etc.). They are synthesised rather than files, which is fine for the "no stock sound files" rule, but a bare sine at fixed pitches is the default synth sound. The THINK pulse loops every 900 ms as long as thinking, which can get annoying on a slow Mac route (up to 20 s default for GPT). Consider a gentler, evolving sound or a cap.
M6. Phrases mix scripts and persona: jarvis says "네, Ji?" but other assistants say "네?"; spoken "Ji" via Korean TTS will be pronounced inconsistently. Owner asked to be called Ji in Latin letters in text, but TTS pronunciation was not checked. The English lines ("Yes, Ji?") exist for en-voice profiles and are untested on the device.
M7. Code: the orb animator runs at full frame rate continuously (also when stopped or in SLEEPING at 0.02 scale change), a battery cost on a service-backed always-on app; `Orb` is a nested class with `kotlin.math.cos` fully qualified next to imports; the log click toggles 6 and 40 lines with no affordance; no onboarding or failure path for mic-permission denial other than a log line inside the same debug log.

### Passes worth keeping
- Single screen, one toggle, no auto-toggling controls; the main object (orb) gets the screen centre.
- Spoken lines are short, concrete, and state what happens next ("보낼 내용이 아직 없어요", "아직 확인이 안 돼서 다시 보내진 않을게요").
- Send only on "메시지 전송" is visible in UI copy (modulo M2).
- Earcons are synthesised with click-free envelopes and distinct rising/falling direction.

### Not done (needed before a real pass)
- Real-device walk on the S10 and screenshots; 5-reference comparison with other always-on voice assistants; usage check of what the owner actually sees in the log; /synthetic-panel Quick.
