# Carry Mobile: test build behaviour spec

USH policy rev 6d19eb9305d9. Status: built, host-tested; **no device measurement yet**. The owner's message is the requirement; everything under "Choices" is the implementer's and has not been approved separately.

## Requirement (owner, verbatim)
> Carry Mobile의 로컬 AI 모델(Sico-GUI-4B)과 STT는 매 명령마다 재로딩하지 말고 메모리에 상주시켜 warm 상태를 유지해라. 추론은 필요할 때만 실행한다.
> 원작처럼 llama.cpp의 2-slot KV/prompt cache를 구현하고, Accessibility API로 해결 가능한 명령은 모델 호출 없이 즉시 실행한다.
> Galaxy Z Flip7(Exynos 2500)에서 CPU/GPU 가속을 우선 검증하고, Android 백그라운드 종료·메모리·발열·배터리 정책을 고려해 Active/Idle/Battery Saver 모드를 구현하라.
> 목표: 최소 명령 지연시간, 반복 로딩 제거, 완전 로컬 실행. 실제 기기에서 cold/warm latency, RAM, 배터리 소모를 측정하고 검증하라.

## Acceptance
| # | Must hold | Evidence needed |
|---|---|---|
| 1 | Two commands in a row load the model once | one `LOAD` log line, second `RESULT` has `cold:false` |
| 2 | The prompt slot changes speed, never the answer | `hosttest/slots` PASS; `BENCH` steps with `slot:true` report `cached_tokens` > 0 |
| 3 | Open / home / back / scroll / tap by name / type never run the model | `RESULT` has `path:direct` |
| 4 | CPU and Vulkan measured on the Flip7, faster one kept | `BENCH` results file |
| 5 | Idle keeps the models and does no work; Saver unloads them | `MODE` log, PSS before and after, battery drain over a timed idle |
| 6 | Nothing leaves the phone except the requests for the models and for updates | code: `Models.kt` and `Update.kt` are the only network use; airplane-mode run |
| 7 | Never pays, sends, deletes or types passwords | `CoreTest`, then attempts on the device |

| 8 | Eyes are asleep whenever a readiness check fails, and say which one; asleep never listens | `FaceTest` (all combinations), then on the device |
| 9 | A short spoken command is understood once, in Korean or English | `hosttest/speech`, then on the device |
| 10 | Holding the side button starts Carry once it is the phone's digital assistant | on the device |
| 11 | Carry updates itself without the owner downloading a file, and keeps its models (owner, 2026-12-17: "To update in app instead of downloads each time") | on the device: 0.3.0 installs a later build; `Models: 3 of 3` afterwards |

The eyes: `design/CARRY-EYES.md`.

## Choices
- Slot 0 holds the evaluated system prompt; slot 1 is a copy of it per step. Sico-GUI is a hybrid model whose recurrent state cannot be cut back, so prefix trimming is not possible.
- Modes: Active (in use or used in the last 60 s), Idle (loaded, no work, no wake lock), Battery Saver (below 20%, phone power saving, or chosen: the model loads per command and is dropped after; real memory pressure also drops it). Severe heat keeps it loaded but refuses to think; critical heat drops everything.
- Owner, 2026-12-17: "Shouldnt be "listening" when model isnt available". While any readiness check fails, no way of talking to Carry opens the microphone; it says why instead.
- The model loads on its own thread, so the eyes and Stop keep working meanwhile.
- Speech: whisper base. On synthetic voices with light noise on a Mac, English commands were all usable (30 of 30). Korean was right for one voice on the hinted commands and unreliable for the other voices and for words outside the hint. whisper small was not better there. No human voice has been measured.
- Speech is read while the owner talks (`Reader.kt`): the language is settled during the sentence, reading starts at each 0.2 s pause, and a whole open / home / back / scroll command ends listening without the full 0.6 s of silence.
- The evaluated system prompt is kept on disk, so only the first start after a new prompt or model reads it again. `hosttest/slots` checks that replies are the same.
- "Measure speed" times one screen on the GPU and one on the CPU, at most 90 s each, with 256 image tokens, and keeps the faster. The effect of 256 instead of 512 on success rate has not been measured.
- What Carry is doing is always shown: on its face, and in a panel over other apps (design/CARRY-STATUS.md). Owner, 2026-12-17: "Can't see whether carry is listening, understood my words, running a job, stopping, idling, sleeping, failed, blocked, ...". The side button starts a command and never stops one.
- "Open X" with a short X that fits no app is answered at once instead of asking the model. Owner, 2026-12-17: "Open camera -> no response, only showed 'thinking..'".
- Stop also ends reading a screenshot (`hosttest/slots` cancels part way through). Owner, 2026-12-17: "Listening wont trigger, only shows 'Stopped'": the old step was still running, so every press stopped it again. "Stopped" now appears only when it has.
- Reasoning is skipped with an empty think block, for speed. Its effect on success rate has not been measured.
- Android can still kill the process. The service restarts and reloads, but Android may refuse the microphone until Carry is opened again.
- Updates come from this repository's releases tagged `carry-v<versionCode>`, found through the public release list (no API, whose hourly limit is shared by a home network), checked by the sha256 in the release's carry.json and Android's same-signature rule. By itself Carry looks at most hourly, when opened, when left or a minute after a command, on unmetered networks, and installs only while it is not in use. Android needs "allow installing" once and may ask to confirm the first update. The restart reads the model into memory again; nothing is downloaded again.

## Measured on the owner's Flip7 (SM-F766B, Android 17), from the report of 2026-12-17, version 0.3.0
One sample each; not repeated under controlled conditions.
| What | Result |
|---|---|
| Model load | 4.6 to 7.3 s, plus 33 to 48 s reading the system prompt |
| Last word to text, first command in a process / later ones | 3.5 s / 1.2 to 1.3 s, plus 0.6 s of silence |
| "Open Settings.", last word to done, first command | 4.1 s |
| One screen on the CPU (3 threads, 512 image tokens, no prompt slot) | 256 s; image encoding alone 142 s. Not usable |
| Memory (PSS / swapped) | 3.8 GB / 1.7 GB |
| GPU | not measured yet |

## Not in this build
- Saying "stop" while a command runs. Volume down, the accessibility button or the notification stops it.
- A designed settings screen; it is plain system widgets behind a long press on the face.

## License
`RoboEyes.kt` is a port of FluxGarage RoboEyes, GPL-3.0-or-later (text in `COPYING.RoboEyes`). An APK that contains it is distributed under GPL-3.0; the other files here stay under the repository's MIT license.
