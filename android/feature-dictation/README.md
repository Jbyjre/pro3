# `:feature-dictation`

Cross-app voice dictation UI, Android 17 WIU service/trampoline layer, Quick Settings tile, floating pill, and orchestration for the **Flow** tab inside `pro`.

| Package | Responsibility |
|---|---|
| `bridge/FlowHostBridge.kt` | Zero-coupling host bridge connecting `:feature-dictation` to `:app`'s `BreathAccessService`, `AirPodsService`, `MainActivity`, and `BreathInteraction` without circular dependencies. |
| `controller/FlowDictationController.kt` | `FlowEngineHub` + `FlowDictationController` managing the decoupled recording lifecycle, PCM tee fan-out, append-only WAV writer, Gemini Live + Local `:asr` + Single-Emission Dual-Engine Racing, post-polish, Recovery Drawer replay/re-transcribe/re-polish, and cursor-safe paste vs Artifact Mode clipboard delivery. |
| `service/FlowDictationService.kt` | Android 17 `foregroundServiceType="microphone"` service, 1-frame translucent WIU `FlowTriggerActivity` trampoline (for One Hand Operation+, Side Button, RegiStar, overlays, AirPods), and `FlowQSTileService`. |
| `overlay/FlowOverlayController.kt` | Draggable dark-glass `FlowFloatingPill` using `TYPE_ACCESSIBILITY_OVERLAY` (or `TYPE_APPLICATION_OVERLAY` fallback), live whisper waveform, Privacy Lock toggle, and Artifact Mode `Paste / Copy`. |
| `ui/` | `FlowScreen` (Flow tab studio + durable Recovery & History Drawer), `FlowKeyVaultSheet` (all 4 key strategies + Paid/ZDR badges), `FlowEngineAndModelSheets` (racing, mic source, 1,000-term vocabulary, local model downloads, S26 FE trigger guide), and `FlowTheme`. |
