# Carry body: motion review (ChatGPT, temporary chat, High, 2026-12-17)

Shown: poses computed by the app's motion code at 60 steps a second (`BodyTest` writes them, `design/motion/carry-body/strips.py`
draws them). Not a recording, and not a phone. Six situations: own flight, the same told "move like a curious cat", phone tilted
40 degrees, picked up and thrown, shaken, a notification.

| round | verdict | what it said |
|---|---|---|
| 1 | PIVOT | speed plateau like a controller; "a curious cat is not simply a faster cat"; no struggle on a slope; same flat face while thrown; dizziness looks like tiredness; glance too long |
| 2 | PIVOT | flight and glance pass; the slowdown has no visible cause; falling pose does not change; walls barely felt; dizzy gaze too faint |
| 3 | **PASS** (all six) | "I would stop iterating on computed poses." Dizziness is the weakest. Nothing blocking |

Found while working on round 1, not by the reviewer: Carry leaned downhill while holding on. It now leans uphill.

Not covered, in the reviewer's words: "Physical-phone playback, runtime smoothness, reading interference and unlabelled
recognition have not been verified." It asks for at least 80 % correct recognition without labels before production approval.

Optional, only if playback asks for it: first dizzy gaze 10 to 15 % wider; look at the passed thing 50 to 100 ms earlier;
check landings frame by frame at 60 fps.
