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
import android.view.View
import android.widget.RemoteViews
import androidx.compose.material3.ExperimentalMaterial3Api
import me.kavishdevar.librepods.MainActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus
import me.kavishdevar.librepods.presentation.overlays.GlintOverlays
import me.kavishdevar.librepods.services.DeviceChoice
import me.kavishdevar.librepods.services.HeadphoneLink
import me.kavishdevar.librepods.services.PhoneStatus
import me.kavishdevar.librepods.services.ServiceManager
import kotlin.io.encoding.ExperimentalEncodingApi

class BatteryWidget : AppWidgetProvider() {

    data class Slot(val level: Int?, val charging: Boolean = false)

    data class RenderState(
        val showPhone: Boolean,
        val phone: Slot,
        val airPodsMode: Boolean,
        val left: Slot = Slot(null),
        val right: Slot = Slot(null),
        val case: Slot = Slot(null),
        val headphones: Slot = Slot(null),
    )

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context, currentState(context)))
    }

    companion object {
        fun currentState(context: Context): RenderState {
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val showPhone = prefs.getBoolean("show_phone_battery_in_widget", true)
            val phoneInfo = PhoneStatus.readNow(context)
            val phone = Slot(
                level = phoneInfo.level.takeIf { phoneInfo.known },
                charging = phoneInfo.activelyCharging,
            )
            val chosen = DeviceChoice.load(context)
            if (chosen.isAirPods) {
                val live = ServiceManager.getService()?.batteryNotification?.getBattery().orEmpty()
                if (live.isNotEmpty()) {
                    fun pick(comp: Int): Slot {
                        val b = live.find { it.component == comp && it.status != BatteryStatus.DISCONNECTED }
                            ?: return Slot(null)
                        val charging = b.status == BatteryStatus.CHARGING || b.status == BatteryStatus.OPTIMIZED_CHARGING
                        return Slot(b.level.takeIf { it in 0..100 }, charging)
                    }
                    return RenderState(
                        showPhone = showPhone,
                        phone = phone,
                        airPodsMode = true,
                        left = pick(BatteryComponent.LEFT),
                        right = pick(BatteryComponent.RIGHT),
                        case = pick(BatteryComponent.CASE),
                    )
                }
                val snap = GlintOverlays.snapshot.value
                val linkUp = me.kavishdevar.librepods.services.GlintStatus.link.value is me.kavishdevar.librepods.services.LinkState.Connected
                return RenderState(
                    showPhone = showPhone,
                    phone = phone,
                    airPodsMode = true,
                    left = Slot(snap.left.takeIf { linkUp }, snap.leftCharging && linkUp),
                    right = Slot(snap.right.takeIf { linkUp }, snap.rightCharging && linkUp),
                    case = Slot(snap.case.takeIf { linkUp }, snap.caseCharging && linkUp),
                )
            }
            val hp = HeadphoneLink.state.value
            val level = hp.battery?.takeIf { hp.connected && it in 0..100 }
            return RenderState(
                showPhone = showPhone,
                phone = phone,
                airPodsMode = false,
                headphones = Slot(level),
            )
        }

        @OptIn(ExperimentalMaterial3Api::class)
        fun buildViews(context: Context, state: RenderState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.battery_widget)
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.battery_widget, openApp)

            fun bindSlot(textId: Int, progressId: Int, chargingId: Int, slot: Slot) {
                views.setTextViewText(textId, slot.level?.let { "$it%" } ?: "--")
                views.setProgressBar(progressId, 100, (slot.level ?: 0).coerceIn(0, 100), false)
                views.setViewVisibility(chargingId, if (slot.charging) View.VISIBLE else View.GONE)
            }

            views.setViewVisibility(R.id.phone_battery_widget_container, if (state.showPhone) View.VISIBLE else View.GONE)
            if (state.showPhone) {
                bindSlot(R.id.phone_battery_widget, R.id.phone_battery_progress, R.id.phone_charging_icon, state.phone)
            }

            val podsVis = if (state.airPodsMode) View.VISIBLE else View.GONE
            views.setViewVisibility(R.id.left_battery_widget_container, podsVis)
            views.setViewVisibility(R.id.right_battery_widget_container, podsVis)
            views.setViewVisibility(R.id.case_battery_widget_container, podsVis)
            views.setViewVisibility(R.id.headphones_battery_widget_container, if (state.airPodsMode) View.GONE else View.VISIBLE)

            if (state.airPodsMode) {
                bindSlot(R.id.left_battery_widget, R.id.left_battery_progress, R.id.left_charging_icon, state.left)
                bindSlot(R.id.right_battery_widget, R.id.right_battery_progress, R.id.right_charging_icon, state.right)
                bindSlot(R.id.case_battery_widget, R.id.case_battery_progress, R.id.case_charging_icon, state.case)
            } else {
                bindSlot(R.id.headphones_battery_widget, R.id.headphones_battery_progress, R.id.headphones_charging_icon, state.headphones)
            }
            return views
        }

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, BatteryWidget::class.java))
            if (ids.isEmpty()) return
            manager.updateAppWidget(ids, buildViews(context, currentState(context)))
        }
    }
}
