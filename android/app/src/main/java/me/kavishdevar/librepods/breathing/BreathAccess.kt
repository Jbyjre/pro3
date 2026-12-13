package me.kavishdevar.librepods.breathing

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object BreathAccess {
    internal val connection = MutableStateFlow(false)
    val connected = connection.asStateFlow()
    internal val presentationFailed = MutableStateFlow(false)
    val needsAttention = presentationFailed.asStateFlow()
    internal val gate = BreathAppGate()

    /** The last pause's real speed on this phone, for the Breathe page. Nothing about the app is recorded. */
    data class Timing(val reportedToShownMs: Long, val shownToDrawnMs: Long)
    internal val timing = MutableStateFlow<Timing?>(null)
    val lastTiming = timing.asStateFlow()

    /** The wall clock, replaceable so tests can move time without waiting. */
    internal var wallClock: () -> Long = { System.currentTimeMillis() }

    fun enabled(context: Context): Boolean = runCatching {
        val component = ComponentName(context, BreathAccessService::class.java)
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return@runCatching false
        manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info ->
                val si = info.resolveInfo?.serviceInfo ?: return@any false
                ComponentName(si.packageName, si.name) == component
            }
    }.getOrDefault(false)

    fun settings(context: Context): Intent = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
        .putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(context, BreathAccessService::class.java).flattenToString())
}
