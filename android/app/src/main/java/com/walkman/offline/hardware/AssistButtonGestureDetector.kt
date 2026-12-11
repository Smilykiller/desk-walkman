package com.walkman.offline.hardware

enum class AssistPressOutcome {
    IGNORED,
    ARM_CLICK_WINDOW,
    IMMEDIATE_TRIPLE_PREVIOUS
}

enum class AssistTimeoutOutcome {
    NONE,
    SINGLE_CLICK,
    DOUBLE_CLICK_NEXT
}

/**
 * Pure JVM-testable multi-click state machine for Nokia 3.4's dedicated left-side Assistant button:
 * - 1x click -> executes configured single-click action (Play/Pause by default) once 380ms window closes.
 * - 2x double-click -> skips to Next Track once 380ms window closes.
 * - 3x triple-click -> skips immediately to Previous Track.
 */
class AssistButtonGestureDetector(
    val multiClickWindowMs: Long = 380L
) {
    private var clickCount = 0
    private var generation = 0L

    fun onPress(): AssistPressOutcome {
        clickCount++
        generation++
        if (clickCount >= 3) {
            clickCount = 0
            return AssistPressOutcome.IMMEDIATE_TRIPLE_PREVIOUS
        }
        return AssistPressOutcome.ARM_CLICK_WINDOW
    }

    fun currentGeneration(): Long = generation

    fun onTimeout(expectedGeneration: Long): AssistTimeoutOutcome {
        if (expectedGeneration != generation || clickCount == 0) {
            return AssistTimeoutOutcome.NONE
        }
        val count = clickCount
        clickCount = 0
        generation++
        return when (count) {
            1 -> AssistTimeoutOutcome.SINGLE_CLICK
            2 -> AssistTimeoutOutcome.DOUBLE_CLICK_NEXT
            else -> AssistTimeoutOutcome.NONE
        }
    }

    fun reset() {
        clickCount = 0
        generation++
    }
}
