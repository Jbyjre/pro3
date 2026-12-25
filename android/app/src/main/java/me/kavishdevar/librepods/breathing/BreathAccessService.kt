package me.kavishdevar.librepods.breathing

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Insets
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.presentation.glint.FrameRate
import me.kavishdevar.librepods.presentation.glint.GlintComfort
import me.kavishdevar.librepods.presentation.overlays.GlintOverlays

/**
 * Window events only: no screen tree, text, usage polling, app relaunch, or Bluetooth dependency.
 * Selected activity classes, labels, appearance and the layer are prepared before an app opens.
 *
 * What starts a pause is decided by [BreathAppGate] (new opens from Home, Recents or a notification;
 * never when you simply switch back through another app), per app mode permitting. That is decided only
 * when a window opens, so there is no timer. What can stop a running pause: Home or Back, the screen
 * turning off, another app taking over, losing the chosen app, or the permission being removed.
 * System windows (a heads-up notification, the volume panel) never cut a running pause short.
 * Every decision is written to [BreathLog] so "why did it not pause?" can be answered from the phone.
 */
class BreathAccessService : AccessibilityService() {
    private enum class Window { App, Launcher, Notification, Ignore }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var revision = 0
    private var eventRevision = 0
    private var lastTransition = 0
    private var prepared = false
    private var historyLoaded = false
    private var pendingForeground: String? = null
    private var pendingShow: String? = null
    private var selected = emptySet<String>()
    private var labels = emptyMap<String, String>()
    private var allAppLabels = emptyMap<String, String>()
    private var baseOptions = BreathOptions()
    private var appRules = emptyMap<String, AppRule>()
    private var launchers = emptySet<String>()
    private var gray = false
    private var lastPalette: BreathPalette? = null
    private var permissionController: String? = null
    private val activities = mutableSetOf<ComponentName>()
    private val rejectedWindows = android.util.LruCache<ComponentName, Boolean>(128)
    private val pendingWindows = mutableMapOf<ComponentName, PendingWindow>()
    private class PendingWindow(var sequence: Int)
    private var layer: BreathView? = null
    private var shownPackage: String? = null
    private var windowManager: WindowManager? = null
    private var session = BreathSession()
    private var attached = false
    private var acceptingEvents = false
    private var attachedAt = 0L
    private var protectUntil = 0L
    private var reportedToAttach = 0L
    private var lastEventTime = 0L
    private val back = OnBackInvokedCallback { leave() }
    private var backDispatcher: OnBackInvokedDispatcher? = null
    private val firstFrameTimeout = Runnable {
        if (attached && session.startedAt == null) failPresentation()
    }
    private val motionObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { refresh(reloadPackages = false) }
    }
    private val audioModeListener = AudioManager.OnModeChangedListener { mode ->
        if (isCallAudioMode(mode)) {
            main.post {
                if (attached) {
                    shownPackage?.let { note(it, "a phone call started, closing pause") }
                    hide()
                }
            }
        }
    }
    private val packageEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (acceptingEvents) refresh(reloadPackages = true)
        }
    }
    private val cancelInteraction: () -> Unit = { interruptPending(resetEntry = false) }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (prefs === BreathPrefs.prefs(this)) refresh(reloadPackages = key == "apps")
        else if (key == GlintComfort.PREF_REDUCE_MOTION) refresh(reloadPackages = false)
    }
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_USER_PRESENT -> { unlocked(); return }
                Intent.ACTION_SCREEN_ON -> {
                    if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) unlocked()
                    return
                }
            }
            // The phone went to sleep. The app in front stays in front: waking later is judged by how long it was off.
            hide()
            BreathAccess.gate.screenOff(SystemClock.elapsedRealtime())
            pendingForeground = null
            pendingShow = null
            invalidatePending()
        }
    }
    private val finishPause = object : Runnable {
        override fun run() {
            if (!attached || session.cancelled) return
            val left = session.remaining(SystemClock.elapsedRealtime())
            if (left > 0) main.postDelayed(this, left) else hide()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        acceptingEvents = true
        BreathAccess.presentationFailed.value = false
        windowManager = windowManager ?: getSystemService(WindowManager::class.java)
        registerFlowAccessibilityBridge()
        if (layer != null) { refresh(); return }
        BreathAccess.gate.onPause = { pkg, at ->
            val dur = session.durationMs
            scope.launch(Dispatchers.IO) { BreathHistory.record(applicationContext, pkg, at, dur) }
        }
        layer = BreathView(this).apply {
            onSystemBarAppearance = { appearance ->
                val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                runCatching { windowInsetsController?.setSystemBarsAppearance(appearance, mask) }
            }
            onFirstFrame = {
                main.removeCallbacks(firstFrameTimeout)
                val now = SystemClock.elapsedRealtime()
                BreathAccess.timing.value = BreathAccess.Timing(reportedToAttach, now - attachedAt)
                android.util.Log.d("Breathe", "Android reported the app, layer attached $reportedToAttach ms later, first draw ${now - attachedAt} ms after that")
                session.firstFrame(now)
                main.postDelayed(finishPause, session.durationMs)
                // Only now has the app really paused: a layer that never drew must not use up its turn.
                shownPackage?.let { BreathAccess.gate.recordPause(it, BreathAccess.wallClock()) }
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    backDispatcher = view.findOnBackInvokedDispatcher()
                    backDispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
                }
                override fun onViewDetachedFromWindow(view: View) { releaseBackDispatcher() }
            })
            setOnKeyListener { _, key, event ->
                if (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    leave()
                    true
                } else key == KeyEvent.KEYCODE_BACK
            }
        }
        BreathPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        getSharedPreferences("settings", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        ContextCompat.registerReceiver(this, screenEvents,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
        runCatching {
            ContextCompat.registerReceiver(this, packageEvents,
                IntentFilter().apply {
                    addAction(Intent.ACTION_PACKAGE_ADDED)
                    addAction(Intent.ACTION_PACKAGE_REPLACED)
                    addAction(Intent.ACTION_PACKAGE_REMOVED)
                    addDataScheme("package")
                }, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        runCatching {
            getSystemService(AudioManager::class.java)?.addOnModeChangedListener(mainExecutor, audioModeListener)
        }
        runCatching {
            contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver)
        }
        for (uri in BreathGray.watched) {
            runCatching { contentResolver.registerContentObserver(uri, false, motionObserver) }
        }
        refresh()
    }

    private fun leave() {
        val leftPkg = shownPackage
        val started = session.startedAt != null
        layer?.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        leftPkg?.let { pkg ->
            note(pkg, "chose to leave — went Home")
            if (started) {
                val wall = BreathAccess.wallClock()
                scope.launch(Dispatchers.IO) { BreathHistory.markSteppedAway(applicationContext, pkg, wall) }
            }
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
        interruptPending(resetEntry = false)
    }

    private fun invalidatePending() {
        lastTransition = ++eventRevision
        pendingForeground = null
        pendingShow = null
        pendingWindows.clear()
    }

    private fun interruptPending(resetEntry: Boolean) {
        invalidatePending()
        if (resetEntry) BreathAccess.gate.reset()
        hide()
    }

    private fun releaseBackDispatcher() {
        backDispatcher?.unregisterOnBackInvokedCallback(back)
        backDispatcher = null
    }

    private fun failPresentation() {
        shownPackage?.let { note(it, "the layer could not be shown; the next real open will try again"); BreathAccess.gate.retry(it) }
        hide()
        BreathAccess.presentationFailed.value = true
    }

    private fun note(pkg: String, text: String) = BreathLog.add(labels[pkg] ?: pkg, text)

    private fun isCallAudioMode(mode: Int): Boolean =
        mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_CALL_SCREENING

    /** Never interrupt an incoming ring, active cellular call, or VoIP call with a breathing overlay. */
    private fun isPhoneCallActive(): Boolean = runCatching {
        val mode = getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
        isCallAudioMode(mode)
    }.getOrDefault(false)

    private fun overlayBounds(): Pair<Int, Int>? {
        val metrics = runCatching { windowManager?.currentWindowMetrics }.getOrNull() ?: return null
        val tappable = metrics.windowInsets.getInsets(WindowInsets.Type.tappableElement())
        val bounds = metrics.bounds
        return (bounds.width() - tappable.left - tappable.right).coerceAtLeast(1) to
            (bounds.height() - tappable.bottom).coerceAtLeast(1)
    }

    private fun refresh(reloadPackages: Boolean = true) {
        // Apply the chosen set before any background metadata work. A user can leave setup
        // and open an app immediately; removing a choice must also release its layer now.
        val apps = BreathPrefs.selected(this) - packageName
        selected = apps
        if (shownPackage != null && shownPackage !in apps) hide()
        val version = ++revision
        val loadHistory = !historyLoaded
        val scanPackages = reloadPackages || !prepared
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val names = if (scanPackages) mutableMapOf<String, String>() else null
                val flowNames = if (scanPackages) mutableMapOf<String, String>() else null
                val components = if (scanPackages) mutableSetOf<ComponentName>() else null
                if (scanPackages) {
                    for (pkg in apps) runCatching {
                        val info = packageManager.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES)
                        info.applicationInfo?.let {
                            val lbl = packageManager.getApplicationLabel(it).toString()
                            names!![pkg] = lbl
                            flowNames!![pkg] = lbl
                        }
                        info.activities.orEmpty().forEach { act ->
                            components!! += ComponentName(pkg, act.name)
                            act.targetActivity?.takeIf { it.isNotBlank() }?.let { target ->
                                components += ComponentName(pkg, if (target.startsWith(".")) pkg + target else target)
                            }
                        }
                    }
                    // Preload every launchable app's main activity (and activity-alias target) so switching is 0 ms.
                    runCatching {
                        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                            .forEach { info ->
                                val ai = info.activityInfo ?: return@forEach
                                if (ai.packageName != packageName) {
                                    components!! += ComponentName(ai.packageName, ai.name)
                                    ai.targetActivity?.takeIf { it.isNotBlank() }?.let { target ->
                                        components += ComponentName(ai.packageName, if (target.startsWith(".")) ai.packageName + target else target)
                                    }
                                    if (!flowNames!!.containsKey(ai.packageName)) {
                                        runCatching {
                                            packageManager.getApplicationLabel(ai.applicationInfo).toString()
                                        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { lbl ->
                                            flowNames[ai.packageName] = lbl
                                        }
                                    }
                                }
                            }
                    }
                }
                val options = BreathPrefs.options(this@BreathAccessService)
                BreathPalette.entries.forEach { it.gradientColors; it.deep }
                Prepared(
                    apps = apps,
                    names = names,
                    allNames = flowNames,
                    components = components,
                    options = options,
                    reduced = GlintComfort.reduceMotion(this@BreathAccessService),
                    permissionController = if (scanPackages) {
                        runCatching { packageManager.resolveActivity(Intent("android.content.pm.action.REQUEST_PERMISSIONS"), PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo?.packageName }.getOrNull()
                    } else null,
                    history = if (loadHistory) BreathHistory.load(this@BreathAccessService, BreathAccess.wallClock()) else null,
                    lastPause = if (loadHistory) BreathHistory.lastPause(this@BreathAccessService, BreathAccess.wallClock()) else null,
                    lastPalette = if (loadHistory) BreathHistory.lastPalette(this@BreathAccessService) else null,
                    rules = BreathPrefs.appRules(this@BreathAccessService),
                    launchers = if (scanPackages) {
                        runCatching {
                            (packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                                .map { it.activityInfo.packageName }.toSet() + KNOWN_LAUNCHERS) - packageName
                        }.getOrDefault(KNOWN_LAUNCHERS)
                    } else null,
                    gray = BreathGray.active(this@BreathAccessService, options.gray),
                )
            }
            if (version != revision || !acceptingEvents) return@launch
            selected = loaded.apps
            loaded.names?.let { labels = it }
            loaded.allNames?.let { allAppLabels = it }
            baseOptions = loaded.options
            appRules = loaded.rules
            loaded.launchers?.let { launchers = it }
            gray = loaded.gray
            if (scanPackages) permissionController = loaded.permissionController
            if (loaded.history != null || loaded.lastPause != null) {
                BreathAccess.gate.restore(loaded.history.orEmpty(), loaded.lastPause)
                historyLoaded = true
            }
            loaded.lastPalette?.let { lastPalette = it }
            loaded.components?.let { comps ->
                activities.clear()
                activities.addAll(comps)
                rejectedWindows.evictAll()
            }
            layer?.let { view ->
                view.systemReduced = loaded.reduced
                if (!attached) {
                    view.options = loaded.options
                    view.saying = loaded.options.saying
                    overlayBounds()?.let { (w, h) -> view.prewarm(w, h) }
                }
            }
            if (shownPackage != null && shownPackage !in selected) hide()
            BreathAccess.connection.value = true
            if (!prepared) {
                prepared = true
                pendingForeground?.let { pendingForeground = null; enter(it) }
            }
        }
    }

    private fun kindOf(pkg: String, cls: String): Window = when {
        pkg in launchers || pkg in LAUNCHER_HELPERS -> Window.Launcher
        pkg == "com.android.systemui" -> when {
            RECENTS_HINTS.any { cls.contains(it, ignoreCase = true) } -> Window.Launcher
            IGNORE_SYSTEMUI_HINTS.any { cls.contains(it, ignoreCase = true) } -> Window.Ignore
            NOTIFICATION_HINTS.any { cls.contains(it, ignoreCase = true) } -> Window.Notification
            else -> Window.Ignore
        }
        pkg == "android" || pkg == permissionController || pkg in SYSTEM_TRANSIENTS ||
            cls.startsWith("android.inputmethodservice.") -> Window.Ignore
        else -> Window.App
    }

    private fun ruleFor(pkg: String) = BreathAppGate.Rule(appRules[pkg]?.mode ?: baseOptions.mode, baseOptions.graceMs)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!acceptingEvents || event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            handleFlowWindowsChanged()
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        ) {
            handleFlowEditableFocusEvent(event)
            return
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        val eventTime = event.eventTime
        val mono = SystemClock.elapsedRealtime()
        // Our own overlay sends window events too. Only pro's real activity counts as leaving.
        if (pkg == packageName) {
            if (cls == "me.kavishdevar.librepods.MainActivity") {
                lastTransition = ++eventRevision
                pendingForeground = null
                pendingShow = null
                hide()
                me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(false, pkg, null)
                BreathAccess.gate.enter(pkg, BreathAppGate.Kind.App, selected, mono, BreathAccess.wallClock(), ruleFor(pkg))
            }
            return
        }
        if (pkg in INCALL_PACKAGES) {
            invalidatePending()
            if (attached) {
                shownPackage?.let { note(it, "a phone call appeared, closing pause") }
                hide()
            }
            return
        }
        if (BreathWebApps.isTrampolineWindow(cls)) {
            // Browser launch trampolines immediately forward to either a tab or an installed WebAPK.
            return
        }
        if (BreathWebApps.isWebAppWindow(pkg, cls)) {
            // An installed web app (for example a workout page added from Chrome or Samsung Internet) is never paused,
            // even when the browser hosting it is a chosen app. Clear any pause that began for the browser.
            lastTransition = ++eventRevision
            pendingForeground = null
            pendingShow = null
            BreathAccess.gate.leave(BreathWebApps.marker(pkg))
            if (pkg in selected) note(pkg, "an installed web app opened inside it, so no pause")
            hide()
            return
        }
        when (kindOf(pkg, cls)) {
            Window.Ignore -> return
            Window.Notification -> { BreathAccess.gate.notificationWindow(mono); return }
            Window.Launcher -> {
                // Home pressed during a pause ends it. The first instant after the layer appears is ignored:
                // launchers report their own windows while an app is still opening, and must not overwrite gate.foreground.
                if (attached && mono < protectUntil) return
                lastTransition = ++eventRevision
                pendingForeground = null
                pendingShow = null
                me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(false, pkg, null)
                BreathAccess.gate.enter(pkg, BreathAppGate.Kind.Launcher, selected, mono, BreathAccess.wallClock())
                BreathLog.add("Home or Recents", "window ${cls.substringAfterLast('.')}")
                if (attached) hide()
                return
            }
            Window.App -> Unit
        }
        val component = ComponentName(pkg, if (cls.startsWith(".")) pkg + cls else cls)
        if (component in activities) {
            lastTransition = ++eventRevision
            lastEventTime = eventTime
            enter(pkg)
        } else if (rejectedWindows.get(component) != true) {
            // Coalesce repeated windows while classification is in flight. Dialog/IME misses are
            // bounded and cached, so typing cannot flood package-manager work.
            val version = ++eventRevision
            val existing = pendingWindows[component]
            if (existing != null) { existing.sequence = version; return }
            val request = PendingWindow(version)
            pendingWindows[component] = request
            scope.launch {
                val isActivity = withContext(Dispatchers.IO) {
                    runCatching { packageManager.getActivityInfo(component, 0) }.isSuccess
                }
                if (pendingWindows[component] !== request) return@launch
                pendingWindows.remove(component)
                if (isActivity) activities += component else {
                    rejectedWindows.put(component, true)
                    if (pkg in selected) note(pkg, "ignored a window that is not a screen of the app (${cls.substringAfterLast('.')})")
                }
                if (acceptingEvents && request.sequence > lastTransition && isActivity) {
                    lastTransition = request.sequence
                    lastEventTime = eventTime
                    enter(pkg)
                }
            }
        }
    }

    private fun enter(pkg: String) {
        if (!prepared) { pendingForeground = pkg; return }
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onForegroundAppChanged(pkg, labels[pkg] ?: allAppLabels[pkg])
        val mono = SystemClock.elapsedRealtime()
        val decision = BreathAccess.gate.enter(pkg, BreathAppGate.Kind.App, selected, mono, BreathAccess.wallClock(), ruleFor(pkg))
        if (pkg in selected && decision.why != BreathAppGate.Why.SameApp) {
            note(pkg, (if (decision.pause) "pausing: " else "no pause: ") + decision.why.text)
        }
        // Another app took the front: its own pause replaces the old one at once, and any other app ends it.
        // Only the Home launcher is given a first instant of grace (it reports stray windows while an app opens).
        if (shownPackage != null && shownPackage != pkg) hide()
        if (!decision.pause) return
        if (isPhoneCallActive()) {
            note(pkg, "a phone call is active, so no pause")
            return
        }
        val power = getSystemService(PowerManager::class.java)
        if (!power.isInteractive) {
            // Opened while the screen is off: keep the turn and pause when the phone is back on and unlocked.
            pendingShow = pkg
            note(pkg, "screen is off, will pause when it is back on")
            return
        }
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            // Opened from the lock screen: keep the turn and pause as soon as the phone is unlocked.
            pendingShow = pkg
            note(pkg, "waiting for unlock")
            return
        }
        if (BreathInteraction.active) { note(pkg, "another pause or alert is already showing"); return }
        show(pkg)
    }

    /**
     * The phone was unlocked. Handles both apps opened while locked ([pendingShow]) and waking
     * back into a chosen app after a long sleep — while clearing [screenOffAt] after short locks
     * so normal in-app navigation minutes later never triggers a phantom pause.
     */
    private fun unlocked() {
        if (!acceptingEvents || !prepared) return
        if (!getSystemService(PowerManager::class.java).isInteractive) return
        lastEventTime = 0L
        val pending = pendingShow
        pendingShow = null
        val mono = SystemClock.elapsedRealtime()
        val wall = BreathAccess.wallClock()
        val wakeDecision = BreathAccess.gate.screenOn(selected, mono, wall, ::ruleFor)
        if (BreathInteraction.active) return
        if (isPhoneCallActive()) {
            (pending ?: wakeDecision?.takeIf { it.second.pause }?.first)?.let {
                note(it, "a phone call is active, so no pause")
            }
            return
        }
        if (pending != null) {
            if (pending !in selected || BreathAccess.gate.frontPackage() != pending) return
            val rule = ruleFor(pending)
            if (rule.mode != PauseMode.EveryTime && BreathAccess.gate.inCooldown(wall, rule.graceMs)) {
                note(pending, "no pause: " + BreathAppGate.Why.Cooldown.text)
                return
            }
            note(pending, "unlocked, pausing now")
            show(pending, protect = true)
            return
        }
        if (wakeDecision != null) {
            val (pkg, decision) = wakeDecision
            if (decision.pause) {
                note(pkg, "pausing: " + decision.why.text)
                // Do not apply launcher grace to wake-decision overlays so unlocking to Home clears immediately.
                show(pkg, protect = false)
            }
        }
    }

    /**
     * Covers the whole screen, status bar and gesture area included, so no strip of the loading app
     * shows above or below the color. With three-button navigation the bottom/side buttons stay
     * usable while the status bar at the top stays fully covered.
     */
    private fun overlayParams(): WindowManager.LayoutParams {
        val metrics = runCatching { windowManager?.currentWindowMetrics }.getOrNull()
        val tappable = metrics?.windowInsets?.getInsets(WindowInsets.Type.tappableElement()) ?: Insets.NONE
        val bounds = metrics?.bounds
        // Exclude only bottom/side tappable navigation buttons, never tappable.top (the status bar),
        // so the top strip behind the camera cutout never flashes the underlying app.
        val navLeft = tappable.left
        val navRight = tappable.right
        val navBottom = tappable.bottom
        val full = bounds == null || (navLeft == 0 && navRight == 0 && navBottom == 0)
        return WindowManager.LayoutParams(
            if (full) WindowManager.LayoutParams.MATCH_PARENT else (bounds.width() - navLeft - navRight).coerceAtLeast(1),
            if (full) WindowManager.LayoutParams.MATCH_PARENT else (bounds.height() - navBottom).coerceAtLeast(1),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Physical LEFT matches tappable.left in both LTR and RTL locales.
            gravity = Gravity.TOP or Gravity.LEFT
            x = if (full) 0 else navLeft
            y = 0
            title = "pro · Breathe"
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            // Ask for the screen's fastest refresh rate only when animating (120 Hz on the S26 FE).
            if (layer?.motionReduced != true) FrameRate.applyTo(this, this@BreathAccessService)
        }
    }

    private fun show(pkg: String, protect: Boolean = true) {
        val view = layer ?: return
        if (attached) hide()
        val options = baseOptions
        // One app may be made harder than the rest: its own length (and mode, decided before we got here).
        val duration = BreathOptions.clampAppDuration(appRules[pkg]?.durationMs ?: options.durationMs)
        // A grayscale phone gets the light-and-dark look; otherwise one of the chosen colours is picked.
        val palette = if (gray) BreathPalette.Mono
            else BreathPalette.pick(options.chosenPalettes, options.paletteOrder, lastPalette)
        val appWords = appRules[pkg]?.normalizedWords
        view.options = options.copy(durationMs = duration, palettes = setOf(palette))
        view.saying = if (appWords != null) BreathWords.sayingFor(BreathWords.Custom, appWords) else options.saying
        session = BreathSession(duration)
        shownPackage = pkg
        view.destination = labels[pkg].orEmpty()
        view.restart()
        val params = overlayParams()
        attachedAt = SystemClock.elapsedRealtime()
        reportedToAttach = if (lastEventTime > 0) (SystemClock.uptimeMillis() - lastEventTime).coerceAtLeast(0) else 0
        runCatching { windowManager?.addView(view, params) }.onSuccess {
            attached = true
            protectUntil = if (protect) attachedAt + PROTECT_MS else 0L
            BreathAccess.presentationFailed.value = false
            main.postDelayed(firstFrameTimeout, 1_000L)
            BreathInteraction.cancel = cancelInteraction
            GlintOverlays.dismissAll()
            view.requestFocus()
            if (palette != BreathPalette.Mono && lastPalette != palette) {
                lastPalette = palette
                scope.launch(Dispatchers.IO) { BreathHistory.savePalette(applicationContext, palette) }
            }
        }.onFailure { failPresentation() }
    }

    private fun hide() {
        session.cancel()
        main.removeCallbacks(finishPause)
        main.removeCallbacks(firstFrameTimeout)
        layer?.stopAnimation()
        if (attached) {
            releaseBackDispatcher()
            runCatching { windowManager?.removeViewImmediate(layer) }
        }
        attached = false
        shownPackage = null
        if (BreathInteraction.cancel === cancelInteraction) BreathInteraction.cancel = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotating or folding during a pause: keep covering the new screen instead of a stale rectangle.
        if (attached) runCatching { windowManager?.updateViewLayout(layer, overlayParams()) }
    }

    private fun registerFlowAccessibilityBridge() {
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.apply {
            accessibilityWindowManager = { windowManager }
            pasteIntoFocusedField = { text, keepOnClipboard -> performCursorSafePaste(text, keepOnClipboard) }
            focusedInputBounds = { queryFocusedEditableBounds() }
            keyboardBoundsProvider = { queryKeyboardBounds() }
            onAccessibilityConnectionChanged(true)
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Zero volume-button interference when hardware shortcut is turned off.
        if (!me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.shouldInterceptHardwareKeys()) {
            return super.onKeyEvent(event)
        }
        // Never intercept hardware keys during a Breathe pause, phone/VoIP call, or while screen is off.
        if (attached || isPhoneCallActive()) return super.onKeyEvent(event)
        val interactive = runCatching {
            getSystemService(PowerManager::class.java)?.isInteractive ?: true
        }.getOrDefault(true)
        if (!interactive) return super.onKeyEvent(event)
        val handled = me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onHardwareKeyEvent?.invoke(event) ?: false
        return if (handled) true else super.onKeyEvent(event)
    }

    @Volatile private var lastFlowEditableBounds: android.graphics.Rect? = null
    private val flowWindowCheckRunnable = Runnable { runFlowWindowsCheck() }

    /** Returns the visible soft-keyboard window screen bounds via `TYPE_INPUT_METHOD`, or null when closed. */
    private fun queryKeyboardBounds(): android.graphics.Rect? {
        val list = runCatching { windows }.getOrNull() ?: return null
        for (win in list) {
            if (win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                val rect = android.graphics.Rect()
                win.getBoundsInScreen(rect)
                if (!rect.isEmpty && rect.height() > 100) {
                    return rect
                }
            }
        }
        return null
    }

    /**
     * Strict Flow-only handler for `TYPE_WINDOWS_CHANGED`: trailing-debounces bursts by 60 ms so the
     * final keyboard open/close state is never dropped when checking whether Flow's quick popup should show.
     */
    private fun handleFlowWindowsChanged() {
        if (attached || isPhoneCallActive()) return
        main.removeCallbacks(flowWindowCheckRunnable)
        main.postDelayed(flowWindowCheckRunnable, 60L)
    }

    private fun runFlowWindowsCheck() {
        if (!acceptingEvents || attached || isPhoneCallActive()) return

        val imeBounds = queryKeyboardBounds()
        val focusedNode = findFocusedEditableNode()
        val activePkg = focusedNode?.packageName?.toString()?.takeIf { it.isNotBlank() }
            ?: runCatching { windows }.getOrNull()
                ?.firstOrNull {
                    it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                        (it.isActive || it.isFocused)
                }
                ?.let { win -> runCatching { win.root?.packageName?.toString() }.getOrNull() }
                ?.takeIf { it.isNotBlank() }

        if (focusedNode?.isPassword == true) {
            lastFlowEditableBounds = null
            me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(
                focused = false,
                packageName = activePkg,
                bounds = null,
                keyboardBounds = imeBounds,
                keyboardVisible = false,
            )
            return
        }
        if (activePkg == packageName) {
            if (me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.isInTriggerTransition()) {
                return
            }
            lastFlowEditableBounds = null
            me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(
                focused = false,
                packageName = activePkg,
                bounds = null,
                keyboardBounds = imeBounds,
                keyboardVisible = false,
            )
            return
        }

        if (imeBounds != null && activePkg != null) {
            val fieldRect = focusedNode?.let { node ->
                val r = android.graphics.Rect()
                node.getBoundsInScreen(r)
                r.takeIf { !it.isEmpty && it.width() > 0 && it.height() > 0 }
            } ?: lastFlowEditableBounds
            if (fieldRect != null) lastFlowEditableBounds = fieldRect
            me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(
                focused = true,
                packageName = activePkg,
                bounds = fieldRect,
                keyboardBounds = imeBounds,
                keyboardVisible = true,
            )
        } else if (imeBounds == null && focusedNode == null) {
            lastFlowEditableBounds = null
            me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(
                focused = false,
                packageName = activePkg,
                bounds = null,
                keyboardBounds = null,
                keyboardVisible = false,
            )
        }
    }

    /**
     * Strict Flow-only handler for `TYPE_VIEW_FOCUSED` / `TYPE_VIEW_CLICKED`.
     * Never invokes Breathe logic, never touches passwords, and never reads or stores field contents.
     */
    private fun handleFlowEditableFocusEvent(event: AccessibilityEvent) {
        if (attached || isPhoneCallActive()) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        val cls = event.className?.toString().orEmpty()
        if (cls.startsWith("android.inputmethodservice.")) return

        val imeBounds = queryKeyboardBounds()
        val node = runCatching { event.source }.getOrNull()
            ?: runCatching { findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (node != null && !node.isPassword && isFlowEditableNode(node)) {
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            val cleanRect = rect.takeIf { !it.isEmpty && it.width() > 0 && it.height() > 0 }
            lastFlowEditableBounds = cleanRect
            me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(
                focused = true,
                packageName = pkg,
                bounds = cleanRect,
                keyboardBounds = imeBounds,
                keyboardVisible = imeBounds != null,
            )
        } else if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED && imeBounds == null) {
            lastFlowEditableBounds = null
            me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onEditableFieldFocusChanged(
                focused = false,
                packageName = pkg,
                bounds = null,
                keyboardBounds = null,
                keyboardVisible = false,
            )
        }
    }

    private fun isFlowEditableNode(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        val cls = node.className?.toString().orEmpty()
        return cls.contains("EditText", ignoreCase = true) ||
            node.actionList.any { it.id == android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT.id }
    }

    /** Finds the actively focused editable non-password node across active and interactive app windows. */
    private fun findFocusedEditableNode(): android.view.accessibility.AccessibilityNodeInfo? {
        runCatching { findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?.takeIf { !it.isPassword && isFlowEditableNode(it) }
            ?.let { return it }

        runCatching { rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?.takeIf { !it.isPassword && isFlowEditableNode(it) }
            ?.let { return it }

        val appWindows = runCatching { windows }.getOrNull().orEmpty()
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { (if (it.isActive) 2 else 0) + (if (it.isFocused) 1 else 0) }
        for (win in appWindows) {
            val root = runCatching { win.root }.getOrNull() ?: continue
            if (root.packageName?.toString() == packageName) continue
            runCatching { root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                ?.takeIf { !it.isPassword && isFlowEditableNode(it) }
                ?.let { return it }
            findFocusedEditableDfs(root, maxVisits = 64)?.let { return it }
        }
        return null
    }

    private fun findFocusedEditableDfs(
        root: android.view.accessibility.AccessibilityNodeInfo,
        maxVisits: Int,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxVisits) {
            val node = queue.removeFirst()
            visited++
            if (node.isFocused && !node.isPassword && isFlowEditableNode(node)) {
                return node
            }
            val count = node.childCount
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }
        return null
    }

    /** Lazily returns screen bounds of the focused editable input box for smart overlay positioning. */
    private fun queryFocusedEditableBounds(): android.graphics.Rect? {
        val focused = findFocusedEditableNode() ?: return lastFlowEditableBounds
        val rect = android.graphics.Rect()
        focused.getBoundsInScreen(rect)
        return rect.takeIf { !it.isEmpty && it.width() > 0 && it.height() > 0 } ?: lastFlowEditableBounds
    }

    /**
     * Inserts dictated text DIRECTLY into the focused text box without touching the clipboard whenever
     * `ACTION_SET_TEXT` is supported (native EditText / Compose BasicTextField / chat inputs).
     * Falls back cleanly to a silent `EXTRA_IS_SENSITIVE` transient `ACTION_PASTE` for WebViews/Chrome
     * and restores the previous clipboard (or clears it) after 220 ms so One UI 9 never spams clipboard popups.
     */
    private fun performCursorSafePaste(
        text: String,
        keepOnClipboard: Boolean,
    ): me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        val focused = findFocusedEditableNode()
        if (focused == null) {
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Flow transcript", text))
            return me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome.COPIED_ARTIFACT_MODE
        }

        // Path 1: Zero-clipboard direct cursor splice for native editable fields (non-WebView).
        val cls = focused.className?.toString().orEmpty()
        val focusedPkg = focused.packageName?.toString().orEmpty()
        val isWebEditor = cls.contains("WebView", ignoreCase = true) ||
            cls.contains("Chromium", ignoreCase = true) ||
            runCatching { focused.extras?.containsKey("AccessibilityNodeInfo.chromeRole") == true }.getOrDefault(false) ||
            focusedPkg in FLOW_WEB_EDITOR_PACKAGES
        val supportsSetText = focused.actionList.any {
            it.id == android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT.id
        }
        if (!isWebEditor && supportsSetText && !focused.isPassword) {
            val existing = if (focused.isShowingHintText) "" else focused.text?.toString().orEmpty()
            val spliced = me.kavishdevar.librepods.flow.asr.engine.CursorTextSplicer.splice(
                existing = existing,
                selStart = focused.textSelectionStart,
                selEnd = focused.textSelectionEnd,
                insertText = text,
            )
            if (spliced != null) {
                val args = android.os.Bundle().apply {
                    putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        spliced.text,
                    )
                }
                val setOk = runCatching {
                    focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }.getOrDefault(false)
                if (setOk) {
                    val selArgs = android.os.Bundle().apply {
                        putInt(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,
                            spliced.cursorOffset,
                        )
                        putInt(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,
                            spliced.cursorOffset,
                        )
                    }
                    runCatching {
                        focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    }
                    if (keepOnClipboard) {
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Flow transcript", text))
                    }
                    return me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome.INSERTED
                }
            }
        }

        // Path 2: Silent transient ACTION_PASTE fallback (WebViews / Chrome / rich editors).
        // These editors only take a paste, so the joining spaces go into the pasted text itself.
        val toPaste = if (focused.isPassword) {
            text
        } else {
            me.kavishdevar.librepods.flow.asr.engine.CursorTextSplicer.forPaste(
                existing = if (focused.isShowingHintText) "" else focused.text?.toString().orEmpty(),
                selStart = focused.textSelectionStart,
                selEnd = focused.textSelectionEnd,
                insertText = text,
            )
        }
        val previousClip = if (!keepOnClipboard) runCatching { clipboard?.primaryClip }.getOrNull() else null
        val transientClip = android.content.ClipData.newPlainText("Flow transcript", toPaste).apply {
            if (!keepOnClipboard) {
                description.extras = android.os.PersistableBundle().apply {
                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }
        clipboard?.setPrimaryClip(transientClip)
        if (!focused.isFocused) {
            runCatching {
                focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS)
            }
        }
        val pasted = runCatching {
            focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
        if (!pasted) {
            // Expose transcript on regular clipboard so user can tap Paste manually if editor blocked ACTION_PASTE.
            runCatching { clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Flow transcript", text)) }
        } else if (!keepOnClipboard) {
            main.postDelayed({
                runCatching {
                    if (previousClip != null) {
                        val restoredExtras = android.os.PersistableBundle(previousClip.description.extras ?: android.os.PersistableBundle()).apply {
                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        val restoredDesc = android.content.ClipDescription(previousClip.description).apply {
                            extras = restoredExtras
                        }
                        val items = List(previousClip.itemCount) { idx -> previousClip.getItemAt(idx) }
                        if (items.isNotEmpty()) {
                            val restored = android.content.ClipData(restoredDesc, items.first())
                            for (i in 1 until items.size) restored.addItem(items[i])
                            clipboard?.setPrimaryClip(restored)
                        } else {
                            clipboard?.clearPrimaryClip()
                        }
                    } else {
                        clipboard?.clearPrimaryClip()
                    }
                }
            }, 350L)
        }
        if (pasted && keepOnClipboard && toPaste != text) {
            // What stays on the clipboard is the words alone, without the joining spaces.
            main.postDelayed({
                runCatching { clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Flow transcript", text)) }
            }, 350L)
        }
        return if (pasted) {
            me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome.INSERTED
        } else {
            me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome.COPIED_ARTIFACT_MODE
        }
    }

    override fun onInterrupt() { interruptPending(resetEntry = true) }
    override fun onUnbind(intent: Intent?): Boolean {
        acceptingEvents = false
        main.removeCallbacks(flowWindowCheckRunnable)
        revision++; invalidatePending()
        prepared = false; pendingForeground = null; pendingShow = null
        BreathAccess.gate.reset()
        hide()
        BreathAccess.connection.value = false
        BreathAccess.presentationFailed.value = false
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onAccessibilityConnectionChanged(false)
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        acceptingEvents = false
        main.removeCallbacks(flowWindowCheckRunnable)
        revision++; invalidatePending()
        hide()
        scope.cancel()
        BreathAccess.connection.value = false
        BreathAccess.presentationFailed.value = false
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.onAccessibilityConnectionChanged(false)
        BreathAccess.gate.reset()
        BreathAccess.gate.onPause = null
        BreathPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        getSharedPreferences("settings", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        runCatching { contentResolver.unregisterContentObserver(motionObserver) }
        runCatching { unregisterReceiver(screenEvents) }
        runCatching { unregisterReceiver(packageEvents) }
        runCatching { getSystemService(AudioManager::class.java)?.removeOnModeChangedListener(audioModeListener) }
        layer = null
        super.onDestroy()
    }

    private data class Prepared(
        val apps: Set<String>, val names: Map<String, String>?, val allNames: Map<String, String>?, val components: Set<ComponentName>?,
        val options: BreathOptions, val reduced: Boolean, val permissionController: String?,
        val history: Map<String, Long>?, val lastPause: Long?, val lastPalette: BreathPalette?,
        val rules: Map<String, AppRule>, val launchers: Set<String>?, val gray: Boolean,
    )

    internal companion object {
        /** Packages whose main input surfaces are WebView/Chromium/React editors needing ACTION_PASTE. */
        private val FLOW_WEB_EDITOR_PACKAGES = setOf(
            "com.android.chrome",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox",
            "com.brave.browser",
            "com.microsoft.emmx",
            "com.google.android.gm",
        )
        /** Known launchers in case package visibility filters queryIntentActivities. */
        val KNOWN_LAUNCHERS = setOf(
            "com.sec.android.app.launcher",
            "com.google.android.apps.nexuslauncher",
        )
        /** Samsung One UI launcher companions (Finder, Edge Panels, DeX): launching from them is launching from Home. */
        val LAUNCHER_HELPERS = setOf(
            "com.samsung.android.app.galaxyfinder",
            "com.samsung.android.app.cocktailbarservice",
            "com.samsung.android.app.appsedge",
            "com.samsung.android.app.taskedge",
            "com.sec.android.app.desktoplauncher",
            "com.samsung.android.app.spage",
        )
        /** Active call UIs that immediately clear any running pause and are never offered in the app picker. */
        val INCALL_PACKAGES = setOf(
            "com.samsung.android.incallui",
            "com.android.incallui",
            "com.android.server.telecom",
        )
        /** SystemUI windows whose class name points at Recents / Overview. */
        val RECENTS_HINTS = listOf("recent", "overview", "taskchanger", "quickstep")
        /** SystemUI windows that must always be ignored (volume panel, lockscreen, PiP, split divider, edge handle). */
        val IGNORE_SYSTEMUI_HINTS = listOf("keyguard", "bouncer", "volume", "pip", "divider", "toast", "screenshot", "biometric", "edge")
        /** SystemUI windows whose class name points at the notification shade or a heads-up. */
        val NOTIFICATION_HINTS = listOf("shade", "notification", "headsup", "heads_up")
        /** System transient overlays (share sheet, biometric prompt, app lock, One Hand Operation+, keyboards) that are never an app open. */
        val SYSTEM_TRANSIENTS = setOf(
            "com.android.intentresolver",
            "com.samsung.android.intentresolver",
            "com.samsung.android.biometrics.app.setting",
            "com.samsung.android.applock",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.samsung.android.permissioncontroller",
            "com.samsung.android.honeyboard",
            "com.samsung.android.inputmethod.latin",
            "com.samsung.android.app.smartcapture",
            "com.samsung.android.game.gametools",
            "com.samsung.android.authfw",
            "com.samsung.android.samsungpassautofill",
            "com.android.credentialmanager",
            "com.samsung.android.app.clipboardedge",
            "com.samsung.android.app.aodservice",
            "com.samsung.android.bixby.agent",
            "com.samsung.android.bixbyvision.framework",
            "com.samsung.android.sidegesturepad",
            "com.google.android.gms",
            "com.android.vpndialogs",
            "com.samsung.android.app.sharelive",
        )
        /** Packages that belong to One UI / Android system helpers and should not appear in the Breathe app picker. */
        val NON_APP_PACKAGES: Set<String> = LAUNCHER_HELPERS + SYSTEM_TRANSIENTS + INCALL_PACKAGES
        /** Launchers report their own windows while an app is still opening; ignore Home for this long after the layer appears. */
        const val PROTECT_MS = 400L
    }
}
