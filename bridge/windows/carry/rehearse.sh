#!/usr/bin/env bash
# Rehearse the same three-turn conversation N times and print one line per turn.
# Usage: rehearse.sh <questions dir> <out dir> [runs=3]   (extra env, e.g. CARRY_AEC=0, is passed through)
set -u
IN="$1"; OUT="$2"; RUNS="${3:-3}"
HERE="$(cd "$(dirname "$0")" && pwd)"
PY="${CARRY_PY:-E:/venvs/carry/Scripts/python}"
export PYTHONUTF8=1 PYTHONUNBUFFERED=1
mkdir -p "$OUT"
for n in $(seq 1 "$RUNS"); do
  rm -f "$OUT/memory-$n.sqlite"
  "$PY" "$HERE/carry.py" --memory "$OUT/memory-$n.sqlite" rehearse \
    --script "1=$IN/q01-ko.wav" "14=$IN/q02-ko.wav" "27=$IN/q04-ko.wav" \
    --record "$OUT/room-$n.wav" --log "$OUT/run-$n.jsonl" 2>&1 \
    | grep -E "^you|^carry|^stages|interrupts|early"
  echo "--- run $n"
done
