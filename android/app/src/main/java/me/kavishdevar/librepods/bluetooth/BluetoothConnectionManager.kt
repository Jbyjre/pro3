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

package me.kavishdevar.librepods.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.ParcelUuid
import android.util.Log

object BluetoothConnectionManager {
    @Volatile var aacpSocket: BluetoothSocket? = null
    @Volatile var attSocket: BluetoothSocket? = null

    @Volatile internal var cachedConstructorIndex: Int = -1
    @Volatile internal var cachedConstructor: java.lang.reflect.Constructor<BluetoothSocket>? = null
}

fun createBluetoothSocket(
    adapter: BluetoothAdapter, device: BluetoothDevice, uuid: ParcelUuid, psm: Int
): BluetoothSocket {
    val type = 3 // L2CAP
    val constructorSpecs = listOf(
        arrayOf(adapter, device, type, true, true, psm, uuid), // A16QPR3+
        arrayOf(device, type, true, true, psm, uuid),
        arrayOf(device, type, 1, true, true, psm, uuid),
        arrayOf(type, 1, true, true, device, psm, uuid),
        arrayOf(type, true, true, device, psm, uuid)
    )

    val cachedIdx = BluetoothConnectionManager.cachedConstructorIndex
    val cachedCtor = BluetoothConnectionManager.cachedConstructor
    if (cachedCtor != null && cachedIdx in constructorSpecs.indices) {
        try {
            return cachedCtor.newInstance(*constructorSpecs[cachedIdx])
        } catch (e: Exception) {
            Log.w("createSocket<psm>", "Cached constructor #$cachedIdx failed, retrying discovery: ${e.message}")
            BluetoothConnectionManager.cachedConstructor = null
            BluetoothConnectionManager.cachedConstructorIndex = -1
        }
    }

    var lastException: Exception? = null
    var attemptedConstructors = 0

    for ((index, params) in constructorSpecs.withIndex()) {
        try {
            attemptedConstructors++
            val paramTypes =
                params.map { it::class.javaPrimitiveType ?: it::class.java }.toTypedArray()
            val constructor = BluetoothSocket::class.java.getDeclaredConstructor(*paramTypes)
            constructor.isAccessible = true
            val socket = constructor.newInstance(*params)
            BluetoothConnectionManager.cachedConstructor = constructor
            BluetoothConnectionManager.cachedConstructorIndex = index
            Log.d("createSocket<psm>", "Resolved BluetoothSocket constructor signature #${index + 1}")
            return socket
        } catch (e: Exception) {
            Log.d("createSocket<psm>", "Constructor signature #${index + 1} did not match: ${e.message}")
            lastException = e
        }
    }

    val errorMessage =
        "Failed to create BluetoothSocket after trying $attemptedConstructors constructor signatures"
    Log.e("createSocket<psm>", errorMessage)
    throw lastException ?: IllegalStateException(errorMessage)
}
