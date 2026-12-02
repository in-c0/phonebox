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

## 2026-12-02 (re-check after /iterate #7)

Judge: independent, code-only (no device, no preview, no usage data, no 5-reference run). Verdict is provisional until an S10 walk. Result: slop_pass = true, 0 Critical, 6 major/minor.

### Previous Critical findings

C1 Privacy claim stronger than the code - FIXED. Root mechanism was a label that generalised from the wake stage (on-device Vosk) to the whole pipeline. AmbientService notification now reads "이름 듣기는 폰 안에서만", which is true (wake spotting only). Dictation still uses SpeechRecognizer with PREFER_OFFLINE (on-device recogniser when API 31+ and installed, else system recogniser), and the UI no longer claims otherwise. Residual (minor, R1 below).

C2 Generic assets - PARTLY FIXED, no longer Critical.
- Icon: FIXED. Own adaptive icon (ic_launcher_fg orb + two arcs with radial gradient, themed monochrome layer) and own monochrome notification glyph (ic_ambient_glyph), both matching the in-app orb. Stock ic_btn_speak_now is gone from the manifest and from Notices/AmbientService.
- Font: CHANGED, not removed. Gowun Dodum (OFL, subset to fixed UI words, licence file shipped) replaces Roboto for the fixed words only. It is a deliberate choice but an off-the-shelf Google font (see M-A).
- Voices: unchanged by design. Every Profile has voiceIndex = -1, so the four assistants are the engine default voice shifted by pitch/rate (0.85, 1.0, 1.15, 0.95). Not Critical for this owner: she summons by name, the orb label and screen name the assistant, the cloning stage is declared, and lines are short. It is the weakest part of the "no generic assets" rule and the first thing to replace (M-B).

C3 Debug output on the only screen - FIXED. Root mechanism was that the diagnostics view was the product view. Now: log TextView is GONE by default and toggled only by long-press on the orb; the screen shows the assistant name, a state word under the orb ("이름을 부르면 깨어나요", "부른 건지 확인 중", "듣는 중", "이렇게요?", "생각 중", "꺼져 있어요"), what was heard, the draft, one switch. Class doc no longer says "Debug launcher". Status lines now say what to do ("맥에서 설치 명령을 다시 실행하면 연결돼요"; "맥 연결 전 · 시간·날씨·설정은 지금도 돼요"). The updater card has a reason and an action. Mic denial is a human line ("마이크를 허용해야 이름을 들을 수 있어요").

### Previous minors re-checked
M1 color-only orb states and 8 Hz flicker: FIXED (state in words; VERIFYING is a 1 Hz pulse).
M2 repeated "메시지 전송 하면 보냄" under every draft: FIXED (draft card is the draft only).
M3 location requested with the mic: FIXED (startAmbient asks mic and notifications only; weather falls back to Sydney). Manifest still declares ACCESS_COARSE_LOCATION, so the permission can only be granted from system settings; harmless but unused UI path (minor).
M4 unexplained amber updater card: FIXED (text states the reason and action; now muted CARD colour, not amber).
M5 sine earcons: NOT FIXED (see M-C).
M6 "Ji" spoken by Korean TTS: NOT FIXED / untested (minor R2).
M7 always-running orb animator: NOT FIXED (SLEEPING draws at full frame rate for a 2 percent scale wobble).

### New findings
M-A (major, borderline for the owner rule) Font is stock. Gowun Dodum is a popular Google Font; applied only to fixed words while the most-read text (draft, what was heard, status, log) uses the system face, so the screen mixes two faces with no rule the user can see. Mechanism: asset picked from a free library to clear the "no Roboto" finding, not designed for this product. Fix: either one face for everything, or an owner-approved choice and say why.
M-B (major) TTS identity is pitch/rate on the default voice (voiceIndex never set). Even before cloning, `voices.sortedBy{name}[voiceIndex % size]` is order-dependent if someone later sets an index. Fix direction: pin by voice name with fallback when the cloning stage lands; until then label this as a known stage gap rather than a pass.
M-C (major) Earcons are bare sine two-note chimes at fixed pitches (660/990, 880/520, 784/1175/1568, 440 pulse). Synthesised, click-free, direction-coded (good), but timbre is the default synth voice. The THINK pulse repeats every 900 ms with no cap while a slow GPT route runs (up to minutes). Mechanism: smallest correct implementation of "distinct sounds". Fix: give them a timbre (harmonics, decay, a motif tied to the orb) and cap or fade the think loop.
R1 (minor) Privacy copy gap: nothing tells her dictation after wake may use the system recogniser (cloud on a phone without the on-device model), and Diag telemetry to the Ji Line Worker is never mentioned on screen. Diag.mask only masks Hangul, so Latin words in wake-window text or error strings are sent unmasked. Not a false claim now, but an always-on mic app should state what leaves the phone in one line, or mask Latin too.
R2 (minor) Mixed-script spoken lines: "네, Ji?" / "알겠어요, Ji." go to a Korean voice; pronunciation of Latin "Ji" unchecked on the S10. English profile lines still untested on device.
R3 (minor) Manifest label "Ambient" and notification title "Ambient 대기 중" are English product name next to Korean copy; fine as a brand, just inconsistent with the Korean-first surface.
R4 (minor) Orb animator never pauses while running; battery cost on an always-on app.

### Passes kept
Single screen, one switch, controls never change by themselves; orb gets the screen centre; spoken lines are short and concrete; send only on "메시지 전송"; diagnostics hidden but still reachable; own icon and glyph.

### Not done (before this counts as a real pass)
S10 walk with screenshots; 5-reference comparison with always-on voice assistants; check whether the owner ever opens the long-press log; /synthetic-panel Quick.
