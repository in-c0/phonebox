# Ambient journey replay

Runs the app the way a person uses it, before a release: one continuous microphone stream per case goes through the
app's own classes (WakeStream + Vosk → WakeVerifier + Whisper → Conductor → Segmenter → Silero VAD → SpeechSpans →
Whisper → draft), with the phone's models and the whisper.cpp commit the app pins.

```sh
cd android
export $(bash ambient-bench/journey/setup.sh | xargs)   # models + tools into ~/.cache/ambient-journey (first run ≈ 5 min)
./gradlew -q :ambient-bench:journey                     # exit 1 on a new failure; record in ambient-bench/build/journey-record.json
```

`ambient/release.sh` runs it and does not publish when a case that passed before now fails.

## The loop

1. A complaint or a diagnostic from the phone becomes a case in `journey.json` first: what the person did, at the
   levels the phone reported, and what they expected to see. It must fail on the current build.
2. Change the app. Run the replay. The case passes and nothing else broke.
3. Release. Then the device pass in Project Harness (`harness/journeys/ambient.json`) on a real phone.

A case that fails and is not fixed yet carries `"known"` with the date and the reason. Known failures are printed on
every run and do not block; they are the list of what a user still hits. Do not add `"known"` to make a release go out.

## Real recordings from the phone

With "테스트 녹음 보내기" switched on in the app (off by default, Ji agreed 2026-12-03), the phone uploads the exact
samples its pipeline was fed: the first 90 s after listening starts, and each wake attempt from 8 s before it until it is
asleep again. `CVF=… bash ambient-bench/journey/fetch-tapes.sh` downloads them into `journey/tapes/` (gitignored), and
`./gradlew -q :ambient-bench:journey -Ptape=ambient-bench/journey/tapes/<file>.raw` prints what the current code does
with one. A tape is private audio: never commit it or quote what is said on it. To turn a tape into a permanent case,
re-create the situation with the committed clips at the levels the tape shows.

## What a pass does not mean

It is not a phone. Not exercised: the microphone and Android's audio effects, other apps holding the microphone, the
update installer, the real speaker (our own voice is a time window with no sound), and transcription time (instant
here, 1–2 s on the phone). The service glue (`AmbientService.apply`, `setListening`) is re-stated in `Journey.kt`.
Voices are TTS and the room and music are synthetic, at levels taken from Ji's phone on 2026-12-03. Record kind is
`DESKTOP_REPLAY`; the Project Harness checker rejects it as device evidence on purpose.

Checked 2026-12-03: with `SpeechSpans.MIN_SPEECH_SEC` set to 3.0 (speech thrown away, the 0.2.9 failure) the replay
exits 1 with new failures; restored, it passes.
