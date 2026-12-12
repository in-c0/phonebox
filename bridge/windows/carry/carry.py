"""carry: a local voice turn on a Windows PC. Hear -> understand -> answer in a voice.

No cloud, no OpenAI or Anthropic API. Speech recognition is faster-whisper, the
brain is an open-weight model behind llama.cpp's llama-server, the voice is
Supertonic (ONNX, CPU). Every stage is timed, because the number that decides
whether a voice assistant feels alive is the time from the end of the user's
speech to the first sound of the answer.

Modes
  file  --in question.wav --out DIR   one turn from a recording, nothing is played
  mic                                 live conversation on the default microphone

All model files live under CARRY_MODELS (default D:/Models/carry). Nothing is
written to C:.
"""
from __future__ import annotations

import argparse
import json
import os
import queue
import re
import sqlite3
import sys
import threading
import time
from pathlib import Path

MODELS = Path(os.environ.get("CARRY_MODELS", "D:/Models/carry"))
os.environ.setdefault("HF_HOME", str(MODELS / "hf"))
os.environ.setdefault("SUPERTONIC_CACHE_DIR", str(MODELS / "supertonic"))

import numpy as np  # noqa: E402
import requests  # noqa: E402
import soundfile as sf  # noqa: E402

LLM_URL = os.environ.get("CARRY_LLM_URL", "http://127.0.0.1:8791")
STT_MODEL = os.environ.get("CARRY_STT_MODEL", "small")
STT_DEVICE = os.environ.get("CARRY_STT_DEVICE", "cpu")
THREADS = int(os.environ.get("CARRY_THREADS", "6"))
VOICE = os.environ.get("CARRY_VOICE", "M1")
OWNER = os.environ.get("CARRY_OWNER", "Ji")

SYSTEM = (
    "You are carry, {owner}'s personal voice assistant. Your words are spoken aloud, "
    "so answer the way a calm, capable person talks: one to three short sentences, "
    "no lists, no markdown, no emoji, numbers written so they can be read aloud. "
    "Answer in the language {owner} just used (Korean or English). "
    "If you do not know or cannot do something, say so in one sentence. "
    "Never claim an action was done; you have no tools yet.\n"
    "What you remember about {owner}:\n{memory}"
)

# A sentence ends at ., !, ? or their CJK forms, or at a Korean clause long enough to speak.
SENTENCE_END = re.compile(r"(.+?[.!?。!?…]+[\"')\]]*)(\s+|$)", re.S)


class Ears:
    """Korean goes through a streaming zipformer (fast on CPU, and it can run while the
    owner is still talking). Whisper tiny only decides which language was spoken; any
    other language is transcribed by the larger Whisper model."""

    def __init__(self) -> None:
        import sherpa_onnx
        from faster_whisper import WhisperModel

        t = time.perf_counter()
        z = str(MODELS / "zipformer-ko") + "/"
        self.korean = sherpa_onnx.OnlineRecognizer.from_transducer(
            tokens=z + "tokens.txt",
            encoder=z + "encoder-epoch-99-avg-1.int8.onnx",
            decoder=z + "decoder-epoch-99-avg-1.onnx",
            joiner=z + "joiner-epoch-99-avg-1.int8.onnx",
            num_threads=2, sample_rate=16000, feature_dim=80, decoding_method="greedy_search",
        )
        self.detector = WhisperModel("tiny", device="cpu", compute_type="int8", cpu_threads=2,
                                     download_root=str(MODELS / "whisper"))
        self._whisper = None
        if os.environ.get("CARRY_PRELOAD_WHISPER", "1") == "1":
            _ = self.model
        self.load_s = time.perf_counter() - t

    @property
    def model(self):
        if self._whisper is None:
            from faster_whisper import WhisperModel

            self._whisper = WhisperModel(
                STT_MODEL, device=STT_DEVICE,
                compute_type="int8" if STT_DEVICE == "cpu" else "float16",
                cpu_threads=THREADS, download_root=str(MODELS / "whisper"),
            )
        return self._whisper

    def hear_korean(self, audio: np.ndarray) -> str:
        s = self.korean.create_stream()
        s.accept_waveform(16000, audio)
        s.accept_waveform(16000, np.zeros(8000, dtype=np.float32))
        s.input_finished()
        while self.korean.is_ready(s):
            self.korean.decode_stream(s)
        return self.korean.get_result(s).strip()

    def hear(self, audio: np.ndarray, hint: str = "") -> dict:
        t = time.perf_counter()
        lang, lang_p, _ = self.detector.detect_language(audio[: 16000 * 6])
        detect_s = time.perf_counter() - t
        if lang == "ko" or lang_p < 0.5:
            text = self.hear_korean(audio)
            return {
                "text": text, "lang": "ko", "lang_p": round(float(lang_p), 3), "engine": "zipformer-ko",
                "audio_s": round(len(audio) / 16000, 2), "detect_s": round(detect_s, 3),
                "stt_s": round(time.perf_counter() - t, 3),
            }
        return self.hear_whisper(audio, hint, t)

    def hear_whisper(self, audio: np.ndarray, hint: str, t: float) -> dict:
        segments, info = self.model.transcribe(
            audio,
            beam_size=1,
            vad_filter=True,
            vad_parameters={"min_silence_duration_ms": 400},
            condition_on_previous_text=False,
            initial_prompt=hint or None,
        )
        text = " ".join(s.text.strip() for s in segments).strip()
        return {
            "text": text,
            "lang": info.language,
            "lang_p": round(float(info.language_probability), 3),
            "engine": f"whisper-{STT_MODEL}",
            "audio_s": round(len(audio) / 16000, 2),
            "stt_s": round(time.perf_counter() - t, 3),
        }


class Brain:
    """Streams the answer from llama-server and yields it sentence by sentence."""

    def __init__(self) -> None:
        self.session = requests.Session()

    def ready(self) -> bool:
        try:
            return self.session.get(f"{LLM_URL}/health", timeout=2).status_code == 200
        except requests.RequestException:
            return False

    def stream(self, messages: list[dict], cancel: threading.Event | None = None):
        body = {
            "messages": messages,
            "stream": True,
            "temperature": 0.6,
            "max_tokens": 160,
            "cache_prompt": True,
            # Qwen drifts into Chinese mid-sentence; the grammar makes Han, kana and
            # fullwidth characters impossible to emit.
            "grammar": 'root ::= [^\\u2E80-\\u9FFF\\uF900-\\uFAFF\\uFF00-\\uFFEF]*',
        }
        with self.session.post(
            f"{LLM_URL}/v1/chat/completions", json=body, stream=True, timeout=120
        ) as r:
            r.raise_for_status()
            buf = ""
            for raw in r.iter_lines():
                if cancel is not None and cancel.is_set():
                    return
                if not raw or not raw.startswith(b"data: "):
                    continue
                data = raw[6:]
                if data == b"[DONE]":
                    break
                delta = json.loads(data)["choices"][0].get("delta", {}).get("content") or ""
                buf += delta
                while True:
                    m = SENTENCE_END.match(buf)
                    if not m:
                        break
                    yield m.group(1).strip()
                    buf = buf[m.end():]
            if buf.strip():
                yield buf.strip()


class Mouth:
    def __init__(self) -> None:
        from supertonic import TTS

        t = time.perf_counter()
        self.tts = TTS(intra_op_num_threads=THREADS)
        self.style = self.tts.get_voice_style(VOICE)
        self.rate = 44100
        self.load_s = time.perf_counter() - t

    def say(self, text: str, lang: str) -> np.ndarray:
        lang = lang if lang in ("ko", "en") else "en"
        wav, _ = self.tts.synthesize(text, voice_style=self.style, lang=lang, total_steps=5)
        return np.asarray(wav, dtype=np.float32).reshape(-1)


class Memory:
    """What carry keeps between conversations: every turn, and a few facts the owner told it."""

    def __init__(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(str(path), check_same_thread=False)
        self.db.executescript(
            "create table if not exists turns(id integer primary key, at real, role text, text text);"
            "create table if not exists facts(id integer primary key, at real, text text unique);"
        )

    def add_turn(self, role: str, text: str) -> None:
        self.db.execute("insert into turns(at, role, text) values(?,?,?)", (time.time(), role, text))
        self.db.commit()

    def remember(self, fact: str) -> None:
        self.db.execute("insert or ignore into facts(at, text) values(?,?)", (time.time(), fact))
        self.db.commit()

    def facts(self) -> list[str]:
        return [r[0] for r in self.db.execute("select text from facts order by id")]

    def recent(self, n: int = 8) -> list[dict]:
        rows = self.db.execute("select role, text from turns order by id desc limit ?", (n,)).fetchall()
        return [{"role": r, "content": t} for r, t in reversed(rows)]


REMEMBER = re.compile(r"^(?:기억해(?:\s?줘)?[,:]?\s*|remember (?:that )?)(.+)$|^(.+?)[,.]?\s*(?:기억해(?:\s?줘)?)[.!]?$", re.I)


class Carry:
    def __init__(self, memory_path: Path) -> None:
        self.ears = Ears()
        self.mouth = Mouth()
        self.brain = Brain()
        self.memory = Memory(memory_path)

    def messages(self, user_text: str, lang: str = "ko") -> list[dict]:
        facts = self.memory.facts()
        memory = "\n".join(f"- {f}" for f in facts) if facts else "- (nothing yet)"
        return (
            [{"role": "system", "content": SYSTEM.format(owner=OWNER, memory=memory)}]
            + self.memory.recent()
            + [{"role": "user", "content": user_text},
               {"role": "system", "content": "Answer only in Korean (한국어로만 답하세요)." if lang == "ko"
                else "Answer only in English."}]
        )

    def turn(self, audio: np.ndarray, on_audio=None, cancel: threading.Event | None = None) -> dict:
        """One turn. `on_audio(wav, rate)` is called per spoken sentence as soon as it exists."""
        t0 = time.perf_counter()
        heard = self.ears.hear(audio, hint=f"{OWNER}, carry")
        out = {"heard": heard, "sentences": [], "first_audio_s": None}
        if not heard["text"]:
            out["reply"] = ""
            return out
        m = REMEMBER.match(heard["text"])
        if m:
            self.memory.remember((m.group(1) or m.group(2)).strip())
        msgs = self.messages(heard["text"], heard["lang"])
        t_llm = time.perf_counter()
        first_sentence_s = None
        parts = []
        for sentence in self.brain.stream(msgs, cancel):
            if first_sentence_s is None:
                first_sentence_s = time.perf_counter() - t_llm
            t_tts = time.perf_counter()
            wav = self.mouth.say(sentence, heard["lang"])
            tts_s = time.perf_counter() - t_tts
            if out["first_audio_s"] is None:
                out["first_audio_s"] = round(time.perf_counter() - t0, 3)
            out["sentences"].append(
                {"text": sentence, "tts_s": round(tts_s, 3), "audio_s": round(len(wav) / self.mouth.rate, 2)}
            )
            parts.append(sentence)
            if on_audio:
                on_audio(wav, self.mouth.rate)
            if cancel is not None and cancel.is_set():
                break
        out["llm_first_sentence_s"] = round(first_sentence_s, 3) if first_sentence_s else None
        out["total_s"] = round(time.perf_counter() - t0, 3)
        out["reply"] = " ".join(parts)
        self.memory.add_turn("user", heard["text"])
        if parts:
            self.memory.add_turn("assistant", out["reply"])
        return out


def load_wav_16k(path: Path) -> np.ndarray:
    audio, rate = sf.read(str(path), dtype="float32", always_2d=True)
    audio = audio.mean(axis=1)
    if rate != 16000:
        n = int(len(audio) * 16000 / rate)
        audio = np.interp(np.linspace(0, len(audio) - 1, n), np.arange(len(audio)), audio).astype(np.float32)
    return audio


def run_file(args) -> int:
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    carry = Carry(Path(args.memory))
    if not carry.brain.ready():
        print(f"brain not reachable at {LLM_URL}; start it with start-brain.ps1", file=sys.stderr)
        return 2
    results = []
    for i, wav_path in enumerate(args.inputs, 1):
        chunks: list[np.ndarray] = []
        result = carry.turn(load_wav_16k(Path(wav_path)), on_audio=lambda w, r: chunks.append(w))
        result["input"] = str(wav_path)
        if chunks:
            gap = np.zeros(int(carry.mouth.rate * 0.18), dtype=np.float32)
            joined = np.concatenate([np.concatenate([c, gap]) for c in chunks])
            reply_path = out_dir / f"turn{i:02d}-reply.wav"
            sf.write(str(reply_path), joined, carry.mouth.rate)
            result["reply_wav"] = str(reply_path)
        results.append(result)
        print(json.dumps(result, ensure_ascii=False))
    report = {
        "stt_model": STT_MODEL,
        "stt_device": STT_DEVICE,
        "threads": THREADS,
        "ears_load_s": round(carry.ears.load_s, 2),
        "mouth_load_s": round(carry.mouth.load_s, 2),
        "turns": results,
    }
    (out_dir / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    return 0


def run_mic(args) -> int:
    """Live loop: speak, pause, carry answers. Speaking over the answer stops it."""
    import sounddevice as sd
    from faster_whisper.vad import VadOptions, get_speech_timestamps

    carry = Carry(Path(args.memory))
    if not carry.brain.ready():
        print(f"brain not reachable at {LLM_URL}; start it with start-brain.ps1", file=sys.stderr)
        return 2
    rate, block = 16000, 1600  # 100 ms blocks
    mic: "queue.Queue[np.ndarray]" = queue.Queue()
    stream = sd.InputStream(samplerate=rate, channels=1, dtype="float32", blocksize=block,
                            callback=lambda d, *_: mic.put(d[:, 0].copy()))
    vad = VadOptions(min_silence_duration_ms=300, speech_pad_ms=100)
    speaking = threading.Event()   # carry's voice is playing
    cancel = threading.Event()

    def play(wav: np.ndarray, r: int) -> None:
        if cancel.is_set():
            return
        speaking.set()
        sd.play(wav, r)
        while sd.get_stream().active:
            if cancel.is_set():
                sd.stop()
                break
            time.sleep(0.03)
        speaking.clear()

    print("carry is listening. Ctrl+C to stop.")
    buf = np.zeros(0, dtype=np.float32)
    silent_blocks, in_speech = 0, False
    worker: threading.Thread | None = None
    with stream:
        try:
            while True:
                chunk = mic.get()
                buf = np.concatenate([buf, chunk])[-rate * 30:]
                tail = buf[-rate:]  # judge the last second
                has_speech = bool(get_speech_timestamps(tail, vad)) and float(np.abs(chunk).mean()) > 0.008
                if has_speech:
                    if speaking.is_set() or (worker and worker.is_alive()):
                        cancel.set()  # barge-in: the owner spoke over the answer
                    in_speech, silent_blocks = True, 0
                elif in_speech:
                    silent_blocks += 1
                    if silent_blocks >= 7:  # 700 ms of quiet ends the turn
                        utterance, buf = buf.copy(), np.zeros(0, dtype=np.float32)
                        in_speech, silent_blocks = False, 0
                        if worker and worker.is_alive():
                            worker.join()
                        cancel.clear()

                        def answer(u=utterance):
                            r = carry.turn(u, on_audio=play, cancel=cancel)
                            if r["heard"]["text"]:
                                print(f"you   : {r['heard']['text']}")
                                print(f"carry : {r.get('reply', '')}   [first sound {r['first_audio_s']} s]")

                        worker = threading.Thread(target=answer, daemon=True)
                        worker.start()
                else:
                    buf = buf[-rate * 2:]  # keep two seconds of lead-in while idle
        except KeyboardInterrupt:
            cancel.set()
    return 0


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--memory", default=str(MODELS / "memory" / "carry.sqlite"))
    sub = p.add_subparsers(dest="mode", required=True)
    f = sub.add_parser("file")
    f.add_argument("--in", dest="inputs", nargs="+", required=True)
    f.add_argument("--out", required=True)
    sub.add_parser("mic")
    args = p.parse_args()
    return run_file(args) if args.mode == "file" else run_mic(args)


if __name__ == "__main__":
    sys.exit(main())
