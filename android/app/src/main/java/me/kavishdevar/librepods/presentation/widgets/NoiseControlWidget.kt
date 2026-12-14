/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

@file:OptIn(ExperimentalEncodingApi::class)

package me.kavishdevar.librepods.presentation.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.material3.ExperimentalMaterial3Api
import me.kavishdevar.librepods.MainActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import me.kavishdevar.librepods.services.CommandFeedback
import me.kavishdevar.librepods.services.DeviceChoice
import me.kavishdevar.librepods.services.ServiceManager
import kotlin.io.encoding.ExperimentalEncodingApi

class NoiseControlWidget : AppWidgetProvider() {

    data class RenderState(
        val connected: Boolean,
        val activeMode: Int,
        val allowOff: Boolean,
        val adaptiveAllowed: Boolean,
    )

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context, currentState(context)))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_SET_ANC_MODE) {
            val mode = intent.getIntExtra(EXTRA_ANC_MODE, 1)
            val service = ServiceManager.getService()
            val connected = DeviceChoice.followsAirPods(context) &&
                service != null &&
                BluetoothConnectionManager.aacpSocket?.isConnected == true

            if (service == null || !connected) {
                if (service != null && DeviceChoice.followsAirPods(context)) {
                    service.retryConnectionNow()
                } else {
                    runCatching {
                        context.startActivity(
                            Intent(context, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        )
                    }
                }
                updateAll(context)
                return
            }

            if (mode == 4 && !service.supportsAdaptiveAudio()) {
                updateAll(context)
                return
            }

            Log.d(TAG, "Setting ANC mode to $mode")
            service.aacpManager.sendControlCommand(
                AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
                mode.toByte()
            )
            updateAll(context)
        }
    }

    companion object {
        private const val TAG = "NoiseControlWidget"
        const val ACTION_SET_ANC_MODE = "ACTION_SET_ANC_MODE"
        const val EXTRA_ANC_MODE = "ANC_MODE"

        /** Live AirPods ALLOW_OFF_OPTION wins when known; falls back to saved preference otherwise. */
        internal fun resolveAllowOff(liveByte: Byte?, prefDefault: Boolean): Boolean =
            if (liveByte != null) liveByte == 0x01.toByte() else prefDefault

        fun currentState(context: Context): RenderState {
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val service = ServiceManager.getService()
            val connected = DeviceChoice.followsAirPods(context) &&
                service != null &&
                BluetoothConnectionManager.aacpSocket?.isConnected == true
            val rawMode = service?.getANC() ?: 0
            val activeMode = if (connected) (CommandFeedback.pending ?: rawMode) else 0
            val allowOffValue = service?.aacpManager?.controlCommandStatusList?.find {
                it.identifier == AACPManager.Companion.ControlCommandIdentifiers.ALLOW_OFF_OPTION
            }
            val allowOff = resolveAllowOff(
                allowOffValue?.value?.firstOrNull(),
                prefs.getBoolean("off_listening_mode", true),
            )
            val adaptiveAllowed = service?.supportsAdaptiveAudio() ?: true
            return RenderState(
                connected = connected,
                activeMode = activeMode,
                allowOff = allowOff,
                adaptiveAllowed = adaptiveAllowed,
            )
        }

        @OptIn(ExperimentalMaterial3Api::class)
        fun buildViews(context: Context, state: RenderState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.noise_control_widget)
            val openApp = PendingIntent.getActivity(
                context,
                10,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.noise_control_widget, openApp)

            fun modeClick(requestCode: Int, mode: Int): PendingIntent {
                if (!state.connected) return openApp
                val i = Intent(context, NoiseControlWidget::class.java).apply {
                    action = ACTION_SET_ANC_MODE
                    putExtra(EXTRA_ANC_MODE, mode)
                }
                return PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }

            views.setOnClickPendingIntent(R.id.widget_off_button, modeClick(0, 1))
            views.setOnClickPendingIntent(R.id.widget_transparency_button, modeClick(1, 3))
            views.setOnClickPendingIntent(R.id.widget_adaptive_button, modeClick(2, 4))
            views.setOnClickPendingIntent(R.id.widget_anc_button, modeClick(3, 2))

            val selected = if (state.connected) state.activeMode else 0
            views.setInt(
                R.id.widget_off_button,
                "setBackgroundResource",
                if (selected == 1) R.drawable.widget_button_checked_shape_start else R.drawable.widget_button_shape_start,
            )
            views.setInt(
                R.id.widget_transparency_button,
                "setBackgroundResource",
                if (selected == 3) {
                    if (state.allowOff) R.drawable.widget_button_checked_shape_middle else R.drawable.widget_button_checked_shape_start
                } else {
                    if (state.allowOff) R.drawable.widget_button_shape_middle else R.drawable.widget_button_shape_start
                },
            )
            views.setInt(
                R.id.widget_adaptive_button,
                "setBackgroundResource",
                if (selected == 4) R.drawable.widget_button_checked_shape_middle else R.drawable.widget_button_shape_middle,
            )
            views.setInt(
                R.id.widget_anc_button,
                "setBackgroundResource",
                if (selected == 2) R.drawable.widget_button_checked_shape_end else R.drawable.widget_button_shape_end,
            )
            views.setViewVisibility(R.id.widget_off_button, if (state.allowOff) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_adaptive_button, if (state.adaptiveAllowed) View.VISIBLE else View.GONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setViewLayoutMargin(
                    R.id.widget_transparency_button,
                    RemoteViews.MARGIN_START,
                    if (state.allowOff) 2f else 8f,
                    TypedValue.COMPLEX_UNIT_DIP,
                )
            }
            return views
        }

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, NoiseControlWidget::class.java))
            if (ids.isEmpty()) return
            manager.updateAppWidget(ids, buildViews(context, currentState(context)))
        }
    }
}
