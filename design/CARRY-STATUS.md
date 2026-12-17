# Carry's status display ("Visible Intent")

Owner (2026-12-17, verbatim): "Can't see whether carry is listening, understood my words, running a job, stopping, idling, sleeping, failed, blocked, ...". USH policy rev 6d19eb9305d9. Settled in a ChatGPT temporary chat the same day (3 directions: Living Face, Instrument, Visible Contract; merged). **Not built yet, not reviewed.** The eyes themselves stay as in CARRY-EYES.md.

- Face screen: eyes, then a state word and one detail line, always. Over other apps: a panel with the same eyes, word, detail and its own Stop button.
- Every state has its own word. The detail is always real: recognised words, step, elapsed seconds, the action, the reason. No invented progress.
- The button that starts Carry never stops it. A press during a command only shows the status; Stop is separate. Presses within 350 ms count once.

| | Face screen | Panel over apps |
|---|---|---|
| Eyes | 200 x 120 dp | 44 x 32 dp |
| State / detail | 26 sp medium / 18 sp | 18 sp medium / 16 sp |
| Gap eyes to text | 24 dp | 12 dp |
| Width | screen - 48 dp | min(328 dp, safe width - 24 dp) |
| Height, corner | by content | at least 80 dp, 14 dp |
| Stop | 108 x 48 dp | 48 x 48 dp |

Black #000000, white #FFFFFF, grey #BFBFBF. System font and scaling; grow for Korean and large text. Panel: 8 dp under the safe area, draggable, not focusable, only as large as it looks, never in the model's screenshot.

| Word | Detail | Stays | Vibration |
|---|---|---|---|
| Asleep | the reason | until awake; tap does the fix | |
| Ready | Tap to speak | always on the face; not over apps | |
| Listening | No sound yet / Hearing you; eye height 55 to 125 % from the real level | while recording | |
| Reading speech | Recognising words | until the text is there | 25 ms at the end of recording |
| Understood | "the words" | until the action starts; never delays it | |
| Waiting for model | Starting model, seconds | until ready | |
| Thinking | Step n, seconds | while it runs | |
| Acting | Opening Calendar | while it runs | |
| Stopping | Finishing the current operation | until it has really stopped | |
| Stopped | last completed action | 8 s | |
| Done | the result; says so when it was not verified | 5 s | 35, 65 pause, 35 ms |
| Failed | the reason | 12 s, then small until seen | 180 ms |
| Blocked | the safety rule | 12 s, then small until seen | 100, 80 pause, 100 ms |

Accepted when: every state can be told apart in a still picture without colour; readable at 60 cm on the Flip7; a second press while speech is read cancels nothing; a 45 s start never looks frozen; Carry is never in the model's screenshots; English, Korean and large text fit.
