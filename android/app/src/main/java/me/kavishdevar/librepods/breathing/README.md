# breathing/

The pause that appears the first time a chosen app opens. Behaviour, limits and verification are in
[docs/APP_OPEN_BREATHING.md](../../../../../../../../../docs/APP_OPEN_BREATHING.md). This page is only the code map.

| File | What it is |
|---|---|
| `BreathAccessService.kt` | The accessibility service. Reads window-opened events only (no screen text). Preloads launchable activities (and `<activity-alias>` targets) so app switches classify synchronously (0 ms), covers the top status bar (`y = 0`) while excluding nav insets, suppresses pauses during active/ringing phone calls, recognises Samsung One UI launcher helpers (Finder, Edge Panels) as Home/Launcher, ignores transient One UI overlays (VolumePanel, PiP, keyguard, DeX, One Hand Operation+, Samsung Pass, Bixby, AOD, share sheet, biometrics, keyboards) and Chrome launcher trampolines, reloads preferences without rescanning packages or overwriting a live pause, pre-warms `BreathView`, and writes every decision to the log. |
| `BreathAppGate.kt` | Thread-safe pure rules, no Android: **new opens pause, then a 15-minute cooldown prevents another pause from opening** (at most 4 times in an hour; switching back through another app stays quiet), `screenOff()` preserves the earliest sleep timestamp across lock-screen glances, `screenOn()` clears short-lock timestamps to prevent phantom pauses, `leave()` clears transient notification/sleep state, plus the three modes, wake and retry handling. Checked only when a window opens, so no timer and no battery use. Why it cannot know "closed" for certain is in its header. |
| `BreathLog.kt` | The last 60 decisions in plain words ("Recent decisions" on the Breathe page, Copy button). Memory only. |
| `BreathRules.kt` | `AppRule`: one app's own mode, length (up to 30 s; ignores corrupt or non-positive durations) and optional custom reminder words, stored as JSON. |
| `BreathGray.kt` | Detects Android's grayscale colour filter AND Samsung One UI Sleep Mode / Modes & Routines `greyscale_mode` so the layer switches to Mono automatically. |
| `BreathHistory.kt` | Thread-safe store for the last pause timestamp (both overall and per app, pruning stale >24 h `app:<pkg>` keys), a bounded 7-day event log + `markSteppedAway()` tracking for the calm "Your rhythm" summary, `clearCooldown` ("Ready now"), and the last colour in its own small file (`breath_seen`), so a pause starting never reloads the settings the service watches and the 15-minute cooldown survives restarts. |
| `BreathWebApps.kt` | Recognises websites installed from Chrome (`org.chromium.webapk.*`, Chromium's `...browser.webapps.*` windows) and Samsung Internet (`com.sec.android.app.sbrowser.webapk.*` / `.webapp.*`) plus Chrome launcher trampolines so they never pause. Sources are in the file header. |
| `BreathTimeline.kt` | The whole run as pure math: the rise, then Fade, Lift, Drop, Iris, Slide, Zoom or Instant. Shared by the phone, the preview and the tests. |
| `BreathView.kt` | Draws the pause (also used by the preview and the shortcut route). Opaque from the first frame, cached per-palette shaders and word layout (pre-uppercased sub-notes, zero per-frame String allocations), skips redundant dual-clipped text passes when the sheet is settled/off-screen/matching base ink, display-cutout insets, deep base in the gradient's own hue, gradient rising, light on the leading edge, touch glow, Barlow Condensed type, still-mode progress/finish haptic cues, and frame-clock sleeping whenever a steady phrase is settled. |
| `BreathWords.kt` | What it says: the Psalm 51:10 reference (default, one steady phrase, never the verse text), your own words (with balanced 2-line splits for multi-word phrases), or the older sayings. |
| `BreathOptions.kt` | Every user choice (colours and their order, length, exit, words, haptics, app name, mode, cooldown defaulting to 15 min, grayscale) plus the six gradients (Cobalt, Tangerine, Pool, Violet, Crimson, Mono) and their deep bases. |
| `BreathPrefs.kt` | Saved choices and chosen apps. Never returns a web app as a chosen app. |
| `BreathSession.kt` | One monotonic deadline per pause, and the "a pause is running" flag other features respect. |
| `BreathAccess.kt` | Setup status for the page, the replaceable wall clock for tests, and the last pause's measured speed. |
| `BreathActivity.kt`, `BreathShortcuts.kt` | The older pinned-shortcut route (also respects `BreathGray.active()` Mono mode). It shares the view, length and words, and hands over without a second layer. |

Rules worth remembering when changing this folder:

- **Never write to the `breathing` preference file while a pause runs.** The service reloads when it changes, which would rebuild the layer mid-animation. History lives in `breath_seen` for that reason.
- **Record "this app has paused" only at the first drawn frame**, never at attach, so a layer that failed to draw cannot use up an app's turn.
- **Nothing is measured, allocated for the first time or rebuilt while it animates.** Prepare it in `refresh()` or `BreathView`'s caches.
- **No timers or polling.** Every rule is a timestamp or a remembered window, compared only when a window opens.
- **Breathe never reads screen content or text.** `canRetrieveWindowContent="true"` and `typeWindowsChanged` are declared solely so the multiplexed **Flow** dictation module can share the single AccessibilityService on One UI 9 for zero-clipboard `ACTION_SET_TEXT` cursor splicing via `CursorTextSplicer` (falling back to silent `EXTRA_IS_SENSITIVE` `ACTION_PASTE` on WebView/React), `TYPE_INPUT_METHOD` soft-keyboard bounds tracking (60 ms trailing debounce via `flowWindowCheckRunnable`, cleaned up in `onUnbind`/`onDestroy`) for the auto-appearing bubble above the keyboard, and optional `onKeyEvent` volume shortcuts (exiting immediately via `FlowHostBridge.shouldInterceptHardwareKeys()` when off) - always refusing `isPassword` nodes and never reading text content. Breathe's own `onAccessibilityEvent` path remains strictly `TYPE_WINDOW_STATE_CHANGED` only.
- Fonts are Barlow Condensed (SIL Open Font License, `res/raw/barlow_condensed_license.txt`).
