"""Turn a file-mode run (report.json) into one captioned video the owner can watch.

The wait between the end of each question and the first sound of the answer is kept at its
measured length, so the video shows the real pace of the conversation.
Usage: python make_preview.py <run dir with report.json> <out.mp4>
"""
import json
import subprocess
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

RATE = 44100


def ts(t: float) -> str:
    h, rem = divmod(t, 3600)
    m, s = divmod(rem, 60)
    return f"{int(h)}:{int(m):02d}:{s:05.2f}"


def main(run_dir: str, out_path: str) -> None:
    run = Path(run_dir)
    report = json.loads((run / "report.json").read_text(encoding="utf-8"))
    track, events, t = [], [], 0.6
    track.append(np.zeros(int(RATE * t), dtype=np.float32))
    for turn in report["turns"]:
        q, _ = sf.read(turn["input"], dtype="float32")
        q = q[int(RATE * 0.4): len(q) - int(RATE * 0.4)]  # drop the padding added for the recogniser
        events.append((t, t + len(q) / RATE, "You", turn["heard"]["text"]))
        track.append(q)
        t += len(q) / RATE
        wait = float(turn["first_audio_s"])
        events.append((t, t + wait, "Wait", f"{wait:.1f} s"))
        track.append(np.zeros(int(RATE * wait), dtype=np.float32))
        t += wait
        a, _ = sf.read(turn["reply_wav"], dtype="float32")
        events.append((t, t + len(a) / RATE, "Carry", turn["reply"]))
        track.append(a)
        t += len(a) / RATE + 0.9
        track.append(np.zeros(int(RATE * 0.9), dtype=np.float32))
    wav_path = run / "preview.wav"
    sf.write(str(wav_path), np.concatenate(track), RATE)

    head = (
        "[Script Info]\nScriptType: v4.00+\nPlayResX: 1280\nPlayResY: 720\nWrapStyle: 0\n\n"
        "[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, OutlineColour, BackColour, Bold, "
        "Alignment, MarginL, MarginR, MarginV, BorderStyle, Outline, Shadow\n"
        "Style: You,Malgun Gothic,44,&H00FFFFFF,&H00000000,&H00000000,0,7,90,90,150,1,0,0\n"
        "Style: Carry,Malgun Gothic,44,&H0066D9FF,&H00000000,&H00000000,1,7,90,90,330,1,0,0\n"
        "Style: Wait,Malgun Gothic,30,&H00999999,&H00000000,&H00000000,0,7,90,90,280,1,0,0\n"
        "Style: Tag,Malgun Gothic,26,&H00999999,&H00000000,&H00000000,0,7,90,90,60,1,0,0\n\n"
        "[Events]\nFormat: Layer, Start, End, Style, Text\n"
    )
    lines = [f"Dialogue: 0,{ts(0)},{ts(t)},Tag,carry sample 01 · questions are a synthetic voice · everything runs on this PC"]
    for i in range(0, len(events), 3):
        (qs, qe, _, qtext), (ws, we, _, wtext), (as_, ae, _, atext) = events[i:i + 3]
        end = ae + 0.8
        lines.append(f"Dialogue: 0,{ts(qs)},{ts(end)},You,{qtext}")
        lines.append(f"Dialogue: 0,{ts(ws)},{ts(we)},Wait,thinking…")
        lines.append(f"Dialogue: 0,{ts(we)},{ts(end)},Wait,first sound after {wtext}")
        lines.append(f"Dialogue: 0,{ts(as_)},{ts(end)},Carry,{atext}")
    ass_path = run / "preview.ass"
    ass_path.write_text(head + "\n".join(lines) + "\n", encoding="utf-8")

    subprocess.run(
        ["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", f"color=c=0x101418:s=1280x720:r=25:d={t:.2f}",
         "-i", wav_path.name, "-vf", "ass=preview.ass", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "23",
         "-c:a", "aac", "-b:a", "128k", "-shortest", str(Path(out_path).resolve())],
        check=True, cwd=str(run),
    )
    print(out_path, f"{t:.1f} s")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
