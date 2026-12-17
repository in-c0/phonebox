# Carry's status display ("Visible Intent")

Owner (2026-12-17, verbatim): "Can't see whether carry is listening, understood my words, running a job, stopping, idling, sleeping, failed, blocked, ...". USH policy rev 6d19eb9305d9. Settled in a ChatGPT temporary chat the same day (3 directions: Living Face, Instrument, Visible Contract; merged). Built 2026-12-17 in 0.4.0. Three design reviews (PIVOT, PIVOT, PASS with three fixes, all made): reviews/carry-status.md. **Not yet seen on a phone.** Eye poses: CARRY-EYES.md.

- Face screen: eyes, then a state word and one detail line, always. Over other apps: a panel with the same eyes, word, detail and its own Stop button.
- Every state has its own word. The detail is always real: recognised words, step, elapsed seconds, the action, the reason. No invented progress.
- The button that starts Carry never stops it. A press during a command only shows the status; Stop is separate. Presses within 350 ms count once.

| | Face screen | Panel over apps |
|---|---|---|
| Eyes | as before, 33 % down on low screens | 60 x 40 dp |
| State / detail | 30 sp semibold / 20 sp, 22 on low screens | 20 sp semibold / 18 sp, on a row of its own |
| Width | screen - 48 dp | min(328 dp, safe width - 24 dp) |
| Stop | 112 x 56 dp, 200 dp above the bottom edge, 14 on low screens | 80 x 56 dp, top right |
| Corner, padding | | 20 dp, 12 dp |

Low means under 600 dp high: the Flip7's nearly square cover, or any phone on its side. Black #000000, white #FFFFFF, grey #BFBFBF, cyan #1FFAFF. System font and scaling. Panel: 8 dp under the safe area, moves up and down by dragging, takes no focus, is removed while a screenshot is taken or a touch is sent, and hides over permission, install and sign-in dialogs and any window Carry cannot read. It looks every 300 ms, so such a dialog can be covered for a moment.

| Word | Detail | Stays | Vibration |
|---|---|---|---|
| Asleep / Waking up / Not ready | the reason; eyes closed in all three | face: while true; panel 8 s | |
| Ready | Tap to speak | always on the face; no panel | |
| Starting | seconds | until the microphone is open | |
| Listening | Say a command / Hearing you (in the caption, if captions are on); eye height from the real level; shown once the microphone is open | while recording | |
| Recognising | Reading your words (caption, if on) | until the text is there | 25 ms at the end of recording |
| Heard | "the words" (caption, if on) | until the action starts; never delays it | |
| Loading | Starting the model, seconds | until ready | |
| Thinking | Step n, seconds | while it runs | |
| Acting | Opening Camera | while it runs | |
| Checking | Is Camera open? | at most 1.5 s | |
| Stopping | Finishing the current operation, seconds; Stop dimmed | until it has really stopped | |
| Stopped | Nothing was done / Already done: the last completed action | 8 s | |
| Done | what was seen or carried out | 5 s | 35, 65 pause, 35 ms |
| Not confirmed | I could not check the result | 12 s, then small until closed | as Done |
| Failed | the reason | 12 s, then small until closed | 180 ms |
| Blocked | the safety rule | 12 s, then small until closed | 100, 80 pause, 100 ms |

To check on the phone: readable at 60 cm; a second press while speech is read cancels nothing; a 45 s start never looks frozen; Carry is never in the model's screenshots; Stop answers at once; folding during a command; large system text; TalkBack.

## Captions (0.5.0)

Owner, 2026-12-17: "While listening, show captions on screen (bottom center 30%)", read as: centred, inside the lowest 30 % of the screen. Concept: ChatGPT, reviews/carry-eyes-poses.md.

- Over other apps while Listening, Recognising and Heard. "Say a command" until there is speech, then "Hearing you" until the first words. Then every reading replaces the text at once: no typing effect, no fade, no marks.
- Always two lines high, so nothing jumps; longer text shows its last two lines. 20 sp medium, line 26 sp (18 / 24 on low screens), #FFF7E3 on #141414, 1 dp #414141, corners 12 dp. Width: safe width - 48 dp (32 on low screens), at most 560 dp. 40 dp above the bottom edge (16), and at least 8 dp above the navigation bar.
- Stays 650 ms after the command starts, which does not wait for it. Gone at once on Stop, a result, a screenshot or a touch.
- Takes no touch. Hidden wherever the panel is hidden. Switch in the settings, on by default; off also stops the extra readings. A panel that was dragged down makes room for the caption from Starting on, so Stop does not move when listening begins, and stays up there until its status is gone or the owner drags it. Until then it may move further up when its text grows, never down by itself.
- The panel does not repeat the words meanwhile. On Carry's own face the words are in the detail line.
- A caption is a reading of the sentence so far, at most every 0.6 s of speech. It is given up as soon as a reading that counts is needed, or on Stop. Settling the language is never given up. With automatic language the first words come after the language is known. Cost in heat and battery on the phone: not measured.
