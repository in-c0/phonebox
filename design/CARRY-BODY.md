# Carry's body over other apps: spec

Policy: USH rev 6d19eb9305d9. Brief: [CARRY-BODY-BRIEF.md](CARRY-BODY-BRIEF.md).
Status: look and numbers PASS in a ChatGPT design review (2026-12-17, from a still picture, `motion/carry-body/on-apps-2.png`, row B).
That is a reviewer's approval, not the owner's. Motion has not been reviewed from real frames. Nothing here has run on the owner's phone.

## Fixed
- The eyes are the ones the owner approved in PR #35: same shapes, same shader maths. Nothing is added to them: no body, limbs, shadow, glow or plate.
- Fill `#FFF7E3`. Rim `#292620`, 1.25 dp open, 0.85 dp closed, so that they are visible on white. The rim is the one change to the approved look; the colour never adapts to the background.
- At rest it draws no frames. No idle bobbing.
- It rests only where it covers no text, and may be grabbed only where no button, scrolling area or unknown thing is under it. `Keepout` holds this; no changed nature can relax it.
- The drawing window never takes a touch.

## Motion
| What | Rule |
|---|---|
| Going somewhere | notice, look, crouch, go, land, settle |
| Losing its hold | tilt over 25° for 400 ms, or over 50° for 100 ms; once per tilt, again only after the tilt changes |
| Leaning | spring 220/30, at most 22°, nothing within 3° |
| Thrown / falling | at most 1500 / 1200 dp/s |
| Dizzy | 3 reversals of a shake within 650 ms; then not again for 15 s |
| Notification | a glance, never a trip; at most one per 15 s |
| List scrolls under it | rides the row exactly; a jump over 160 dp means the row was reused, so it lets go |
| "Remove animations" is on | no trips, no lean; changes place unseen |

## What decides what
| Level | Here | Language model |
|---|---|---|
| L0 rules nothing may change | `Keepout`, secret screens, `Nature.LIMITS`, Stop | no |
| L1 reflexes | dialogs, touch, falls | no |
| L2 footing | staying on a moving row | no |
| L3 attention | glances, notifications | no |
| L4 going somewhere | seats, trips | no |
| L5 its nature | words of the owner become bounded numbers, tried in a rehearsal first | no |
| L6 to L8 tasks, plans, learning between devices | `CarryService` for tasks; the rest is not built | yes, for tasks |

A motion policy is one function, `Motion`. A learned one can replace `Animal`; it can choose pushes, not places or touches.

## What Android lets it do
Native: Android does it. Imitated: it only looks that way. All from code and documentation; none is checked on One UI yet.

| | Kind | Note |
|---|---|---|
| Over every app, the launcher, through app changes | native | one accessibility overlay stays up |
| Over system dialogs | not done | it hides from permission, install, password and unreadable windows |
| Following a scrolling list | imitated | asks the row for its place up to 250 times a second; can be a frame or more behind |
| Behind an icon or edge | imitated | would be drawn by clipping; `cut` exists, the behaviour is not built |
| Really behind an app's content | not built | `attachAccessibilityOverlayToWindow` may allow it for some windows; only tried on an AOSP emulator by another session |
| Moving with the app-opening animation | unsupported | Android does not give other apps that surface; it stays put and settles in the new app |
| Lock screen, cover screen | native in theory | Samsung may refuse; to be measured |
| Tilt, shake | native | from the gravity and linear acceleration sensors, which Android computes from accelerometer and gyroscope |
| Walking, microphone as a sense | not built | |

## Not built
Peeking and hiding; hiding in video and games; a settings page with history, undo and off switch; settings that obey spoken changes; avoiding Carry's own status panel.

## Following a row: measured

Emulator (Android 15, 60 Hz), Settings list, six slow swipes, recorded from the host, `android/carry/check/follow.py`. SYNTHETIC: not a phone.

| build | recording | moving frames | row speed p95, px a frame | error median | error p95 | after it stops |
|---|---|---|---|---|---|---|
| before | old1, old2 | 223, 60 | 18, 56 | 22, 69 | 60, 207 | 4, 232 |
| first version of following | new1, new2 | 200, 77 | 20, 57 | 4, 6 | 16, 54 | 0, 0 |
| now | now1, now2, now3 | 234, 122, 140 | 16, 27, 36 | 2, 4, 4 | 11, 12, 22 | 2, 0, 2 |

The computer was busy (load 60 to 110), so frames were dropped and rows jumped further than they would on an idle one. Limit (C04): 12 px or one
frame of scrolling, whichever is larger. "Before" is not a build with following switched off, so C04's negative control is still open.

## Where a touch on Carry counts

Carry takes a touch only where the app under it would lose nothing. Not over buttons, rows, scrolling areas (most home screens count as one), large views that draw themselves such as games and video, the
keyboard, another window, or the side strips of the back gesture. There the touch goes to the app, as if Carry were not there. "Play with me" lifts this for a minute.

When the screen has no room at its size and distance, it sits closer to the text (2 dp), then gets smaller (48 dp, then 28 dp), until it next changes place. It never covers text. Only when
even that does not fit does it leave, and if a change the owner just asked for is the reason, it says so.
Carry sees only what an app tells accessibility services. A game that names none of its parts inside other views can still be missed.

A button can appear under Carry just before a tap. Android cannot pass that tap on, so Carry looks again at once and, if something that takes touches is new at that spot, taps there itself:
once, only for a short tap, only within 0.7 s, never on a protected screen. When no look comes back within 0.6 s but Android has reported a change there, the tap goes to the app without one.
Not given back: a drag, a long press, and a late tap when another window has come to the front or nothing was reported.

"Go away" (저리 가) switches the body off until "come back" (돌아와). "Get out of the way" (비켜) makes it sit somewhere else.
