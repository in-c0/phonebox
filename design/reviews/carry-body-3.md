# Carry body: independent code review of 4c83afd8 (2026-12-17)

Read-only review by a second agent of the same model family, so it does not count as C16. Verdict: "Would I let this run on a person's only phone today? No."

| # | finding | state |
|---|---|---|
| 1 | blocker: stays "held" for good when its touch window is removed, then no longer hides | changed, JVM test, emulator check added |
| 2 | blocker: touch window stays over new content | changed: judged again on every look, removed when a window opens or it moves away |
| 3 | blocker: games, other windows and silent parts count as free | changed: their touches are blocked; other app windows are read for secrets too |
| 4 | blocker: hiding waits for a slow look | changed: 300 ms without an answer hides it; hidden from screen-off until the first look |
| 5 | asleep, it woke 20 times a second after 10 minutes | changed, JVM test |
| 6 | frames went on while hidden | changed, JVM test |
| 7 | Carry's own taps could land on Carry | changed |
| 8 | ordinary commands taken as feedback | changed: direct commands first, then only whole sentences about Carry; JVM tests with the collisions found |
| 9 | heavy accessibility traffic | reduced: shorter following after a touch, pause after each full look; not measured on a phone |
| 10 | no off switch | OPEN, comes with the settings after 0.5.0; no release before it |
| 11 | gaps for PIN pads and card apps | changed: ten digit keys anywhere, more app names; real Korean bank apps not tried |
| 12 | screenshot waited a fixed time | changed: waits until the frame without Carry is out |
| 13 | cover display: wrong density and windows | changed, not tried: the emulator has one display |
| 14 | back gesture strips | changed: the touch window stays out of them |
| 15 | documents claimed more than shown | corrected |

"Changed" is not "verified": none of this has run on the phone.

Found while fixing: Carry could not be picked up while it looked around, the likely cause of the check that failed now and then.

Still true: views that apps mark as sensitive for accessibility may be missing from what Carry can read, and then it cannot know that they are there.

## Second look by the same reviewer, c6647bea

Verdict: still no. Closed: 1, 5, 6, 7, 12, 14. Partly: 2, 3, 4, 8, 9, 11, 13, 15. Open: 10.

- **N1, blocker, brought in by the fix for 7:** every touch Carry makes was sent twice, because "null" means success there. Changed: `once()`, with a test that counts.
- N2 games that draw themselves, N3 late looks after a change in the same window, N4 missed sentences, N5 ambiguous short ones, N8 a rare race, N9 digit labels: changed in the same commit.
- N6 (leaves for a moment when an app answers later than 300 ms) and N7 (a full-screen system window would make it ungrabbable): to be judged on the phone.

## Third look by the same reviewer, d6a7a261

Yes for a first supervised run if every emulator round passed; no for a release. The rounds did not pass, so that yes does not stand:

| commit | round | result |
|---|---|---|
| dcbfe952 | 1 | 24 of 24 |
| d6a7a261 | 1 | 23 of 24: two of five throws never reached Carry |
| d6a7a261 | 2 | failed the same throw check; the series was stopped then |
| d85bd354 | 1 | 23 of 24: the first throw never reached Carry |

In both, no touch arrived and the touch window had been made anew around the swipe. Changed since: Carry's own captions and status no longer take it away,
every removal notes its reason (`lost=` in the state), and a new check wants the window to stay put while nothing happens. Whether that was the cause is open until rounds pass.
| 56e9595e | 1 | 23 of 25: the new steadiness check and all five throws failed; every removal says `late` |

Cause, from that log: a change on the home screen raised a doubt, the pause between looks made the answer later than 300 ms, the window went, and its going caused the next look.
Now a doubt is checked within a quarter of a second while the window is there. In an app that never stops changing the window goes once and comes back after 0.7 s of quiet.
| f092bcd2 | 1 | 24 of 25: five of five throws; the steadiness check failed, still `late`, though a look took 2 ms |

Open: whether the late answers come from the check itself (each question starts a program on a two-core emulator). The state now gives the time of each removal and of each answer.
The check was changed with it: it asks, leaves the device alone for 8 s, asks again, and counts the removals in between. The earlier form asked every 1.5 s.
| 4988a74b | 1 | 23 of 25: the window went three times in 6 s while the device was left alone; at least two of five throws failed, the log cuts the last two off |

So the check's own questions are not the cause. Looks now start within 60 to 203 ms, but the answer took up to 1.4 s. Android's own handlers on that emulator waited up to 644 ms in the same run.
Not decided: slow test machine, or something Carry does. The 0.4 s limit stays until that is known.
| 44c9311b | 1 | 23 of 25: steadiness and two of five throws failed |

Measured in that run: load 36. Starting a look took up to 304 ms, reading up to 997 ms, handing the answer to Carry's idle main thread up to 1042 ms, and Android delivered some events 2 s late.
No single part is slow; everything waits for the processor. Next: is the load there without Carry? The check now waits for a calm device before Carry is switched on and prints the load and the busiest programs before and after.
| 884765a8 | 1 | 24 of 25: steadiness passed with no removal in 6 s; three of five throws failed |

Load 2.7 before Carry was on and 2.7 with Carry at rest, which is then not among the busiest programs: the load was Android starting up, not Carry.
The emulator had 2 cores and draws in software. The throws came about a second after Home, while the home screen was still drawing; one late answer each.
Changed in the check, not in Carry: as many cores as the machine has, and 3 s after Home before each throw.
**To measure on the phone:** taking hold of Carry at once after Home; how long answers take (`answers=`) and how often the touch window goes (`lost=`) in everyday apps.
| 4e811b9f | 1 | 24 of 25: two of five throws failed, with 4 cores and 3 s after Home |

So the slow emulator was only part of it. Removing the touch window by the clock was the wrong means: whether it may stay is for the next look to say.
Changed in Carry: the window stays while a look is on its way (250 ms after the last one, 800 ms in an app that never stops redrawing).
**For the reviewer to judge:** the time limit went from 300 to 1200 ms and is now only for when no answer comes. A new button can lie under Carry until the look answers;
a tap there in that time is lost. `worst=` gives the longest such time, to be read on the phone.

## Fourth look by the same reviewer, 868407fc

868407fc passed three rounds of three, 25 of 25 each (GitHub run 50039941111, attempts 1 to 3).

**Yes for a first supervised run, for exactly 868407fc. No for daily use or a release.** No finding had to be fixed before a supervised run. Changed since, so the yes does not cover what follows:

1. Slower checking of busy apps had no effect, a battery cost: now only one place decides when to look, and a slow look is followed by a longer pause.
2. A window that takes no focus, such as a call banner, had no time limit: now handled like a change under Carry.
3. "Keeping further away" said on a full screen: now says that it sits closer there.
4. `hear()` touched Carry's clock from another thread: no longer.
5. Changes inside Carry's own screen were not seen: now they are.
6. It could grow over text for a moment before it moved: it now takes the new size when it leaves.

Open: 7, the 48 and 28 dp sizes need the owner's eye. The reviewer's limits for the phone: 95 of 100 answers within 300 ms, also while the model runs; 500 ms at most for a release.
Hidden by the checks, for the phone: Carry while the model works; grabbing right after Home; holding it without "play with me"; a new button under it.

## Track F, F-043 (S2): a lost tap is lost, however quick the next look is

C06 allows no lost or redirected touch. Changed: a short tap that Carry took is given to whatever newly takes touches at that spot (`Keepout.owed`, `Presence.giveBack`).
New check, 20 rounds: a button appears right under Carry and is tapped 0 to 600 ms later; each tap must reach the button exactly once. Debug builds have a bare screen for it (`Probe`).
Still lost: a drag or a long press that begins on such a button, and a tap when the look takes longer than 0.7 s. afcb6918 passed one round, 25 of 25, and was then replaced.

| c651227f | 1 | 25 of 26: the new check did not run one round. Its empty screen looked like a game to Carry, which then never takes a touch there. The screen now has a line of text |
| f5669538 | 1 | 25 of 26: the 20-tap check ran for the first time, 16 of 20 arrived |

Carry received 5 of the 20 taps and gave all 5 back, each once. Four, 157 to 315 ms after the button appeared, reached neither Carry nor the button: Android had already sent them to a touch window that was just being removed.
That loss is older than this check. Now the window first stops taking new touches and is removed 300 ms later; a tap that still arrives is given back (`given=given back/arrived late`). On screens that may be protected it is removed at once, as before.
| 831acdd1 | 1 | 25 of 26: 19 of 20 taps arrived, two of them caught on their way to a window being removed |

The lost one was the first, 0 ms after the button, on a screen that had just opened: Carry had it, but the look took longer than 0.7 s.
**For the reviewer to judge:** with no look after 0.6 s, the tap now goes to the app unseen, if Android reported a change there, nothing took touches there before, and no other window came to the front (`given=given back/arrived late/without a look`).
