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
# The first thing said may stop at a comma, so the voice starts before the sentence is finished.
FIRST_CLAUSE = re.compile(r"(.{10,}?[,，])(\s+)", re.S)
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

    def stream(self, messages: list[dict], cancel: threading.Event | None = None, stats: dict | None = None):
        """`stats`, when given, receives the time to the first token and llama-server's own timings."""
        stats = {} if stats is None else stats
        t = time.perf_counter()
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
            buf, spoken = "", 0
            for raw in r.iter_lines():
                if cancel is not None and cancel.is_set():
                    return
                if not raw or not raw.startswith(b"data: "):
                    continue
                data = raw[6:]
                if data == b"[DONE]":
                    break
                event = json.loads(data)
                timings = event.get("timings")
                if timings:
                    stats["prompt_tokens"] = timings.get("prompt_n")
                    stats["prompt_ms"] = round(timings.get("prompt_ms") or 0)
                    stats["tokens_per_s"] = round(timings.get("predicted_per_second") or 0, 1)
                choices = event.get("choices") or [{}]
                delta = choices[0].get("delta", {}).get("content") or ""
                if delta and "first_token_s" not in stats:
                    stats["first_token_s"] = round(time.perf_counter() - t, 3)
                buf += delta
                while True:
                    m = SENTENCE_END.match(buf)
                    if not m and spoken == 0:
                        m = FIRST_CLAUSE.match(buf)
                    if not m:
                        break
                    spoken += 1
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
        """One turn from a recording. `on_audio(wav, rate, text)` is called per spoken chunk as soon as it exists."""
        t0 = time.perf_counter()
        heard = self.ears.hear(audio, hint=f"{OWNER}, carry")
        return self.respond(heard, t0, on_audio, cancel)

    def respond(self, heard: dict, t0: float, on_audio=None, cancel: threading.Event | None = None,
                reply: "Reply | None" = None) -> dict:
        """Answer something already transcribed. `t0` is when the owner stopped speaking.

        `on_audio(wav, rate, text)` is called per spoken chunk. `reply` is an answer that was
        started early, while the owner was still pausing; it must be for the same words."""
        out = {"heard": heard, "sentences": [], "first_audio_s": None}
        if not heard["text"]:
            out["reply"] = ""
            return out
        m = REMEMBER.match(heard["text"])
        if m:
            self.memory.remember((m.group(1) or m.group(2)).strip())
        early = reply is not None
        if reply is None:
            reply = Reply(self, heard, cancel)
        # Where the time to the first sound goes. `start_s` is negative when the answer was
        # started before the pause that ends the turn had run out.
        stages = {"started_early": early, "start_s": round(reply.t_start - t0, 3)}
        parts = []
        for sentence, wav, tts_s, ready_at in reply.chunks():
            if out["first_audio_s"] is None:
                out["first_audio_s"] = round(time.perf_counter() - t0, 3)
                stages["first_chunk_ready_s"] = round(ready_at - t0, 3)
                stages["first_chunk_tts_s"] = round(tts_s, 3)
                stages["first_chunk_chars"] = len(sentence)
            out["sentences"].append(
                {"text": sentence, "tts_s": round(tts_s, 3), "audio_s": round(len(wav) / self.mouth.rate, 2)}
            )
            parts.append(sentence)
            if on_audio:
                on_audio(wav, self.mouth.rate, sentence)
            if reply.cancel.is_set():
                break
        stages.update(reply.stats)
        if reply.error:
            out["error"] = reply.error
        out["stages"] = stages
        out["llm_first_sentence_s"] = reply.stats.get("first_clause_s")
        out["total_s"] = round(time.perf_counter() - t0, 3)
        out["reply"] = " ".join(parts)
        self.memory.add_turn("user", heard["text"])
        if parts:
            self.memory.add_turn("assistant", out["reply"])
        return out


class Reply:
    """An answer being made. The brain and the voice run ahead on their own thread; the caller
    takes each spoken chunk when it wants it. Nothing is remembered until `respond` uses it,
    so a reply started on a guess can be thrown away with `cancel.set()`."""

    def __init__(self, carry: Carry, heard: dict, cancel: threading.Event | None = None) -> None:
        self.text = heard["text"]
        self.cancel = cancel or threading.Event()
        self.stats: dict = {}
        self.error: str | None = None
        self.t_start = time.perf_counter()
        self._ready: "queue.Queue" = queue.Queue()
        self._thread = threading.Thread(target=self._make, args=(carry, heard), daemon=True)
        self._thread.start()

    def _make(self, carry: Carry, heard: dict) -> None:
        sentences = carry.brain.stream(carry.messages(heard["text"], heard["lang"]), self.cancel, self.stats)
        try:
            for sentence in sentences:
                self.stats.setdefault("first_clause_s", round(time.perf_counter() - self.t_start, 3))
                t = time.perf_counter()
                wav = carry.mouth.say(sentence, heard["lang"])
                if self.cancel.is_set():
                    break
                self._ready.put((sentence, wav, time.perf_counter() - t, time.perf_counter()))
        except Exception as e:  # the brain went away mid-answer; the turn ends with what was said
            self.error = repr(e)
        finally:
            sentences.close()  # frees the model's single slot straight away
            self._ready.put(None)

    def chunks(self):
        while True:
            item = self._ready.get()
            if item is None:
                return
            yield item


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
        result = carry.turn(load_wav_16k(Path(wav_path)), on_audio=lambda w, r, _text: chunks.append(w))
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


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--memory", default=str(MODELS / "memory" / "carry.sqlite"))
    sub = p.add_subparsers(dest="mode", required=True)
    f = sub.add_parser("file")
    f.add_argument("--in", dest="inputs", nargs="+", required=True)
    f.add_argument("--out", required=True)
    m = sub.add_parser("mic")
    m.add_argument("--log", default=None)
    r = sub.add_parser("rehearse")
    r.add_argument("--script", nargs="+", required=True, help="SECONDS=question.wav ...")
    r.add_argument("--leak", type=float, default=0.3, help="how much of carry's voice returns to the microphone")
    r.add_argument("--record", required=True, help="stereo wav of the room: left owner, right carry")
    r.add_argument("--log", default=None)
    args = p.parse_args()
    if args.mode == "file":
        return run_file(args)
    from live import run_live

    return run_live(args)


if __name__ == "__main__":
    sys.exit(main())
