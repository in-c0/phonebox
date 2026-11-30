# Ambient AI

Extend PhoneBox without changing existing behavior. Tracking: https://github.com/in-c0/personalos/issues/49.

## Baseline
Run existing build workflow unchanged on this documentation-only PR. Record metadata, Android lint/build/unit tests, Kotlin stream/bridge checks, Playwright, agent matrix and smoke tests. No production release.

## Architecture
Native Android listener with bounded local audio ring buffer; provisional wake followed by +/-3 second intent verification; discard rejected audio. Separate explicit send from silence detection. Drafts remain local until explicit authorized commitment; command ambiguity fails closed. Distinct assistant profiles and voices; one active input recipient. Use authenticated AgentLink transport and agent events, not generic widget microphone access. No OpenAI or Anthropic API. Provider capabilities must be verified individually; unsupported controls fail visibly.

## Gates
P1: compare foreground service and VoiceInteractionService on physical Android, screen off, reboot, battery, mute. P2: existing-client new conversation/model selection/response retrieval feasibility. P3: draft editing, wake/command ambiguity, idempotent sends and privacy tests. P4: multi-assistant and device handoff. P5: real-world pilot. No claim of implementation or device validation until evidence exists.
