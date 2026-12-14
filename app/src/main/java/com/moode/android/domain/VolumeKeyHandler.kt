package com.moode.android.domain

import com.moode.android.domain.model.VolumeDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Turns volume key events into volume changes: one step per press, then a ramp while held.
 *
 * The ramp has its own timer because Android sends no key repeats while the screen is off, only
 * the press and the release. A lost release would drive the volume to its maximum, so the ramp
 * only runs with evidence that the key is held, and never longer than [MAX_HOLD_MS].
 *
 * Not thread-safe: use from a single thread.
 *
 * @param now monotonic clock in milliseconds
 * @param onStep called once per press
 * @param onRamp called while the key is held, with the number of volume points to add
 */
class VolumeKeyHandler(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val onStep: (VolumeDirection) -> Unit,
    private val onRamp: (VolumeDirection, Int) -> Unit
) {
    companion object {
        private const val HOLD_DELAY_MS = 400L
        private const val RAMP_INTERVAL_MS = 100L
        private const val FAST_RAMP_AFTER_MS = 1_500L
        private const val MAX_HOLD_MS = 7_000L
        /** A repeat this recent proves that the key is still held. */
        private const val REPEAT_TIMEOUT_MS = 200L
        /** Without release events, a longer gap means a new press. */
        private const val NEW_PRESS_GAP_MS = 600L
    }

    private var heldDirection: VolumeDirection? = null
    private var lastPressEventAt = 0L
    private var rampJob: Job? = null

    // Some devices might not report releases to this source: rely on them only once seen
    private var releasesReported = false

    /** Handles a press or a system key repeat; both look the same to a media session. */
    fun onPressed(direction: VolumeDirection) {
        val time = now()
        val isRepeat = heldDirection == direction &&
            (releasesReported || time - lastPressEventAt < NEW_PRESS_GAP_MS)
        lastPressEventAt = time
        if (isRepeat) return

        rampJob?.cancel()
        heldDirection = direction
        onStep(direction)
        rampJob = scope.launch { ramp(direction) }
    }

    fun onReleased() {
        releasesReported = true
        cancel()
    }

    /** Stops the ramp when the keys are taken away, without counting as a key release. */
    fun cancel() {
        heldDirection = null
        rampJob?.cancel()
        rampJob = null
    }

    private suspend fun ramp(direction: VolumeDirection) {
        var heldFor = HOLD_DELAY_MS
        delay(HOLD_DELAY_MS)
        while (heldFor < MAX_HOLD_MS) {
            if (releasesReported || now() - lastPressEventAt <= REPEAT_TIMEOUT_MS) {
                onRamp(direction, if (heldFor < FAST_RAMP_AFTER_MS) 1 else 2)
            }
            delay(RAMP_INTERVAL_MS)
            heldFor += RAMP_INTERVAL_MS
        }
        // Still "held" until the release, so that late repeats do not start a new ramp
    }
}
