# `:core-asr`

Self-contained speech capture, protocol, storage, encryption, and arbitration module for **Flow** inside `pro`.
Zero dependency on `:app` or Jetpack Compose so Bluetooth/AirPods, Breathe, and UI layers stay cleanly decoupled.

| Package | Responsibility |
|---|---|
| `model/FlowModels.kt` | Execution profiles (`Cloud`, `Local`, `Race`), racing heuristics, audio sources, per-app `DictationPersona` + `PersonaResolver`, vendor definitions, `LocalModelKind`, `DictationSession`, and `FlowSettings`. |
| `audio/AudioCapture.kt` | Single-capture 16 kHz mono PCM `PcmFanOutBus`, `BuiltInMicCaptureSource` (`TYPE_BUILTIN_MIC` override keeping AirPods Pro 3 in A2DP stereo), `ExternalPcmCaptureSource` + `PcmResampler` (experimental AirPods AAC-ELD bridge), `WhisperNormalizer` (soft-knee whisper boost), and `WaveformAnalyzer`. |
| `storage/AppendOnlyWavWriter.kt` | Crash-resilient append-only WAV writer with periodic header checkpoint + fsync and `WavHeaderRepair` + peak extraction. |
| `storage/FlowSessionStore.kt` | WAL-mode SQLite `FlowSessionRepository` with crash recovery (`recoverInterruptedSessions()`). |
| `storage/FlowSettingsStore.kt` | Atomic JSON settings store (`filesDir/flow/settings.json`). |
| `vault/FlowKeyVault.kt` | Hardware-backed Android Keystore AES-256-GCM + `AtomicFile` encrypted Multi-Key Vendor Vault supporting Manual Active, Per-Capability, Explicit Failover (with cooldowns), and Opt-In Pool policies. |
| `network/Rfc6455WebSocket.kt` | Zero-dependency RFC 6455 TLS WebSocket client with custom header auth (`x-goog-api-key`) and testable factory seam. |
| `engine/GeminiLiveTranscribeClient.kt` | `gemini-transcribe-live-1` streaming client enforcing `setupComplete` barrier, `START_SENSITIVITY_HIGH`/`END_SENSITIVITY_LOW`, `SMART` cumulative buffering, up to 1,000 custom vocab terms, and ZDR-safe session resumption. |
| `engine/CloudBatchAndPolishClients.kt` | `gemini-transcribe-1` batch recovery (resumable Files API >15 MB), Groq `whisper-large-v3-turbo` + `qwen/qwen3.8-27b`, OpenAI-compatible client, and `ContextPromptBuilder`. |
| `local/` | `EnergyVadChunker` (32 s hard cap for Cohere Nano), pluggable `LocalAsrRuntime` SPI, `LocalModelManager`, and isolated `android:process=":asr"` worker (`LocalAsrProcessService` + `LocalAsrProcessClient`) with 4-thread Exynos 2500 cap and automatic idle RAM unload. |
| `arbiter/SingleEmissionArbiter.kt` | Atomic single-emission latch (`AtomicBoolean`), `TranscriptSanityGuard` hallucination filter, `AndroidDevicePressureProbe` (8 GB RAM/thermal guard), and Grace-Window / Fastest-Valid / Adaptive Hybrid arbitration. |
