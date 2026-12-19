package me.kavishdevar.librepods.flow.asr.controller

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import kotlin.math.abs

/**
 * Pure, clock-injectable hardware volume-key shortcut detector invoked from `BreathAccessService.onKeyEvent`.
 *
 * Supports:
 * - [VolumeShortcutMode.BOTH_VOLUME_KEYS]: chord within 220 ms triggers with zero volume jump.
 * - [VolumeShortcutMode.HOLD_VOLUME_DOWN] / [VolumeShortcutMode.HOLD_VOLUME_UP]: 500 ms hold triggers;
 *   short tap replays normal volume adjustment via [onShortTapVolumeAdjust] so regular volume still works.
 * - [VolumeShortcutMode.DOUBLE_PRESS_VOLUME_DOWN]: two quick taps within 350 ms trigger Flow.
 */
class VolumeShortcutDetector(
    private val modeProvider: () -> VolumeShortcutMode,
    private val shouldIntercept: () -> Boolean = { true },
    private val onTrigger: () -> Unit,
    private val onShortTapVolumeAdjust: (direction: Int) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val scheduler: DelayedScheduler = AndroidDelayedScheduler,
) {
    interface DelayedScheduler {
        fun postDelayed(delayMs: Long, action: () -> Unit): Any
        fun cancel(token: Any)
    }

    private var volUpDownAt = 0L
    private var volDownDownAt = 0L
    private var chordTriggered = false

    private var holdKeyCode = 0
    private var holdTriggered = false
    private var holdToken: Any? = null

    private var lastVolDownUpAt = 0L
    private var suppressNextVolDownUp = false
    private var volDownRepeated = false

    /** Returns `true` to consume the event, `false` to pass it through to Android normally. */
    fun onKeyEvent(event: KeyEvent): Boolean =
        handle(keyCode = event.keyCode, action = event.action, repeatCount = event.repeatCount)

    /** Testable entry point decoupled from Android KeyEvent construction. */
    fun handle(keyCode: Int, action: Int, repeatCount: Int = 0): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }
        val mode = modeProvider()
        if (mode == VolumeShortcutMode.OFF || !shouldIntercept()) {
            cancelHold()
            return false
        }
        val now = clockMs()
        return when (mode) {
            VolumeShortcutMode.OFF -> false
            VolumeShortcutMode.BOTH_VOLUME_KEYS -> handleChord(keyCode, action, repeatCount, now)
            VolumeShortcutMode.HOLD_VOLUME_DOWN -> handleHold(keyCode, action, repeatCount, KeyEvent.KEYCODE_VOLUME_DOWN, -1)
            VolumeShortcutMode.HOLD_VOLUME_UP -> handleHold(keyCode, action, repeatCount, KeyEvent.KEYCODE_VOLUME_UP, 1)
            VolumeShortcutMode.DOUBLE_PRESS_VOLUME_DOWN -> handleDoublePress(keyCode, action, repeatCount, now)
        }
    }

    fun reset() {
        cancelHold()
        volUpDownAt = 0L
        volDownDownAt = 0L
        chordTriggered = false
        lastVolDownUpAt = 0L
        suppressNextVolDownUp = false
        volDownRepeated = false
    }

    private fun handleChord(keyCode: Int, action: Int, repeatCount: Int, now: Long): Boolean {
        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount > 0) return chordTriggered
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpDownAt = now
                if (volDownDownAt > 0L && abs(now - volDownDownAt) <= CHORD_WINDOW_MS && !chordTriggered) {
                    chordTriggered = true
                    onTrigger()
                    return true
                }
            } else {
                volDownDownAt = now
                if (volUpDownAt > 0L && abs(now - volUpDownAt) <= CHORD_WINDOW_MS && !chordTriggered) {
                    chordTriggered = true
                    onTrigger()
                    return true
                }
            }
            return false
        }
        if (action == KeyEvent.ACTION_UP) {
            val wasChord = chordTriggered
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) volUpDownAt = 0L else volDownDownAt = 0L
            if (volUpDownAt == 0L && volDownDownAt == 0L) chordTriggered = false
            return wasChord
        }
        return false
    }

    private fun handleHold(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        targetKey: Int,
        volumeDirection: Int,
    ): Boolean {
        if (keyCode != targetKey) return false
        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount == 0 && holdToken == null) {
                holdKeyCode = targetKey
                holdTriggered = false
                holdToken = scheduler.postDelayed(HOLD_MS) {
                    holdToken = null
                    if (holdKeyCode == targetKey && !holdTriggered) {
                        holdTriggered = true
                        onTrigger()
                    }
                }
            }
            return true
        }
        if (action == KeyEvent.ACTION_UP) {
            val fired = holdTriggered
            cancelHold()
            if (!fired) {
                // Short tap: preserve normal volume button behavior cleanly.
                onShortTapVolumeAdjust(volumeDirection)
            }
            return true
        }
        return false
    }

    private fun handleDoublePress(keyCode: Int, action: Int, repeatCount: Int, now: Long): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount > 0) {
                volDownRepeated = true
                return suppressNextVolDownUp
            }
            volDownRepeated = false
            if (lastVolDownUpAt > 0L && now - lastVolDownUpAt <= DOUBLE_PRESS_WINDOW_MS) {
                lastVolDownUpAt = 0L
                suppressNextVolDownUp = true
                onTrigger()
                return true
            }
            return false
        }
        if (action == KeyEvent.ACTION_UP) {
            if (suppressNextVolDownUp) {
                suppressNextVolDownUp = false
                volDownRepeated = false
                return true
            }
            if (volDownRepeated) {
                volDownRepeated = false
                lastVolDownUpAt = 0L
                return false
            }
            lastVolDownUpAt = now
            return false
        }
        return suppressNextVolDownUp
    }

    private fun cancelHold() {
        holdToken?.let { scheduler.cancel(it) }
        holdToken = null
        holdKeyCode = 0
        holdTriggered = false
    }

    private object AndroidDelayedScheduler : DelayedScheduler {
        private val handler = Handler(Looper.getMainLooper())
        override fun postDelayed(delayMs: Long, action: () -> Unit): Any {
            val r = Runnable(action)
            handler.postDelayed(r, delayMs)
            return r
        }

        override fun cancel(token: Any) {
            (token as? Runnable)?.let { handler.removeCallbacks(it) }
        }
    }

    companion object {
        const val CHORD_WINDOW_MS = 220L
        const val HOLD_MS = 500L
        const val DOUBLE_PRESS_WINDOW_MS = 350L
    }
}
