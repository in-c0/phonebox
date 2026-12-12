"""Synthesise spoken test questions so a turn can be measured without a person or a speaker.

These are SYNTHETIC inputs (a TTS voice, clean audio). They prove the pipeline runs and give
stage timings; they say nothing about a real voice in a real room.
"""
import os
import sys
from pathlib import Path

MODELS = Path(os.environ.get("CARRY_MODELS", "D:/Models/carry"))
os.environ.setdefault("HF_HOME", str(MODELS / "hf"))
os.environ.setdefault("SUPERTONIC_CACHE_DIR", str(MODELS / "supertonic"))

import numpy as np  # noqa: E402
import soundfile as sf  # noqa: E402
from supertonic import TTS  # noqa: E402

QUESTIONS = [
    ("ko", "내 이사 날짜는 십일월 중순이야, 기억해 줘."),
    ("ko", "오늘 저녁에 삼십 분만 쓸 수 있는데, 운동이랑 공부 중에 뭘 먼저 하는 게 좋을까?"),
    ("en", "Give me a one sentence pep talk before my interview."),
    ("ko", "내 이사 날짜가 언제라고 했지?"),
]


def main(out: str) -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    out_dir = Path(out)
    out_dir.mkdir(parents=True, exist_ok=True)
    tts = TTS()
    style = tts.get_voice_style("F1")
    for i, (lang, text) in enumerate(QUESTIONS, 1):
        wav, _ = tts.synthesize(text, voice_style=style, lang=lang)
        wav = np.asarray(wav, dtype=np.float32).reshape(-1)
        pad = np.zeros(int(44100 * 0.4), dtype=np.float32)
        sf.write(str(out_dir / f"q{i:02d}-{lang}.wav"), np.concatenate([pad, wav, pad]), 44100)
        print(f"q{i:02d}-{lang}.wav  {text}")


if __name__ == "__main__":
    main(sys.argv[1])
