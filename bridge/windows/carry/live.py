"""Live conversation.

The recogniser runs while the owner is talking, so the words are ready the moment the turn
ends. A turn ends after a pause (CARRY_PAUSE_S, default 0.7 s). Speaking over carry stops it.

Echo: carry's own voice comes back through the microphone. Two layers deal with it.
  1. WebRTC echo cancellation (livekit's AudioProcessingModule) subtracts what the speakers
     are playing from what the microphone hears, before the recogniser sees it.
  2. Whatever words still get through while carry is speaking are compared with what carry
     is saying, and dropped if they are mostly its own.

Two sound paths share the same loop:
  mic        the real microphone and speakers (sounddevice, one duplex stream)
  rehearse   a scripted owner (recordings played at set times) in a simulated room where
             carry's voice leaks back into the microphone. Silent, repeatable, real time.
"""
from __future__ import annotations

import json
import os
import queue
import sys
import threading
import time
from pathlib import Path

import numpy as np
import soundfile as sf

from carry import LLM_URL, MODELS, Carry, Reply, load_wav_16k

RATE = 16000        # what the recogniser hears
BLOCK = 1600        # 100 ms
PAUSE_S = float(os.environ.get("CARRY_PAUSE_S", "0.7"))
BARGE_IN_CHARS = 4  # without echo cancellation: syllables heard over carry before it stops
USE_AEC = os.environ.get("CARRY_AEC", "1") == "1"
# With echo cancelled, a voice over carry shows up as plain loudness: residual echo measured
# 0.0002 RMS against 0.02-0.05 for speech (simulated room). Two loud blocks = 200 ms.
BARGE_IN_RMS = float(os.environ.get("CARRY_BARGE_IN_RMS", "0.006"))
# Start the answer once the owner has been quiet this long with the words unchanged, without
# waiting for the full pause. 0 turns it off.
EARLY_START_S = float(os.environ.get("CARRY_EARLY_START_S", "0.3"))


def tone(freqs, seconds: float, rate: int = 44100, volume: float = 0.12) -> np.ndarray:
    """A soft glide through `freqs`; the earcons are made here so no sound file is needed."""
    n = int(rate * seconds)
    f = np.interp(np.linspace(0, 1, n), np.linspace(0, 1, len(freqs)), freqs)
    wave = np.sin(2 * np.pi * np.cumsum(f) / rate)
    envelope = np.minimum(1, np.minimum(np.arange(n), n - np.arange(n)) / (rate * 0.03))
    return (wave * envelope * volume).astype(np.float32)


EARCONS = {"thinking": tone([520, 520], 0.09), "stopped": tone([660, 440], 0.16)}


def resample(wav: np.ndarray, rate: int, to: int) -> np.ndarray:
    if rate == to:
        return wav.astype(np.float32)
    n = int(len(wav) * to / rate)
    return np.interp(np.linspace(0, len(wav) - 1, n), np.arange(len(wav)), wav).astype(np.float32)


class EchoCanceller:
    """Removes the speaker signal from the microphone signal, 10 ms at a time."""

    def __init__(self, rate: int) -> None:
        from livekit import rtc

        self.rtc = rtc
        self.rate = rate
        self.frame = rate // 100
        # Noise suppression is left off: measured on the test questions it clipped word onsets
        # ("11월" became "1월") while adding nothing to echo removal.
        self.apm = rtc.AudioProcessingModule(echo_cancellation=True, noise_suppression=False, high_pass_filter=True)

    def _frame(self, samples: np.ndarray):
        pcm = (np.clip(samples, -1, 1) * 32767).astype(np.int16)
        return self.rtc.AudioFrame(bytearray(pcm.tobytes()), self.rate, 1, self.frame)

    def clean(self, mic: np.ndarray, speaker: np.ndarray) -> np.ndarray:
        out = np.empty_like(mic)
        for i in range(0, len(mic), self.frame):
            self.apm.process_reverse_stream(self._frame(speaker[i:i + self.frame]))
            f = self._frame(mic[i:i + self.frame])
            self.apm.process_stream(f)
            out[i:i + self.frame] = np.frombuffer(f.data, dtype=np.int16).astype(np.float32) / 32767
        return out


class RealSound:
    """The PC's default microphone and speakers on one 48 kHz duplex stream, so the echo
    canceller always knows exactly what was playing while each block was recorded."""

    DEVICE_RATE = 48000

    def __init__(self) -> None:
        import sounddevice as sd

        self.blocks: "queue.Queue[np.ndarray]" = queue.Queue()
        self.pending = np.zeros(0, dtype=np.float32)
        self.lock = threading.Lock()
        self.aec = EchoCanceller(self.DEVICE_RATE) if USE_AEC else None
        self.stream = sd.Stream(samplerate=self.DEVICE_RATE, channels=1, dtype="float32",
                                blocksize=self.DEVICE_RATE // 10, callback=self._callback)
        self.stream.start()

    def _callback(self, indata, outdata, frames, *_):
        with self.lock:
            out = self.pending[:frames]
            self.pending = self.pending[frames:]
        out = np.concatenate([out, np.zeros(frames - len(out), dtype=np.float32)])
        outdata[:, 0] = out
        self.blocks.put((indata[:, 0].copy(), out))

    def read(self) -> np.ndarray | None:
        mic, speaker = self.blocks.get()
        if self.aec:
            mic = self.aec.clean(mic, speaker)
        return mic.reshape(-1, 3).mean(axis=1)  # 48 kHz -> 16 kHz

    def play(self, wav: np.ndarray, rate: int) -> None:
        with self.lock:
            self.pending = resample(wav, rate, self.DEVICE_RATE)

    def stop(self) -> None:
        with self.lock:
            self.pending = np.zeros(0, dtype=np.float32)

    def close(self) -> None:
        self.stream.stop()


class RehearsalRoom:
    """A scripted owner and a room with echo, paced in real time, with no sound device.

    `script` is a list of (seconds from start, wav path). Whatever carry plays is mixed back
    into the microphone at `leak` of its level, 30 ms late, as a speaker near a microphone
    would do. The room is written to `record_path` (left = owner, right = carry) so the run
    can be listened to afterwards.
    """

    ECHO_DELAY = 480  # samples

    def __init__(self, script: list[tuple[float, str]], leak: float, record_path: Path, tail_s: float = 14.0) -> None:
        end = 0.0
        clips = []
        for at, path in script:
            audio = load_wav_16k(Path(path))
            clips.append((int(at * RATE), audio))
            end = max(end, at + len(audio) / RATE)
        self.total = int((end + tail_s) * RATE)
        self.owner = np.zeros(self.total, dtype=np.float32)
        for start, audio in clips:
            self.owner[start:start + len(audio)] += audio[: self.total - start]
        self.carry = np.zeros(self.total, dtype=np.float32)
        self.leak = leak
        self.pos = 0
        self.lock = threading.Lock()
        self.play_from = self.play_to = 0
        self.record_path = record_path
        self.aec = EchoCanceller(RATE) if USE_AEC else None
        self.t0 = time.perf_counter()

    def read(self) -> np.ndarray | None:
        if self.pos + BLOCK > self.total:
            return None
        delay = self.t0 + (self.pos + BLOCK) / RATE - time.perf_counter()
        if delay > 0:
            time.sleep(delay)
        with self.lock:
            speaker = self.carry[self.pos:self.pos + BLOCK].copy()
            late = max(0, self.pos - self.ECHO_DELAY)
            echo = self.carry[late:late + BLOCK]
            mic = self.owner[self.pos:self.pos + BLOCK] + self.leak * np.pad(echo, (0, BLOCK - len(echo)))
        self.pos += BLOCK
        if self.aec:
            mic = self.aec.clean(mic.astype(np.float32), speaker)
        return mic.astype(np.float32)

    def play(self, wav: np.ndarray, rate: int) -> None:
        audio = resample(wav, rate, RATE)
        with self.lock:
            start = self.pos + BLOCK  # starts with the next block the microphone reads
            audio = audio[: max(0, self.total - start)]
            self.carry[start:start + len(audio)] = audio
            self.play_from, self.play_to = start, start + len(audio)

    def stop(self) -> None:
        with self.lock:
            now = self.pos + BLOCK
            if now < self.play_to:
                self.carry[max(now, self.play_from):self.play_to] = 0
                self.play_to = now

    def close(self) -> None:
        sf.write(str(self.record_path), np.stack([self.owner, self.carry], axis=1), RATE)


def hangul_only(text: str) -> str:
    return "".join(c for c in text if "가" <= c <= "힣")


def is_echo(heard: str, saying: str) -> bool:
    """True when what the microphone heard is mostly what carry itself is saying."""
    h, s = hangul_only(heard), hangul_only(saying)
    if len(h) < 2 or not s:
        return False
    pairs = [h[i:i + 2] for i in range(len(h) - 1)]
    by_pair = sum(1 for p in pairs if p in s) / len(pairs)
    by_char = sum(1 for c in h if c in s) / len(h)  # survives one misheard syllable
    return by_pair >= 0.5 or by_char >= 0.75


def run_live(args) -> int:
    import sherpa_onnx

    carry = Carry(Path(args.memory))
    if not carry.brain.ready():
        print(f"brain not reachable at {LLM_URL}; start it with start-brain.ps1", file=sys.stderr)
        return 2
    z = str(MODELS / "zipformer-ko") + "/"
    recogniser = sherpa_onnx.OnlineRecognizer.from_transducer(
        tokens=z + "tokens.txt",
        encoder=z + "encoder-epoch-99-avg-1.int8.onnx",
        decoder=z + "decoder-epoch-99-avg-1.onnx",
        joiner=z + "joiner-epoch-99-avg-1.int8.onnx",
        num_threads=2, sample_rate=RATE, feature_dim=80, decoding_method="greedy_search",
        enable_endpoint_detection=True,
        rule1_min_trailing_silence=2.4,      # nothing said
        rule2_min_trailing_silence=PAUSE_S,  # said something, then paused
        rule3_min_utterance_length=30.0,
    )
    log_path = Path(args.log) if args.log else MODELS / "logs" / f"live-{int(time.time())}.jsonl"
    log_path.parent.mkdir(parents=True, exist_ok=True)
    log = log_path.open("w", encoding="utf-8")

    if args.mode == "rehearse":
        script = [(float(item.split("=", 1)[0]), item.split("=", 1)[1]) for item in args.script]
        sound = RehearsalRoom(script, args.leak, Path(args.record))
    else:
        sound = RealSound()

    cancel = threading.Event()            # set to stop the answer being spoken; one per answer
    saying = {"text": "", "until": 0.0}   # what carry is speaking right now, for the echo check
    events = []

    def note(kind: str, **more) -> None:
        events.append({"at": round(time.perf_counter() - started, 2), "event": kind, **more})

    def play(wav: np.ndarray, rate: int, text: str, cancel: threading.Event) -> None:
        if cancel.is_set():
            return
        saying["text"] += " " + text
        saying["until"] = time.time() + len(wav) / rate + 0.5
        sound.play(wav, rate)
        note("carry speaks", text=text)
        end = time.time() + len(wav) / rate
        while time.time() < end:
            if cancel.is_set():
                sound.stop()
                saying["until"] = time.time() + 0.3
                return
            time.sleep(0.02)

    def answer(heard: dict, t_end: float, reply: Reply) -> None:
        saying["text"] = ""
        # The reply makes its next chunk on its own thread while this one is being spoken.
        result = carry.respond(heard, t_end, reply=reply,
                               on_audio=lambda w, r, text: play(w, r, text, reply.cancel))
        result["interrupted"] = reply.cancel.is_set()
        print(f"you   : {heard['text']}")
        print(f"carry : {result.get('reply', '')}   [first sound {result['first_audio_s']} s"
              + (", interrupted]" if result["interrupted"] else "]"), flush=True)
        print(f"stages: {json.dumps(result.get('stages', {}), ensure_ascii=False)}", flush=True)
        log.write(json.dumps(result, ensure_ascii=False) + chr(10))
        log.flush()

    print(f"carry is listening (pause {PAUSE_S} s ends a turn). Ctrl+C to stop. Log: {log_path}", flush=True)
    started = time.perf_counter()
    if args.mode == "rehearse":
        sound.t0 = started
    stream = recogniser.create_stream()
    worker: threading.Thread | None = None
    last_partial = ""
    was_talking = False
    loud_blocks = quiet_blocks = 0
    early: Reply | None = None   # an answer started on the words so far, before the pause ran out
    try:
        while True:
            chunk = sound.read()
            if chunk is None:
                break
            stream.accept_waveform(RATE, chunk)
            while recogniser.is_ready(stream):
                recogniser.decode_stream(stream)
            partial = recogniser.get_result(stream).strip()
            busy = worker is not None and worker.is_alive()
            talking = time.time() < saying["until"]
            if was_talking and not talking and not cancel.is_set():
                # carry just finished a line uninterrupted: anything half-heard is its own tail
                if partial:
                    note("own voice ignored", heard=partial)
                recogniser.reset(stream)
                partial = last_partial = ""
            was_talking = talking
            loud = float(np.sqrt((chunk ** 2).mean())) > BARGE_IN_RMS
            loud_blocks = loud_blocks + 1 if loud else 0
            quiet_blocks = 0 if loud else quiet_blocks + 1
            if USE_AEC and busy and not cancel.is_set() and loud_blocks >= 2 and saying["text"]:
                cancel.set()                   # the owner spoke over the answer
                sound.stop()
                saying["until"] = 0.0
                note("owner interrupts", after_ms=200)
            if partial and partial != last_partial:
                last_partial = partial
                if talking and is_echo(partial, saying["text"]):
                    note("own voice ignored", heard=partial)
                    recogniser.reset(stream)
                    last_partial = ""
                    continue
                quiet_blocks = 0   # new words: wait for them to settle before guessing
                if not USE_AEC and busy and not cancel.is_set() and len(hangul_only(partial)) >= BARGE_IN_CHARS:
                    cancel.set()               # the owner spoke over the answer
                    sound.stop()
                    note("owner interrupts", heard=partial)
            # The owner has gone quiet and the words have stopped changing: start the answer
            # now. If the pause turns out to be the end of the turn the answer is already on
            # its way; if more words come, it is thrown away.
            if (EARLY_START_S > 0 and partial and not talking and quiet_blocks * BLOCK / RATE >= EARLY_START_S
                    and (early is None or early.text != partial)):
                if early is not None:
                    early.cancel.set()
                    note("early answer dropped", was=early.text, now=partial)
                early = Reply(carry, {"text": partial, "lang": "ko", "engine": "zipformer-ko-streaming"})
                note("answer started early", text=partial)
            if recogniser.is_endpoint(stream):
                t_end = time.perf_counter() - PAUSE_S  # the owner stopped a pause ago
                text = partial
                recogniser.reset(stream)
                last_partial = ""
                if not text or (talking and is_echo(text, saying["text"])):
                    if early is not None:
                        early.cancel.set()
                        early = None
                    continue
                if busy:
                    cancel.set()
                    worker.join()
                heard = {"text": text, "lang": "ko", "engine": "zipformer-ko-streaming"}
                if early is not None and early.text != text:
                    early.cancel.set()
                    note("early answer dropped", was=early.text, now=text)
                    early = None
                reply = early or Reply(carry, heard)
                early = None
                cancel = reply.cancel
                note("owner finished", text=text)
                sound.play(EARCONS["thinking"], 44100)
                worker = threading.Thread(target=answer, args=(heard, t_end, reply), daemon=True)
                worker.start()
    except KeyboardInterrupt:
        cancel.set()
        sound.stop()
    if worker is not None:
        worker.join(timeout=30)
    sound.close()
    log.write(json.dumps({"events": events}, ensure_ascii=False) + chr(10))
    log.close()
    for e in events:
        print(e)
    return 0
