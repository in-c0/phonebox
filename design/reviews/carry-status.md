# Carry status display, design reviews (2026-12-17, ChatGPT temporary chats)

Drawn by `FaceTest.drawsStatus` and `drawsStrips` from the app's own shapes and texts with a computer's font. No phone.

1. **PIVOT.** Eyes too alike between states; text and Stop too small; reason lost in the small reminder; Asleep, loading and missing permission mixed up. Changed: a pose per state (`FaceTest.statesDiffer` measures the overlap of every pair), larger type, detail on its own row, Stop stays in place.
2. **PIVOT.** Recognised words are not understanding; a model's claim is not Done; Checking should be a state; Blocked looked angry; Ready and Done alike; Stop moved with the text; no way to dismiss. Changed all.
3. **PASS**, with fixes before the owner's test: show Asleep, give Not confirmed a Close button and better words, larger text on the cover screen. Made; not reviewed again.

Not taken: three sizes of panel (one is simpler); Stop needs no new motion code (the eyes already move by elapsed time). Open: recognition of the eyes without labels was never tested with people.

Code review by a second agent, same day, of b5e7252: 7 defects (Stop lost when pressed during a screenshot; the front app asked on the main thread; a stale Stop in the notification; the old state shown while starting; "Stopping" stuck by a race; old words; drag dead zone). All changed; the changes were not reviewed again.
