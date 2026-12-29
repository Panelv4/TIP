# TIP voice navigation + virtual screens — approved plan (Phases 0–2)

Status: **approved by project owner** (decisions recorded below). Implementation follows
this document; phases 3–4 are *not* approved and need a separate go-ahead.

## Decisions (owner-approved)

| # | Decision | Choice |
|---|---|---|
| 1 | Meaning of "virtual calculator / YouTube on a virtual screen" | **In-scene panels only.** The calculator and YouTube exist as virtual panels anchored in TIP's camera scene. Voice never launches the phone's real Calculator/YouTube apps. |
| 2 | Voice activation | **Always-on "Hey TIP" wake word from the start**, via an opt-in foreground microphone service, plus tap-to-talk on the in-app mic orb. Wake mode is off until the user enables it, consents, and grants `RECORD_AUDIO`. |
| 3 | How CRADEL is attached | **CRADEL-like patterns rebuilt natively in TIP.** No CRADEL dependency, no copied CRADEL app architecture, no AccessibilityService. Patterns adopted (ideas, rewritten for TIP): in-app `SpeechRecognizer` with live partials instead of leaving the app to a recognizer activity; a phonetic-tolerant wake-phrase parser; deterministic intent handling *before* any model round-trip; STOP/approval between proposal and execution. CRADEL (`Panelv4/CRADEL`, PhoneAgent Apache-2.0) exposes no API/intent for other apps, so there is nothing to link against. |
| 4 | Scope of this go-ahead | **Phases 0–2.** Phase 3 (GL-texture panels, speculative answers, wake polish) and Phase 4 (CRADEL-parity AccessibilityService tap/type inside other apps, cross-app overlay orb) are excluded and need separate approval + security review. |

## Target UX — super clean, voice-first

Default screen: camera only.

- Top-centre status pill (`TRACKING` / `INITIALIZING` / …). Tap expands/collapses the
  existing diagnostics block (hidden by default).
- Bottom primary row only: `Cube +`, `Panel +`, `Move`, `Ask TIP`, `More`.
  Everything else (camera switch, smaller/larger, rotate, delete, clear, reinit,
  voice-replies, wake-word toggle, provider & privacy, diagnostics) lives in the
  `More` sheet. Touch drag/pinch/twist and hand pinch-grab keep working unchanged.
- Mic orb (bottom-end): tap-to-talk at any time; its label shows state
  (`HEY TIP` when wake mode is armed, `LISTENING`, partial transcript, `WORKING`).
- The `Ask TIP` console keeps typed tasks but drops the built-in on-screen keyboard
  (system keyboard instead) and its **Voice input** button now starts an in-TIP
  talk session instead of leaving TIP to the system recognizer UI
  (`RecognizerIntent` remains only as a fallback when no on-device recognizer exists).

## Architecture

```text
SpeechRecognizer (TipVoiceEngine, owned by TipWakeWordService)
  ├─ wake sessions  ── WakePhraseParser (core, phonetic wake) ──► command ─┐
  └─ tap-orb session (command directly) ────────────────────────────────┤
                                                                          ▼
VoiceCommandRouter (core, deterministic, before any model) ──► canonical task text
    ├─ "open virtual calculator"            ─┐
    ├─ "play youtube <query>"               ─┤  existing SpatialAgent loop
    ├─ "play <query> on the virtual screen" ─┤  (observe → act → verify)
    └─ spatial tasks ("place a panel", …)   ─┘        │
                                                      ▼
                              WorkspaceState: VIRTUAL_SCREEN objects
                              (content = CALCULATOR | YOUTUBE, panelSource)
                                                      │
                              VirtualPanelHost (app): anchored overlay views
                              positioned each frame from projected panel corners
```

Why the router feeds the existing agent instead of bypassing it: placement still
needs a fresh `TRACKING` pose, actions must still be verified against a fresh
observation, and destructive actions still need approval. The agent gains exactly
two closed actions — `open_virtual_panel` and `set_panel_source` — parsed by the
same strict version-1 parser. No model/router output can execute code, open URLs
in a browser, or tap other apps.

## Voice commands (v1 vocabulary)

Wake forms: `Hey TIP`, `TIP do …`, `OK TIP, …` (phonetic neighbours of "tip" accepted;
bare "TIP" arms command listening). Without wake (tap-orb / typed), the command is
used as-is.

| Say | Result |
|---|---|
| "Hey TIP" | Arms; next utterance is the command |
| "TIP, place a cube" | Existing spatial placement |
| "TIP, open a virtual calculator" | Creates a `VIRTUAL_SCREEN` (calculator) panel, selected, shown as an interactive in-scene calculator |
| "TIP, play lo-fi beats on YouTube" | Creates/selects a YouTube virtual panel playing a YouTube search embed for the query |
| "TIP, play <video URL> on the virtual screen" | Same panel, embeds that video ID |
| "TIP, move it left / make it bigger / delete it" | Existing spatial actions on the selected panel |
| "TIP, what can you do?" | Spoken/listed capability answer |

Honest limits, v1:

- A YouTube *title query* is embedded with YouTube's `listType=search` embed; if a
  given build/device rejects that embed, the panel falls back to YouTube mobile
  search results *inside the panel's WebView*. Direct URLs/video IDs always embed.
  Resolving titles→IDs server-side is out of scope.
- Panels are Android Views anchored by projecting the panel quad each frame
  (position + screen rotation + scale), not GL textures. They hide and pause when
  tracking is lost or the quad faces away/behind the camera. While a panel view is
  shown it receives its own touches (calculator buttons, YouTube controls), so
  drag-moving that exact panel by touch is blocked — move it by voice, or hide it
  from `More` → "Hide virtual screen". True GL-texture panels are Phase 3.
- Wake listening loops `SpeechRecognizer` sessions in a foreground microphone
  service. Audio handling depends on the device's recognizer (often cloud-backed);
  TIP itself records/stores no audio. Battery/network cost is real — that is why
  wake mode is an explicit opt-in toggle with its own consent text.

## Permissions added

`RECORD_AUDIO` (runtime, with consent; required by tap-to-talk and wake mode),
`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MICROPHONE` (wake service),
`POST_NOTIFICATIONS` (API 33+, only to show the service notification controls).
No AccessibilityService, no overlay permission, no `QUERY_ALL_PACKAGES` — this
build never operates other apps.

## Phases

- **Phase 0 (this doc):** decision record; `docs/INTEGRATIONS.md` boundary updated.
- **Phase 1:** `:core/voice` (`WakePhraseParser`, `VoiceCommandRouter`) + tests;
  `:app/voice` (`TipVoiceEngine` loop, `TipWakeWordService` FGS, settings/bus);
  clean UI (status pill, primary row, `More` sheet, mic orb); router→agent wiring.
- **Phase 2:** `:core` virtual-panel model + agent actions + parser + tests;
  `:core/virtual` calculator engine + tests; renderer `VIRTUAL_SCREEN` mesh +
  `projectObjectCorners`; `:app/virtual` calculator/YouTube panel views +
  anchored overlay host in `MainActivity`.
- **Phase 3 (not approved):** GL-texture panels with inverse-touch mapping;
  CRADEL-style speculative open on partial speech; wake-session tuning.
- **Phase 4 (not approved):** CRADEL parity — AccessibilityService tap/type in
  other apps, floating orb over other apps, real-app launching. Separate approval.

## Validation

- `:core` JVM tests: wake parsing, routing/query extraction, calculator engine,
  parser acceptance/rejection for the new actions, agent end-to-end (calculator
  panel, YouTube panel + source change), workspace invariants.
- `:app:assembleDebug` in GitHub Actions (this sandbox has no JDK/Android SDK).
- On-device (realme Pad 2 target): recognizer availability/language, wake-loop
  behaviour per OEM, `TRACKING`-gated placement, panel anchoring while moving,
  YouTube embed playback, battery/thermal during wake listening.
