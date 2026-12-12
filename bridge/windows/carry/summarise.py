"""Print what happened in a set of rehearsal runs: one line per turn with where the time went.

Usage: python summarise.py <rehearsal out dir> [--events]
"""
from __future__ import annotations

import glob
import json
import statistics
import sys


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    out_dir = sys.argv[1]
    show_events = "--events" in sys.argv
    firsts = []
    for path in sorted(glob.glob(f"{out_dir}/run-*.jsonl")):
        print(path.replace("\\", "/").rsplit("/", 1)[-1])
        for line in open(path, encoding="utf-8"):
            d = json.loads(line)
            if "events" in d:
                for e in d["events"]:
                    if show_events or e["event"] in ("owner interrupts", "early answer dropped"):
                        print("    ", e)
                continue
            s = d.get("stages", {})
            if d["first_audio_s"] is not None:
                firsts.append(d["first_audio_s"])
            print(f"  first sound {d['first_audio_s']} s"
                  f" | start {s.get('start_s')} first token {s.get('first_token_s')}"
                  f" first clause {s.get('first_clause_s')} ({s.get('first_chunk_chars')} chars)"
                  f" voice {s.get('first_chunk_tts_s')} | prompt {s.get('prompt_tokens')} tok {s.get('prompt_ms')} ms,"
                  f" {s.get('tokens_per_s')} tok/s"
                  + (" | interrupted" if d.get("interrupted") else "")
                  + (f" | ERROR {d['error']}" if d.get("error") else ""))
            print(f"      you: {d['heard']['text']}")
            print(f"      carry: {d.get('reply', '')}")
    if firsts:
        print(f"first sound over {len(firsts)} turns: min {min(firsts)} median {statistics.median(firsts)} max {max(firsts)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
