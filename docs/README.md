# docs/

Two kinds of pages live here.

## About pro (Jake's app)

| Page | What it is |
|---|---|
| [`APP_OPEN_BREATHING.md`](APP_OPEN_BREATHING.md) | Current app-open breathing behavior, limits, cooldowns and verification. |
| [`BREATHING_AND_UPDATES.md`](BREATHING_AND_UPDATES.md) | Historical breathing note plus current updater, signing continuity and requirement checklist. |
| [`REQUESTS.md`](REQUESTS.md) | **Start here.** Every request Jake has made, where it lives in the code, and how finished it is (done, needs the phone, not built, impossible). |
| [`ROADMAP_PHONE.md`](ROADMAP_PHONE.md) | Ideas for the move toward a multi-purpose phone app, with what each needs. Nothing in it is built. |
| [`../DECISIONS.md`](../DECISIONS.md) | Why the app is the way it is, in plain language, one numbered section per round of work. |
| [`../TESTING.md`](../TESTING.md) | What only Jake's phone can confirm, as short steps. |
| [`../POLISH_LEDGER.md`](../POLISH_LEDGER.md) | Running record of the polish passes: what was done, proof, what still needs the phone. |
| [`../CLAUDE.md`](../CLAUDE.md) | Standing rules from Jake and notes for sessions. |
| [`../android/README.md`](../android/README.md) | Map of the Android app: Headphones, Flow, Breathe, Phone, updates, and gotchas. Folder READMEs sit next to the code they describe. |
| [`../android/core-asr/README.md`](../android/core-asr/README.md) | Flow core speech/cleanup module: PCM tee, chunked streaming, vault, cloud & local engines, `LocalTranscriptCleaner`, `PolishFidelityGuard`, `CursorTextSplicer`, insights, volume detector. |
| [`../android/feature-dictation/README.md`](../android/feature-dictation/README.md) | Flow UI, services, Liquid Glass overlays, quick-launch orb, sheets, and `:asr` local worker. |

## About the AirPods protocol (from LibrePods)

`AAP Definitions.md`, `control_commands.md`, `device-info.md`, `opcodes.md`: notes on the Apple Accessory Protocol the AirPods speak. The app's decoders (`bluetooth/`, `data/Packets.kt`) follow them and `AirPodsProtocolTest` checks real message formats against them.

## Keeping these true

Whoever changes behaviour updates the page that describes it, in the same change. When Jake asks for something, add a row to `REQUESTS.md`. When something can't be checked in the cloud, say "not verified" and add the step to `TESTING.md`.
