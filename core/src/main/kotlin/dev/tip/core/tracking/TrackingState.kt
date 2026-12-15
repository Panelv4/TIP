package dev.tip.core.tracking

/** States describe evidence available now, not merely whether the last pose is still renderable. */
enum class TrackingState {
    WAITING_FOR_CAMERA,
    INITIALIZING,
    TRACKING,
    DEGRADED,
    LOST,
    RECOVERING,
}

data class TrackingStatus(
    val state: TrackingState,
    val confidence: Double,
    val features: Int,
    val matches: Int,
    val inliers: Int,
    val positionValid: Boolean,
    val orientationValid: Boolean,
    val lossEvents: Long,
    val recoveryEvents: Long,
    val message: String,
) {
    init {
        require(confidence in 0.0..1.0)
        require(features >= 0 && matches >= 0 && inliers >= 0)
    }
}

/** Explicit, hysteretic state machine shared by the Android tracker and tests. */
class TrackingStateMachine(
    private val minimumInliers: Int = 18,
    private val minimumMatches: Int = 30,
    private val recoverySuccessesRequired: Int = 3,
    private val failuresBeforeLost: Int = 3,
) {
    private var initialized = false
    private var state = TrackingState.WAITING_FOR_CAMERA
    private var failures = 0
    private var recoverySuccesses = 0
    private var lossEvents = 0L
    private var recoveryEvents = 0L

    init {
        require(minimumInliers > 0 && minimumMatches > 0)
        require(recoverySuccessesRequired > 0 && failuresBeforeLost > 0)
    }

    @Synchronized
    fun beginSession() {
        initialized = false
        state = TrackingState.INITIALIZING
        failures = 0
        recoverySuccesses = 0
        lossEvents = 0
        recoveryEvents = 0
    }

    @Synchronized
    fun waitingForCamera(): TrackingStatus {
        state = TrackingState.WAITING_FOR_CAMERA
        return status(0, 0, 0, false, false, "Waiting for camera")
    }

    @Synchronized
    fun update(
        features: Int,
        matches: Int,
        inliers: Int,
        poseValid: Boolean,
        orientationValid: Boolean = poseValid,
        initializationComplete: Boolean = false,
    ): TrackingStatus {
        val safeFeatures = features.coerceAtLeast(0)
        val safeMatches = matches.coerceAtLeast(0)
        val safeInliers = inliers.coerceAtLeast(0).coerceAtMost(safeMatches)

        if (initializationComplete) initialized = true
        if (!initialized) {
            state = TrackingState.INITIALIZING
            val confidence = confidence(safeMatches, safeInliers)
            return status(safeFeatures, safeMatches, safeInliers, false, orientationValid, "Initializing local map")
                .copy(confidence = confidence)
        }

        val accepted = poseValid && safeMatches >= minimumMatches && safeInliers >= minimumInliers
        if (accepted) {
            failures = 0
            if (state == TrackingState.LOST || state == TrackingState.DEGRADED || state == TrackingState.RECOVERING) {
                if (state != TrackingState.RECOVERING) {
                    recoverySuccesses = 0
                    recoveryEvents++
                }
                recoverySuccesses++
                state = if (recoverySuccesses >= recoverySuccessesRequired) {
                    recoverySuccesses = 0
                    TrackingState.TRACKING
                } else {
                    TrackingState.RECOVERING
                }
            } else {
                state = TrackingState.TRACKING
            }
        } else {
            recoverySuccesses = 0
            failures++
            state = if (failures >= failuresBeforeLost) TrackingState.LOST else TrackingState.DEGRADED
            if (state == TrackingState.LOST && failures == failuresBeforeLost) lossEvents++
        }

        val validPosition = accepted && state == TrackingState.TRACKING
        val message = when (state) {
            TrackingState.TRACKING -> "Local-map pose valid"
            TrackingState.DEGRADED -> "Weak visual support; position not accepted"
            TrackingState.LOST -> "Tracking lost; position invalid"
            TrackingState.RECOVERING -> "Pose reacquired; confirming"
            TrackingState.INITIALIZING -> "Initializing local map"
            TrackingState.WAITING_FOR_CAMERA -> "Waiting for camera"
        }
        return status(
            safeFeatures, safeMatches, safeInliers,
            positionValid = validPosition,
            orientationValid = orientationValid,
            message = message,
        ).copy(confidence = confidence(safeMatches, safeInliers))
    }

    @Synchronized
    fun current(): TrackingStatus = status(0, 0, 0, false, false, state.name)

    private fun confidence(matches: Int, inliers: Int): Double {
        if (matches <= 0) return 0.0
        val inlierRatio = inliers.toDouble() / matches
        val support = (inliers.toDouble() / (minimumInliers * 2.5)).coerceIn(0.0, 1.0)
        return (inlierRatio * support).coerceIn(0.0, 1.0)
    }

    private fun status(
        features: Int,
        matches: Int,
        inliers: Int,
        positionValid: Boolean,
        orientationValid: Boolean,
        message: String,
    ) = TrackingStatus(
        state = state,
        confidence = confidence(matches, inliers),
        features = features,
        matches = matches,
        inliers = inliers,
        positionValid = positionValid,
        orientationValid = orientationValid,
        lossEvents = lossEvents,
        recoveryEvents = recoveryEvents,
        message = message,
    )
}
