package com.esp32s3.car.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Tactile haptic engine for Neo-Tokyo Mecha cockpit (API 26–35 compatible).
 * Silently no-ops on devices without a vibrator hardware unit.
 */
class MechaHaptics(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private fun canVibrate(): Boolean = runCatching { vibrator?.hasVibrator() == true }.getOrDefault(false)

    /** Crisp single click for gear/mode change and drawer ACK. */
    fun click() {
        if (!canVibrate()) return
        runCatching {
            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            } else {
                VibrationEffect.createOneShot(14L, 120)
            }
            vibrator?.vibrate(effect)
        }
    }

    /** Progressive pulse during 1.5s unlock charge (fraction in 0f..1f). */
    fun unlockPulse(fraction: Float) {
        if (!canVibrate()) return
        val amp = (55 + (fraction.coerceIn(0f, 1f) * 170f)).toInt().coerceIn(40, 255)
        runCatching {
            vibrator?.vibrate(VibrationEffect.createOneShot(18L, amp))
        }
    }

    /** Heavy confirmation thump when SYSTEM ARMED completes. */
    fun unlockArmed() {
        if (!canVibrate()) return
        runCatching {
            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            } else {
                VibrationEffect.createOneShot(45L, 230)
            }
            vibrator?.vibrate(effect)
        }
    }

    /** Urgent double long buzz for ESTOP emergency stop. */
    fun estopAlert() {
        if (!canVibrate()) return
        runCatching {
            val timings = longArrayOf(0L, 90L, 60L, 120L)
            val amps = intArrayOf(0, 240, 0, 255)
            vibrator?.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
        }
    }

    /** Short double-buzz rejection for locked joystick touch or Street-mode handbrake conflict. */
    fun reject() {
        if (!canVibrate()) return
        runCatching {
            val timings = longArrayOf(0L, 24L, 40L, 24L)
            val amps = intArrayOf(0, 160, 0, 180)
            vibrator?.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
        }
    }
}
