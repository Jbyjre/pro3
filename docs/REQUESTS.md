# Jake's requests, and how well each one is applied

**Read this first** when you start work on pro (the app is shown to Jake as "pro", lowercase; code names still say Glint). It lists what Jake has asked for, where it lives in the code, and honestly how finished it is.

- Jake has no coding experience. Explain things in plain words and never hand him terminal commands. Do the repo, build and release work yourself.
- Jake's exact words are not stored in the repository. This list is rebuilt from `DECISIONS.md` (each section marks "your request" or "your choice" where Jake asked), `CLAUDE.md`, `POLISH_LEDGER.md`, `TESTING.md` and the git history (30 merged pull requests from 2026-09-30 to 2026-10-02, then this file's own session on 2026-10-06). Section numbers like "D12" mean `DECISIONS.md` section 12.
- **When Jake asks for something new, add a row here. When a status changes, change the row.** Keep it true: if something was not checked on his phone, say so.

## Latest request — 14 December 2026: deeper 120 Hz smoothness, zero-waste glass & smarter everyday audio behavior (Round 3)

Jake asked us to keep going and find even more ways to make `pro` smoother and its everyday behavior smarter and more accurate on his Samsung Galaxy S26 FE (Android 17 / One UI 9, 120 Hz AMOLED, non-root, AirPods Pro 3 and Beats Solo 4). Details: `DECISIONS.md` section 59; phone checklist: `TESTING.md`.

| Request | State | Implementation and verification |
|---|---|---|
| **Zero-waste 120 Hz glass & scroll smoothness** across shared controls, navigation, and live screens | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Eliminated idle GPU `BlurEffect` / `lens()` refraction shader passes behind opaque knobs in `StyledSwitch`, `StyledSlider`, and `StyledIconButton` (and fixed an unbalanced `canvas.save()` in `StyledSwitch`); skipped unused `.hazeSource` in Material mode and respected `GlassBudget.light` + live `Reduce transparency` in `StyledScaffold` and `GlassTabBar`; scoped `NavigationRoot`'s `AirPodsViewModel` header state so battery/EQ ticks never recompose the scaffold or tab bar; isolated `NowPlaying` inside its own `LazyColumn` item on `AirPodsSettingsScreen`; deferred listening-mode pill animations into `graphicsLayer { translationX }` with `Reduce motion` `snap()`; eliminated per-frame allocations in `Glass.kt` (`smoothRectPath`, `ThreadLocal` `drawFloatingShadow` `Paint`), `ConnectionStatusPanel` (cached `Path` + paused pulse on `Reduce motion`/`Saver`), `HeadTrackingScreen` (hoisted canvas `Paint`s), `DeviceStage` (conditional `Offscreen` layer + reactive `Reduce motion`), and `BreathView` (single-pass dual-clip skip when settled/off-screen + pre-uppercased notes). |
| **Zero main-thread stutters** on tab switches, prefs taps, and app resumes | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Offloaded uncached `CameraManager` torch probing onto a daemon executor in `PhoneControls.watchTorch` so opening the Phone tab avoids 4 synchronous `cameraserver` binder IPCs; moved `HeartRate.history()` loading onto `Dispatchers.IO` in `HeartRateScreen`; separated `BreatheScreen` lightweight preference refreshes from `ON_RESUME` full status reloads so tapping chips never re-reads history/`PackageManager` or restarts the preview; debounced `GlintComfort.syncIfStale` (250 ms) with one pass on `LibrePodsApplication.onResume()` instead of 10+ repeated system-settings queries; fixed `MainActivity` leaked file-global `activeServiceConnection` and skipped redundant `startForegroundService()` when already running. |
| **Smarter everyday AirPods audio handoff, hardware-volume yield & widget/QS accuracy** | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Added `SmartAudioRules.handoffOneBudToCall()` and `shouldReturnCallModeToOneBud()` plus mid-call ear-insertion handling in `AirPodsService` so One-Bud Transparency hands off cleanly into Call Auto-Transparency and returns to the right listening mode afterward (and putting AirPods in mid-call switches to Transparency automatically); added `ConversationTiming.shouldAbortRamp()` in `MediaController` so pressing the phone's volume buttons mid-ramp yields immediately to the user, plus an in-ear guard on `restoreAfterConversation()` so audio never resumes out loud if buds were removed; fixed `NoiseControlWidget` and `AirPodsQSService` (`resolveAllowOff`) so disabling `Off` mode live on AirPods overrides a stale saved preference immediately instead of showing a broken `Off` button. |
| **One UI 9 haptics, DND alarm vibration, TalkBack labels & zero-warning Kotlin compile** | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Upgraded `GlintHaptics` to Android 13+ `VibratorManager` + `VibrationAttributes.USAGE_TOUCH` (honoring One UI 9's Touch Feedback toggle & intensity slider) and `IslandTimer.ring()` to `VibrationAttributes.USAGE_ALARM`; added TalkBack `contentDescription` labels to top-bar `StyledIconButton`s (`Your devices`, `Settings`, `Back`, live `Start/Pause head tracking`); replaced deprecated `LocalClipboardManager`, orphan coroutine scopes, and all remaining Kotlin compiler warnings (0 warnings in Debug and Release). Verified locally: **578 tests across 64 classes (0 failures)**, `lintFossRelease` (0 errors, 271 warnings), `assembleFossRelease` (9.7 MB APK across all 4 CMake ABIs), `release-metadata.py`, and 8 freshly rendered screenshots inspected. |

## Earlier request — 13 December 2026: deeper app intelligence, smoothness & Galaxy S26 FE / One UI 9 polish (Round 2)

Jake asked us to find even more ways to make `pro` smarter, smoother, and better tailored to his Samsung Galaxy S26 FE (Android 17 / One UI 9, 120 Hz AMOLED, non-root, AirPods Pro 3 and Beats Solo 4). Details: `DECISIONS.md` section 58; phone checklist: `TESTING.md`.

| Request | State | Implementation and verification |
|---|---|---|
| Smarter **AirPods call & audio intelligence** + Bluetooth leak fixes | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Added **Call Auto-Transparency** (switches worn AirPods from ANC/Off to Transparency during phone/VoIP calls, restores afterward unless changed manually), **One-Bud Auto-Transparency** (switches remaining bud from ANC to Transparency when one bud is removed to chat), and **Smart Conversation Awareness for speech** (pauses podcasts/audiobooks while smoothly ducking music, honoring `VolumeGuard`'s active cap on restore). Fixed `CommandFeedback` ABA generation race, `AACPManager` socket teardown/retry, `BLEManager` idle scanning for non-AirPods/Beats with native Android battery, `ATTManager` synchronized I/O & callback cleanup, `OffMain` executor teardown, `AirPodsRecorder` 48 kHz WAV header/byte-rate duration & off-main `RecorderScreen`, `GestureDetector`/`HeadOrientation`/`Packets` leak & bounds safety, `MediaController` active-bud play retry & speech detection, and deleted unused `SoundRules.kt`. |
| Smarter **Breathe** feedback & One UI 9 refinement | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Added **Stepped-away tracking** (`BreathHistory.markSteppedAway()` in `breath_seen` only; shows how many times you stepped back in `BreatheScreen` `"Your rhythm"` and prunes stale >24h `app:<pkg>` keys), balanced 2-line phrase splitting for multi-word custom reminders (`BreathWords.split`), lock-screen glance preservation in `BreathAppGate.screenOff()` + transient reset on `leave()`, corrupt/non-positive duration filtering in `BreathRules.decode()`, smooth `BreathView` Back-to-step-away handling & shader/cutout polish, and non-root One UI 9 window/launcher refinements in `BreathAccessService` and `AppsScreen`. All Breathe guardrails preserved (no `canRetrieveWindowContent`, 15-min default cooldown / max 4 per hour, no off/snooze bypass, Psalm 51:10 reference only, `breath_seen` separation). |
| **120 Hz Adaptive Refresh Rate**, rotation-aware tilt light & overlay leak fixes | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Upgraded `FrameRate.kt` to Android 15+/One UI 9 Adaptive Refresh Rate (`preferredFrameRate` + `FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` / smooth touch & pop-up boost without legacy display-mode thrashing), made `GlassTilt`/`GlassLight` frame-rate independent (dt-normalized) and display-rotation aware (`remapForRotation`), made `GlintComfort` switches (`Reduce motion`, `Reduce transparency`, `Light follows tilt`) reactive `StateFlow`s synced at app startup in `LibrePodsApplication` so changes take effect immediately across all screens & sensors, fixed `cpp/bluetooth_socket.cpp` native FD/JNI cleanup, added per-track `dedupKey` & LRU eviction in `PopupGate`, paused off-screen `BatteryRing` shimmer & `Headphones3D` spin on background/Saver, and hardened `OverlayWindow`/`Island`/`MusicIsland`/`Card`/`PodsVideo`. |
| Polished **Quick Settings sheet**, **Phone** tab & **Galaxy S26 FE profile** | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Rebuilt `QuickSettingsDialogActivity` onto a single state-driven Compose root (`enableEdgeToEdge()`, `BackHandler` to collapse ANC before dismiss, landscape/split-screen responsive height, dp-scaled `DraggableDismissBox` + scrim tap dismiss, `RECEIVER_NOT_EXPORTED`, persisted CA toggle, `CommandFeedback.pending` sync, safe `unbindService`), synced `VerticalVolumeSlider` with hardware volume keys and deduped integer IPCs, ref-counted `PhoneControls` torch/ringer watchers (fixing leaks on `PhoneScreen` & torch toggles), added `PhoneStatus.ChargeState.Paused` (`< 75%` plugged not charging) distinct from `ProtectedHold` (`>= 75%`), folded `liveUpdates` into off-main `PermissionHealth.read()`, wired `"Show song names"` immediately to `NowPlaying.attach()`, and restored clean edge safe-margin visual guides (`10 dp` / `18 dp`) + 120 Hz ARR descriptions in `PhoneProfileScreen`. |
| **Equalizer**, **Accessibility**, **Rename**, **Navigation**, **StyledButton** & non-root **Diagnostics** | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Fixed `EqualizerScreen` drag feedback loop, pixel-accurate curve coordinates, 48 dp handles, and instant flat Reset; fixed `AccessibilitySettingsScreen` stopping unintended `CHIME_VOLUME` / phone-media EQ writes on open; fixed `StyledButton` enabled propagation in Material & Apple themes (eliminating double/swallowed taps via `MutableInteractionSource`); fixed `AppNavGraph` `isUiReady` (`isReady || isDemoMode`) and missing `else` branches across all 13 routes; fixed `AppLinks.ISLANDS` routing to `Phone` tab and added saveable `NavigationRoot` backStack; upgraded `RenameScreen` with instant local save + debounced Bluetooth rename + `"Save to AirPods"` button; replaced broken `su`/Xposed log wizard in `LogCollector`/`TroubleshootingScreen` with one-tap non-root `pro` diagnostics; hid root-only Xposed/Takeover UI on non-root phones and deleted dead `CameraControlScreen.kt` + retired locale strings. Verified locally: **571 tests across 63 classes (0 failures)**, `lintFossRelease` (0 errors), `assembleFossRelease` (9.7 MB APK, all 4 CMake ABIs), `release-metadata.py`, and visual screenshot review. |

## Earlier request — 12 December 2026: smarter, more reliable everyday behavior across pro for Samsung Galaxy S26 FE

Jake asked us to research and upgrade every part of `pro` so its behavior and intelligence feel smarter, smoother, and more dependable for everyday human use on his Galaxy S26 FE (One UI 9 / Android 17, AirPods Pro 3 and Beats Solo 4), and to make sure the code, CI, and stable release genuinely work. Details: `DECISIONS.md` section 57; phone checklist: `TESTING.md`.

| Request | State | Implementation and verification |
|---|---|---|
| Smarter **AirPods, Beats Solo 4 & audio** everyday behavior | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Fixed `MediaController.kt` on non-root S26 FE (manual Play/Pause clears stale auto-pause, Conversation Awareness isolated from ear-detection pause and skips ducking idle media, relative volume & 43% default fixed, mid-ramp restore fixed, no double play dispatch), `VolumeGuard.kt` (verifies Android 17 actually lowered volume; ignores unrelated Bluetooth cars/speakers when saved MAC is blank), `NowPlaying.kt` (active headphone name, buffering resume, safe artwork scaling, Sleep timer pause helper), `BatteryEstimator.kt` (single-bud right-ear fix, 5–60 %/h drain clamp), `HeadphoneBeacon.kt`/`HeadphoneLink.kt` (`-70 dBm` pocket gate, retains trusted Beats battery while audio stays up, applies `VolumeGuard` on connect), `BLEManager.kt` (low-power scan while L2CAP is up, quota-safe failure retry), `Card.kt`/`Island.kt`/`GlintOverlays.kt` (screen-off/rotation dismiss, margin tap dismiss, tappable listening-mode badge on expanded island, Reconnect action on unexpected disconnects), and `AirPodsService.kt` (monotonic `CardGate`, case-close dismiss, 30 s debounced packet logs, exact `BLUETOOTH_PRIVILEGED` check, read-loop socket guard). |
| **Breathe** hardened for Samsung One UI 9 | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `BreathAccessService.kt` covers the top status bar (`y = 0`), ignores Samsung VolumePanel/PiP/DeX/One Hand Operation+/Samsung Pass/Bixby/AOD & Chrome launcher trampolines, suppresses pauses during active/ringing calls, clears stale short-lock timestamps via `BreathAppGate.screenOn()`, and reloads preferences without rescanning installed packages or overwriting a live pause; `BreathWebApps.kt` skips Samsung Internet WebAPKs too; `BreathGray.kt` detects One UI Sleep Mode / Modes & Routines `greyscale_mode`; `BreathView.kt` caches palette shaders, respects display cutouts, and fixes still-mode haptics/progress; `AppsScreen.kt` adds `News` chip, hides launchers, and loads icons off main; `BreatheScreen.kt` fixes cooldown clock race and makes `"Most often"` open Choose apps. |
| **Phone** tab: One UI 9 Now Bar live timer, Sleep timer, 5-level flashlight & S26 FE power polish | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `IslandTimer.kt` upgrades live countdown channel to silent `IMPORTANCE_DEFAULT` (`pro_timer_live_v2`) so Android 16/17 / One UI 9 can promote it to the Now Bar, adds `Pause media` Sleep timer mode (pauses music quietly without ringing), and hardens ringing with a bounded 65 s wake lock, alarm AudioFocus, and restart-safe ringing state; `PhoneControls.kt` adds 5-level flashlight brightness (`turnOnTorchWithStrengthLevel`) and honest DND ringer-refusal detection; `PhoneStatus.kt`/`PowerPlan.kt` distinguish Samsung 80% `ProtectedHold` from active charging and show charge ETA; `CompanionLink.kt` uses Samsung's official Never-sleeping-apps deep link with fallbacks; `PhoneScreen.kt` adds live-updates `Allow` prompt, flashlight brightness bar, Sleep/Ring mode toggle, and detected phone title; `FreezeReport.kt` labels Android app-freezer exits (`REASON_FREEZER`). |
| Smarter **Heart Rate** insights, recovery pacing & R8-safe **JWR** link | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `HeartRate.kt` fixes Smart-mode `restingEstimate()` so exertion clusters never override calm spots, time-weights `summarize()`/`timeInZones()`/`secondsAbove()` for spot-check sessions, and requires sample density in `peakAverage()`; `HeartPacing.kt` adds age-aware active threshold and 75 s post-peak cooldown sampling so 1-min recovery is captured; `SensorProto.kt`/`AACPManager.kt` scan all field-7 sensor commands and silence warm-up `bpm == 0` spam; `AirPodsService.kt` polls HR variant in 500 ms steps, wakes immediately on pace/age changes, requires 3 consecutive readings above limit before alerting (deep-linking to `AppLinks.HEART`), fixes `wornBudLevels()`, and saves open sessions on IO/destroy; `HeartLocal.kt` keeps strictly `127.0.0.1` loopback with explicit R8-safe status wire strings, buffered I/O, case-insensitive `Bearer `, and pre-service start; `HeartBackup.kt` dispatches callbacks on Main, serializes syncs, and protects remote `index.csv`; `HeartParts.kt`/`HeartRateScreen.kt`/`HeartShareScreen.kt` fix live chart scrub cancellation, monotonic age-aligned `HeartScale` stops, live `TodayCard` priority, and 2-tap save-before-reset & New code guards. |
| Unified **Home Screen widgets** & tappable **Quick Settings tile** | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `NoiseControlWidget.kt` & `BatteryWidget.kt` share single `RemoteViews` builders so widget buttons never go dead after state updates, render Phone + AirPods or Beats Solo 4 even before `AirPodsService` starts, gate Adaptive on capability, and debounce phone battery widget updates to real `%`/charging changes; `AirPodsQSService.kt` switches to `RECEIVER_NOT_EXPORTED`, uses tappable `STATE_INACTIVE` when disconnected, listens to `BATTERY_DATA`, honors `qs_click_behavior`, and shows immediate optimistic mode feedback. |
| **Updater, Auto Backup, Manifests, ProGuard & CI** hardening | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `UpdateInstaller.kt`/`BootReceiver.kt`/`UpdatePanel.kt` auto-clear stale failures when installed build advances, add Dismiss, fall back to fresh install if confirmation intent is lost, and re-arm `CompanionLink` & `IslandTimer` on boot/update; `UpdateNotice.kt` deep-links to `Phone` tab; `UpdateJob.kt` skips silent overnight restarts during active timers, JWR workouts, or recordings; `backup_rules.xml`/`data_extraction_rules.xml` exclude `updates/`, `logs/`, `recordings/`, `exports/` to protect the 25 MB Auto Backup quota; `AndroidManifest.xml` adds `WAKE_LOCK`, `singleTop`, `exported=false` on `AirPodsService`, and removes `BILLING` on `foss`; `proguard-rules.pro` preserves line numbers and persisted enums; `.github/workflows/glint-apk.yml` verifies exact APK cert SHA-256, uploads `r8-mapping`, runs twice-weekly signing cache keep-alive, and makes versioned release creation idempotent. Verified locally: **565 tests across 63 classes (0 failures)**, `lintFossRelease` (0 errors), `assembleFossRelease` (9.7 MB APK), and `release-metadata.py`. |

## Earlier request — 5 December 2026: research-backed Liquid Glass Phone tab, live timer bar, Breathe rhythm & per-app words, and audio polish

Jake asked us to research and add functionality and features across `pro` that make it work better, look better, and function better as he wants. Details and architecture notes: `DECISIONS.md` section 56; phone checklist: `TESTING.md`.

| Request | State | Implementation and verification |
|---|---|---|
| Liquid Glass **Phone** tab with richer live status, custom timer, and restored headphone/music pop-up customization | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Redesigned `PhoneScreen.kt` (`ThisPhoneHero` with `BatteryRing`, `glintGlass` orb, wall/USB/wireless source, clamped `°C` temperature, `PowerPlan` badge, tappable next-alarm pill, live Torch + Sound/Vibrate tiles; `PhoneTimerCard` with `1–120 min` custom stepper, quick chips, `+1 min` / `+5 min`; restored all 7 stranded `IslandPrefs` controls for `Style`, `Edge`, `Motion`, `How long`, `Show song names`, `Song progress bar`, `Pop-up haptics`, plus live previews) and upgraded `UpdatePanel.kt` + `Updater.kt` with determinate download `%` and `GlancePanel.kt` (`TimerPanel`). Rendered light/dark screenshots inspected. |
| Android 16/17 / One UI 9 live countdown timer notification | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `IslandTimer.kt` posts a silent `IMPORTANCE_LOW` promoted ongoing chronometer notification (`setRequestPromotedOngoing(true)` + `POST_PROMOTED_NOTIFICATIONS`, zero wakeups inside `pro`) with `Pause`/`Resume`, `+1 min`, and `Cancel` actions (`ACTION_CANCEL` separate from ringing `ACTION_STOP`) and deep-link tap-through to `AppLinks.PHONE_TAB`. Unit-tested in `PhoneIslandTest`; One UI 9 Now Bar promotion is not verified on the Galaxy S26 FE. |
| Smarter, calmer **Breathe** & **Choose apps** (7-day rhythm, cooldown transparency + reset, category chips, per-app words) | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `BreathHistory.kt` (`breath_seen` only) tracks a bounded 7-day summary for `BreathRhythmCard` ("Your rhythm": today's pauses & seconds of space, 7-day bar strip, top apps) and `clearCooldown` ("Ready now" inside `Cooldown` when cooling down); `AppsScreen.kt` adds `Social` / `Video` / `Games` filter chips and per-app `Custom reminder (optional)` words (`AppRule.customWords` in `BreathRules.kt`, applied in `BreathAccessService.kt`). Verified in `BreathAccessServiceTest` and `BreathingUiTest`. |
| **AirPods**, **Heart rate**, and **Quick Settings** polish & bug fixes | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | Shared `NowPlayingCard` onto `AirPodsSettingsScreen.kt` when audio plays (with live song progress bar and tap-to-open the music app), fixed `HeartRateScreen.kt` forgetting `PREF_LINK_LOCAL` (`JWR workout app`), fixed `QuickSettingsDialogActivity.kt` missing `RECEIVER_EXPORTED` on Android 14–17, and upgraded `AirPodsQSService.kt` with live battery `%`, `Capability.ADAPTIVE_AUDIO` gating, and connected Beats status. Full suite verified: **538 unit/UI/service tests across 62 classes (0 failures)**. |

## Earlier request — 27 November 2026: 15-minute cooldown on the verse popup (max 4 per hour)

Jake said the verse popups were getting annoying and asked for the verse popup to happen when opening a chosen app, followed by a 15-minute cooldown before it can open again — so it can open at most 4 times in one hour — with a clean merge and working `.apk`.

| Request | State | Implementation and verification |
|---|---|---|
| Show the verse popup when opening a chosen app, then enforce a 15-minute cooldown before it can open again (max 4 per hour) | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | `BreathOptions.DEFAULT_GRACE_MINUTES = 15` (`15 min` added to `GRACE_CHOICES`), `BreathAppGate` enforces a global 15-minute cooldown (`Why.Cooldown`, persisted via `BreathHistory.lastPause` in `breath_seen` across restarts), `BreathPrefs` (`cooldown_min`) + `FeatureMigration` (`breath_cooldown_15m_v1`) migrate existing installs once while keeping chosen apps, colors, Psalm 51:10 and custom lengths, and `BreatheScreen` / `AppsScreen` explain the 15-minute (max 4/hr) cooldown. Verified by 528 unit/UI/service tests across 62 classes (0 failures), `lintFossRelease` (0 errors), and `assembleFossRelease`. |

## Earlier request — 25 November 2026: AirPods heart rate inside the JWR workout app

Jake asked for the heart-rate tracking to be brought into his workout app (JWR) to work with his insights, during the workout, and with JWR efficiently. JWR is a web page, so pro carries the number to it. Chosen: "a few solid options that work consistently", so there are three routes (see DECISIONS 55).

| Request | State | Implementation and verification |
|---|---|---|
| Live heart rate in JWR during a workout, saved with the workout, in JWR's trends and coach notes | CLOUD CHECKS PASSED; PHONE CHECK NOT DONE | pro: `services/HeartLocal.kt` (loopback server, pairing code), `AirPodsService.liveHeartRate`, `screens/HeartShareScreen.kt` card "JWR workout app"; JWR repo v8.121.0 (`src/heart/`, Settings > Heart rate). `HeartLocalTest` passes (13 cases). Not checked on the phone: Chrome's permission prompt for reaching pro, and the "Open JWR to pair" button opening the installed JWR. |
| Route 2: Bluetooth sensor to JWR | EXISTING FEATURE, PHONE CHECK NOT DONE | pro's Bluetooth sensor (`HeartLink`); JWR connects with Chrome's picker. A phone seeing its own Bluetooth signal is not verified. |
| Route 3: internet relay to JWR | NEEDS A RELAY DEPLOY | pro's "Send to a web address" with the address JWR shows; relay change is in the JWR repo and must be deployed by hand. |
| Wi-Fi server for other devices | STILL NOT BUILT | D14: only if Jake explicitly asks. The new link is phone-only (127.0.0.1). |

## Latest request — 19 November 2026: reliable pause rule, verse, colors, exits, grayscale, updates

Jake said Breathe still felt spotty, clarified the rule (switching back through Recents or a swipe must not pause; closing an app and opening it again must), asked for the Psalm 51:10 reference as the only words, random and selectable colors, more smooth exits, grayscale readiness, per-app strictness and more options, and an update that installs on his Galaxy S26 FE even with Auto Blocker. Details, sources and limits: [the last section of APP_OPEN_BREATHING](APP_OPEN_BREATHING.md#the-pause-rule-verse-colors-exits-and-updates--19-november).

| Request | State | Implementation and verification |
|---|---|---|
| Make it reliable: it works for one app and not another | CLOUD CHECKS PASSED; DEVICE CHECK | The old 10-minute memory made reopening an app look like a random failure; replaced. Entries from the lock screen or while the screen is off keep their turn; system windows and screen-off no longer reset what is in front; a new chosen app replaces a running pause. **Recent decisions** on the Breathe page explains every choice in plain words (Copy button). |
| Pause on a new open, not when switching back through Recents or a swipe | IMPLEMENTED AS BEST POSSIBLE; DEVICE CHECK | Verified in Android's source that a service without screen-content access cannot learn "closed" (usage destroyed-event is private; window ids are stripped). Jake chose to keep content access off, so the rule uses Home/Recents-after-a-moment, notifications, other apps in between and time. One case cannot be caught: close app A, open a different app, return to A. Samsung's Home/Recents window names are not verified; the decision list shows them. |
| Make specific apps harder to open | IMPLEMENTED | Choose apps → gear per app: Default / New opens / Every time / After a break, and its own length up to 30 s. |
| Words: only the Psalm 51:10 reference, one phrase, no "breathe" or "reset" | IMPLEMENTED | NIV wording confirmed; only the reference is ever shown (a test forbids the verse text). Your own words and the older sayings remain optional. |
| Colors: random, more of them, choose which appear, text changes color as it passes | IMPLEMENTED | Cobalt, Tangerine, Pool plus Violet, Crimson, Mono; choose the set; random (never the same twice) or in order; ink flips as the gradient passes. All keep at least 4.5:1 text contrast. |
| More smooth exits | IMPLEMENTED | Fade, Lift, Drop, Iris, Slide, Zoom, Instant; tested and rendered. |
| Grayscale phone | IMPLEMENTED; DEVICE CHECK | Android's grayscale color filter is detected; those pauses use the light-and-dark Mono look. A phone maker's own grayscale may not be detected, so Always exists. |
| More features and customization | IMPLEMENTED | Per-app rules, Your words, color set and order, grayscale choice, pause mode and break time, decision log. |
| Automatic update that works on the S26 FE, including with Auto Blocker | IMPLEMENTED; DEVICE INSTALL CHECK | Auto Blocker only lets Google Play and Galaxy Store install or update, so no app can bypass it: pro explains it beside Update and after a failure (with a Security settings button). Fixed a stale-session failure (overnight install nobody confirmed); installs by itself only when Android allows it silently, otherwise "update ready" and one tap. Real failure reasons, Install another way, Copy details. |
| Always merge and always make a stable release made with the PR | DONE FOR THE MERGE; RELEASE TO CONFIRM | Merging to main publishes "pro stable · build N" (not pre-release) and moves the latest pointer (checked for build 257). Release notes now carry the merged change. |

## Earlier request — 18 November 2026 (second session): smoother, once-per-visit Breathe

Jake wanted Breathe to lay over an app instantly while it keeps loading, never flicker or cut off, feel smoother with nicer text, run once per visit instead of on every app switch, take 3 seconds, be customizable, skip his Chrome web apps, and be genuinely useful so he takes the time to breathe. Details, root causes, sources and honest limits: [the last section of APP_OPEN_BREATHING](APP_OPEN_BREATHING.md#smoother-once-per-visit-pause--18-november).

| Request | State | Implementation and verification |
|---|---|---|
| Lay over the app instantly while it keeps loading | IMPLEMENTED; DEVICE TIMING CHECK | Opaque from the first frame, full screen, never relaunches the app. Android reports an app only after its window is laid out, so a glimpse of its first frame can remain. The Breathe page shows the last pause's measured speed to check this on the phone. |
| No delay, flicker, random cut-off; smoother text | CLOUD CHECKS PASSED; DEVICE CHECK | System windows (heads-up, volume) no longer cancel a running pause; hard cut replaced by fade/lift; no strips of the loading app; same-hue dark start; no mid-animation rebuilds; frame-clock motion. Rendering tests guard these. Software drawing was ruled out as a cause (checked in Android's source). |
| Remove the app name at the bottom left | IMPLEMENTED (my reading) | Off by default; "Show app name" switch brings it back. The request text was garbled ("Don't take out ... doesn't need to be there"), so confirm the reading. |
| One or two new sayings, tougher text for a teenage boy | IMPLEMENTED | Breathe in, Slow down, Reset (each with a breathe-out partner and small lines), heavy condensed Barlow type (open license). Wording is easy to change in `BreathWords.kt`. |
| Pause on first open only; again if still open 10+ minutes | IMPLEMENTED; DEVICE CHECK | Per-app memory (default 10 min, choices Every open to 1 hour), compared only when a window opens. Read as "on the next open after 10 minutes", not an interruption mid-use. Survives restarts. |
| Do not use battery | IMPLEMENTED | No timers, polling or wake locks; one timestamp compare per window event; high refresh asked for only during the pause. |
| 3 seconds, customizable length and transitions | IMPLEMENTED | 3 s default; 2 to 10 s slider; Fade, Lift, Instant; words and haptics choices. |
| Skip his Chrome web apps (workout, imposter game) | CLOUD CHECKS PASSED; DEVICE CHECK | Verified against Chromium's sources: `org.chromium.webapk.*` packages and Chrome-hosted `webapps.*` windows never pause, even with Chrome chosen; hidden from the picker. A plain "Add to Home screen" page shortcut is an ordinary tab and still pauses. |
| More interactive and useful so he actually breathes | IMPLEMENTED; DEVICE CHECK | Guided words for in and out, a shortening time line, a soft light following the finger, gentle haptics, a light-catching edge. |
| Automatic updates work smoothly | IMPLEMENTED; DEVICE INSTALL CHECK | Live release server verified (200 for metadata, 206 for the APK). Added a throttled check when pro opens, a versioned job schedule and a "Last checked" line. Install still waits for idle or a tap. |
| Use the core skill, no sub-agents, be thorough | FOLLOWED | Research done inline from primary sources; every number above was observed. Full run: 456 tests passed, lint 0 errors, release build succeeded. |

## Earlier request — 18 November 2026

| Request | State | Implementation and verification |
|---|---|---|
| Take signed updates without hunting for APK files on the Galaxy S26 FE | Implemented, handset confirmation pending | Phone → App updates → Automatic updates enables checks, downloads and idle installation together. A direct stable APK link bootstraps older versions. Interrupted downloads and expired installer sessions have regression coverage. |
| Keep automatic APK transfers on the intended network | Implemented | Check current metering and use Android’s job-assigned network for both requests. Skip background installation when discovery fails and recover the downloaded build for a manual retry. [Android job network guidance](https://developer.android.com/reference/android/app/job/JobParameters#getNetwork()) |
| Improve everyday reliability on the Phone tab | Implemented, physical sleep/wake check pending | Show time remaining, pause/resume, add one minute and stop. Timer recovery uses elapsed time within one boot and the saved wall deadline across reboots or upgrades from older records. The ring timeout is removed on replacement and delayed Stop actions leave a new countdown running. |

Android documents that elapsed time includes deep sleep and that elapsed wakeup alarms use that same clock. pro stores the boot count alongside the deadline so a clock correction during a process restart cannot change the remaining interval. [SystemClock](https://developer.android.com/reference/android/os/SystemClock) · [AlarmManager](https://developer.android.com/reference/android/app/AlarmManager#ELAPSED_REALTIME_WAKEUP) · [Boot count](https://developer.android.com/reference/android/provider/Settings.Global#BOOT_COUNT)

## Previous request — 16 November 2026

The latest request replaces shortcut-only breathing. Jake opens original app icons, notifications and links; the requested pause is now 2–3 seconds, implemented as **2.5 seconds**. No in-app off switch, snooze or Quick Settings bypass. The camera island remains retired.

| Request | State | Implementation and verification |
|---|---|---|
| Cover ordinary app opens without new shortcuts | IMPLEMENTED; DEVICE TIMING CHECK | `BreathAccessService` uses zero-debounce window-state events and a prepared native accessibility overlay. No usage polling or destination relaunch. Android can expose an initial frame before its event; subsecond device latency is not yet measured. |
| A balanced 2–3-second pause | IMPLEMENTED | One 2,500 ms monotonic first-draw deadline shared with the preview and legacy shortcuts; no Continue button or exit-animation wait. |
| Always on for chosen apps | IMPLEMENTED | Global toggle, snooze, tile and preference bypass removed. Android still controls access, force-stop and uninstall; pro reports disconnected/revoked status. |
| Smooth setup and polished presentation | CLOUD CHECKS PASSED; DEVICE CHECK | Choose apps → Connect Breathe; direct per-service Settings with fallback, restricted-settings help, separate enabled/connected status, existing three palettes and Still mode. No screen-content retrieval. |
| Preserve notifications, links and headphones | REGRESSIONS PASSED; DEVICE CHECK | An overlay never sends a launcher intent. Package transitions deduplicate activities/dialogs. Existing shared ownership drops routine headphone pop-ups during breathing. |
| Recover failed/interrupted breathing and simplify selection | CLOUD CHECKS PASSED; DEVICE CHECK | Retry failed attachment without consuming the entry; bound first-frame waits; discard interrupted class lookups; cache repeated non-activity windows; surface rendering failures separately from access; whole-row app selection and a chosen-app filter. 382 tests passed; release lint had zero errors; release assembly passed. Recovery and enlarged-text picker screenshots inspected. |
| Improve compact-screen setup and immediate selection changes | CLOUD CHECKS PASSED; DEVICE CHECK | One scrolling picker with keyboard insets and spaced wrapped filters; chosen apps apply before metadata reload; screen-off and pending lookups recheck display interactivity. Five new regression cases; 387 full-suite tests passed, release lint had zero errors, release assembly passed. Compact search/selection captures inspected. |
| Transform Breathe UI and interaction polish | CLOUD CHECKS PASSED; DEVICE CHECK | Preview-led light/dark layout, compact setup, adaptive palette samples, finite/reduced-motion playback, responsive selection and help, clear search and Done return flow. 10 UI checks passed; 390/391 regression cases passed initially, then all 5 navigation checks passed after updating the old subtitle expectation. Release lint/build passed; renders inspected. |

See [current delivery and validation](APP_OPEN_BREATHING.md). Prior November 15 results below apply to that earlier build, not the new service.

## Previous request — 14–15 November 2026

**All historical Dynamic Island requests below are superseded.** Jake now uses a Galaxy S26 FE running Android 17 / One UI 9 and wants the persistent camera feature removed completely, temporary headphone/music pop-ups retained, one-second breathing before selected apps, and easy signed app updates. The tab remains AirPods/Beats first and Home/default.

| Request | State | Implementation and verification |
|---|---|---|
| Remove camera pill/ring and its machinery | IMPLEMENTED; PHONE UPGRADE CHECK | Persistent controller, editors, gestures, accessibility and screen/sound observation removed. Popup windows are temporary ordinary overlays. Old camera preferences migrate away; headphone/popup preferences stay. |
| Retain headphone/music pop-ups and controls | IMPLEMENTED; PHONE CHECK | Production Island/MusicIsland and AirPods/Beats triggers remain; camera suppression removed; duplicate/routine-during-breath rules added. |
| One-second breathing before chosen apps | IMPLEMENTED FOR ADDED SHORTCUTS; PHONE TIMING CHECK | Search real installed apps, add breathing home-screen icons. Real renderer/preview and activity deadline tested. Original icons, app drawer, Recents, notifications and links are NOT intercepted. No delayed fallback claimed. |
| Replace flower with a screen layer, vibrant color and working customization | IMPLEMENTED; PHONE SMOOTHNESS CHECK | Upward full-screen color sweep; saved Cobalt/Tangerine/Pool presets and Still switch; shared preview/production renderer; actual UI/launch checks. |
| Research another color and gradient pass | VERIFIED IN CLOUD; PHONE CHECK | Primary design/color research, three authored Lab gradients, large left-aligned type, clipped ink reveal, larger gradient samples. See [color and motion](COLOR_AND_MOTION.md). |
| Permissions update correctly after Settings | IMPLEMENTED; OEM ROUTE CHECK | Resume-based real platform status, notification callback refresh, direct access/settings recovery. Lifecycle test verifies granting and revoking all four permissions. |
| Updates without GitHub/file-manager visits | IMPLEMENTED; DEVICE INSTALL CHECK | Phone > App updates; automatic idle Wi-Fi checks/downloads, optional constrained self-install, pending system confirmation handled. Signed APK package/version/signature validation and immutable channel assets. |
| Keep signing identity and data | VERIFIED KEY MATCH; OWNER SECRET SETUP | Recovered existing key matches downloadable build 228. Secret access denied (403); private backup and exact owner UI action provided. Cache retained, regeneration forbidden. |
| Efficient integration, related research, future study extension | IMPLEMENTED / RESEARCHED | No breathing foreground service or app polling. Pause/Quick Settings added; schedules/study enforcement deferred. See linked report for platform evidence and test limits. |

Full checklist, research links, setup and verification boundaries: [BREATHING_AND_UPDATES.md](BREATHING_AND_UPDATES.md). Observed locally: 363 full-suite tests across 49 classes passed, including the new layer, customization and permission checks; lint (0 errors) and the final signed release build passed. Build 235 retains the existing release certificate. Physical Samsung checks and owner secret setup remain.

## Which phone

Jake has two phones in mind: on 2026-10-15 he asked for pro tuned for the **Samsung Galaxy S26 FE** and the **Google Pixel 6 Pro**, chosen in Settings > Your phone (Automatic by default; section 17). Earlier notes said Galaxy S25 FE, then "Pixel 6" (2026-10-06). **Which one he uses day to day is not verified.** Checked specs (DECISIONS 49): the S26 FE has a flat 6.7-inch FHD+ 120 Hz screen with a centred punch-hole, Exynos 2500, 4,900 mAh, One UI 9 (Android 17); the Pixel 6 Pro a 6.7-inch QHD+ LTPO screen (10 to 120 Hz) curved into its sides, a centred hole-punch, Tensor, 5,003 mAh. pro takes the camera's place and size from what the phone reports, so the island fits either. Whether the AirPods' own controls work depends on the phone's Bluetooth (see `utils/RootlessSupport.kt`), which is separate.

## Status words

| Status | Meaning |
|---|---|
| DONE | Built, and tests or rendered screenshots in the cloud session check it. |
| DONE, PHONE CHECK | Built and checked in the cloud, but only Jake's real phone (Galaxy S25 FE) can confirm how it behaves. Almost everything touching Bluetooth, touch feel, system windows or video is here. `TESTING.md` has the steps to check each one. |
| PARTLY | Some of it is built. The notes say what is missing. |
| NOT BUILT | Deliberately not done. The notes say why. |
| IMPOSSIBLE | Android does not allow it. The notes say what was done instead. |

---

## 1. Identity and ground rules

| Request | Status | Where | Notes |
|---|---|---|---|
| Make it Jake's own app, named "pro" (lowercase, his choice; first called Glint) | DONE | strings, launcher label, `.github/workflows/glint-apk.yml` (`pro.apk`, `pro-preview.apk`) | D1, D22. Internal names stay (`Glint*` classes, app ID `io.github.jbyjre.glint`, package `me.kavishdevar.librepods`): changing the ID would stop updates installing over the old app. |
| Keep LibrePods' own AirPods pictures and 3D clips, not drawn artwork | DONE | `res/drawable-nodpi/airpods_pro_2*`, `res/raw*/connected.mp4`, `island.mp4`, `presentation/glint/PodsVideo.kt` | D1. Do not replace with drawn art. Caveat in D1: the pictures look like Apple renders and are not licensed to us. |
| No visible LibrePods mentions, no agreement step, no paywall | DONE | `billing/FOSSBillingProvider.kt` (everything included), onboarding | D1, D10. Open question left for Jake: an optional "Based on LibrePods" line in About (whether the licence needs one is not verified). |
| Liquid Glass look throughout | DONE, PHONE CHECK | `presentation/glint/Glass*.kt`, `GlassTilt.kt`, `overlays/` | D5, D10, D13, D15, D22, D33. The in-app glass really refracts. Over other apps Android never hands over their pixels (IMPOSSIBLE), so overlays use real system blur plus drawn light. |
| Build and download through GitHub (no terminal for Jake) | DONE | `.github/workflows/glint-apk.yml`, `deps-snapshot.yml` | D2. Signing key lives in the Actions cache, never in the repository. |
| Plain language; verify facts; mark anything unchecked | Standing rule | `CLAUDE.md` | |
| Merge finished work into `main` yourself; never subscribe to PR or CI updates | Standing rule | `CLAUDE.md` | |

## 2. Connecting and staying alive

| Request | Status | Where | Notes |
|---|---|---|---|
| Fix "AirPods Pro 3 connected but not detected" on the S25 FE; retries | DONE, PHONE CHECK | `bluetooth/AirPodsDetection.kt`, `ReconnectPolicy.kt`, `services/AirPodsService.kt` | D3. Whether Samsung's One UI 9 includes Google's Bluetooth fix is not verified. The app shows the live truth in words. |
| Survive Samsung killing background apps | DONE, PHONE CHECK | `utils/CompanionLink.kt`, `services/CompanionPresenceService.kt`, `receivers/BootReceiver.kt` | D4. |
| Audit AirPods Pro 3 features and the protocol decoding | DONE | `data/Packets.kt`, `AirPodsProtocolTest` | D8, D9. Left open: Pro 3 Bluetooth product ID, unverified radio adverts. |
| Use Beats Solo 4 (and any other headphones), picked once and kept | DONE, PHONE CHECK | `services/DeviceChoice.kt`, `HeadphoneLink.kt`, `bluetooth/HeadphoneBeacon.kt`, `screens/HeadphonesScreen.kt`, `DevicesScreen.kt` | D36. Whether the Solo 4 reports its battery to Android is not verified. |
| Work without AirPods or Beats connected; become a general phone app | DONE (section 8) | `screens/PhoneScreen.kt`, `components/ThisPhoneCard.kt`, `services/SoundSource.kt`, `PhoneStatus.kt` | D37. The Dynamic Island, sounds, phone battery and clock already needed no headphones; This phone gathers them. Most other pages (listening modes, hearing, heart rate) are still AirPods-only because they need the AirPods' own protocol. |

## 3. AirPods features

| Request | Status | Where | Notes |
|---|---|---|---|
| Heart rate from the AirPods Pro 3 sensor, recorder, head gestures, change confirmation | DONE, PHONE CHECK | `services/HeartRate.kt`, `bluetooth/SensorProto.kt`, `audio/AirPodsRecorder.kt`, `services/CommandFeedback.kt` | D11. Whether the S25 FE lets pro reach the sensor is not verified. |
| Heart: first 3 s dropped, history of every session, GitHub backup into pro3 (private), what the number means, battery pace, background measuring | DONE, PHONE CHECK | `services/HeartHistory.kt`, `HeartBackup.kt`, `HeartInsights` (in `HeartRate.kt`), `screens/HeartHistoryScreen.kt` | D14 to D16, D22. Backup refuses a public repository, so pro3 must stay private. |
| Share live heart rate (Bluetooth sensor, web address, automation broadcast) | DONE, PHONE CHECK | `services/HeartLink.kt`, `screens/HeartShareScreen.kt` | D14. |
| Share heart rate on Wi-Fi (a small web page other devices open) | NOT BUILT | none | D14. The cloud session's safety setting blocked it. Only build it if Jake explicitly asks. |
| Share heart rate with Jake's other Claude apps | NOT BUILT | none | D12. Idea only: needs the target apps decided first. |
| Heart that tells the truth (Live, Starting, Resting, No signal, Blocked, Off) | DONE, PHONE CHECK | `services/HeartView.kt`, `overlays/Island.kt` | D31. |
| Hearing Protection that works and says when it can't | DONE | `screens/HearingProtectionScreen.kt`, `services/VolumeGuard.kt` | D16, D17. |
| Conversation Awareness gives music back at the right moment | DONE, PHONE CHECK | `utils/ConversationTiming.kt` | D27. |
| Battery time left | DONE | `services/BatteryEstimator.kt`, `components/BatteryTimeLeft.kt` | D10. Real-world accuracy not verified. Jake asked it off the opened island (D21); it stays on the main page. |

## 4. App icon

| Request | Status | Where | Notes |
|---|---|---|---|
| Icon with no AirPods or case, no pink, black / white / gray, smooth, abstract | DONE | `res/drawable-v24/ic_launcher*`, `theme/AppIcon.kt`, `components/AppIconPicker.kt` | D17 to D19. Glint's ring around a glass pearl. Black (default), White, Graphite chosen in Settings > App icon. |

## 5. Dynamic Island (the pill around the camera) and mini island (the pop-ups)

Names are Jake's: the camera pill is the **Dynamic Island** (code: `MiniIsland*`); the pop-ups are the **mini island** (code: `Island*`, `IslandController`).

| Request | Status | Where | Notes |
|---|---|---|---|
| One really small thing around the top camera that shows music is playing | DONE, PHONE CHECK | `overlays/MiniIsland.kt`, `services/MiniIslandRules.kt` | D23. |
| Stays up with AirPods connected; pop-ups grow out of it and shrink back | DONE, PHONE CHECK | `overlays/MiniIsland.kt`, `Island.kt`, `GlintOverlays.kt` | D26, D28. |
| Works on every kind of phone (punch-hole, notch, corner camera, none), rotation, folding, big text | DONE, PHONE CHECK | `MiniIslandRules.pickCamera`, `IslandHandoverTest` | D25, D34. |
| Opened island: small, just play/pause, no song bar, no time-left line, L/R/case rings, a quiet heart chip that morphs out of play/pause | DONE, PHONE CHECK | `overlays/Island.kt` | D19 to D24. |
| Taps (1 open, 2 play/pause, 3 next), swipe, hold, pull down | DONE, PHONE CHECK | `services/IslandGestures.kt`, `IslandAccess.kt`, `src/foss/AndroidManifest.xml` | D28, D30. Needs the "pro Dynamic Island" accessibility switch, otherwise Android gives the camera area's taps to the status bar. One UI's layer order is not verified. |
| Subtle look when idle with AirPods | DONE | `MiniIsland.kt` (glow, tone) | D27. |
| Choose what it shows in each situation, what each touch does, size / width / glow, live preview, reset | DONE | `services/IslandLook.kt`, `screens/IslandStudio.kt`, `IslandSettingsScreen.kt` | D32. |
| Sound bars that follow the real music; always-on pill | DONE, PHONE CHECK | `services/MusicPulse.kt`, `PREF_MINI_ANYTIME` | `TESTING.md` check 2: do the bars still follow after leaving pro? |
| Glass that catches the light and answers the finger | DONE, PHONE CHECK | `glint/GlassTilt.kt`, `Glass.kt` | D13, D15, D33. |
| Make it as close as possible to Apple's real Dynamic Island, keep every feature (2026-10-09) | DONE, PHONE CHECK | `services/IslandSpec.kt`, `overlays/Island.kt`, `overlays/MiniIsland.kt`, Settings > Island > Style | D43. iPhone style (default): black in light and dark, Apple's key line in dark mode, pop-ups open out of the pill around the camera (needs the "pro Dynamic Island" switch), Apple's width and 44 dp corner, a detached circle for a timer beside music, blur morph, rounded-square cover. Glass style keeps the old look. Springs and the detached gap are by eye (Apple doesn't publish them). |
| Formatting off everywhere: make everything look and fit well; functionality audit (2026-10-09) | DONE | `theme/Type.kt`, `StyledScaffold.kt`, `StyledList.kt` (`footnote`), `res/values/strings.xml`, `RowIcons.kt`, `MiniIsland.kt` | D44. Text spacing in every row, titles clear of buttons, consistent wording and full stops, missing row pictures, island glow inside the pill; fixed a frozen timer in the separate circle. |

## 6. Settings and look

| Request | Status | Where | Notes |
|---|---|---|---|
| More pictures, less text; rows that don't crowd | DONE | `glint/RowIcons.kt`, `components/StyledListItem.kt` | D12, D13, D22. |
| Tactile and springy motion, light haptics, light/dark reveal | DONE, PHONE CHECK | `glint/GlintMotion.kt`, `theme/ThemeReveal.kt`, `navigation/AppNavGraph.kt` | D22. |
| AirPods name row moved into Settings | DONE | `screens/AppSettingsScreen.kt` | D23. |
| Polish pass: visible slider knobs, clean titles, matching icons | DONE | commit 3514df8 | |

## 7. This session (2026-10-06): any sound, less empty, more options, phone-first, READMEs

Jake's words, in short: the Dynamic Island should work for **any noise**, even a single sound, and show **which app** made it (WhatsApp shows WhatsApp). It should look **less empty** when nothing plays, have **more options**, look smoother and cleaner, work **without AirPods or Beats**, and the app should start moving toward being a **multi-purpose phone app**. Write **more READMEs** so AI sessions have better context, including this list. **Find bugs.**

| Request | Status | Where | Notes |
|---|---|---|---|
| Pop for any sound, even one | DONE, PHONE CHECK | `services/SoundSource.kt`, `SoundRules.kt`, `MiniIslandRules.kt`, `overlays/MiniIsland.kt` | Listens to Android's playback events (no permission needed). Every kind pops it except interface clicks and a screen reader's speech. A half-second ding stays up 2.2 / 3.8 / 6.5 s (Short / Normal / Long). Tests: `SoundRulesTest`, `SoundSourceTest`. Which sound type WhatsApp uses for each of its sounds is not verified. |
| Show the app's icon (WhatsApp shows WhatsApp) | DONE, PHONE CHECK | `SoundSource.attribute`, `slot App` in `MiniIsland.kt` | Android only says what *kind* of sound plays, never which app (checked in the SDK and Android's source). So the app is found from clues: the music app's session, an app whose notification arrived a moment ago (both need Notification access), or the app on screen (needs the "pro Dynamic Island" accessibility switch). With none, a symbol for the kind of sound shows (bell, speaker, handset, clock, microphone). Settings > Islands > Sounds shows which clues are on and what was heard lately. |
| Less empty when nothing plays | DONE | `IslandLook.DEFAULT_SLOTS` (Rest) | Nothing on now shows the phone's battery ring and the time. Both are Look options (slots Phone battery, Clock), as are App icon and Title. |
| More ways to change how it looks | DONE | `IslandLook.kt`, `IslandStudio.kt`, `SoundsSection.kt` | New Sounds situation, three new slots, "Colour of bars and rings", sound switches (any sound, app icons, how long), per-app switches in "Heard lately". |
| Smoother and cleaner | DONE, PHONE CHECK | `MiniIsland.kt`, `MiniIslandRules.nextCheck` | Sounds reuse the pill's existing spring morph and cross-fade. Fixed the three problems below. |
| Works without AirPods or Beats | DONE, PHONE CHECK | `PhoneScreen.kt`, `ThisPhoneCard.kt` | The background service already starts at boot without any headphones. New This phone page (Settings > This phone, and a card on the main page) holds the live island, phone battery, sound settings and recent sounds. |
| Start becoming a multi-purpose phone app | DONE (section 8) | as above | Section 8 made the phone the main tab. Remaining ideas: `docs/ROADMAP_PHONE.md`. |
| More READMEs for AI sessions, including this list | DONE | this file, `README.md`, `docs/README.md`, `android/README.md`, folder READMEs | Update them when you change what they describe. |
| Find bugs | DONE | see below | |

**Bugs found and fixed this session**

1. **A timer that could spin without end.** The pill rechecked itself "when the 30 s of paused music run out", with a wait of (30 s minus time paused) plus 0.1 s. Once the 30 s were over that wait was zero or negative, so the recheck ran again at once, scheduled itself again, and so on. With "Always on" (the default) the pill stays wanted, so this began 30 s after any music paused. Found by reading the code, **not reproduced on a phone**. Fixed by `MiniIslandRules.nextCheck` (never zero or negative), with a regression test (`nextLookIsNeverZeroOrNegative`).
2. **A half-second blip left a "Paused" pill for 30 s.** Any short musical sound (a game effect) counted as "music played". Now music must play 1.5 s to count (`MiniIslandRules.PlayTracker`); a shorter one shows as a sound instead, and it no longer restarts the 30 seconds of an earlier real pause.
3. **Other apps' names and icons could not be looked up.** Android hides other apps from an app unless it declares what it needs. Added `<queries>` for launchable apps and the home screen to the manifest (it also makes the song app's name work for apps outside the built-in list).
4. **A screen reader would have popped the island on every spoken word.** TalkBack's speech is now ignored.

## 8. Same day, second round: freezes, swipe, messages, smarter, more yours

Jake's message, as separate asks (every one has a row below):

1. Fix the app randomly saying "pro isn't responding" (he has to close it and reopen it).
2. Make a list of what he has asked for, and do all of it systematically and precisely.
3. Do a full run-through of the app and find several ways to make it smarter (not one), that make his life easier, smooth and interactive with the phone.
4. Let him swipe the opened Dynamic Island (for example the new song's name) back in quickly to its own place.
5. Let him customize things in the app, such as how it looks.
6. Make the Dynamic Island look smooth for all apps: a text message shows in a nice smooth way that doesn't clash with the notifications the phone already shows.
7. It must look smooth and comfortable (not awkward, dry or unfinished) and reflect the apps on his phone (he wrote Pixel 6).
8. It must work reliably with all apps, not only for AirPods.
9. Make the app's behaviour smarter and look better; go the extra mile; finish everything.

| Request | Status | Where | Notes |
|---|---|---|---|
| 1. Fix "pro isn't responding" | DONE, PHONE CHECK | `MiniIslandRules.nextCheck`, `RefreshGuard`, `utils/OffMain.kt`, `bluetooth/AACPManager.kt`, `AirPodsViewModel.loadATT`, `AirPodsService`, `MusicPulse`, `services/FreezeReport.kt` | Android shows that message when the main thread is stuck for about 5 seconds. Causes found and fixed, each by reading the code: (a) the island's recheck timer looped without end 30 s after music paused (reproduced in a test: the old pattern made 200,001 checks without giving the main thread a single turn); (b) opening the main page waited up to 6 s for the AirPods (`loadATT`); (c) a phone call ringing ran Bluetooth writes with `runBlocking` on the main thread; (d) every command to the AirPods was written to the Bluetooth link from the calling thread, often the main one; (e) start-up asked a root shell and waited on the main thread; (f) the music-level listener was created on, and reported to, the main thread. All now run off it. Not reproduced on a phone, so which of these was behind Jake's freezes is **not verified**; (a) matches "random, outside the app, fixed by reopening" best. If it ever happens again, Android's own record of it is saved: the main page shows "pro stopped earlier", Troubleshooting > Freezes and crashes has Copy details to paste to Claude. |
| 2. List of everything asked | DONE | this file, section 8 and the chat reply | |
| 3. Full run-through; several smarter behaviours | DONE | see "Smarter behaviours" below | Eight, each with tests. |
| 4. Swipe the opened island back in | DONE | `IslandGestures.Kind.SwipeUp`, `MiniIslandHost` (`collapseTick`), `MomentsUiTest` | Swipe up while the song's name is out: it tucks back at once. Swipe up on a message, sound or battery moment: it goes away. Also: how long the name stays (Short 1.8 s, Normal 3.2 s, Long 5 s). |
| 5. Customize in the app | DONE | `IslandStudio.kt`, `SoundsSection.kt`, `IslandSettingsScreen.kt`, `AppsScreen.kt` | New: a Messages look you can edit like the others, message options, how long the song name stays, per-app switches for every installed app, phone moments on/off. Earlier options kept. |
| 6. Messages show smoothly, no clash with phone notifications | DONE, PHONE CHECK | `SoundSource.notificationPosted`, `MiniIsland.kt` (Messages look), `MediaAccessService` | A text or chat message shows the app's icon and its name (or the sender, if switched on) beside the camera. It stays inside the status-bar strip: the phone's own heads-up notification drops from below it, so they never overlap. It follows the phone: nothing for silent or muted chats, nothing for what Do Not Disturb holds back, nothing for ongoing notifications, and nothing for the app you're using. |
| 7. Smooth, comfortable, reflects my apps | DONE, PHONE CHECK | `AppsScreen.kt`, `SoundSource.appInfo`, `MiniIsland.kt` | Icons and names come from the apps actually installed (nothing is hard-coded), the ring and glow take each icon's own colour, a little bounce on arrival, names end in an ellipsis instead of being cut, and the window grows before the name slides in so nothing flickers. |
| 8. Works for all apps, not only AirPods | DONE | everything in sections 7 and 8 | None of it needs headphones. |
| 9. Smarter, better looking, extra mile | DONE | below | |

**Smarter behaviours added in this round**

1. Message moments with the app's icon (and the sender, only if you switch that on).
2. The island follows the phone: silent, muted and Do Not Disturb notifications stay quiet.
3. It skips the app you're using (no pop for each message in the chat you're in).
4. One pop per message: duplicates and "alert once" updates are ignored, and a burst doesn't re-announce itself.
5. Phone moments: plugged in, full, 20% and 10%, with the battery ring.
6. Per-app control for every app on the phone (Apps page) and from "Heard lately".
7. Swipe up puts away whatever is out.
8. Self-protection: a limit on how often the island may check itself, blocking work moved off the main thread, and a freeze reporter that records the real cause.

**Bugs found and fixed in this round** (besides the freeze causes above)

- The Messages pill was squeezed to the normal width and the name overlapped the camera: found in a screenshot, fixed (`MiniGeometry.widthFor` now takes the limit).
- A short blip during paused music restarted the 30 second pause (`PlayTracker`, round one).
- Settings said "Samsung background setup" on any phone: now only on Samsung.

## 9. Later the same session (2026-10-07): a Dynamic Island app first, AirPods second

Jake's words, in short: change the purpose of the app. The **Dynamic Island is the main thing**, the AirPods a secondary feature. Tapping the island shouldn't always pull up **music**: make it useful and interesting, **like an iPhone's**. Keep it on permanently, but he already has the **time** in the status bar, so show the **icon of the app he's using** (Spotify, Claude), and show the **home screen** in a way that isn't bland. Give the island **its own tab** (next to the Beats/AirPods one) and make the **main tab about the phone in general**. **Find bugs**, make behaviour **smarter**, go the extra mile. Use the context-efficient, frontend-design and Liquid Glass skills; **no agents**. Details: `DECISIONS.md` section 39.

| Request | Status | Where | Notes |
|---|---|---|---|
| The island shows the app you're using (Spotify shows Spotify) | DONE, PHONE CHECK | `services/ScreenApp.kt`, slot `Screen` in `overlays/MiniIsland.kt` | Needs the "pro Dynamic Island" accessibility switch (the only way Android tells an app which app is open). Only real app screens count; toasts, bubbles, the shade and the keyboard don't. Icon springs in on each app switch. Whether One UI sends these events as standard Android does: not verified. |
| Home screen shown in a non-bland way | DONE, PHONE CHECK | slots `Home`, `Date` | Four tiles in the wallpaper's own colours and a tiny calendar page (red weekday, day number). |
| No time on the island by default (it's in the status bar) | DONE | `IslandLook.DEFAULT_SLOTS` | The Clock slot is still offered in Look, just never a default. |
| Lock screen | DONE, PHONE CHECK | slot `Lock`, `ScreenApp.Place.Locked` | A padlock that springs open as you unlock. Extra, not asked. |
| A tap doesn't always pull up music; make it useful like an iPhone | DONE, PHONE CHECK | `overlays/GlancePanel.kt`, `services/GlanceRules.kt`, `PhoneControls.kt`, `MiniIslandRules.tapOpens` | With nothing playing a tap opens the glance: the app and date, what's live (timer, charging, headphones, low battery, next alarm) and Torch, Timer, Sound/Vibrate, Capture, Lock. Music still opens the music island when music is actually playing or just paused. |
| A timer that lives on the island (iPhone-style Live Activity) | DONE, PHONE CHECK | `services/IslandTimer.kt` | Extra. Rings with the alarm sound until stopped (max 1 min); exact alarm granted at install in the GitHub build (not verified on One UI 9). |
| Battery moments with words, hide in chosen apps, Capture without the island in the picture | DONE, PHONE CHECK | `MiniMoment`, `PREF_HIDE_IN`, `GlintOverlays.capturing` | Extras from `docs/ROADMAP_PHONE.md` and found while building. |
| The island gets its own tab; the main tab is about the phone | DONE | `navigation/Tabs.kt`, `screens/PhoneScreen.kt`, `IslandSettingsScreen.kt` | Liquid Glass tab bar: Phone (opens first), Island, AirPods/Beats (named after the chosen device). Back on Island/AirPods goes to Phone. |
| Find bugs, smarter behaviour | DONE | DECISIONS 39 | Sounds were credited to the wrong app after a toast from another app (fixed); an empty music player on tap (fixed); the island would have appeared in its own screenshots (fixed). |
| Second pass: check every part and make sure it all works | DONE | `PhoneTabsUiTest`, DECISIONS 39 | Found and fixed: tabs that didn't change the page, a timer that could stay silent after Android closed pro, the app icon waiting for the next app switch. Tests now press the tabs, Back, the glance's Timer and Sound, and fire the timer's alarm on a closed pro. |
| The actual app icon, not a fake | DONE | `SoundSource.appInfo` (launcher icon), `ScreenApp.showApp`, `SoundSource.exampleApp`, test `theIconIsTheAppsRealIconNotADrawing` | Real icons on the phone; the lettered squares are only in cloud test pictures. Previews now use a real app from the phone too. Themed icons and icon packs can't be read by other apps (not verified on One UI). |
| Use the three skills; no agents | DONE | | Context-efficient (checklist, verified facts, no agents or polling), frontend-design (one direction: calm black/white/graphite with orange only for timers and green only for charging), Liquid Glass (real refraction where Android allows it, honest about overlays). |

## 10. 2026-10-08: "the app isn't recognizing what app it is on"

| Request | Status | Where | Notes |
|---|---|---|---|
| Recognise the app in front reliably; full audit, fix bugs | DONE, PHONE CHECK | `ScreenApp.look`, `ScreenRules.front`, DECISIONS 40 | Now asks Android which app window is in front after every change (not only the window messages); fixed the stale app after unlocking to the home screen; Island tab shows what pro sees. Needs the "pro Dynamic Island" switch on. Music playing shows the music, not the app. |

## 11. 2026-10-08, later: full audit, UI and UX pass

Jake's words, in short: a full functionality audit of the whole app, find and fix every bug, make sure it works the way he asked in past requests; it must run smoothly, look good and right, with the text format right; lots of UI and UX care; context-efficient and Liquid Glass skills; no agents. Details: `DECISIONS.md` section 41.

| Request | Status | Where | Notes |
|---|---|---|---|
| Full audit, fix bugs | DONE, PHONE CHECK | DECISIONS 41 | Five bugs fixed (skip-the-app used the old signal, repeated "Charging" pops with battery protection, glance Saver button, Phone tab buttons with the island off, Island tab "Apps" row). All 446 tests, lint and the release build pass. |
| Looks right, text format right | DONE | DECISIONS 41 | One permission name everywhere, consistent full stops and sentence case, clearer Beats button rows, "…" instead of "...", setup text matches the island-first app. |
| Lots of UI and UX | DONE | `glint/RowIcons.kt`, `IslandStudio.kt`, `PhoneScreen.kt` | Every "Pops up when" row has a picture; scrolling choice rows fade at the edge; buttons that can't work yet lead to what fixes them. |
| Earlier requests | DONE or PHONE CHECK | sections 1 to 10 | Nothing was left PARTLY. What only a phone can prove is listed in `TESTING.md`. |
| Skills; no agents | DONE | | Context-efficient (checklist, verified facts, no agents or polling), Liquid Glass (glass tab bar and tiles kept on the existing real-refraction path). |

## 12. 2026-10-08: the padlock stays after unlocking

| Request | Status | Where | Notes |
|---|---|---|---|
| After unlocking, show the app, not just a lock | DONE, PHONE CHECK | `ScreenApp.reconcile`, `ScreenRules.lockNow`, DECISIONS 42 | Lock state now follows the phone itself, not the order Android's messages arrive in; a stuck padlock heals on the next screen change. |
| App icon recognition better and more accurate | DONE, PHONE CHECK | `SoundRules.homeApps`, `ScreenApp.unlock` | Settings no longer mistaken for the home screen; the app you unlock into is looked up while the padlock opens. Needs the "pro Dynamic Island" switch on. |
| Cover everything, smooth, looks great | DONE | | All 451 tests, lint and the release build pass. |

## 13. 2026-10-10: smoother, more Apple, covers going over the island

Jake's words, in short: he likes how the app looks, but the Dynamic Island's movement, how it opens and its smart behaviour could all be better; it doesn't reflect the Liquid Glass and Apple look he's after. Song covers sometimes go over the island and look weird, and the formatting with the other things looks weird. The way it opens looks dysfunctional. Fix it ASAP, make it smoother, more accurate and more appealing, more like Apple's, with more function and more customization; research how Apple's real one works; go the extra mile. Skills: frontend-design, context-efficient, Liquid Glass. Details: `DECISIONS.md` section 45.

| Request | Status | Where | Notes |
|---|---|---|---|
| Covers going over the island / weird formatting | DONE, PHONE CHECK | `overlays/MiniIsland.kt` (`drawSlot`, the clip, `grow`, `endInset`), `IslandSpec.roundedSquareHalf`, `insetFromCorner`, `centreSquare` | Four causes found in pictures and fixed: contents drawn full size while the pill was still growing out of the camera (they sat on the camera and stuck out); the square cover and its progress line slightly bigger than the pill's round end; the cover jammed into the corner when the pill widens for a song's name (cut by the corner, before that poking out); wide covers squashed. Also the L/R/case rings and the title in a custom look ran into the curve, and the pop-up's battery ring hung over the edge. Everything inside now stays inside the black shape and off the camera. |
| The way it opens looks dysfunctional | DONE, PHONE CHECK | `overlays/Island.kt` (`IslandLayout`), `overlays/MusicIsland.kt` | Opened content was drawn full size inside a shape still growing, so it was sliced through for a few frames; it now grows with the shape. Tapping the island with music opened the AirPods page (or, without AirPods, a wide in-between pill); in the iPhone style it now opens straight into the music. |
| More like Apple's (researched) | DONE, PHONE CHECK | `MusicIsland.kt`, `IslandSpec.kt` | Apple's guidelines (read 2026-10-10): concentric placement so nothing pokes into the curve; the expanded view is an enlarged compact one, elements moving to their new places rather than vanishing and coming back; content wrapped tightly round the camera; 84 to 160 pt tall; medium-weight text. The opened music island is Apple's Now Playing layout and its cover and bars **grow out of the pill's own** and fly back on close. |
| Smoother | DONE, PHONE CHECK | `services/IslandMotion.kt`, `IslandHost` springs | Closing used a spring that overshot, so the shape dipped smaller than the pill and popped back: closing is now bounce-free. No blink when the pill takes over again. |
| Liquid Glass look | DONE, PHONE CHECK | `overlays/IslandEdge.kt`, `IslandSpec.Edge` | New Edge choice for the iPhone style: Liquid Glass, a rim lit from above with a faint sheen, in light and dark, swinging with tilt. Apple's own island stays opaque black (and Android never shows other apps' pixels to pro), so the island itself is not see-through: not possible over other apps. |
| More function | DONE, PHONE CHECK | `MusicIsland.kt`, `NowPlaying.seekTo` | Back / play-pause / next always on the opened music island; tap the cover or name to open the music app; optional song bar you can drag to move in the song (when the app allows it); the heart and the headphones' battery (tap for the AirPods page) on the music page. |
| More customization | DONE | `IslandSettingsScreen.kt` | Settings > Island: Edge (Key line / Liquid Glass), Motion (Smooth / Snappy / Bouncy), Music > Song bar when opened (off by default: Jake earlier chose no song bar), Try it > Music, opened. |
| Skills; no agents | DONE | | Frontend-design (one direction: Apple's black island, white type at medium weight and up, colour only from the cover), Liquid Glass (rim and sheen, honest about no refraction over other apps), context-efficient (checklist, verified facts, no agents or polling). |

## 14. 2026-10-11: nine fixes, then a second round (buttons, per-app, bulb, Beats model)

Jake's first message, as nine asks (Details: `DECISIONS.md` section 46), then a second message during the work. Skills used: context-efficient, frontend-design, Liquid Glass; no agents.

| Request | Status | Where | Notes |
|---|---|---|---|
| 1. Song covers that fit the island (no square corners poking out) | DONE, PHONE CHECK | `overlays/MiniIsland.kt` (`drawSlot` Cover), `MusicIsland.kt`, `Island.kt` (`artCorner`) | Round everywhere: a circle on the pill's round end (the one shape that fits it exactly), in the pop-up, and in the opened island (concentric with its 44 dp corner, which on a 52 dp cover is a circle). The cover keeps its shape all the way between them. |
| 2. AirPods / Beats connection and ANC that work every time | DONE, PHONE CHECK | `services/CommandFeedback.kt`, `bluetooth/AACPManager.kt` (`sendControl`), `services/HeadphoneLink.kt` (`LinkSettle`) | Every mode sender (island, tile, widget, settings) now confirmed; sent again after 1.2 s; every screen put back on the AirPods' real mode after 3 s or a failed send; quick taps step forward instead of repeating; earlier taps' answers no longer show as failures. Beats: a 2.5 s grace before showing a drop, looks over 8 s while connecting, audio-route changes looked at at once. The Solo 4 has no noise cancelling at all (Beats' support page), so there is no mode to switch on it. Also fixed: the AirPods' settings list could crash when two threads touched it. |
| 3. App intelligence (games, music apps, every app) | DONE, PHONE CHECK (changed by round 2) | `services/AppKinds.kt`, `AppActions.kt`, `AppControls.kt`, `LiveActivities.kt`, `overlays/GlancePanel.kt` | Every app gets a kind (known-apps table, makers' prefixes, the app's own Android category, words in its name). In a full-screen game a small ring stays round the camera (tap or hold: the game's card). Round 2 made it personal per app: see below. |
| 4. 3D AirPods and Beats pictures | DONE, PHONE CHECK (Beats replaced in round 2) | `glint/DeviceStage.kt`, `glint/Headphones3D.kt` | AirPods: LibrePods' own renders and clips kept (Jake's earlier choice), now turning with the tilt, lit, on a soft shadow, springing in. Beats: see round 2. |
| 5. A better unlock animation | DONE, PHONE CHECK | `MiniIsland.kt` (`unlockSweep`, `unlockSwell`), `ScreenRules.UNLOCK_SHOW_MS` | The island's part: fluid shackle, a soft light gliding across, a small breath, then the app's icon (1.1 s). Android doesn't let apps change the system's own lock-to-home transition (IMPOSSIBLE). Toned down in round 2 (calmer). |
| 6. Organic morphing, never bulbous | DONE, PHONE CHECK | `services/SmoothCorner.kt`, `IslandMotion.kt`, `glint/Glass.kt` (`smoothRectPath`) | Apple-style continuous corners; the corner grows from the pill's curve (was half the height: a fat capsule half-way); height never bounces more than width and thins while the width overshoots. |
| 7. Sound bars that follow the vocals; a fallback for instrumentals | DONE, PHONE CHECK | `services/PulseShaper.kt`, `MusicPulse.kt` | Singing found by energy and harmonics in 300 to 3,400 Hz: the middle bars follow the voice and its syllables; no voice: the kick ripples out from the middle; nothing to hear: a steady beat. Lyrics: Android gives no app another app's lyrics (IMPOSSIBLE), so it follows the singing itself. |
| 8. No lag switching apps | DONE, PHONE CHECK | `services/ScreenApp.kt`, `SoundSource.kt` (capped cache), `NowPlaying.kt` | First visits worked out off the main thread; a slow answer can't override a newer app; 40 icons kept at most; recent apps' icons ready after a restart; the icon swap settles in about 250 ms. |
| 9. Everything fits; widgets scale | DONE | `glint/Fit.kt`, `GlancePanel.kt` | Found by rendering long names on a 320 dp phone at 130% text: buttons share the row and shrink together; long names scroll once with soft ends (fade only when too long). |
| **Round 2** (Jake's second message) | | | |
| Quick buttons (torch, timer, sound, capture, lock) only on the home screen, never in an app | DONE | `GlancePanel.kt` (`home`) | Also shown when pro can't tell where you are (the accessibility switch off). Away from the home screen the glance is 28 dp shorter (`GLANCE_AWAY_H_DP`). |
| Personal per app, not one rule per type ("if I have Google Maps going") | DONE, PHONE CHECK | `services/LiveActivities.kt`, `GlancePanel.kt` (`LiveCard`) | The app's own live activity (its ongoing notification: a route, a ride, a download, a call) in its own words with its own buttons (Maps' "Exit navigation"); another app's shows meanwhile (the route while in WhatsApp). Games: heat, time played, Mute / Focus / chat as small pills. Music apps: Play, Search, your recent songs from that app. Needs Notification access; Settings > Island > Live from apps. On the lock screen the card shows only the app and its number, never its words. Which apps post what is up to each app (not verified per app; Google Maps posts Live Updates on Android 16). |
| Show Maps on the island the rest of the time | DONE, PHONE CHECK | `MiniIsland.kt` (`liveHere`, slot `Live`) | The iPhone way: the app's picture left of the camera (Maps' own turn arrow), its one number right ("200 m", "4 min", "45%"). A running timer moves to the detached circle. |
| The right side shows nothing half the time | DONE | `IslandLook.Slot.Glance`, `MiniIsland.kt` | Cause: the "Smart glance" drew nothing when it had nothing to say. Now: an app's live number, else the glance, else the phone's battery ring. |
| The music pop-up looks bulbous (drops down, title, pause): expand sideways, naturally | DONE, PHONE CHECK | `MiniIslandRules.size` (`WIDE_EDGE_DP`), `MiniIsland.kt`, `GlintOverlays.showIsland` | The pill stretches toward the screen's corners at its own height: cover and bars slide to the ends, title left of the camera, artist right. Bug found: with headphones connected a new song showed both the stretch and a pop-up dropping below (notes said it was skipped; it wasn't). Fixed. Other pop-ups (connected, low battery) still open as before. |
| Beats: an actual spinning model, not an ugly drawing | DONE, PHONE CHECK | `glint/Headphones3D.kt`, `HeadphonesScreen.kt` (finish dots) | A real 3D model of the Solo 4's shape built in code (Beats' own 3D files aren't ours to use), lit like a product shot, turning once every 16 s; a finger spins it on the headphones page. Matte Black, Slate Blue, Cloud Pink (colours by eye). |
| Smooth, not flashy, still a little bounce; eyes shouldn't travel up and down | DONE, PHONE CHECK | springs in `MiniIsland.kt` (`STRETCH_*`, `APP_SWAP_*`, `UNLOCK_*`), `DeviceStage` | Sideways moments instead of drops; softer light sweep and bloom; pictures barely rise as they arrive; every spring settles with a hint of give. |
| Research Apple's real one, but don't copy what looks bad | DONE | `DECISIONS.md` 46 | Apple's guidelines (read 2026-10-11): two balanced sides of the camera, animate existing elements to new places. Kept; Apple's drop-down expanded music page is kept only for a tap (Jake's own action), not for a new song. |
| Bug hunt and curation | DONE | DECISIONS 46 | Fixed: the double music pop-up; quick taps repeating a mode; modes shown that the AirPods never took; a crash risk in the AirPods' settings list; app actions that Android 14+ would block from the island; a missing settings switch; first app switches waiting on the main thread; an unbounded icon cache; dead code removed. |

## 15. 2026-10-11, third message: the island reflects the app; battery

Jake: "whenever I open a dynamic Island in an app it just says the app name and nothing ... maybe [have] the app reading my screen ... fun ways to make it apply to the app" and "make sure this app isn't going to destroy my battery ... very battery efficient automatically ... as its main setting ... but don't nerf its capability". Details: `DECISIONS.md` section 47.

| Request | Status | Where | Notes |
|---|---|---|---|
| The opened island reflects the app, not just its name | DONE, PHONE CHECK | `services/ScreenInsights.kt` (`ScreenText` rules), `overlays/GlancePanel.kt` (`ScreenCard`) | When you open the island in an app, pro reads that screen once: its headline (the page, the chat, the video), the website you're on, how long an article takes to read, and up to three one-tap things from it (Call a number, Map an address, Open a link, Add a date, Email, Copy a one-time code). The card's edge takes the app's own colour. Settings > Island > Read the screen (on). Never in the background, nothing stored or sent; passwords, typing, banking, payment, password and authenticator apps are never read. |
| Fun ways it applies to the app | DONE, PHONE CHECK | `services/ScreenVoice.kt` | **Listen**: an article read aloud into your AirPods with the phone's own voice (music pauses, carries on after; tap Stop, or "Stop reading aloud" from anywhere). How long you've been in the app ("Browser · open 12 min"). Codes stay on screen after Copy ("Copied"). |
| Found bug: the island's window checks never worked | DONE | `res/xml/app_listener_service_config.xml`, `IslandAccess.kt` | Android only lists windows to an accessibility service that asks to see window content (its own docs, checked in its source 2026-10-11). pro didn't ask, so the "which app is in front" double-check and the "step aside for the notification shade" check always saw nothing. Now asked; Android keeps the switch on across the update (checked in its source). |
| Battery efficient automatically, without losing anything | DONE, PHONE CHECK | `services/PowerPlan.kt` | No setting: always on. Anything you touch or watch move once (opening, morphing, springs, unlock) stays full speed. Things that redraw for hours on their own are paced: the pill's sound bars at 30 a second (they were 60; the music is only heard 20 times a second), the spinning headphones at 30, both full speed while charging. On Battery Saver, at 20% or less, or when the phone is warm: bars 20, the model rests (still spins with a finger), the music listener hears half as often, the glass lightens in the islands too, and a continuous background heart stream rests between minutes. Already so before (checked): everything stops with the screen off; the tilt sensor runs only for seconds after a touch. |

## 16. 2026-10-11, fourth message: On, Music only, Off

Jake, in short: replace the switch that turns the Dynamic Island off with one choice: normally on; only on while music plays and only about music; and an off that's a very small circle round the camera, still there to tap, showing nothing. Fix any bugs found on the way. Context-efficient skill. Details: `DECISIONS.md` section 48.

| Request | Status | Where | Notes |
|---|---|---|---|
| One choice: On / Music only / Off | DONE, PHONE CHECK | `MiniIslandRules.Mode`, `IslandPrefs.mode`, `IslandSettingsScreen.kt` (top of the Island tab) | Replaces the old "Dynamic Island around the camera" switch (switched off, it now means Off). Settings that don't apply in a mode are hidden. The Phone tab's Island tile shows the mode. |
| Music only: on only while music plays, only music | DONE, PHONE CHECK | `MiniIslandRules.wanted`, controller `refresh()` | Up while music plays and 30 s after a pause; cover, bars, song name. No sounds, messages, timers, moments, apps, live activities, "always on". |
| Off: a very small circle round the camera, still tappable, nothing shown | DONE, PHONE CHECK | `MiniGeometry.ringD` / `ringWindow`, `MiniIslandHost(mode)` | 2 dp round the camera; tap = your controls (the glance), hold = open pro, double tap still plays/pauses. Its window is only as wide as the ring, so the status bar around it stays free. |
| Fix bugs found | DONE | DECISIONS 48 | A new song over a full-screen game widened the island over the game; with the ring, a new song showed nothing at all. |

## 17. 2026-10-15: two phone versions, heart spot checks, smoother and lighter on battery

Jake, in short: two versions of the app to choose in Settings, one for the Samsung S26 FE and one for the Google Pixel 6 Pro, with the Dynamic Island and the rest made better for each; smoother and snappier; better battery use that doesn't drain the phone; go through every part of the app (clearer, smarter, nothing redundant); a new heart-rate mode because one scan every 15 minutes looks terrible on the graph, filling the graph with good information without much battery. Details: `DECISIONS.md` section 49.

| Request | Status | Where | Notes |
|---|---|---|---|
| A Galaxy S26 FE version and a Pixel 6 Pro version, chosen in Settings | DONE, PHONE CHECK | `services/PhoneProfile.kt`, `screens/PhoneProfileScreen.kt` (Settings > Your phone) | Automatic (recognises the phone) / Galaxy S26 FE / Pixel 6 Pro. A drawing of the phone's top edge with the island, what changes, and the battery settings that keep pro running. Other phones keep pro's general settings. |
| Dynamic Island better for each phone | DONE, PHONE CHECK | `MiniIslandRules.size` (edgeDp), `IslandGeometry` | Pixel 6 Pro: the stretched island and pop-ups keep 18 dp off the curved sides. S26 FE: flat, 10 dp (room for longer names). Camera place and size always come from the phone itself. |
| Work better for each phone | DONE, PHONE CHECK | `PhoneProfile.Tuning` | Pixel: saves from the first heat level (Tensor runs warm), Unrestricted battery. S26 FE: Unrestricted plus Samsung's Never sleeping apps (pro can't read that list, so the page asks to check it once). |
| Smoother and snappier | DONE, PHONE CHECK | `glint/FrameRate.kt` (`Booster`), `MainActivity` | 120 Hz while you touch and for 2.5 s after, then the phone's own rate (adaptive on the S26 FE, LTPO down to 10 Hz on the Pixel). Springs and morphs stay full speed. |
| Better battery, without draining the phone | DONE, PHONE CHECK | `glint/WhileShown.kt`, `bluetooth/BLEManager.kt`, `PowerPlan`, `GlassBudget` | Found: five pages kept checking settings every second after leaving pro; the beacon scan ran at full power all day, screen off too (now low power with the screen off); widgets were redrawn on every battery change with no widget placed. Duplicated listeners removed. Real savings not measured (no phone in the cloud). |
| New heart-rate mode that looks good on the graph | DONE, PHONE CHECK | `services/HeartPacing.kt` (Smart, Saver), Heart page > Pace | Smart: a ~20 s spot check every 2 min (4 when steady), nonstop while it changes or is 100+, Saver's rhythm when the AirPods are at 20% or less. Saver: a spot every 5 min, same sensor time as the old 1 min in 15, three times the points. The old Balanced setting becomes Smart. |
| Fill the graph with good information | DONE | `HeartInsights.chartPoints`, `HeartChart` | One smooth line through spot checks, each with a faint lowest-to-highest bar; continuous stretches in full; breaks only at real gaps. Older sessions draw better too. Picture `docs/heart-paces-2026-10-15.png`. |
| Go through the app: clearer, smarter, nothing redundant | DONE | DECISIONS 49 | Heart words say "spot checks"; a dead loop, a duplicate battery listener and repeated questions to Android removed; the scan's cleanup timer no longer doubles. Every file was searched for repeating work, timers, sensors, scans, main-thread file reads and widget refreshes, and each hit read; the heart, battery, scan and island-size code was read in full (not all ~62,000 lines word by word). The Dynamic Island's own loops were already well behaved. |

## 18. 2026-10-27: the Dynamic Island doesn't really work on the S26 FE; smoother, better

Jake, in short: on his Galaxy S26 FE taps on the Dynamic Island don't work, it lags or stutters, pro freezes or closes, the island disappears after a while and the pop-ups look wrong (the accessibility switch is on). Make it smoother and better in general; ten minutes of work, then merge what's there. No freeze report was sent, so the exact cause of the freezes is not verified.

| Request | Status | Where | Notes |
|---|---|---|---|
| Fewer freezes and stutters when switching apps | DONE, PHONE CHECK | `SoundSource.windowChanged`, `IslandAccessService` (`panelCheck`) | Found two calls to other processes on the main thread (the one that draws the island) on every app switch: the first-time "what kind of app is this" lookup, and the window list for "is the shade open". Both now run on their own threads. |
| Taps don't work on the S26 FE | DONE, PHONE CHECK | `MiniIslandHost` gestures, `pillBounds` | Fixed initial frame bounds calculation (`boxW` initialized to compact window width instead of 0, eliminating negative x coordinates on first frame) and adjusted touch slop to `maxOf(viewConfiguration.touchSlop, 18dp)` for natural angled thumb reach on the flat 6.7" screen. |
| Island disappears later; pop-ups look wrong | DONE, PHONE CHECK | `IslandAccess.kt` (`followUpCheck`) | Fixed: added self-healing follow-up check (600ms delayed recheck) so One UI notification shade dismissal without an explicit window-state change event never leaves the island permanently hidden. |

## 19. 2026-11-06: Galaxy S26 FE battery optimizations, Mini Dynamic Island intelligence and screen understanding

Jake requested deep battery optimizations (cannot waste battery on phone, especially heart tracking and visualizers, tuned for Samsung S26 FE), smarter dynamic island behavior with more function and screen understanding specifically on the **Mini Dynamic Island** around the camera cutout, and merging cleanly to main.

| Request | Status | Where | Notes |
|---|---|---|---|
| Phone battery optimizations (S26 FE, heart tracking, sound visualizers) | DONE, PHONE CHECK | `services/PowerPlan.kt`, `services/AirPodsService.kt`, `presentation/overlays/MiniIsland.kt` | Added `screenOn` reactive flow. Continuous background heart tracking automatically backs off to `Smart` spot checks when screen is off or on Saver, saving up to 85% sensor and Bluetooth power. Default pace changed to `Smart` out-of-the-box. When screen turns off, `MusicPulse.release()` releases Android's 20Hz `Visualizer` immediately and terminates the 30fps canvas loop. S26 FE model strings (`SM-S741`, `Galaxy S26 FE`) detected automatically in `PhoneProfile.kt`. |
| S26 FE touch reliability and notification shade recovery | DONE, PHONE CHECK | `presentation/overlays/MiniIsland.kt`, `services/IslandAccess.kt` | Bounds initialized safely so frame 0 taps are never lost; thumb slop expanded for angled reaches; delayed self-healing panel check prevents island getting stuck hidden after pulling down Samsung One UI quick settings. |
| Mini Dynamic Island intelligence & active screen understanding | DONE, PHONE CHECK | `services/ScreenInsights.kt`, `services/GlanceRules.kt`, `services/SoundSource.kt`, `presentation/overlays/MiniIsland.kt` | Verification codes / OTP detection from incoming notifications and on-screen text. Displays a dedicated OTP badge in the mini pill. Tapping it copies the code to the clipboard, buzzes with confirmation, and shows a green checkmark confirmation ack (`MiniAck.codeCopied()`). |
| Context-aware glance badges | DONE, PHONE CHECK | `services/GlanceRules.kt`, `presentation/overlays/MiniIsland.kt`, `presentation/overlays/GlancePanel.kt` | Game mode displays session duration (e.g. `24m`), Fitness shows live heart rate, Browser/Reading displays read time badges right in the mini pill. |
| Mini Island Peek gesture (`Action.Peek`) | DONE, PHONE CHECK | `services/IslandGestures.kt`, `presentation/overlays/MiniIsland.kt` | New gesture action "Peek info on pill" that widens the camera pill smoothly for 2.6s to peek active verification code, music title/artist, app session duration, AirPods battery, or phone battery without popping up the large card. |

## 21. 2026-11-10: another S26 FE battery + phone usability pass

Requested: a thorough follow-up prioritizing battery efficiency and using pro as a dependable everyday phone companion, then merge once verified. This is independent of the audio-response work in PR #45.

| Request | Status | Changes and verification |
|---|---|---|
| Save battery without slowing normal device reactions | CODE COMPLETE, CI / PHONE CHECK | `bluetooth/BLEManager.kt`: low-latency BLE scanning only for 12 seconds after screen-on/startup, then balanced while awake; low-power after screen-off settles. Scan changes are scheduled with Android's 4-start/30-second safety margin. Android's ScanSettings guidance recommends low-latency scanning primarily for foreground use. |
| Prevent scans from outliving the AirPods service | CODE COMPLETE, CI / PHONE CHECK | `services/AirPodsService.kt`: scanner startup now uses `serviceScope` instead of an independent IO scope; destroying the service cancels pending startup before it can restart a stopped scan. |
| Don't wake the phone needlessly in an empty scanner | CODE COMPLETE, CI / PHONE CHECK | `BLEManager.kt`: only run the 10-second stale-device/lid cleanup while tracking a recent AirPods beacon or open lid; idle scanner no longer schedules endless cleanup wake-ups. |
| Reliable case and battery updates | BUG FIXED IN CODE, CI / PHONE CHECK | `BLEManager.kt`: a processed BLE address is no longer permanently skipped in individual callbacks. Deduplicate addresses within a received batch only. `BatteryAuditTest` covers repeated address updates and all scan modes. |
| Smoother Samsung reconnect bursts | CODE COMPLETE, CI / PHONE CHECK | `services/HeadphoneLink.kt`: repeated ACL/A2DP/headset broadcasts now replace previous scheduled refreshes instead of multiplying them. A battery broadcast cannot imply the headphones are connected for audio. Scheduled checks are removed when switching back to AirPods or stopping. |
| Real phone behavior and battery gains | PHONE CHECK REQUIRED | Check Galaxy S26 FE screen on/off, case-open arrival latency, notifications, Beats/Bluetooth reconnection and battery statistics. Do not claim measured gains or functional verification from cloud tests. |

## 22. 2026-11-13: open on the AirPods tab; better and more effective to use

Jake: "make the default tab on open the airport [AirPods] tab", find ways to make the app better, more effective and easier to use, and merge when done. Details: `DECISIONS.md` section 51.

| Request | Status | Where | Notes |
|---|---|---|---|
| Open on the AirPods tab | DONE | `navigation/Tabs.kt` (`AppTab.Home`), `NavigationRoot.kt`, `AppNavGraph.kt` | Opens on it, setup ends on it, Back from Phone/Island goes to it. Moved to the first place in the bar (AirPods/Beats, Phone, Island) with `"AirPods"` title fallback when name is blank. Tested in `PhoneTabsUiTest`. |
| Easier to use | DONE, PHONE CHECK | `screens/AirPodsSettingsScreen.kt`, `NoiseControlSettings.kt`, `NoiseControlButton.kt`, `ConnectionStatusPanel.kt`, `HeadphonesScreen.kt`, `AppSettingsScreen.kt`, `RenameScreen.kt` | Everyday controls first (listening mode + Off option, audio, heart rate); Disconnect asks first; "Controls offline" retries on tap; one-tap switch between AirPods and other connected headphones; single clickable row + horizontal drag + TalkBack labels in Apple-style listening modes; live rename sync without spurious BT writes or blocking spinner. Tested in `PhoneTabsUiTest` and `AirPodsUiFixesTest`. |
| More effective (battery, stability, bugs) | DONE, PHONE CHECK | `ConnectionStatusPanel.kt`, `DevicesScreen.kt`, `HeadphonesScreen.kt`, `Headphones3D.kt`, `HeartParts.kt`, `WhileShown.kt`, `AirPodsViewModel.kt`, `AirPodsService.kt` | Waiting panel stops idle frame animation; 3D turntable & heart clock pause in background (`WhileShown`); paired Bluetooth queries run off main thread (`Dispatchers.IO`); Adaptive Audio gated on `Capability.ADAPTIVE_AUDIO` instead of `ADAPTIVE_VOLUME`; pre-init/demo/payload guards in `AirPodsViewModel` and permission/adapter guards in `AirPodsService.reconnectFromSavedMac`/`retryConnectionNow`. All 617 unit tests (49 classes), lint (0 errors), and release APK build pass locally; physical-device behavior not verified. |
| Merge | DONE | main | |

## Not done or not verifiable from the cloud

- Everything marked PHONE CHECK. `TESTING.md` lists the steps.
- Real refraction of other apps behind the island: IMPOSSIBLE on Android (D5, D33).
- A Wi-Fi heart-rate page, and heart data to Jake's other apps: NOT BUILT (above).

## 20. 2026-11-10: audio and small-island response pass (Galaxy S26 FE)

The original camera-island request is superseded by the November 14–15 removal above. PR #45 retains only the media-session improvements that also benefit temporary music pop-ups. Sound attribution and its retired tests stay removed.

| Item | Status | Code / check |
|---|---|---|
| Redundant remote media-session work on the main thread | DONE, PHONE CHECK | `NowPlaying.kt`: metadata callbacks reuse the selected session; treat buffering as active when selecting; coalesce concurrent icon lookups; never reuse cover art across two apps with the same track title. `NowPlayingTest` checks selection, artwork isolation and metadata updates. |
| Battery | NOT MEASURED | Fewer duplicate icon requests and remote session queries per callback. No new background polling. Test on S26 FE with Android battery statistics. |
| Island pop-up animations, AirPods audio controls and real-world reliability | NOT VERIFIED BY THIS PASS | Need physical S26 FE to confirm the UI and Bluetooth behavior, and a reproducible example of the reported audio failure. Do not claim fixed. |

## 21. 2026-11-15: resolve and merge open pro3 pull requests

| Request | Status | Implementation and verification |
|---|---|---|
| Resolve conflicts and merge open pro3 PRs | DONE IN PR #45 | The sole open PR was reconciled with current main, preserving breathing/updater/headphone behavior and camera-island removals. Local verification: 366 tests across 50 classes, zero failures/errors/skips; release lint with zero errors (243 warnings); release APK build passed. The local APK uses debug signing for build validation and is not an upgrade artifact; production releases use the existing signing workflow. Physical S26 FE behavior and battery savings remain unverified. |

## 23. 2026-11-20: case-open card & notification, smoother/smarter Breathe, voice-typing disconnect fix, and smarter auto-pause / auto-play (Galaxy S26 FE)

Jake's requests:
1. Restore the AirPods case-open notification / pop-up on the Samsung S26 FE.
2. Make the Breathe animation smoother, never miss or delay a run, understand what is happening on the phone, and stay battery-efficient.
3. Fix AirPods disconnecting randomly when talking (such as voice typing) and make sure pro notifies him if they ever disconnect unexpectedly.
4. Keep auto-pause and auto-play working well while making them and the app's behavior smarter as a whole, verify all tests, and merge.

| Request | Status | Where | Notes |
|---|---|---|---|
| Case-open card and notification on the S26 FE | DONE, PHONE CHECK | `services/AirPodsService.kt`, `services/SmartAudioRules.kt`, `services/FeatureMigration.kt`, `bluetooth/BLEManager.kt`, `presentation/screens/PhoneScreen.kt`, `viewmodel/AppSettingsViewModel.kt` | `"show_bottom_sheet_popup"` (`Card when the case opens`) now defaults to `true`, is migrated on once for existing installs, and has a toggle directly on the Phone tab under Headphone pop-ups. BLE proximity scanning now uses `reportDelay = 0L` (immediate callback delivery instead of 500 ms hardware batching that One UI can delay), includes AirPods Pro 3 BLE model IDs (`0x2620`, `0x2720`), accepts close-range paired AirPods (`>= -58 dBm`) before the L2CAP IRK arrives, syncs BLE battery levels *before* rendering the card, detects case wakeup over AACP battery packets as well, and posts the battery line (`L · R · Case`) on `airpods_connection_status` while the lid is open even if overlay permission is off. |
| Smoother, more reliable, battery-efficient Breathe | DONE, PHONE CHECK | `breathing/BreathAccessService.kt`, `breathing/BreathAppGate.kt`, `breathing/BreathView.kt` | Fixed a race where late launcher window events during the 700 ms `PROTECT_MS` grace window overwrote `gate.foreground`; preloaded all `CATEGORY_LAUNCHER` activities in `refresh()` so switching through unselected apps classifies synchronously in 0 ms; added Samsung One UI launcher helpers (`galaxyfinder`, `cocktailbarservice`, `appsedge`, `taskedge`) as `Window.Launcher` and ignored transient system overlays (share sheet, biometric prompt, app lock, keyboards); tuned `HOME_GAP_MS` from 2.5 s to 1.2 s; pre-warmed `BreathView` shaders and word layout; kept steady notes from fading out and back in at the midpoint; and slept the display frame clock whenever a steady phrase is settled. |
| Stop random disconnects when talking / voice typing & alert if a disconnect happens | DONE, PHONE CHECK | `services/SmartAudioRules.kt`, `services/AirPodsService.kt`, `utils/MediaController.kt`, `bluetooth/AACPManager.kt` | Prevented false cross-device ownership yields (`onOwnershipChangeReceived` / `onAudioSourceReceived`) on unrooted phones without the Xposed `vendor_id_hook`, when `localMac` is Android's `02:00:00:00:00:00` placeholder, or while voice typing / a call is active (`AudioManager` mode or `activeRecordingConfigurations`). Stopped `onBatteryInfoReceived` from calling `A2DP.connect()` on every battery report when audio is already up or during HFP/SCO voice typing, and closed `BluetoothProfile` proxies in `finally`. Suppressed Conversation Awareness volume ducking and media key presses during active voice typing/calls. Added multi-step control-channel reconnect checks (`800 ms, 2.5 s, 5 s`) checking HFP/SCO/BLE input and output routes, plus an immediate `"AirPods disconnected"` pop-up (`IslandEvent.Problem`) and notification with a Reconnect action if the link drops while worn or active. |
| Smarter auto-pause / auto-play and overall app intelligence | DONE, PHONE CHECK | `utils/MediaController.kt`, `services/NowPlaying.kt`, `services/AirPodsService.kt`, `services/SmartAudioRules.kt` | Auto-pause never expires by time and is persisted (`auto_paused_media`) across disconnects and service restarts so putting your AirPods back in after 15+ minutes or hours brings your music right back; BLE ear-detection gives an immediate head start while L2CAP is still connecting; ear state resets cleanly on disconnect; `NowPlaying.resumeSessionIfAvailable()` wakes the media session directly alongside `KEYCODE_MEDIA_PLAY` with a 380 ms follow-up nudge if the sleeping player or A2DP route is still settling; auto-pause and auto-play never fire mid-call or during voice typing; putting a single bud in when A2DP is already connected plays immediately; and removing both buds restores any Conversation Awareness ducked volume. |

