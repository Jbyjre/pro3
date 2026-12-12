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

package me.kavishdevar.librepods.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.io.encoding.ExperimentalEncodingApi
import me.kavishdevar.librepods.services.AirPodsService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        me.kavishdevar.librepods.updates.UpdateJob.schedule(ctx)
        when (intent?.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                me.kavishdevar.librepods.updates.UpdateInstaller.clearFailure(ctx)
                me.kavishdevar.librepods.updates.Updater.prefs(ctx).edit()
                    .remove("session").remove("confirmation_filter").remove("result").apply()
                if (me.kavishdevar.librepods.updates.Updater.release(ctx) == null) {
                    runCatching { me.kavishdevar.librepods.updates.Updater.apk(ctx).delete() }
                }
                restoreAfterWake(ctx)
            }
            Intent.ACTION_BOOT_COMPLETED -> restoreAfterWake(ctx)
        }
    }

    private fun restoreAfterWake(context: Context) {
        runCatching { me.kavishdevar.librepods.services.IslandTimer.attach(context) }
        runCatching {
            me.kavishdevar.librepods.utils.CompanionLink.associations(context).forEach { assoc ->
                val addr = assoc.deviceMacAddress?.toString()
                if (!addr.isNullOrBlank()) {
                    me.kavishdevar.librepods.utils.CompanionLink.ensureObserving(context, addr)
                }
            }
        }
        runCatching {
            context.startForegroundService(Intent(context, AirPodsService::class.java))
        }.onFailure { it.printStackTrace() }
    }
}