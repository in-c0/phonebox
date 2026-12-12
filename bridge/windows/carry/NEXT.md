# carry (Windows brain) — state and next step

Written 12/12/2026 ~20:10 Sydney (+11:00), just before a PC restart. Session projects-0f (63c03d7a).
Branch `claude/carry-windows-brain` in `D:/Projects/phonebox-carry`. No PR yet.

## To resume after the restart
1. Start the brain (GPU allowed until 22:43 Sydney on 12/12; after that CPU only, add `--device none`):
   `D:/Models/llama.cpp-b12484-cuda12/llama-server.exe -m D:/Models/gguf/Qwen2.5-7B-Instruct-Q4_K_M.gguf -ngl 99 -t 6 -c 4096 --parallel 1 --host 127.0.0.1 --port 8791`
   (the non-cuda12 build crashes with a CUDA PTX error on this driver).
2. Python env: `E:/venvs/carry` (faster-whisper, sherpa-onnx, supertonic, livekit, sounddevice). Models: `D:/Models/carry`.
3. Rehearse: `bash rehearse.sh D:/Projects/carry/sample-01/in D:/Projects/carry/rehearsal-aec 4`.

## What works (evidence: SYNTHETIC — TTS questions, simulated room, linear echo)
- File mode: 4 turns, Korean first sound 1.4–3.2 s after the question ends; memory recall across turns; sample video sent to Ji (`D:/Projects/carry/sample-01/carry-sample-01.mp4`).
- Live loop in the rehearsal room, 4 runs: every turn heard, barge-in stops carry 200 ms after the owner starts, no self-interruption with WebRTC echo cancellation on.

## Known problems
- First sound varies 1.5–7.3 s between identical runs. Cause not yet isolated (suspect: CPU/GPU contention with the SHOWHAUS session, or TTS of a long first sentence). Log per-stage times in the live loop and find it.
- The first word or two of an interrupting sentence is lost ("날짜가 언제라고 했지?" for "내 이사 날짜가…"): the canceller suppresses double-talk before carry stops.
- This PC's microphone delivers digital silence (RMS 0.00001), so nothing was tested on a real microphone. A VoiceMeeter install is in progress; re-check `sd.query_devices()` after it.
- English goes through Whisper small on CPU: 5–9 s. Live loop is Korean only.
- Answers from Qwen2.5-7B are bland; a Han-character ban grammar stops its drift into Chinese.

## Next
1. Per-stage timing in the live loop; fix the latency variance; start the LLM on the partial transcript during the pause.
2. Semantic turn detection (Pipecat Smart Turn v3) in place of the fixed 0.7 s pause.
3. Wake by name + the ±3 s check, sleep/wake sounds, "이렇게요?" settings by voice (Ji's spec, CVF #1195).
4. Real microphone test once one delivers sound, then open the PR with /slop-gate.
