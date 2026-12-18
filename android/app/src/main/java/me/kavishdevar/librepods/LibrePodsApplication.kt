package me.kavishdevar.librepods

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import kotlinx.coroutines.launch
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import me.kavishdevar.librepods.billing.BillingManager
import me.kavishdevar.librepods.billing.BillingProviderFactory
import me.kavishdevar.librepods.utils.XposedServiceHolder
import me.kavishdevar.librepods.utils.XposedState

class LibrePodsApplication: Application(), XposedServiceHelper.OnServiceListener, DefaultLifecycleObserver {

    private val updateScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    @androidx.annotation.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    override fun onCreate() {
        XposedServiceHelper.registerListener(this)
        BillingManager.provider = BillingProviderFactory.create(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        super<Application>.onCreate()
        // Sync reactive comfort flows and run one-time idempotent preference migrations before UI reads them.
        runCatching { me.kavishdevar.librepods.presentation.glint.GlintComfort.sync(this) }
        runCatching { me.kavishdevar.librepods.services.FeatureMigration.retireCamera(this) }
        // The battery plan follows the phone from the start (PowerPlan): no setting, always on.
        me.kavishdevar.librepods.services.PowerPlan.attach(this)

        // Wire Flow cross-app voice dictation bridges cleanly with zero circular module dependencies.
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.apply {
            openFlowTabIntent = { ctx ->
                android.content.Intent(ctx, MainActivity::class.java).apply {
                    putExtra(
                        me.kavishdevar.librepods.presentation.navigation.AppLinks.EXTRA,
                        me.kavishdevar.librepods.presentation.navigation.AppLinks.FLOW_TAB,
                    )
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            }
            openAccessibilitySettings = { ctx ->
                val direct = me.kavishdevar.librepods.breathing.BreathAccess.settings(ctx)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                val opened = runCatching { ctx.startActivity(direct); true }.getOrDefault(false)
                if (!opened) {
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
            isOverlaySuppressed = { me.kavishdevar.librepods.breathing.BreathInteraction.active }
            isReduceMotionEnabled = { ctx -> me.kavishdevar.librepods.presentation.glint.GlintComfort.reduceMotion(ctx) }
            isReduceTransparencyEnabled = { ctx -> me.kavishdevar.librepods.presentation.glint.GlintComfort.reduceTransparency(ctx) }
            edgeMarginDpProvider = { me.kavishdevar.librepods.services.PhoneProfile.edgeDp }
        }

        // Android keeps a note of why pro last stopped (a freeze, a crash): save a readable copy
        // for Troubleshooting. Off the main thread: it asks Android and may read a trace.
        Thread({
            runCatching { me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub.get(this) }
            runCatching { me.kavishdevar.librepods.updates.UpdateJob.schedule(this) }
            runCatching { me.kavishdevar.librepods.services.IslandTimer.attach(this) }
            runCatching { me.kavishdevar.librepods.services.FreezeReport.check(this) }
        }, "pro-startup-check").apply { isDaemon = true }.start()
    }

    override fun onResume(owner: LifecycleOwner) {
        runCatching { me.kavishdevar.librepods.presentation.glint.GlintComfort.sync(this) }
        // Opening pro is the moment a new build is most useful to hear about: one tiny, throttled check.
        updateScope.launch { runCatching { me.kavishdevar.librepods.updates.Updater.checkOnOpen(this@LibrePodsApplication) } }
        BillingManager.provider.queryPurchases()
        XposedState.isAvailable = XposedServiceHolder.service != null
        XposedState.bluetoothScopeEnabled = XposedServiceHolder.service?.scope?.contains("com.google.android.bluetooth") == true || XposedServiceHolder.service?.scope?.contains("com.android.bluetooth") == true
    }

    override fun onServiceBind(service: XposedService) {
        XposedServiceHolder.service = service
        XposedState.isAvailable = true
        XposedState.bluetoothScopeEnabled = XposedServiceHolder.service?.scope?.contains("com.google.android.bluetooth") == true || XposedServiceHolder.service?.scope?.contains("com.android.bluetooth") == true
    }

    override fun onServiceDied(p0: XposedService) {
        XposedServiceHolder.service = null
        XposedState.isAvailable = false
    }
}
