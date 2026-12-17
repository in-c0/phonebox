# Design log
Stage: 7 — awaiting owner review (spectrum boxes mode)
Direction: Acoustic Architecture, merged with Sound Mass for 2x1 (chosen 2026-12-05)

## Components
| component | build | review # | verdict | notes |
|---|---|---|---|---|
| Carry eyes (Android test app) | android/carry | 2 | PASS for the owner's test build | round 1 PIVOT (shadow, corners, breath, THINKING too close to ACTING, shakes, asymmetry), round 2 PASS; device motion unverified; awaiting owner review. Spec: design/CARRY-EYES.md |
| Carry body over other apps | android/carry/.../body | 1 (still picture) | look PASS, motion not reviewed | Spec: design/CARRY-BODY.md; next: frames from the running app, then motion review |
| Carry status display | android/carry 0.4.0 | 3 | PASS for the owner's test build | PIVOT, PIVOT, PASS with three fixes made after it; not yet seen on a phone; awaiting owner review. Spec: design/CARRY-STATUS.md, review: design/reviews/carry-status.md |
| Spectrum widget, "Boxes" shape | widgets/spectrum.js | 2 | PASS | round 1 PIVOT (peaks, outline, low-level flicker, 2x1 identity), round 2 PASS |

## Spec (settled in a ChatGPT temporary chat, 2026-12-05)
- Owner order (verbatim): "add “boxes” mode for audio analysis that’s more visual and intuitive" — target: the
  Spectrum bars widget on the PC control deck.
- Concept round: 3 directions (Sound Mass, Acoustic Architecture, Sound Fabric); ChatGPT picked Acoustic Architecture.
  Pushback from Claude: its sqrt-area-in-cell channel is illegible at 2x1, springs double-smooth, peak marker only fits
  a height channel. Merged spec: storeys kept, level = bottom-anchored fill height only, instant attack, constant
  release per storey, 2x1 collapses to Sound Mass's single row of six territories.
- Storeys bottom to top: bass 2 boxes (bands 1–6, 7–12), low-mid 3 (13–16, 17–20, 21–24), upper-mid 4 (25–27 …
  34–36), treble 6 (37–38 … 47–48); height 30/27/23/20 %.
- Aggregation per box: 0.7 × mean + 0.3 × max of its bands.
- Release (full heights/s) slow/normal/fast: bass .5/.8/1.25, low-mid .7/1.1/1.7, upper-mid .95/1.5/2.3,
  treble 1.3/2.1/3.2. Peak hold 450 ms, gravity 2.4/3.2/4.4/6.0 heights/s².
- Below 100 css px tall or 140 wide: one row of 6 territories (bands 1–8 … 41–48), widths 1.5:1.3:1.1:1.0:0.9:0.8,
  2 px gaps, rates interpolated bass→treble.
- Silence: still grid, cell fill 3 %, outline 14 %, no colour. Peak line 60 % opacity, hidden below 2 %.
  Fill hysteresis: dark under 1 %, lit again from 2 %.
- Signature moment: the drop — the roof drains while the two foundation boxes ignite and stay lit, the building
  gains weight.

## Open questions (ASK OWNER) / device checks
- Physical-device check at ~60 cm: can non-experts tell bass-heavy / vocal / bright / quiet / loud / silence in
  about a second? (reviewer's item; not checkable from frames)
- Real-music feel on the phone (kick at 120 BPM, hi-hats, speech, abrupt stop); frames were rendered on a fake clock.

## Session history
- 2026-12-05 concept (2 rounds), implementation, motion review round 1 PIVOT → fixes → round 2 PASS.
  Strips: design/motion/spectrum-boxes/. Reviews: design/reviews/spectrum-boxes-*.md.
- 2026-12-17 Carry eyes: concept fixed by the owner (RoboEyes + picture), states and copy settled in a ChatGPT temporary chat, two motion reviews.
  Strips: design/motion/carry-eyes/. Reviews: design/reviews/carry-eyes-*.md.
- 2026-12-17 Carry body: brief, background test and one ChatGPT review of the look (PASS, with a rim). Built; Review: design/reviews/carry-body-1.md.
  Motion: three rounds, PIVOT, PIVOT, PASS on computed poses (design/reviews/carry-body-2.md, strips in design/motion/carry-body/). Emulator check: 21 of 21 in one run, 20 of 21 in another on the same commit (being picked up).
  Independent code review of 4c83afd8 (2026-12-17): not fit for the phone; 4 blockers, 7 major. design/reviews/carry-body-3.md.
  Open: playback on the phone, recognition without labels, owner review. Nothing has run on the phone yet.
