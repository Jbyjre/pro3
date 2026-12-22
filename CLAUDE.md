> **Current breathing behavior:** [docs/APP_OPEN_BREATHING.md](docs/APP_OPEN_BREATHING.md) supersedes shortcut-only/no-accessibility breathing notes: chosen ordinary app windows receive a short breathing layer (3 seconds by default and customizable; it pauses on new opens with a 15-minute cooldown before opening again — max 4 times per hour — not on switching back through another app; never for Chrome web apps) via a dedicated service with no screen-content access. No camera feature is restored.

> Current product: [docs/BREATHING_AND_UPDATES.md](docs/BREATHING_AND_UPDATES.md) supersedes all camera-island implementation notes below. The persistent MiniIsland feature and accessibility/screen readers are removed. Breathe replaces Island; headphones remain Home. Temporary Island/MusicIsland pop-ups stay. Do not restore the ring or request camera Accessibility access. Signing regeneration is forbidden; use existing identity, secrets or its cache.

# Rules for Claude sessions on this repo

## Standing rules from Jake (owner)
- NEVER auto-subscribe to PR or merge updates. Do not call `subscribe_pr_activity`,
  do not enable auto-merge, do not schedule check-ins or polling on PRs/CI, unless
  Jake explicitly asks for it in the current session.
- Jake has no coding experience: explain technical things in plain language, never
  hand him terminal commands to run. Do the repo/build/release work yourself.
- Verify facts before stating them. Mark anything unchecked as "not verified".
- Ask before spending money or doing anything hard to undo.
- Always merge finished work into main yourself once you're confident in it (tests, lint and
  release build pass locally; if CI already finished on the latest commit it must be green, but
  don't wait or poll for it). Jake asked for this; no need to ask first.

## Project notes
- Android app (shown to Jake as "pro", lowercase, his choice; code names still say Glint; app ID
  `io.github.jbyjre.glint` must not change or updates stop installing over the old app) lives in `android/`. Local build:
  `./gradlew assembleFossDebug`. Cloud build: `.github/workflows/glint-apk.yml` runs on
  every branch and publishes `pro.apk` (main) or `pro-preview.apk` (other branches)
  as GitHub Releases. It signs with a key the workflow creates and keeps in the Actions
  cache. Never commit signing keys to this public repo; never use upstream's keys.
- Cloud sessions cannot reach dl.google.com / maven.google.com. `deps-snapshot.yml`
  publishes a Gradle cache snapshot (release tag `ci-deps-snapshot`) that sessions can
  download to build offline.
- Local build in a cloud session: download the `ci-deps-snapshot` release asset
  (`gradle-deps.tgz`), extract into a GRADLE_USER_HOME, then run gradle with `--offline`.
  The Android SDK can be taken from the `cimg/android` Docker image layers (Docker Hub is
  reachable). NDK 30 isn't in that image: pass `-PndkVersion=29.0.14206865 -PcmakeVersion=4.1.2`.
- Screenshot tests: `./gradlew testFossDebugUnitTest --tests '*GlintScreenshots*'` writes PNGs to
  `android/app/build/screenshots`; `*AppTourScreenshots*` renders every app screen (demo data)
  to `build/screenshots/tour`. Robolectric's Android image may need pre-downloading
  (Maven Central rate-limits it); point `ROBOLECTRIC_DEPS_DIR` at a folder containing the jar.
- Jake chose LibrePods' own AirPods pictures and 3D clips (res/drawable-nodpi/airpods_pro_2*,
  res/raw*/connected.mp4, res/raw/island.mp4) over drawn artwork. Don't replace them with drawn art.
- New Glint code lives in `presentation/glint` (glass, symbols, video, parts), `presentation/overlays`
  (island, card, overlay window), `services/GlintStatus.kt`, `bluetooth/AirPodsDetection.kt`,
  `bluetooth/ReconnectPolicy.kt`, `utils/CompanionLink.kt`. Hidden Lab: Settings >
  About > tap "Version code" 7 times.
- The foss build has no paywall: `FOSSBillingProvider` reports everything included; the purchase page is Play-only.
- The island plays island.mp4 as video (a frame-blending spinner glitched; don't bring it back).
  Light/dark: `presentation/theme/Appearance.kt` (`GlintAppearance`, overlays use its context).
  Battery time left: `services/BatteryEstimator.kt`; bottom-card rules: `services/CardGate.kt`.
- Glass rim light: always `GlintLight.rim()` (Kyant's default highlight is a 45-degree diagonal that looks tilted).
  It swings up to 14 degrees with phone tilt (`glint/GlassTilt.kt`); level = straight overhead.
- Heart rate: `bluetooth/SensorProto.kt` + `services/HeartRate.kt`; recorder: `audio/AirPodsRecorder.kt`;
  change confirmation: `services/CommandFeedback.kt`. Live sharing: `services/HeartLink.kt` (BLE heart-rate sensor,
  https webhook, broadcast; screen `HeartShareScreen.kt`). A Wi-Fi local server was blocked by the session safety
  setting; only add it if Jake explicitly asks. History: `services/HeartHistory.kt` (one CSV per session in
  files/heart); GitHub backup: `services/HeartBackup.kt` (into pro3 itself, orphan branch `heart-backup`
  that the APK workflow skips; fine-grained token for pro3 with Contents: write; refuses public repos, so pro3 must be
  private; Keystore-encrypted token; retries by itself when the internet returns);
  screens `HeartHistoryScreen.kt`. Readings in the first 3 s of each sensor start are dropped (`HR_WARMUP_MS`).
  Background pace `PREF_HR_PACE`. "Only in Adaptive" CA: `PREF_CA_ADAPTIVE_ONLY`. Motion helpers: `glint/GlintMotion.kt`.
  App icon (Jake's choice: no AirPods/case, no pink, black/white/gray, smooth and abstract): Glint's ring around a glass pearl, in
  Black (default), White and Graphite (`drawable-v24/ic_launcher*`); chosen in Settings > App icon via manifest activity-aliases (`theme/AppIcon.kt`).
  Island moments and options: `services/IslandPrefs.kt` (Settings > Island, `IslandSettingsScreen.kt`). Music on the island: `services/NowPlaying.kt`
  (media keys always; song names via optional Notification access, `MediaAccessService`). Jake wants the opened island small: no song bar,
  no time-left line, batteries as L/R/case rings, just a play/pause button. Heart shows only inside the opened island as a small
  chip in the island's own white/graphite (never red); it is always there ("-- BPM" with no reading, tap opens the app),
  morphing out of the play/pause button 1 s after opening (`CHIP_DELAY_MS`); with a reading, tapping it grows the island to the explanation page. It pops the island only for high-rate alerts. Heart beat: one steady loop (`rememberHeartBeat`), never restarted per reading. Ear packets are primary/secondary, not left/right.
  NAMES (Jake's): the camera pill is the "Dynamic Island" in the UI (code: MiniIsland*); the pop-ups are the "mini island"
  (code: Island*/IslandController). Conversation Awareness restore timing: `utils/ConversationTiming.kt`.
  Mini island (black pill around the front camera while music plays; cover + progress ring left, bars in cover colour right,
  widens with the song name; tap = big island, swipe = skip, hold = open app; hides in landscape/full-screen/lock screen/30 s
  after pause): `overlays/MiniIsland.kt`, rules `services/MiniIslandRules.kt`, prefs in `IslandPrefs` (`PREF_MINI*`). While it's
  on, the big island skips the music-start/new-song pops. Placement works for punch-hole, notch, corner camera and no
  cutout (`MiniIslandRules.pickCamera`); overlays cap font scale at 1.15 (`CappedFontScale`); island widths clamp to the screen.
  Dynamic Island: always on with AirPods (also landscape/lock screen; hides only in full-screen after 0.7 s; 5 s link grace);
  taps 1 = expand, 2 = play/pause, 3 = next; stays (blurred) under pop-ups. Status bar height = max(insets, status_bar_height
  resource, cutout bottom) because insets can be 0 from the service. Opened island: back/skip bud out of play with the heart chip. The AirPods name row lives in Settings, not the main page (Jake's choice).
  Row pictures: `glint/RowIcons.kt` (picked from the row name; `RowIconTile`); icon buttons with press-and-hold label:
  `glint/IconAction.kt`. Glass lightens on Battery Saver/heat: `glint/GlassBudget.kt`. Screen changes use springs (`AppNavGraph.kt`).
  Light/dark switch reveal: `theme/ThemeReveal.kt` (`ThemeReveal.change`). Don't `remember` theme colours (rows went white-on-white).
  Other headphones (Jake's Beats Solo 4): the chosen device is `services/DeviceChoice.kt` (Settings > Your devices, kept until
  changed; default AirPods). Only the chosen device's controls run: non-AirPods close the AirPods channel and go through
  `services/HeadphoneLink.kt` (Android battery, Solo 4 beacon 0x2520 via `bluetooth/HeadphoneBeacon.kt`, media keys). Page:
  `screens/HeadphonesScreen.kt`; `PodsSnapshot.headphones` = one ring in the islands. Fast refresh: `glint/FrameRate.kt`.
  Sound bars follow the real music: `services/MusicPulse.kt` (Android Visualizer on the whole output, 4 bands; needs
  RECORD_AUDIO, asked once after setup and in Settings > Island; falls back to the old wiggle without it). Dynamic Island
  "Always on" (`PREF_MINI_ANYTIME`, default on): stays even with nothing playing/connected as a plain black pill
  (`Content.Rest` / `Situation.Rest`, tap = the glance, not music controls).
  Volume limit (hearing protection without root): `services/VolumeGuard.kt`. Always-on heart rate: `PREF_HR_ALWAYS`, `autoHeartRate()` in the service. The status notification is hidden unless
  `glint_status_notification` is on. Jake's app is personal: no visible LibrePods mentions.
- Any sound on the Dynamic Island (session 2026-10-06): `services/SoundRules.kt` (pure rules), `SoundSource.kt` (hears every
  sound; app from media session, just-posted notification or app on screen; Android never says which app, only the kind),
  `PhoneStatus.kt` (phone battery), Sounds situation + App icon / Phone battery / Clock slots in `IslandLook`, `SoundsSection.kt`.
  Other apps' names and icons need the `<queries>` in the
  manifest. Never schedule a recheck with a computed wait without making sure it is above zero (`MiniIslandRules.nextCheck`).
- **Never block the main thread** (Android shows "pro isn't responding" after about 5 s): no socket reads or writes (use `OffMain` /
  `serviceScope` on IO), no root shell, no `runBlocking`, no waiting for the AirPods (ATT reads wait up to 2 s) on it. A recheck that
  reschedules itself must have a wait above zero (`MiniIslandRules.nextCheck`); the island's checks are also capped (`RefreshGuard`).
  `FreezeReport` saves Android's own record of a freeze or crash (Troubleshooting > Freezes and crashes, Copy details): ask Jake for it.
- Messages and moments (round 2): `SoundRules.worthAMoment`/`Dedupe`, `SoundSource.message`, `IslandLook.Situation.Message`
  (its window is temporarily wider: `MiniGeometry.messageWindow`), `PhoneStatus.momentBetween`, swipe up (`Kind.SwipeUp`),
  `screens/AppsScreen.kt` (switches are the same set as `IslandPrefs.soundIgnored`). Jake's phones (2026-10-15): Galaxy S26 FE and
  Pixel 6 Pro (which one he uses day to day is not verified; older notes said S25 FE / Pixel 6).
- Phone-first (session 2026-10-07, Jake: the app is now a Dynamic Island app first, AirPods second): three tabs (`navigation/Tabs.kt`,
  Liquid Glass bar; Phone = `screens/PhoneScreen.kt`, Island = `IslandSettingsScreen.kt`, Headphones = the old main page;
  all inside root `Screen.AirPodsSettings`). The pill shows the app in front (`services/ScreenApp.kt`, via the accessibility service,
  only real activities count), wallpaper-coloured home tiles + date on the home screen, a padlock that springs open on unlock; never
  the time by default (Jake has it in the status bar). A tap with nothing playing opens the glance (`overlays/GlancePanel.kt`,
  `services/GlanceRules.kt`, `PhoneControls.kt`), never an empty music player. Island timer: `services/IslandTimer.kt`
  (`USE_EXACT_ALARM` in the foss manifest only). Hide in apps `PREF_HIDE_IN`; phone moments (`PREF_PHONE_MOMENTS`)
  also widen with a line of words (`MiniMoment.of`).
- iPhone-accurate island (session 2026-10-09, default "iPhone" style, Settings > Island > Style): Apple's numbers live in
  `services/IslandSpec.kt` (quoted from Apple's HIG); black in light and dark, key line only on dark, pop-ups open out of the pill around
  the camera (`IslandGeometry.around`/`band`, needs the accessibility layer), detached timer circle (`MiniIsland` `detached`/`restWindow`).
  The old glass look is the "Glass" style. Jake's gestures stay (Apple's own: tap = open app, hold = expand).
- Smoother, closer to Apple (session 2026-10-10, DECISIONS 45): everything inside the pill is clipped to the shape minus the camera,
  grows with it and sits concentric with the ends (`IslandSpec.roundedSquareHalf`/`insetFromCorner`, `endInset`); pictures `centreSquare`.
  iPhone-style music opens into Apple's Now Playing (`overlays/MusicIsland.kt`; cover/bars are one element from the pill, `SharedMusicArt`,
  `MiniOrigin.side`); opened content scales with the shape (`IslandLayout` `fit`). Springs: `services/IslandMotion.kt` (closing never
  overshoots). Edge: `IslandSpec.Edge` (key line / Liquid Glass, `IslandEdge.kt`). Song bar `PREF_MUSIC_BAR` off by default (Jake's
  earlier no-song-bar choice). If tests crash with "mNativePtr", the Robolectric jar download was rate-limited (re-run cloud-setup.sh).
- Session 2026-10-11 (DECISIONS 46): covers are round everywhere (never square in the pill's round end); every island shape uses
  continuous corners (`SmoothCorner`, `glint/Glass.kt` `smoothRectPath`); morph rules in `IslandMotion` (`morphRadius`, `volumeGive`).
  Listening modes from every sender go through `AACPManager.sendControl` + `CommandFeedback` (resend, restore, quick taps).
  Jake's rules: the phone's quick buttons (torch, timer, sound, capture, lock) **only on the home screen**; inside an app the glance
  shows the app itself (`services/LiveActivities.kt`: its ongoing notification's words, number and own buttons; never messages;
  `GlancePanel` `LiveCard`), games get heat + Mute/Focus/chat pills, music apps Play/Search/recent songs. The Dynamic Island's right
  side must never be blank (live number, else glance, else phone battery). Song names and moments **stretch the pill sideways at
  its own height** (title left of the camera, artist right), never a drop-down "bulb"; while the pill is up no music pop-up drops below.
  Beats picture = real 3D model `glint/Headphones3D.kt` (Solo 4 shape, finishes, spins; no drawn flat art). Motion: calm, a hint of
  bounce, no big vertical travel. Fitting rules: `glint/Fit.kt`. App kinds: `services/AppKinds.kt`.
- Session 2026-10-11, third message (DECISIONS 47): the glance in an app reads its screen once on open (`services/ScreenInsights.kt`,
  `ScreenText`; `PREF_READ_SCREEN`; never banks/password apps, passwords or typing; nothing stored) and shows `ScreenCard` (headline, site,
  Call/Map/Open/Add/Copy, Listen = `ScreenVoice` text-to-speech). The accessibility config now has canRetrieveWindowContent +
  flagRetrieveInteractiveWindows (without them `getWindows()` was always empty). Battery: `services/PowerPlan.kt` (automatic, no setting;
  paces bars, the 3D model, the visualiser and background heart; never springs/morphs). New redraw loops must use `PowerPlan`.
- Modes (2026-10-11, Jake): Dynamic Island On / Music only / Off (`MiniIslandRules.Mode`, `IslandPrefs.mode`, top of the Island tab).
  Off = a tiny ring 2 dp round the camera, always there to tap (glance), nothing shown (`MiniGeometry.ringD`); games use the same ring.
- **`docs/REQUESTS.md` is the ledger of everything Jake has asked for and how finished each thing is: read it first and update it
  whenever he asks for something or a status changes.** Folder READMEs (`android/`, `services/`, `overlays/`, `glint/`, `screens/`,
  tests) map the code: update them with the code. Check a README doesn't already exist before writing one (`git ls-files | grep -i readme`).
- Faster cloud build setup: `android/tools/cloud-setup.sh` (then `source <dir>/env.sh`); it does the steps in the two notes above
  (it falls back to Google's Maven Central mirror when Maven Central rate-limits the Robolectric jar).
- Session 2026-10-15 (DECISIONS 49): Settings > Your phone = `services/PhoneProfile.kt` (Automatic / Galaxy S26 FE / Pixel 6 Pro;
  `edgeDp` 18 on the Pixel's curved sides, 10 flat; `warmFrom` heat level; keep-awake page). Islands and the card read `PhoneProfile.edgeDp`.
  Heart pace = `services/HeartPacing.kt` (Every 5 s / Smart / Saver spot checks; stored 1 = old Balanced = Smart); the graph joins
  spots (`HeartInsights.chartPoints`). Repeating checks on a page must use `glint/WhileShown.kt` (plain `LaunchedEffect` loops kept
  running in the background). Refresh rate: `FrameRate.Booster` (fast while touching + 2.5 s). BLE beacon scan: low power with the screen off.
- Session 2026-11-13 (DECISIONS 51): **the AirPods/Beats tab is first and the home tab** (`AppTab.Home`): pro opens on it, setup
  ends on it, Back from Phone/Island returns to it (Jake's choice; it was Phone first). AirPods page order: listening mode + Off option,
  audio, heart rate, buttons, health, connection/charging, rare rows last. Disconnect asks first. Infinite animations and frame loops
  must stop when not needed (`WhileShown`, no `rememberInfiniteTransition` while idle).
- Breathing (updated 2026-11-27, map in `breathing/README.md`): **when to pause** is `BreathAppGate` (modes New opens / Every time / After a break, per app via `AppRule`, with a **15-minute default cooldown** across Breathe after any pause so the verse popup opens at most 4 times in an hour): once the cooldown is clear, a new open = first open, or from Home/Recents after 1.2 s with no other app between, or from a notification, or returning after the cooldown; switching back through another app never pauses when cooldown is off. Existing installs migrate once to the 15-minute cooldown via `FeatureMigration` (`breath_cooldown_15m_v1`) and `BreathPrefs` (`cooldown_min`). Android cannot tell a service without content access whether an app was *closed* (usage "destroyed" event is private; window ids are stripped from events), and Jake chose to keep content access OFF: do not turn `canRetrieveWindowContent` on. Every decision goes to `BreathLog` ("Recent decisions" on the Breathe page); use it before guessing why a pause did not happen. A pause counts only once its first frame is drawn; **never write the `breathing` preference file while a pause runs** (history lives in `breath_seen`, including `last_pause`); system windows never cut a running pause short; installed Chrome web apps never pause (`BreathWebApps`). Default words are the **Psalm 51:10 reference only** (never print the verse). Colors: several palettes, chosen set, random or in order; grayscale phones get Mono (`BreathGray`). Updates: overnight installs only when Android will do them silently, otherwise a "ready" notification and a fresh install on tap; failures explain themselves (`InstallFailure`) and Samsung's Auto Blocker (only Play and Galaxy Store may install or update) cannot be bypassed, only explained. Every merge to main publishes a stable "pro stable · build N" release whose notes carry the merged change.
- JWR workout app link (2026-11-25, DECISIONS 55): `services/HeartLocal.kt` serves the live heart rate to Jake's JWR web app on this phone only. **It must only ever bind 127.0.0.1** (the Wi-Fi server is still not allowed without Jake explicitly asking), every request needs the pairing code, and `live=1` is what makes the AirPods measure (`AirPodsService.liveHeartRate`). JWR lives in the `Jbyjre/JWR` repo (`src/heart/`).
- **Flow cross-app voice dictation (updated 2026-12-21, DECISIONS 60-64):** 4th bottom tab `AppTab.Flow` (Home stays `AppTab.Headphones`), isolated in `:core-asr` and `:feature-dictation` (map in each module's `README.md`). Real Kyant `backdrop` Liquid Glass hero (`FlowBackdropGlass.kt`, `vibrancy`/`blur`/`lens` over `layerBackdrop(heroBackdrop)`, `Reduce transparency` & Robolectric fallbacks), grouped 28 dp settings list incl. **Insights & Usage**, full non-truncated `FlowTranscriptReaderSheet` (`Cleaned`/`Raw original` toggle, replay, Copy, Share) opened from tappable `FlowSessionCard` + `"Read full · N words ›"` pill, and searchable/sortable **Recent Dictations** with `SwipeToDeleteCard`. Default `FloatingUiStyle.WISPR_FLOW` dark capsule (`FlowWisprPopup`) with 40 Hz raw pre-AGC loudness-reactive sound bars and 2-line (5-6 word) live words; `settingsVersion = 5` preserves v4 defaults (`showQuickBubbleOnTextFocus = true`, `volumeShortcutMode = OFF`), sets `whisperBoostEnabled = false` (raw un-normalized PCM to engines and WAV), and enables `finalAccuracyPassEnabled = true`. Live (`gemini-transcribe-live-1`, `["en-US"]` hint, 600 ms quiet tail, 6 s finalize timeout), batch (`gemini-transcribe-1`), Cohere (`transcript_mode=verbatim`), and local ONNX always run in **VERBATIM** mode (disables Voice Editing rewrites); `VocabularyPacks.filterApiHintTerms` caps API hints to `<=100` proper nouns while keeping all 124 terms for local casing; `smartModeEnabled` gates only local cleanup/polish (`LocalTranscriptCleaner` now strips false starts like `"I- I think"` and comma-wrapped `"like"`/`"you know"`). On stop, recordings `>1.5 s` online with a Google key run a 12 s `gemini-transcribe-1` verbatim final accuracy pass (preferred if valid and `>=60%` of live words; live text saved as alternate). Hold/drag bottom `x` (2-min Hide) / `Snooze` (`5/10/15/30m`, default `15m`) dock, free precise drag saving normalized `(xFraction, yFraction)`, and instant `FlowAppearanceSheet` live preview. Single-capture 16 kHz PCM tee locked to primary bottom `TYPE_BUILTIN_MIC` + 950 ms AirPods silent-mic failover watchdog, `220 ms` stop tail, `0.008f` whisper-safe empty floor, `0.0035f` slicer, continuation guard, tightened `PolishFidelityGuard` (`0.78`/`0.22`), `TranscriptSanityGuard.isSuspiciouslyTruncated`, `FlowQuotaTracker`, and default **Cohere Trial Quota-Saver**. Breathe remains strictly `TYPE_WINDOW_STATE_CHANGED` only with all guardrails intact. `flow/` and `flow_sessions.db` are excluded from Auto Backup.
- See `DECISIONS.md` and `TESTING.md` at the repo root.
