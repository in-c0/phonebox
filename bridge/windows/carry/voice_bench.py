"""How long the voice takes to make a first chunk, by thread count and diffusion steps.

The time to the first sound is mostly this number, so measure it on the machine as it is
(other work running or not) before choosing CARRY_THREADS / CARRY_VOICE_STEPS.

Usage: python voice_bench.py [threads ...]     default: 2 4 6 8
"""
from __future__ import annotations

import os
import statistics
import sys
import time
from pathlib import Path

MODELS = Path(os.environ.get("CARRY_MODELS", "D:/Models/carry"))
os.environ.setdefault("HF_HOME", str(MODELS / "hf"))
os.environ.setdefault("SUPERTONIC_CACHE_DIR", str(MODELS / "supertonic"))

LINES = ["11월 중순입니다.", "운동을 먼저 하는 것이 좋을 수 있습니다.", "좋아, 이사 날짜는 11월 중순이라고 기억해두겠습니다."]


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    from supertonic import TTS

    print(f"logical CPUs: {os.cpu_count()}")
    for threads in [int(a) for a in sys.argv[1:]] or [2, 4, 6, 8]:
        tts = TTS(intra_op_num_threads=threads)
        style = tts.get_voice_style("M1")
        tts.synthesize("안녕하세요.", voice_style=style, lang="ko", total_steps=5)  # warm up
        for steps in (5, 3, 2):
            row = []
            for line in LINES:
                times = []
                for _ in range(3):
                    t = time.perf_counter()
                    wav, _ = tts.synthesize(line, voice_style=style, lang="ko", total_steps=steps)
                    times.append(time.perf_counter() - t)
                row.append(f"{len(line)} chars {statistics.median(times):.2f} s (max {max(times):.2f})")
            print(f"threads {threads} steps {steps}: " + " | ".join(row), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
