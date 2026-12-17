# Carry's expressive eyes (owner-approved visual update)

Owner, verbatim: “Much better. Lets use it rn in Carry Mobile”.

This replaces the active RoboEyes visual renderer with the approved Shadertoy eye anatomy: solid pearl-white organic silhouettes, dark pupils, no face, no flames, no cyan shadow. The earlier readiness, touch, settings and accessibility contracts below remain unchanged. The old RoboEyes implementation is retained for now; this change does not alter the licensing assessment.

- OpenGL ES 3 fragment shader (`android/carry/src/main/assets/eyes.frag`), 12 continuous values per eye. GPU shader has no timing logic; `EyeMotion` supplies authored trajectories as a replaceable controller. No neural model is trained yet.
- Real readiness selects ASLEEP; no looping demo. On wake, independent squeeze, peek, stretch and recoil (about 1.1 s). On failed readiness, immediately show the actual reason and finish independent upper/lower-lid close within 120 ms as in the previous acceptance contract. Reduced motion snaps to the target. Normal ready and acting states blink occasionally.
- Preserves the existing portrait/landscape placement, OLED pixel shift, tap/stop, settings long press and state accessibility description. Uses on-demand frames and pauses the GL surface when the Activity is paused.
- Verification: shader compiled, linked and rendered under headless Mesa OpenGL ES 3; eight poses visually inspected. Closed endpoints pixel-identical. Host visual test uses mirrored controller values, not the actual Kotlin execution. Android build, JVM tests, device screen/lifecycle/touch verification and battery measurement remain pending. No APK release yet.

## Previous visual specification (historical; superseded for appearance and motion only)

# Carry's eyes

Owner's order (2026-12-17, verbatim): "Give Carry Eyes with FluxGarage RoboEyes and make it reflect status. Its eyes should be sleeping if any system check doesnt pass (not fully ready to have a convo) e.g. the model not loaded". The owner's picture (flat cyan domes on black, hard blue shadow, phone sideways on a small base) is the concept art. Lengths are fractions of S, the screen's shorter side. USH policy rev 6d19eb9305d9.

- Colours: black, cyan #1FFAFF, shadow #0000F0 offset 4% right and 7.5% down of eye width, grey #B0B0B0. No glow, gradient or mouth.
- Eyes: round, HAPPY cuts 33% off the bottom, cut corners rounded at 10% of eye width. Sideways: width 0.44, gap 0.29, centre at 46% of the height. Upright: width 0.32, gap 0.12, centre at 42%.
- Motion: RoboEyes' own rule, every 20 ms half of the way to the target. Nothing else eases. With animations off in Android, states change without movement.

| State (real, from the app) | Height | Mood | Extra |
|---|---|---|---|
| ASLEEP: any check fails | 7 ± 2%, 4.8 s breath | default | 12% wider, 0.06 lower, reason text under the eyes |
| READY | 100% | happy dome | blink every 4–7 s |
| LISTENING | 115% | default | no blink |
| TRANSCRIBING | 55% | default | looks down |
| THINKING | 85% | default | looks right 25% and up 14% of eye width, right eye 18% taller |
| ACTING | 100% | default | blink every 4–7 s |
| DONE, 1.2 s | 110% | happy | 500 ms decaying bounce |
| REFUSED, 1.2 s | 60% | tired | still |
| FAILED, 1.2 s | 45% | tired | 500 ms decaying side shake |
| STOPPED, 0.4 s | 35% | default | |

Waking (only when every check passes): 0 ms peek at 35%, 260 ms dip to 8%, 400 ms open, 620 ms domes, 800 ms blinking starts. A check that fails closes the eyes at once. Talking works from the first moment.

Asleep, first failed check wins. Text 14sp medium, "Switch greyed out?" 12sp, targets 48dp. Tapping the face does the same as the cyan line; where there is none (loading, downloading, hot) it does nothing. Asleep never listens.

| Reason | Line under it |
|---|---|
| Microphone access needed | Allow microphone |
| Notifications are off | Answers could not be shown over other apps · Allow notifications |
| Accessibility is off | Enable accessibility · Switch greyed out? (App info, for Allow restricted settings) |
| Models not downloaded / Downloading models | Download models (3.4 GB) / progress |
| Phone is too hot | Waiting until it cools |
| Model loading | Carry wakes up when it is ready |
| Model failed to load / Model not loaded | Retry; also retried every 5 s while the face is open |
| Model unloaded by battery saver | Wake up (stays until a minute without use) |
| Other apps need the memory | Retry |

Awake: tap talks; Stop has its own button. Hold opens settings. Over other apps a panel shows the same eyes, see CARRY-STATUS.md. The face shifts by 0.012 S each minute against burn-in.

## Poses since 0.4.0 (2026-12-17), so that states differ without their word

Parts of the normal eye. LISTENING 78 % wide, 100 to 130 % high with the microphone. TRANSCRIBING 50 % high. UNDERSTOOD 112 x 85 %, raised. WAITING right eye 40 % high. ACTING 72 %, looking down. CHECKING 60 x 95 %, closer together. DONE a thin raised smile. UNSURE 60 % high, right eye taller, looking left. REFUSED a level lid. FAILED 55 %, tired. STOPPING 30 x 95 %, the pause sign. STOPPED 24 % high. Where the table above differs, this counts.
