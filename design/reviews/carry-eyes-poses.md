# Eye poses and captions, design review (2026-12-17, ChatGPT temporary chat)

Pictures drawn by `FaceTest` from the app's own shapes. No phone.

1. **PIVOT.** The approved character is kept. Loading winked, Blocked looked annoyed, Stopping startled, Stopped asleep, Acting like Ready; microphone movement to be limited and smoothed; panel eyes larger. All changed, except: "Stopped" stays 8 s, not 0.8, because the owner complained about not seeing states; Acting looks at a real target only when one is known.
2. **PASS**: "Freeze the character and pose library for the first on-device build." Left for the phone: movement in real time, closed eyes in the panel, legibility over bright and busy apps, recognition by people who do not know Carry.

Captions: concept from the same chat, built as written in CARRY-STATUS.md. Differences: no fade, and the bottom distance respects the navigation bar. The built caption has not been seen rendered or reviewed as a picture.

Code review (independent agent, of f2cecce): one must-fix (a pause could make a Korean command be read as English), five should-fix, four minor. All changed, except the last: when the eye shader fails, the face stays black and the report says why. The changes were not reviewed again.
