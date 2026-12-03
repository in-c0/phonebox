#!/bin/bash
# Fetches and builds what the journey replay needs into $JOURNEY_CACHE (default ~/.cache/ambient-journey):
# the phone's Vosk model, Whisper model and Silero VAD model, whisper.cpp at the commit the app pins, and vadprobs.
# Prints the env lines the runner reads. Safe to re-run.
set -euo pipefail
C="${JOURNEY_CACHE:-$HOME/.cache/ambient-journey}"; mkdir -p "$C"; HERE="$(cd "$(dirname "$0")" && pwd)"
PIN=$(grep -o 'GIT_TAG [0-9a-f]*' "$HERE/../../ambient/src/main/cpp/CMakeLists.txt" | cut -d' ' -f2)
if [ ! -f "$C/vosk-model-small-ko-0.22/am/final.mdl" ]; then
  curl -sfL -o "$C/vosk.zip" https://alphacephei.com/vosk/models/vosk-model-small-ko-0.22.zip && (cd "$C" && unzip -q -o vosk.zip && rm vosk.zip)
fi
[ -f "$C/base.bin" ] || curl -sfL -o "$C/base.bin" https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin
[ -f "$C/vad.bin" ] || curl -sfL -o "$C/vad.bin" https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin
W="$C/whisper.cpp"
if [ ! -x "$W/build/bin/whisper-cli" ] || [ "$(git -C "$W" rev-parse HEAD 2>/dev/null)" != "$PIN" ]; then
  [ -d "$W/.git" ] || (cd /; git clone -q https://github.com/ggml-org/whisper.cpp "$W")
  git -C "$W" fetch -q origin && git -C "$W" checkout -q "$PIN"
  cmake -S "$W" -B "$W/build" -DCMAKE_BUILD_TYPE=Release -DWHISPER_BUILD_TESTS=OFF >/dev/null
  cmake --build "$W/build" -j2 --target whisper-cli >/dev/null
fi
B="$W/build/bin"
[ -x "$C/vadprobs" ] && [ "$C/vadprobs" -nt "$B/whisper-cli" ] || gcc -O2 "$HERE/../dictation/vadprobs.c" -I"$W/include" -I"$W/ggml/include" -L"$B" -lwhisper -lggml -lggml-base -Wl,-rpath,"$B" -o "$C/vadprobs"
echo "VOSK_MODEL=$C/vosk-model-small-ko-0.22"; echo "WHISPER_CLI=$B/whisper-cli"; echo "WHISPER_MODEL=$C/base.bin"; echo "VAD_PROBS=$C/vadprobs"; echo "VAD_MODEL=$C/vad.bin"
