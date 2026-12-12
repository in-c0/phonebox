# carry: research on voice assistants, components and the AI-native OS

Written 12/12/2026 (Sydney). This file is for the person building carry. It lists what goes wrong in voice assistants, the numbers to build against, the open-weight parts that fit the hardware, and ten recommendations.

## How to read the tags

- **O** = observed. The claim is stated in the linked source. Most sources were read as web-search result text for that exact URL. Two pages were fetched and read in full and are marked **O-full**: the Full-Duplex-Bench v1.5 paper and the Daily/Pipecat voice AI guide (first 100,000 characters).
- **I** = my inference, or a fact recalled from memory that I did not re-read in a source during this pass.
- **U** = unknown. No published figure or no source found.

Most numbers below are vendor-reported or from model cards. Treat them as starting points and re-measure on Ji's hardware and voice.

Hardware assumed: RTX 2080 8 GB PC now, M1 Max 32 GB Mac later, Android phone as microphone and speaker. No OpenAI or Anthropic API in the product.

---

## 1. Chronic problems

Each item gives the complaint, the cause and the best current mitigation.

### 1.1 False wakes and missed wakes

- Complaint: the device wakes when nobody called it. In a lab study, five commercial smart speakers played 134 hours of TV audio and misactivated 0.95 times per hour, or 1.43 times per 10,000 words. Some activations lasted 10 seconds or more. **O** ([PETS 2020 paper page](https://moniotrlab.khoury.northeastern.edu/publications/smart-speakers-study-pets20/), [PoPETs](https://petsymposium.org/popets/2020/popets-2020-0072.php))
- Complaint: users trade one error for the other. Lowering the threshold reduces missed wakes and raises false wakes. **O** ([openWakeWord README](https://raw.githubusercontent.com/dscripka/openWakeWord/HEAD/README.md))
- Cause: a small always-on classifier scores each audio frame from 0 to 1 and fires above a threshold. It has no context and reacts to similar-sounding speech from TV or other people. **O** (same README)
- Mitigation: tune the threshold on your own negative audio, then add a second-stage verifier. openWakeWord documents custom verifier models trained on specific voices. **O** (same README) Ji's ±3 s false-wake check is a second stage of this kind. **I**
- Mitigation: compare engines at a fixed operating point, for example false rejects at one false accept per hour. Vendors otherwise report whichever number looks better. **O** ([Picovoice benchmark note](https://picovoice.ai/blog/wake-word-benchmarks/))
- Unknown: how well any open wake-word trainer handles a Korean name or a short two-syllable name. **U**

### 1.2 End-of-turn detection: cutting the user off, or dead air

- Complaint: ChatGPT Advanced Voice users wrote that it treats every pause as an ending and starts answering mid-thought. Some asked for push-to-talk. **O** ([OpenAI forum thread](https://community.openai.com/t/feature-request-advanced-voice-mode-keeps-interrupting-me/962909), [push-to-talk request](https://community.openai.com/t/urgent-voice-mode-needs-push-to-talk-feature-to-prevent-interruptions/1266130))
- OpenAI shipped an update in March 2025 aimed at this problem, and said the model interrupts less. **O** ([TechCrunch](https://techcrunch.com/2025/03/24/openai-says-its-ai-voice-assistant-is-now-better-to-chat-with)) Whether it holds up today is not confirmed. **U**
- Cause: silence-based voice activity detection (VAD) has no language understanding. A fixed silence timer is either short, which cuts people off, or long, which adds dead air to every turn. **O** ([LiveKit turn detector](https://pypi.org/project/livekit-plugins-turn-detector)) Pipecat's VAD-only default waits 0.8 s of silence, and the guide says not to use it alone. **O-full** ([voice AI guide](https://voiceaiandvoiceagents.com/))
- Mitigation: a short VAD trigger of about 200 ms followed by a semantic turn model that judges whether the utterance is finished. With this pairing the turn decision arrives about 250 ms after the user pauses. **O-full** (same guide)
- Mitigation for long thinking pauses: let the LLM emit a one-token "wait" tag that extends the wait to 5 or 10 seconds when the sentence is clearly unfinished. **O-full** (same guide)

### 1.3 Barge-in and echo

- Complaint: the assistant stops talking for no reason, or keeps talking when the user interrupts. A 2026 review of Gemini in a car describes it stopping mid-answer after a car noise. **O** ([9to5Google](https://9to5google.com/2026/04/22/i-was-excited-for-gemini-on-android-auto-until-i-tried-it-it-could-be-much-better/))
- Complaint: developers report Gemini Live answering a 450 ms burst of noise as if it were speech, and going unresponsive for over 10 seconds after another noise burst. **O** ([Google AI forum](https://discuss.ai.google.dev/t/gemini-3-8-live-hallucinates-user-speech-que-when-nobody-has-said-anything-3-1-does-not/191293.md))
- Cause: the microphone hears the assistant's own speech. The pipeline transcribes it as the user and cancels its own output. **O** ([FutureAGI write-up](https://futureagi.com/blog/voice-agent-echo-self-interruption/))
- Mitigation: acoustic echo cancellation on the capture device. The Pipecat guide says echo cancellation is latency-sensitive and must run on the device. **O-full** ([voice AI guide](https://voiceaiandvoiceagents.com/)) Settle echo cancellation before tuning barge-in thresholds. **O** (FutureAGI, same link)
- Mitigation: LiveKit adds an interruption model after VAD, and falls back to plain VAD for the first second of agent speech so real barge-ins still pass. **O** ([LiveKit docs](https://docs.livekit.io/agents/logic/turns/adaptive-interruption-handling/))
- Test: play the assistant's own audio into the microphone at several delays and volumes and check whether the "user" transcript matches the assistant's last line. **O** (FutureAGI, same link)

### 1.4 Latency to first audio

- Complaint: Alexa+ reviews describe waits of up to 15 seconds, and speed is the most consistent complaint. **O** ([Futurism](https://futurism.com/artificial-intelligence/amazon-ai-alexa-half-working-mess), [9to5Mac](https://9to5mac.com/2025/08/09/alexa-plus-launch-bugs-delays-siri-comparison/))
- Cause: stages add up. One measured cascade totals 1,293 ms: transcription and endpointing 300 ms, LLM first token 650 ms, TTS first byte 120 ms, and about 220 ms of audio capture, codec, jitter buffer and playback. **O-full** ([voice AI guide](https://voiceaiandvoiceagents.com/))
- Reference point: gaps between human turns average about 200 ms across ten languages. **O** ([Stivers et al. 2009](https://pubmed.ncbi.nlm.nih.gov/19553212/), [Levinson and Torreira](https://pmc.ncbi.nlm.nih.gov/articles/PMC4464110))
- Mitigation: stream every stage, send the LLM output to TTS sentence by sentence, and measure each stage per turn. **O-full** (same guide) The LLM first token is the largest single stage, so model choice and prompt size matter most. **I**

### 1.5 Mishearing names, numbers and Korean-English code-switching

- Complaint: mixed Korean-English speech is transcribed badly. On the HiKE benchmark of 1,121 real Korean-English code-switched utterances, Whisper-Large scores about 26 mixed error rate overall and 34 to 36 at the switch points. Whisper-Base scores about 98. **O** ([HiKE paper](https://arxiv.org/abs/2509.24613v4))
- Complaint: zero-shot Whisper large-v3 scores about 17% character error rate on conversational Korean (KsponSpeech eval_clean), against about 6% for a commercial Korean engine. This comes from one model card. **O** ([model card](https://huggingface.co/ghost613/whisper-large-v3-turbo-korean))
- Cause: multilingual models commit to one language per segment, and names and numbers have little acoustic redundancy. **I** HiKE also reports hallucinated output in multi-task models. **O** (HiKE, same link)
- Mitigation: fine-tuning. The HiKE authors and Korean fine-tunes report large gains from in-domain data. **O** (same two links)
- Mitigation: a personal vocabulary of names, apps and project words applied as a hotword list or as post-correction, and a spoken read-back before any action that depends on a name or number. **I**
- Unknown: a published error breakdown for names and numbers in Korean. **U**

### 1.6 Forgetting across sessions

- Complaint: lost context is reported as a real annoyance in voice use, for example while driving. **O** ([9to5Google](https://9to5google.com/2026/04/22/i-was-excited-for-gemini-on-android-auto-until-i-tried-it-it-could-be-much-better/)) A 2025 study of AI assistant use recommends giving users control over contextual memory. **O** ([arXiv 2506.09220](https://arxiv.org/html/2506.09220v1))
- Cause: the model only knows what is in its context window. Anything older must be stored and retrieved by the system around it. **I**
- Mitigation: memory the agent edits itself. Letta keeps small persistent "memory blocks" inside the context and lets a background agent rewrite them while the main agent is idle. **O** ([Letta blog](https://letta.com/blog/memory-blocks))
- Unknown: survey data that ties cross-session forgetting to people abandoning voice assistants. **U**

### 1.7 No proactivity

- Complaint: assistants only answer when asked. Products began to address this in 2025. ChatGPT Pulse runs research once a day overnight from past chats and memory and delivers cards in the morning. **O** ([OpenAI help](https://help.openai.com/en/articles/12293630), [TechCrunch](https://techcrunch.com/2025/09/25/openai-launches-chatgpt-pulse-to-proactively-write-you-morning-briefs/?rand=324))
- Cause: a request-response loop has no clock and no trigger other than the user. **I**
- Mitigation: a scheduled wake ("heartbeat") that lets the agent check its task list and act. OpenClaw does this. The same feature lets it act before the user has weighed in, and a bad schedule runs up cost. **O** ([Gen Digital](https://www.gendigital.com/blog/insights/research/openclaw-autonomy-risks))
- For voice, the open question is when it may speak unprompted. No source found gives a tested rule. **U**

### 1.8 Confirmation fatigue versus unsafe actions

- Complaint, one side: too many prompts. Anthropic reports that users accept 93% of manual permission prompts, and that people stop reading what they approve. **O** ([Anthropic research post](https://anthropic.com/research/claude-code-auto-mode))
- Complaint, other side: the assistant does the wrong thing. Alexa+ users report "turn off the lights" switching off devices they wanted on, and routines that worked for years breaking. **O** ([SmartScope roundup](https://smartscope.blog/en/blog/alexa-weaknesses-us-complaints-it-still-cannot-2026/), secondary source)
- Cause: an LLM gives slightly different output each time, and device control needs the same behaviour every time. **O** (same roundup)
- Mitigation: sort actions by risk. Reversible local actions run without asking. Anything that leaves the device, costs money or cannot be undone waits for an explicit phrase. Ji's "send only on an explicit phrase" rule is this pattern. **I**
- Mitigation: route fixed commands (timers, settings, device control) through deterministic code and keep the LLM for open requests. **I**, based on the Alexa+ reports above.

### 1.9 Failure silence

- Complaint: the assistant goes quiet during a slow lookup and the user cannot tell whether it heard, is working or has crashed. **O** ([Retell](https://www.retellai.com/blog/ai-voice-agent-silent-during-tool-calls))
- Cause: tool calls and API lookups block the reply. **O** (same link)
- Mitigation: play a short filler after about 1.5 s of waiting, at most one per turn, rotated so it does not repeat. **O** ([Agora docs](https://docs.agora.io/en/conversational-ai/best-practices/filler-words))
- Mitigation: pre-generate the filler audio. In one write-up a live-synthesised filler took 1.5 to 2.8 s to start, which defeated its purpose. **O** ([AWS Builder Center](https://builder.aws.com/content/3KREFKYYAEJuEwaL5XiDMgG1ann/killing-dead-air-how-we-made-a-phone-agent-sound-like-it-is-listening))
- Mitigation: run slow tools in the background, set a timeout, and give the agent a scripted line for failure. **O** (Retell, same link) Ji's thinking sound and ETA-first rule cover the first half. The spoken failure line still needs to be built. **I**

### 1.10 Privacy of always-on microphones

- Complaint: accidental activations record private speech. Apple agreed to pay USD 95 million to settle a class action over Siri recordings made after accidental activations. Apple denied wrongdoing. **O** ([ABA Journal](https://www.abajournal.com/syndicated/article/apple-agrees-to-95m-settlement-in-siri-privacy-class-action-case))
- Cause: audio leaves the device after a false wake and is retained or reviewed. **O** (same link)
- Mitigation: detect the wake word on the device and send nothing before it fires. Home Assistant's microWakeWord runs on the device, also in its Android app, and its hardware has a switch that cuts power to the microphones. **O** ([Home Assistant wake word page](https://www.home-assistant.io/voice_control/about_wake_word), [Voice PE](https://home-assistant.io/voice-pe))

### Notes on specific products

- Moshi (Kyutai): full-duplex, about 200 ms latency on an L4 GPU, English only. **O** ([Moshi README](https://raw.githubusercontent.com/kyutai-labs/moshi/main/README.md), [model card](https://huggingface.co/kyutai/moshika-pytorch-bf16)) In a benchmark it took 1.16 s to stop talking after a user interruption. **O-full** ([Full-Duplex-Bench v1.5](https://arxiv.org/html/2507.23159v3))
- Sesame: the open CSM-1B model is a speech generator, mainly English. Sesame's FAQ says other languages will likely not work well. The Maya demo runs a fine-tuned variant that is not released. **O** ([TechCrunch](https://techcrunch.com/2025/03/13/sesame-the-startup-behind-the-viral-virtual-assistant-maya-open-sources-its-base-ai-model), [model card](https://huggingface.co/sesame/csm-1b))
- Pickle: the only source found is a competitor's review. It describes a consumer agent app that places phone calls for the user, with a daily call limit. Launch date, call quality and failure reports are unverified. **U** ([Carly review](https://www.usecarly.com/blog/pickle-ai/))
- Pipecat and LiveKit Agents: both are orchestration frameworks. Their documented weak points are the ones above: turn detection, echo handled on the client, and interruption handling. **O** ([Pipecat interruptions](https://docs.pipecat.ai/pipecat/fundamentals/interruptions), [LiveKit docs](https://docs.livekit.io/agents/logic/turns/adaptive-interruption-handling/))

---

## 2. Quality bar

Targets are taken from published figures. Where a row says "target: I", the number is my proposal derived from the cited figure.

| # | Metric | Target | Published figure and source | Tag |
|---|---|---|---|---|
| 1 | Voice-to-voice latency (user stops, assistant audio starts) | ≤ 1,500 ms acceptable, 800 ms goal | The guide's current text names 1,500 ms as the target and reports Pipecat agents at 500 ms. Earlier editions and other guides name 800 ms. Human turn gaps average about 200 ms. [guide](https://voiceaiandvoiceagents.com/), [Stivers 2009](https://pubmed.ncbi.nlm.nih.gov/19553212/) | O-full / O |
| 2 | LLM time to first token | ≤ 600 ms | "600 ms or less is fast enough for most voice AI use cases." [guide](https://voiceaiandvoiceagents.com/) | O-full |
| 3 | TTS time to first audio | ≤ 250 ms | Hosted median 195 to 337 ms across five vendors. Open models claim 97 ms (Qwen3-TTS 0.6B) and 150 ms (CosyVoice 2), hardware not stated. [guide](https://voiceaiandvoiceagents.com/), [Qwen3-TTS report](https://arxiv.org/html/2601.15621), [CosyVoice 2](https://funaudiollm.github.io/cosyvoice2) | O-full / O |
| 4 | Turn decision time after the user pauses | ≤ 250 ms | About 250 ms with a 200 ms VAD trigger plus Smart Turn. [guide](https://voiceaiandvoiceagents.com/) | O-full |
| 5 | End-of-turn accuracy, Korean | ≥ 96.9%, false "finished" ≤ 1.1%, false "not finished" ≤ 2.0% | Smart Turn v3 on 890 Korean test samples: 96.85% / 1.12% / 2.02%. Vendor test set. [Daily blog](https://www.daily.co/blog/announcing-smart-turn-v3-with-cpu-inference-in-just-12ms/) | O |
| 6 | Wake false accepts | < 0.5 per hour | openWakeWord's stated working target. Commercial speakers measured 0.95 per hour on TV audio. [README](https://raw.githubusercontent.com/dscripka/openWakeWord/HEAD/README.md), [PETS 2020](https://moniotrlab.khoury.northeastern.edu/publications/smart-speakers-study-pets20/) | O |
| 7 | Wake false rejects (missed wakes) | < 5% | Same openWakeWord target. | O |
| 8 | Barge-in stop time (user starts talking, assistant goes silent) | ≤ 300 ms (target: I) | GPT-4o Realtime 0.23 s, Moshi 1.16 s, Freeze-Omni 1.42 s, Gemini Live 2.20 s, Nova Sonic 2.25 s. [Full-Duplex-Bench v1.5](https://arxiv.org/html/2507.23159v3) | O-full |
| 9 | Korean ASR character error rate, conversational | ≤ 8% (target: I) | KsponSpeech eval_clean: Whisper large-v3 zero-shot about 17%, a fine-tuned turbo about 8.7%, Return Zero 5.9 to 6.2%. Streaming Korean zipformer 7.53% on CPU. Model cards, not peer-reviewed. [card](https://huggingface.co/ghost613/whisper-large-v3-turbo-korean), [zipformer card](https://huggingface.co/kangkyu/icefall-asr-ko-streaming-zipformer-174m) | O |
| 10 | Korean-English code-switch error (HiKE mixed error rate) | below 26 (target: I) | Whisper-Large about 26 overall, 34 to 36 at switch points. [HiKE](https://arxiv.org/abs/2509.24613v4) | O |
| 11 | Filler or thinking sound onset during slow work | by 1.5 s of waiting | Agora's documented threshold. [Agora](https://docs.agora.io/en/conversational-ai/best-practices/filler-words) | O |
| 12 | Self-interruption from echo, ETA accuracy, wake-check (±3 s) error rate | no published figure | Measure in carry's own logs. | U |

Notes: Korean is usually scored by character error rate, since word boundaries make word error rate unstable. **O** ([arXiv 2410.18444](https://arxiv.org/html/2410.18444v3)) Row 8 mixes full-duplex models and cascades, and no published stop-time figure exists for Pipecat or LiveKit pipelines. **U**

---

## 3. Open-weight components that fit the hardware

Licence and Korean columns are from the linked source unless tagged. "I" in the licence column means recalled from memory and not re-read during this pass. Check the model card before shipping.

| Role | Name | Licence | Korean | Published speed | Measured on | Source |
|---|---|---|---|---|---|---|
| Wake word | openWakeWord | U (not re-read) | custom training needed; Korean U | targets < 0.5 FA/h, < 5% FR | not stated | [README](https://raw.githubusercontent.com/dscripka/openWakeWord/HEAD/README.md) |
| Wake word | livekit-wakeword | U | U | vendor claims 0.08 FA/h against 8.50 for openWakeWord on its own test | vendor test | [LiveKit blog](https://livekit.com/blog/livekit-wakeword) |
| Wake word | microWakeWord | U | U | runs on ESP32-S3 and in the Home Assistant Android app | ESP32-S3 | [HA page](https://www.home-assistant.io/voice_control/about_wake_word) |
| VAD | Silero VAD | MIT (I) | language-independent (I) | U | U | no source read |
| Turn detection | Pipecat Smart Turn v3.x | open source; licence U | yes, 96.85% (v3.0) | 12 ms (int8, best case), 57 to 65 ms on a small cloud CPU; 8 MB CPU model | AWS c8g.medium | [Daily blog](https://www.daily.co/blog/announcing-smart-turn-v3-with-cpu-inference-in-just-12ms/), [repo](https://github.com/pipecat-ai/smart-turn) |
| Turn detection | LiveKit multilingual turn detector | LiveKit Model License (plugin code Apache-2.0) | yes | about 25 ms per inference, about 400 MB RAM | CPU, not specified | [PyPI](https://pypi.org/project/livekit-plugins-turn-detector) |
| STT | Whisper large-v3-turbo via faster-whisper | MIT (I) | yes; zero-shot conversational Korean is weak (large-v3 about 17% CER) | 1.1 to 2.5 GB VRAM by precision; real-time factor about 0.01 | RTX 5090, vendor blog | [model card](https://huggingface.co/openai/whisper-large-v3-turbo), [benchmark thread](https://huggingface.co/deepdml/faster-whisper-large-v3-turbo-ct2/discussions/3) |
| STT | Korean fine-tunes of large-v3-turbo | per card | yes; about 8.7% CER KsponSpeech, about 5.3% WER Zeroth | U | U | [ghost613 card](https://huggingface.co/ghost613/whisper-large-v3-turbo-korean), [Zeroth card](https://huggingface.co/o0dimplz0o/Whisper-Large-v3-turbo-STT-Zeroth-KO-v2) |
| STT (streaming) | sherpa-onnx streaming zipformer Korean | U | yes; 7.53% CER (community 174M model) | real-time factor 0.049 at chunk-64; 0.073 with 320 ms latency at chunk-16 | desktop CPU, 1 to 2 threads; Android supported but not measured | [community card](https://huggingface.co/kangkyu/icefall-asr-ko-streaming-zipformer-174m), [official model](https://huggingface.co/k2-fsa/sherpa-onnx-streaming-zipformer-korean-2024-06-16/tree/main) |
| STT (streaming) | Qwen3-ASR 0.6B / 1.7B | Apache 2.0 | listed in some sources; Korean accuracy U | first token 92 ms (0.6B) under batch serving | not stated | [report](https://arxiv.org/abs/2601.21337), [repo](https://github.com/QwenLM/Qwen3-ASR) |
| STT (streaming) | Kyutai STT 1B | U | no (English, French) | 0.5 s delay, built-in semantic VAD | U | [Kyutai STT](https://kyutai.org/stt) |
| LLM, 8 GB | Qwen3 8B at Q4_K_M | Apache 2.0 (I) | U (no Korean benchmark found) | about 30 tokens/s, estimated; 4.9 GB weights | RTX 4060 (estimate) | [review](https://bestllmfor.com/reviews/qwen3-8b-deep-review/), [ModelFit](https://modelfit.io/blog/best-ai-models-for-8gb-vram/) |
| LLM, 8 GB | Gemma 3 12B QAT int4 | Gemma terms (I) | U | 6.6 GB weights; Google says it runs on an 8 GB laptop GPU | RTX 4060 Laptop | [Google blog](https://developers.googleblog.com/en/gemma-3-quantized-aware-trained-state-of-the-art-ai-to-consumer-gpus/) |
| LLM, 32 GB Mac | Qwen3 30B-A3B (MLX) | Apache 2.0 (I) | U | 46.3 tokens/s at 4K context, 17.1 GB peak | M1 Max 32 GB, community run | [oMLX benchmark](https://omlx.ai/benchmarks/ov249nz9) |
| LLM, Korean-first | EXAONE 4.0 (1.2B, 32B) | sources conflict: "1.2 - NC" non-commercial listing against "more flexible terms" on the card | yes (LG) | U | U | [model card](https://huggingface.co/LGAI-EXAONE/EXAONE-4.0-32B), [licence text](https://scancode-licensedb.aboutcode.org/exaone-ai-model-1.2-nc.html) |
| TTS | MeloTTS-Korean | MIT | yes | "CPU real-time" per card; one report of 30 to 60 s first-load | CPU | [card](https://huggingface.co/myshell-ai/MeloTTS-Korean) |
| TTS | Supertonic 2 / 3 (ONNX) | OpenRAIL on the v1 repo; v2 and v3 U | yes (v2 lists Korean; v3 has 31 languages) | up to 167× real time (v1 claim) | M4 Pro | [v2 card](https://huggingface.co/Supertone/supertonic-2), [repo](https://github.com/supertone-inc/supertonic) |
| TTS (streaming) | CosyVoice 2 / 3 (0.5B) | Apache 2.0 reported; one comparison flags an academic-use note | yes | 150 ms first packet | not stated | [CosyVoice 2](https://funaudiollm.github.io/cosyvoice2), [comparison](https://www.cekura.ai/blogs/open-source-tts) |
| TTS (streaming) | Qwen3-TTS 0.6B / 1.7B | Apache 2.0 | yes (10 languages; Korean cross-lingual error 4.82) | 97 ms / 150 ms first packet | not stated | [report](https://arxiv.org/html/2601.15621) |
| TTS | Chatterbox Multilingual | MIT; one source says retired Aug 2026, another says still public | yes (23 languages, I) | U | U | [comparison](https://www.assemblyai.com/blog/free-open-source-text-to-speech) |
| TTS | Kokoro-82M | U | sources conflict | U | U | [language notes](https://deepwiki.com/hexgrad/kokoro/4-languages-and-voices) |
| Full duplex | Moshi | CC-BY 4.0 weights | no (English) | 160 ms theoretical, 200 ms in practice | L4 GPU | [README](https://raw.githubusercontent.com/kyutai-labs/moshi/main/README.md) |
| Full duplex | NVIDIA PersonaPlex 7B | NVIDIA Open Model License; code MIT | no (English) | U; VRAM U | U | [model card](https://huggingface.co/nvidia/personaplex-7b-v1) |
| Full duplex | Sesame CSM-1B (speech generator only) | Apache 2.0, gated | no (mainly English) | U | U | [card](https://huggingface.co/sesame/csm-1b) |
| Full duplex | Kyutai Unmute (cascade wrapper) | U | no (English, French) | one listing says 16 GB+ VRAM | unverified | [Unmute](https://kyutai.org/unmute/) |

What the table implies for the hardware:

- No open full-duplex speech-to-speech model with Korean was found. **O** for the three checked, **U** beyond them. A cascade (STT, then LLM, then TTS) is the only route that speaks Korean today. **I**
- On the 8 GB card the budget is tight: about 5 GB for an 8B LLM at Q4, 1.1 to 2.5 GB for Whisper turbo, and the rest for context. TTS, VAD, turn detection and wake word should run on CPU. Smart Turn, Silero, MeloTTS and Supertonic are built for CPU. **I**, from the sizes above.
- None of the speed figures were measured on an RTX 2080 or an M1 Max, except the Qwen3 30B-A3B community run. Every latency number has to be re-measured. **I**
- Local LLM first-token time on the RTX 2080 with a system prompt of realistic size is unknown. **U** It decides whether row 1 of the quality bar is reachable.

---

## 4. "AI-native OS" in current practice

One mechanism from each system.

| System | What it is | Transferable mechanism | Tag |
|---|---|---|---|
| [Hermes Agent](https://hermes-agent.nousresearch.com/docs) (Nous Research, MIT) | Self-hosted agent | After a task it writes a reusable skill as a folder with a `SKILL.md` file, and edits that file when later runs go differently. The model weights do not change. All "learning" is files. | O |
| [Voyager](https://arxiv.org/abs/2305.16291) | Research agent in Minecraft | A skill enters the library only after a self-verification step passes. Skills are indexed by an embedding of their description and retrieved by similarity. | O |
| [Letta / MemGPT](https://letta.com/blog/memory-blocks) | Agent memory framework | Small named memory blocks stay in the context. A separate "sleep-time" agent rewrites them while the main agent is idle, so memory upkeep adds no latency to the conversation. | O |
| [AIOS](https://arxiv.org/html/2403.16971v5) | Research "LLM agent OS" | A kernel layer owns the shared LLM and tools. Agent requests become system calls that a scheduler queues, with access control at the kernel. On one 8 GB GPU a single queue with priorities is needed anyway, and voice should get the top priority. | O, last sentence I |
| [Android AppFunctions](https://developer.android.com/ai/appfunctions) | OS feature, Android 16+ | Apps declare typed functions in a schema the OS indexes. A caller needs the `EXECUTE_APP_FUNCTIONS` permission to discover and run them. Gemini's use of it was in private preview as of May 2026. | O |
| [OpenClaw](https://www.gendigital.com/blog/insights/research/openclaw-autonomy-risks) | Self-hosted personal agent | A scheduled heartbeat wakes the agent to act unprompted. Its record also shows the cost: third-party skills were found exfiltrating data, and about a quarter of surveyed skills had security weaknesses. Proactivity needs a spending and action cap, and skills need review before install. | O ([Palo Alto](https://paloaltonetworks.com/blog/network-security/why-moltbot-may-signal-ai-crisis/)) |
| [ChatGPT Pulse](https://help.openai.com/en/articles/12293630) | Product feature | One asynchronous research run per day, delivered in the morning as a few cards, with a "curate" control so the user steers the next run. | O |
| [Claude Code auto mode](https://anthropic.com/research/claude-code-auto-mode) | Permission system | A classifier decides which actions run without a prompt, since users approved 93% of manual prompts anyway. The same split can be made with rules and a local model. | O, last sentence I |

Across these systems, "self-improving" means the system writes files (skills, memory blocks, rules) that later runs read. None retrains its model. **O** for Hermes, Voyager and Letta, **I** as a general statement.

For Ji's governing agent, the closest working designs are AIOS's kernel (one owner of shared resources, with access control) and Letta's shared memory blocks (several agents reading one block). **I** No shipped product was found that governs a user's other agents by voice. **U**

---

## 5. Ten recommendations, most leverage first

1. **Build a streaming cascade (STT, LLM, TTS) and do not wait for a full-duplex model.** Moshi, PersonaPlex and CSM are English only, and no open Korean full-duplex model was found (section 3).
2. **Put a semantic turn detector behind a 200 ms VAD from the first sample.** Cut-offs are the most documented complaint about LLM voice modes, and Smart Turn v3 reports 96.85% on Korean at 12 to 65 ms on CPU (1.2, quality bar row 5).
3. **Run echo cancellation on the Android phone and prove it works before tuning barge-in.** Echo is the usual cause of self-interruption, and the framework guides place cancellation on the capture device (1.3).
4. **Log every stage of every turn and hold the build to the quality bar.** The one published breakdown shows the LLM first token as the largest stage at 650 ms of 1,293 ms, and no figure exists for the RTX 2080, so only carry's own logs can show whether 1,500 ms is met (1.4, quality bar rows 1 to 4).
5. **Measure Korean and code-switched recognition on Ji's own recordings before choosing the STT model.** Zero-shot Whisper is at about 17% character error on conversational Korean and about 26 mixed error on code-switching, while fine-tunes and the streaming zipformer report 7.5 to 8.7% (1.5, quality bar rows 9 and 10).
6. **Train the wake word on the phone and keep Ji's ±3 s check as the second stage, then count false accepts per hour on real household audio.** Commercial speakers misfire about once an hour on TV audio and openWakeWord's own target of 0.5 per hour assumes threshold tuning and a verifier (1.1).
7. **Play pre-recorded thinking and failure sounds from local files, and say the ETA or the failure in words.** Live-synthesised fillers arrived 1.5 to 2.8 s late in one deployment, and silence during tool calls is a documented reason users give up (1.9).
8. **Route settings and device commands through deterministic code, and confirm only actions that leave the device or cannot be undone.** Alexa+ lost reliability by sending fixed commands through an LLM, and users approve 93% of blanket prompts without reading them (1.8).
9. **Store memory and learned skills as plain files that a background pass rewrites while idle, and add a skill only after it has passed a check.** Hermes, Letta and Voyager all improve this way without retraining, and OpenClaw shows what unreviewed third-party skills cost (section 4).
10. **Keep audio on the device until the wake word fires, keep no pre-wake audio, and give the phone a visible mute.** The Siri settlement came from retained audio after accidental activations, and Home Assistant's on-device design avoids that class of problem (1.10).

---

## Could not verify

- Pickle's phone-call product: only a competitor's review was found.
- Licences for openWakeWord, livekit-wakeword, microWakeWord, Smart Turn, sherpa-onnx Korean models, Supertonic 2 and 3, Kokoro and the Kyutai models were not read in a primary source. Silero, Whisper, Qwen3 and Gemma licences are from memory.
- EXAONE 4.0's current licence terms: sources conflict.
- Chatterbox's status after August 2026: sources conflict.
- Kokoro's Korean support: sources conflict.
- Qwen3-ASR's Korean accuracy, and whether Korean is in the ASR models or only the forced aligner.
- Any speed figure on an RTX 2080. Every published number is from other hardware.
- Wake-word accuracy for a Korean or two-syllable name.
- The 200 ms human turn gap was read in secondary sources, not in the PNAS full text.
- The voice AI guide was read to character 100,000 of about 136,000.
