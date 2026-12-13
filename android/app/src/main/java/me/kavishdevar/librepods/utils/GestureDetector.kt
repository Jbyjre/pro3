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

package me.kavishdevar.librepods.utils

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.services.AirPodsService
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class GestureDetector(
    private val airPodsService: AirPodsService
) {
    companion object {
        private const val TAG = "GestureDetector"

        private const val IMMEDIATE_FEEDBACK_THRESHOLD = 600
        private const val DIRECTION_CHANGE_SENSITIVITY = 150

        private const val FAST_MOVEMENT_THRESHOLD = 300.0
        private const val MIN_REQUIRED_EXTREMES = 3
        private const val MAX_REQUIRED_EXTREMES = 4

        private const val MAX_VALID_ORIENTATION_VALUE = 6000
        private const val EXTREME_WINDOW_MS = 4_000L
    }

    val audio = GestureFeedback(airPodsService.applicationContext)

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val detectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val horizontalBuffer = ArrayList<Double>(104)
    private val verticalBuffer = ArrayList<Double>(104)

    private val horizontalAvgBuffer = ArrayList<Double>(4)
    private val verticalAvgBuffer = ArrayList<Double>(4)

    private var hasSeedFrame = false
    private var prevHorizontal: Double = 0.0
    private var prevVertical: Double = 0.0
    private var sampleIndex: Int = 0

    private val horizontalPeaks = ArrayList<Triple<Int, Double, Long>>()
    private val horizontalTroughs = ArrayList<Triple<Int, Double, Long>>()
    private val verticalPeaks = ArrayList<Triple<Int, Double, Long>>()
    private val verticalTroughs = ArrayList<Triple<Int, Double, Long>>()

    private var lastPeakTime: Long = 0
    private val peakIntervals = ArrayList<Double>(6)
    private val movementSpeedIntervals = ArrayList<Long>(6)

    private val peakThreshold = 400
    private val directionChangeThreshold = DIRECTION_CHANGE_SENSITIVITY
    private val rhythmConsistencyThreshold = 0.5

    private var horizontalIncreasing: Boolean? = null
    private var verticalIncreasing: Boolean? = null

    private val minConfidenceThreshold = 0.7

    @Volatile private var isRunning = false
    private var detectionJob: Job? = null
    @Volatile private var gestureDetectedCallback: ((Boolean) -> Unit)? = null

    private var significantMotion = false
    private var lastSignificantMotionTime = 0L

    init {
        while (horizontalAvgBuffer.size < 3) horizontalAvgBuffer.add(0.0)
        while (verticalAvgBuffer.size < 3) verticalAvgBuffer.add(0.0)
    }

    fun startDetection(doNotStop: Boolean = false, onGestureDetected: (Boolean) -> Unit) {
        if (isRunning) return

        Log.d(TAG, "Starting gesture detection...")
        isRunning = true
        gestureDetectedCallback = onGestureDetected

        Log.d(TAG, "started: ${airPodsService.startHeadTracking()}")

        synchronized(lock) {
            clearDataLocked()
            hasSeedFrame = false
            prevHorizontal = 0.0
            prevVertical = 0.0
        }

        detectionJob?.cancel()
        detectionJob = detectorScope.launch {
            while (isRunning) {
                delay(50)

                val gesture = detectGestures()
                if (gesture != null && isRunning) {
                    withContext(Dispatchers.Main) {
                        if (!isRunning) return@withContext
                        audio.playConfirmation(gesture)
                        val cb = gestureDetectedCallback
                        stopDetection(doNotStop)
                        cb?.invoke(gesture)
                    }
                    break
                }
            }
        }
    }

    fun stopDetection(doNotStop: Boolean = false) {
        if (!isRunning) return

        Log.d(TAG, "Stopping gesture detection")
        isRunning = false

        if (!doNotStop) airPodsService.stopHeadTracking()

        detectionJob?.cancel()
        detectionJob = null
        gestureDetectedCallback = null
    }

    fun release() {
        stopDetection(doNotStop = true)
        audio.release()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun processHeadOrientation(horizontal: Int, vertical: Int) {
        if (!isRunning) return

        if (abs(horizontal) > MAX_VALID_ORIENTATION_VALUE || abs(vertical) > MAX_VALID_ORIENTATION_VALUE) {
            Log.d(TAG, "Ignoring likely calibration data: h=$horizontal, v=$vertical")
            return
        }

        var cueVertical: Boolean? = null
        var cueDelta = 0.0

        synchronized(lock) {
            if (!hasSeedFrame) {
                hasSeedFrame = true
                prevHorizontal = horizontal.toDouble()
                prevVertical = vertical.toDouble()
                horizontalAvgBuffer.clear()
                verticalAvgBuffer.clear()
                repeat(3) {
                    horizontalAvgBuffer.add(prevHorizontal)
                    verticalAvgBuffer.add(prevVertical)
                }
                return
            }

            val horizontalDelta = horizontal - prevHorizontal
            val verticalDelta = vertical - prevVertical
            val now = System.currentTimeMillis()

            val significantHorizontal = abs(horizontalDelta) > IMMEDIATE_FEEDBACK_THRESHOLD
            val significantVertical = abs(verticalDelta) > IMMEDIATE_FEEDBACK_THRESHOLD

            if (significantHorizontal && (!significantVertical || abs(horizontalDelta) > abs(verticalDelta))) {
                cueVertical = false
                cueDelta = horizontalDelta
                significantMotion = true
                lastSignificantMotionTime = now
            } else if (significantVertical) {
                cueVertical = true
                cueDelta = verticalDelta
                significantMotion = true
                lastSignificantMotionTime = now
            } else if (significantMotion && (now - lastSignificantMotionTime) > 300) {
                significantMotion = false
            }

            prevHorizontal = horizontal.toDouble()
            prevVertical = vertical.toDouble()

            val smoothHorizontal = applySmoothingLocked(horizontal.toDouble(), horizontalAvgBuffer)
            val smoothVertical = applySmoothingLocked(vertical.toDouble(), verticalAvgBuffer)

            horizontalBuffer.add(smoothHorizontal)
            if (horizontalBuffer.size > 100) horizontalBuffer.removeAt(0)

            verticalBuffer.add(smoothVertical)
            if (verticalBuffer.size > 100) verticalBuffer.removeAt(0)

            sampleIndex++
            detectPeaksAndTroughsLocked(now)
        }

        cueVertical?.let { vert ->
            mainHandler.post {
                if (isRunning) audio.playDirectional(isVertical = vert, value = cueDelta)
            }
        }
    }

    private fun applySmoothingLocked(newValue: Double, buffer: MutableList<Double>): Double {
        buffer.add(newValue)
        if (buffer.size > 3) buffer.removeAt(0)
        return buffer.average()
    }

    private fun detectPeaksAndTroughsLocked(now: Long) {
        if (horizontalBuffer.size < 4 || verticalBuffer.size < 4) return

        val hVariance = calculateVariance(horizontalBuffer.takeLast(4))
        val vVariance = calculateVariance(verticalBuffer.takeLast(4))

        processDirectionChangesLocked(
            horizontalBuffer,
            horizontalIncreasing,
            hVariance,
            horizontalPeaks,
            horizontalTroughs,
            now,
        )?.let { horizontalIncreasing = it }

        processDirectionChangesLocked(
            verticalBuffer,
            verticalIncreasing,
            vVariance,
            verticalPeaks,
            verticalTroughs,
            now,
        )?.let { verticalIncreasing = it }

        pruneOldExtremesLocked(now)
    }

    private fun pruneOldExtremesLocked(now: Long) {
        val cutoff = now - EXTREME_WINDOW_MS
        horizontalPeaks.removeAll { it.third < cutoff }
        horizontalTroughs.removeAll { it.third < cutoff }
        verticalPeaks.removeAll { it.third < cutoff }
        verticalTroughs.removeAll { it.third < cutoff }
    }

    private fun processDirectionChangesLocked(
        buffer: List<Double>,
        isIncreasing: Boolean?,
        variance: Double,
        peaks: MutableList<Triple<Int, Double, Long>>,
        troughs: MutableList<Triple<Int, Double, Long>>,
        now: Long,
    ): Boolean? {
        if (buffer.size < 2) return isIncreasing

        val current = buffer.last()
        val prev = buffer[buffer.size - 2]
        var increasing = isIncreasing ?: (current > prev)

        val dynamicThreshold = max(50.0, min(directionChangeThreshold.toDouble(), variance / 3))

        if (increasing && current < prev - dynamicThreshold) {
            if (abs(prev) > peakThreshold) {
                peaks.add(Triple(sampleIndex, prev, now))
                recordPeakTimingLocked(now)
            }
            increasing = false
        } else if (!increasing && current > prev + dynamicThreshold) {
            if (abs(prev) > peakThreshold) {
                troughs.add(Triple(sampleIndex, prev, now))
                recordPeakTimingLocked(now)
            }
            increasing = true
        }

        return increasing
    }

    private fun recordPeakTimingLocked(now: Long) {
        if (lastPeakTime > 0) {
            val timeDiff = now - lastPeakTime
            val interval = timeDiff / 1000.0
            peakIntervals.add(interval)
            if (peakIntervals.size > 5) peakIntervals.removeAt(0)
            movementSpeedIntervals.add(timeDiff)
            if (movementSpeedIntervals.size > 5) movementSpeedIntervals.removeAt(0)
        }
        lastPeakTime = now
    }

    private fun calculateVariance(values: List<Double>): Double {
        if (values.size <= 1) return 0.0
        val mean = values.average()
        return values.sumOf { (it - mean) * (it - mean) } / values.size
    }

    private fun calculateRhythmConsistencyLocked(): Double {
        if (peakIntervals.size < 2) return 0.0
        val meanInterval = peakIntervals.average()
        if (meanInterval == 0.0) return 0.0
        val variances = peakIntervals.map { (it / meanInterval - 1.0).pow(2) }
        val consistency = 1.0 - min(1.0, variances.average() / rhythmConsistencyThreshold)
        return max(0.0, consistency)
    }

    private fun calculateConfidenceScoreLocked(
        extremes: List<Triple<Int, Double, Long>>,
        isVertical: Boolean,
        requiredExtremes: Int,
    ): Double {
        if (extremes.size < requiredExtremes) return 0.0

        val recent = extremes.sortedBy { it.first }.takeLast(requiredExtremes)

        val avgAmplitude = recent.map { abs(it.second) }.average()
        val amplitudeFactor = min(1.0, avgAmplitude / 600)
        val rhythmFactor = calculateRhythmConsistencyLocked()

        val signs = recent.map { if (it.second > 0) 1 else -1 }
        val alternating = (1 until signs.size).all { signs[it] != signs[it - 1] }
        val alternationFactor = if (alternating) 1.0 else 0.5

        val isolationFactor = if (isVertical) {
            val horizVals = horizontalBuffer.takeLast(recent.size * 2)
            val horizAmplitude = if (horizVals.isEmpty()) 0.0 else horizVals.map { abs(it) }.average()
            min(1.0, avgAmplitude / (horizAmplitude + 0.1) * 1.2)
        } else {
            val vertVals = verticalBuffer.takeLast(recent.size * 2)
            val vertAmplitude = if (vertVals.isEmpty()) 0.0 else vertVals.map { abs(it) }.average()
            min(1.0, avgAmplitude / (vertAmplitude + 0.1) * 1.2)
        }

        return (
            amplitudeFactor * 0.4 +
                rhythmFactor * 0.2 +
                alternationFactor * 0.2 +
                isolationFactor * 0.2
            )
    }

    private fun getRequiredExtremesLocked(): Int {
        if (movementSpeedIntervals.isEmpty()) return MIN_REQUIRED_EXTREMES
        val avgInterval = movementSpeedIntervals.average()
        return if (avgInterval < FAST_MOVEMENT_THRESHOLD) MAX_REQUIRED_EXTREMES else MIN_REQUIRED_EXTREMES
    }

    private fun detectGestures(): Boolean? = synchronized(lock) {
        pruneOldExtremesLocked(System.currentTimeMillis())
        val requiredExtremes = getRequiredExtremesLocked()

        if (verticalPeaks.size + verticalTroughs.size >= requiredExtremes) {
            val allExtremes = verticalPeaks + verticalTroughs
            val confidence = calculateConfidenceScoreLocked(allExtremes, isVertical = true, requiredExtremes)
            if (confidence >= minConfidenceThreshold) {
                Log.d(TAG, "\"Yes\" Gesture Detected (confidence: $confidence, extremes: ${allExtremes.size}/$requiredExtremes)")
                return true
            }
        }

        if (horizontalPeaks.size + horizontalTroughs.size >= requiredExtremes) {
            val allExtremes = horizontalPeaks + horizontalTroughs
            val confidence = calculateConfidenceScoreLocked(allExtremes, isVertical = false, requiredExtremes)
            if (confidence >= minConfidenceThreshold) {
                Log.d(TAG, "\"No\" Gesture Detected (confidence: $confidence, extremes: ${allExtremes.size}/$requiredExtremes)")
                return false
            }
        }

        null
    }

    private fun clearDataLocked() {
        horizontalBuffer.clear()
        verticalBuffer.clear()
        horizontalPeaks.clear()
        horizontalTroughs.clear()
        verticalPeaks.clear()
        verticalTroughs.clear()
        peakIntervals.clear()
        movementSpeedIntervals.clear()
        horizontalIncreasing = null
        verticalIncreasing = null
        lastPeakTime = 0
        sampleIndex = 0
        significantMotion = false
        lastSignificantMotionTime = 0L
    }

    private fun Double.pow(exponent: Int): Double = this.pow(exponent.toDouble())
}
