package com.walkman.offline.hardware

enum class VolumeKeyDownOutcome {
    IGNORED,
    ARM_LONG_PRESS
}

enum class VolumeKeyUpOutcome {
    NONE,
    ADJUST_VOLUME_UP,
    ADJUST_VOLUME_DOWN
}

enum class VolumeLongPressOutcome {
    NONE,
    SKIP_NEXT,
    SKIP_PREVIOUS
}

/**
 * Pure state machine for hardware Volume Up / Volume Down gestures:
 * - Holding Vol+ >= 480ms triggers SKIP_NEXT (zero volume change).
 * - Holding Vol- >= 480ms triggers SKIP_PREVIOUS (zero volume change).
 * - Single press or rapid double press releases before 480ms and adjusts volume normally.
 *
 * Driven by a platform Handler.postDelayed timer so long-press works even on devices
 * whose input EventHub reports HandlesKeyRepeat = false (e.g. Nokia 3.4 screen-off keys).
 */
class VolumeKeyGestureDetector(
    val longPressThresholdMs: Long = 480L
) {
    private var activeIsVolumeUp: Boolean? = null
    private var longPressTriggeredForCurrentPress = false
    private var generation = 0L

    fun onKeyDown(isVolumeUp: Boolean, repeatCount: Int): VolumeKeyDownOutcome {
        if (repeatCount == 0 || activeIsVolumeUp != isVolumeUp) {
            activeIsVolumeUp = isVolumeUp
            longPressTriggeredForCurrentPress = false
            generation++
            return VolumeKeyDownOutcome.ARM_LONG_PRESS
        }
        return VolumeKeyDownOutcome.IGNORED
    }

    fun ownsKey(isVolumeUp: Boolean): Boolean = activeIsVolumeUp == isVolumeUp

    fun currentGeneration(): Long = generation

    fun onLongPressTimeout(isVolumeUp: Boolean, expectedGeneration: Long): VolumeLongPressOutcome {
        if (expectedGeneration != generation || activeIsVolumeUp != isVolumeUp || longPressTriggeredForCurrentPress) {
            return VolumeLongPressOutcome.NONE
        }
        longPressTriggeredForCurrentPress = true
        return if (isVolumeUp) {
            VolumeLongPressOutcome.SKIP_NEXT
        } else {
            VolumeLongPressOutcome.SKIP_PREVIOUS
        }
    }

    fun onKeyUp(isVolumeUp: Boolean): VolumeKeyUpOutcome {
        if (activeIsVolumeUp != isVolumeUp) {
            return VolumeKeyUpOutcome.NONE
        }
        val wasLongPress = longPressTriggeredForCurrentPress
        activeIsVolumeUp = null
        longPressTriggeredForCurrentPress = false
        generation++
        if (wasLongPress) {
            return VolumeKeyUpOutcome.NONE
        }
        return if (isVolumeUp) {
            VolumeKeyUpOutcome.ADJUST_VOLUME_UP
        } else {
            VolumeKeyUpOutcome.ADJUST_VOLUME_DOWN
        }
    }

    fun reset() {
        activeIsVolumeUp = null
        longPressTriggeredForCurrentPress = false
        generation++
    }
}
