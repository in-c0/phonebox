"""Speaker-to-microphone test of the live loop, with nobody in the room.

Plays recorded questions through the speakers while `carry.py mic` is running, so the real
microphone, the room and carry's own voice coming back (echo) are all in the test. It plays
sound. Start `carry.py mic --log <file>` first, then run this with the question files.

The third question is played while carry is still answering the second, to test that
speaking over carry stops it.
Usage: python loopback_test.py q1.wav q2.wav q3.wav [--device N]
"""
import sys
import time

import sounddevice as sd
import soundfile as sf


def main() -> None:
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    device = int(sys.argv[sys.argv.index("--device") + 1]) if "--device" in sys.argv else None
    waits = [14.0, 3.5, 14.0, 14.0]  # after q2 only 3.5 s pass, so q3 interrupts the answer
    for path, wait in zip(args, waits):
        audio, rate = sf.read(path, dtype="float32")
        print("playing", path, flush=True)
        sd.play(audio, rate, device=device)
        sd.wait()
        time.sleep(wait)


if __name__ == "__main__":
    main()
