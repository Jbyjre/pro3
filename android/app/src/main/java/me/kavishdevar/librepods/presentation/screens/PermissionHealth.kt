package me.kavishdevar.librepods.presentation.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.services.NowPlaying

/** Exact platform access, refreshed on resume rather than polled or assumed granted. */
data class PermissionHealth(
    val overlays: Boolean,
    val music: Boolean,
    val install: Boolean,
    val notifications: Boolean,
    val liveUpdates: Boolean = true,
) {
    companion object {
        fun read(c: Context) = PermissionHealth(
            overlays = Settings.canDrawOverlays(c),
            music = NowPlaying.hasAccess(c),
            install = c.packageManager.canRequestPackageInstalls(),
            notifications = c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            liveUpdates = canPostLiveUpdates(c),
        )

        /** True when Android allows promoted Live Update chips (status bar + One UI 9 Now Bar). */
        fun canPostLiveUpdates(c: Context): Boolean {
            if (android.os.Build.VERSION.SDK_INT < 36) return true
            val nm = c.getSystemService(android.app.NotificationManager::class.java) ?: return true
            return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(true)
        }

        /** Opens Android's Live Updates / Now Bar promotion toggle for pro on API 36+, else notification settings. */
        fun liveUpdatesSettingsIntent(c: Context): android.content.Intent =
            if (android.os.Build.VERSION.SDK_INT >= 36) {
                android.content.Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            } else {
                android.content.Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            }
    }
}

@Composable
fun rememberPermissionHealth(refreshKey: Int = 0): State<PermissionHealth?> {
    val c=LocalContext.current
    val owner=LocalLifecycleOwner.current
    val scope=rememberCoroutineScope()
    val state=remember { mutableStateOf<PermissionHealth?>(null) }
    DisposableEffect(owner,c,refreshKey) {
        var query: Job?=null
        val observer=object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                query?.cancel()
                query=scope.launch { state.value=withContext(Dispatchers.IO) { PermissionHealth.read(c) } }
            }
            override fun onPause(owner: LifecycleOwner) { query?.cancel() }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); query?.cancel() }
    }
    return state
}
