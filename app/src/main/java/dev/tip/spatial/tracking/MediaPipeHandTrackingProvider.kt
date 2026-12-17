package dev.tip.spatial.tracking

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import dev.tip.core.diagnostics.FrameRateCounter
import dev.tip.core.input.CoordinateFrameMetadata
import dev.tip.core.input.HandFrame
import dev.tip.core.input.HandLandmark
import dev.tip.core.input.HandTrackingListener
import dev.tip.core.input.HandTrackingProvider
import dev.tip.core.input.HandTrackingStatus
import dev.tip.spatial.camera.CameraHandFrame
import java.util.Optional
import java.util.concurrent.Executors

/**
 * TIP adapter for the MediaPipe Hand Landmarker used by Project-Life's MediaPipeHandTracker.
 *
 * It consumes a small Camera2 RGB bitmap, uses LIVE_STREAM mode and one hand, submits at no more than
 * 15 Hz, and drops input while an inference is outstanding. Its normalized image landmarks are input
 * coordinates only; no monocular depth is promoted to metric 3D.
 */
class MediaPipeHandTrackingProvider(context: Context) : HandTrackingProvider, AutoCloseable {
    override val providerId: String = "project-life-mediapipe-hand-landmarker"

    private data class PendingFrame(
        val frame: CameraHandFrame,
        val frameId: Long,
        val mediaTimestampMs: Long,
        val submittedElapsedNs: Long,
        val mpImage: MPImage,
    )

    data class Diagnostics(
        val state: String = "OFF",
        val delegate: String = "—",
        val resultFps: Double = 0.0,
        /** Callback latency from detectAsync submission to MediaPipe result (not pure model time). */
        val detectorLatencyMs: Double? = null,
        /** Camera-frame arrival to result callback; does not rely on cross-clock timestamp assumptions. */
        val frameToResultMs: Double? = null,
        val droppedFrames: Long = 0L,
        val timestampRepairs: Long = 0L,
        val error: String? = null,
    )

    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "TIP-MediaPipe-Init") }
    private val lock = Any()
    private val pending = LinkedHashMap<Long, PendingFrame>()
    private val resultRate = FrameRateCounter()

    @Volatile private var landmarker: HandLandmarker? = null
    @Volatile private var requested = false
    @Volatile private var listener: HandTrackingListener? = null
    @Volatile private var diagnosticsValue = Diagnostics()
    @Volatile var onDiagnostics: ((Diagnostics) -> Unit)? = null

    private var inFlight = false
    @Volatile private var generation = 0L
    private var nextFrameId = 0L
    private var lastAcceptedCameraTimestampNs = Long.MIN_VALUE
    private var lastAcceptedAnalysisElapsedNs = Long.MIN_VALUE
    private var lastMediaTimestampMs = Long.MIN_VALUE
    @Volatile private var droppedFrames = 0L
    @Volatile private var timestampRepairs = 0L

    fun diagnostics(): Diagnostics = diagnosticsValue

    override fun start(listener: HandTrackingListener) {
        this.listener = listener
        val startGeneration = synchronized(lock) {
            requested = true
            if (landmarker != null) generation else ++generation
        }
        if (landmarker != null) {
            publish(diagnosticsValue.copy(state = "READY"))
            return
        }
        publish(Diagnostics(state = "STARTING", delegate = diagnosticsValue.delegate))
        worker.execute {
            if (!requested || generation != startGeneration || landmarker != null) return@execute
            var created: HandLandmarker? = null
            var selectedDelegate: Delegate? = null
            var lastFailure: Throwable? = null
            for (candidate in listOf(Delegate.GPU, Delegate.CPU)) {
                val result = runCatching { createLandmarker(candidate, startGeneration) }
                if (result.isSuccess) {
                    created = result.getOrNull()
                    selectedDelegate = candidate
                    break
                }
                lastFailure = result.exceptionOrNull()
                Log.w(TAG, "MediaPipe delegate ${candidate.name} initialization failed", lastFailure)
            }
            if (!requested || generation != startGeneration) {
                runCatching { created?.close() }
                return@execute
            }
            if (created == null) {
                val message = lastFailure?.message ?: "Could not load hand_landmarker.task"
                publish(diagnosticsValue.copy(state = "UNAVAILABLE", error = message))
                emitLostFrame()
                return@execute
            }
            landmarker = created
            resultRate.reset()
            publish(
                diagnosticsValue.copy(
                    state = "READY",
                    delegate = selectedDelegate?.name ?: "unknown",
                    resultFps = 0.0,
                    detectorLatencyMs = null,
                    frameToResultMs = null,
                    error = null,
                ),
            )
        }
    }

    private fun createLandmarker(delegate: Delegate, callbackGeneration: Long): HandLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET)
            .setDelegate(delegate)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setResultListener { result, input -> handleResult(result, input, callbackGeneration) }
            .setErrorListener { error -> handleError(error, callbackGeneration) }
            .build()
        return HandLandmarker.createFromOptions(appContext, options)
    }

    /** Called from Camera2's serialized analysis callback before doing the optional RGB conversion. */
    fun shouldAnalyzeFrame(cameraTimestampNs: Long): Boolean = synchronized(lock) {
        if (!requested || landmarker == null || cameraTimestampNs <= 0L) return@synchronized false
        if (inFlight) {
            droppedFrames++
            return@synchronized false
        }
        if (lastAcceptedCameraTimestampNs == cameraTimestampNs) return@synchronized false
        val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
        if (lastAcceptedAnalysisElapsedNs != Long.MIN_VALUE &&
            nowElapsedNs - lastAcceptedAnalysisElapsedNs < MIN_INPUT_INTERVAL_NS
        ) return@synchronized false
        lastAcceptedCameraTimestampNs = cameraTimestampNs
        lastAcceptedAnalysisElapsedNs = nowElapsedNs
        true
    }

    /** The input bitmap is reused by Camera2 only after the result callback releases this in-flight slot. */
    fun submitFrame(frame: CameraHandFrame): Boolean {
        val detector = landmarker
        if (!requested || detector == null) {
            frame.release()
            return false
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val mediaTimestampMs = nextMediaTimestamp(frame.cameraTimestampNs)
        val image = try {
            BitmapImageBuilder(frame.bitmap).build()
        } catch (error: Exception) {
            frame.release()
            recordSubmissionFailure("Could not build MediaPipe image: ${error.message}")
            return false
        }
        val context = synchronized(lock) {
            if (!requested || inFlight || detector !== landmarker) {
                droppedFrames++
                null
            } else {
                inFlight = true
                val frameId = ++nextFrameId
                PendingFrame(frame, frameId, mediaTimestampMs, nowNs, image).also {
                    pending[mediaTimestampMs] = it
                }
            }
        }
        if (context == null) {
            runCatching { image.close() }
            frame.release()
            return false
        }
        return try {
            detector.detectAsync(image, mediaTimestampMs)
            true
        } catch (error: Exception) {
            synchronized(lock) {
                pending.remove(mediaTimestampMs)
                inFlight = false
            }
            runCatching { image.close() }
            frame.release()
            recordSubmissionFailure("detectAsync failed: ${error.message ?: error.javaClass.simpleName}")
            false
        }
    }

    private fun nextMediaTimestamp(cameraTimestampNs: Long): Long = synchronized(lock) {
        val raw = cameraTimestampNs / 1_000_000L
        val next = if (lastMediaTimestampMs == Long.MIN_VALUE || raw > lastMediaTimestampMs) {
            raw
        } else {
            timestampRepairs++
            lastMediaTimestampMs + 1L
        }
        lastMediaTimestampMs = next
        next
    }

    private fun handleResult(result: HandLandmarkerResult, input: MPImage, callbackGeneration: Long) {
        if (callbackGeneration != generation) {
            runCatching { input.close() }
            return
        }
        val resultTimestampMs = resultTimestampMs(result)
        val frame = synchronized(lock) {
            val key = if (resultTimestampMs != null) {
                resultTimestampMs.takeIf { pending.containsKey(it) }
            } else {
                pending.keys.firstOrNull()
            }
            key?.let { pending.remove(it) }
        }
        if (frame == null) {
            runCatching { input.close() }
            synchronized(lock) {
                if (callbackGeneration == generation && pending.isEmpty()) inFlight = false
            }
            return
        }

        runCatching { frame.mpImage.close() }
        if (input !== frame.mpImage) runCatching { input.close() }
        frame.frame.release()
        try {
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val detectorLatencyMs = ((nowNs - frame.submittedElapsedNs).coerceAtLeast(0L)) / 1_000_000.0
            val frameToResultMs = ((nowNs - frame.frame.arrivalElapsedRealtimeNs).coerceAtLeast(0L)) / 1_000_000.0
            val fps = resultRate.record(nowNs)
            val hands = runCatching { result.landmarks() }.getOrDefault(emptyList())
            val firstHand = hands.firstOrNull().orEmpty()
            val handScore = detectionScore(result)
            val points = firstHand.mapIndexedNotNull { index, landmark ->
                if (index >= LANDMARK_NAMES.size) return@mapIndexedNotNull null
                val x = landmark.x().toDouble()
                val y = landmark.y().toDouble()
                val z = landmark.z().toDouble()
                val rawConfidence = landmarkConfidence(landmark, handScore)
                val validCoordinates = x.isFinite() && y.isFinite()
                HandLandmark(
                    id = LANDMARK_NAMES[index],
                    x = if (validCoordinates) x else 0.0,
                    y = if (validCoordinates) y else 0.0,
                    z = z.takeIf { it.isFinite() },
                    confidence = rawConfidence.coerceIn(0.0, 1.0),
                    visible = validCoordinates && x in -0.15..1.15 && y in -0.15..1.15 && rawConfidence >= MIN_LANDMARK_CONFIDENCE,
                )
            }
            val status = when {
                points.isEmpty() -> HandTrackingStatus.LOST
                points.count { it.visible } >= MIN_VISIBLE_LANDMARKS -> HandTrackingStatus.TRACKING
                else -> HandTrackingStatus.DEGRADED
            }
            val handFrame = HandFrame(
                timestampNs = frame.frame.cameraTimestampNs,
                sequence = frame.frameId,
                frame = COORDINATE_FRAME,
                status = status,
                landmarks = points,
            )

            synchronized(lock) {
                if (callbackGeneration == generation) inFlight = false
            }
            if (!requested || callbackGeneration != generation) return
            publish(
                diagnosticsValue.copy(
                    state = if (status == HandTrackingStatus.TRACKING) "TRACKING" else if (status == HandTrackingStatus.LOST) "NO HAND" else "DEGRADED",
                    resultFps = fps,
                    detectorLatencyMs = detectorLatencyMs,
                    frameToResultMs = frameToResultMs,
                    droppedFrames = droppedFrames,
                    timestampRepairs = timestampRepairs,
                    error = null,
                ),
            )
            if (requested && callbackGeneration == generation) runCatching { listener?.onHandFrame(handFrame) }
        } catch (error: Exception) {
            if (requested && callbackGeneration == generation) {
                recordSubmissionFailure("Could not process MediaPipe result: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun handleError(error: RuntimeException, callbackGeneration: Long) {
        if (callbackGeneration != generation) return
        val abandoned = synchronized(lock) {
            val frames = pending.values.toList()
            pending.clear()
            inFlight = false
            frames
        }
        abandoned.forEach {
            runCatching { it.mpImage.close() }
            it.frame.release()
        }
        val message = "MediaPipe: ${error.message ?: error.javaClass.simpleName}"
        publish(diagnosticsValue.copy(state = "ERROR", error = message))
        emitLostFrame()
    }

    private fun emitLostFrame() {
        if (!requested) return
        val frame = HandFrame(
            timestampNs = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L),
            sequence = synchronized(lock) { ++nextFrameId },
            frame = COORDINATE_FRAME,
            status = HandTrackingStatus.LOST,
            landmarks = emptyList(),
        )
        runCatching { listener?.onHandFrame(frame) }
    }

    private fun recordSubmissionFailure(message: String) {
        synchronized(lock) {
            inFlight = false
            droppedFrames++
        }
        publish(diagnosticsValue.copy(state = "ERROR", droppedFrames = droppedFrames, error = message))
        emitLostFrame()
    }

    override fun stop() {
        requested = false
        listener = null
        val old = synchronized(lock) {
            generation++
            landmarker.also { landmarker = null }
        }
        publish(Diagnostics(state = "OFF", delegate = diagnosticsValue.delegate))
        if (worker.isShutdown) return
        worker.execute {
            runCatching { old?.close() }
            val abandoned = synchronized(lock) {
                val frames = pending.values.toList()
                pending.clear()
                inFlight = false
                lastAcceptedCameraTimestampNs = Long.MIN_VALUE
                lastAcceptedAnalysisElapsedNs = Long.MIN_VALUE
                lastMediaTimestampMs = Long.MIN_VALUE
                frames
            }
            abandoned.forEach {
                runCatching { it.mpImage.close() }
                it.frame.frame.release()
            }
        }
    }

    override fun close() {
        stop()
        worker.shutdown()
    }

    private fun publish(value: Diagnostics) {
        diagnosticsValue = value.copy(droppedFrames = droppedFrames, timestampRepairs = timestampRepairs)
        runCatching { onDiagnostics?.invoke(diagnosticsValue) }
    }

    private fun resultTimestampMs(result: HandLandmarkerResult): Long? = runCatching {
        val method = result.javaClass.methods.firstOrNull { it.name == "timestampMs" && it.parameterCount == 0 }
            ?: return@runCatching null
        (method.invoke(result) as? Number)?.toLong()
    }.getOrNull()

    private fun detectionScore(result: HandLandmarkerResult): Double {
        val groups = runCatching {
            val method = result.javaClass.methods.firstOrNull {
                (it.name == "handedness" || it.name == "handednesses") && it.parameterCount == 0
            } ?: return@runCatching null
            method.invoke(result) as? List<*>
        }.getOrNull()
        val category = (groups?.firstOrNull() as? List<*>)?.firstOrNull() ?: return DEFAULT_CONFIDENCE
        val score = runCatching {
            val method = category.javaClass.methods.firstOrNull { it.name == "score" && it.parameterCount == 0 }
                ?: return@runCatching null
            (method.invoke(category) as? Number)?.toDouble()
        }.getOrNull()
        return score?.takeIf { it.isFinite() && it in 0.0..1.0 } ?: DEFAULT_CONFIDENCE
    }

    private fun landmarkConfidence(landmark: Any, handScore: Double): Double {
        fun optional(field: String): Double? = runCatching {
            val method = landmark.javaClass.methods.firstOrNull { it.name == field && it.parameterCount == 0 }
                ?: return@runCatching null
            when (val value = method.invoke(landmark)) {
                is Number -> value.toDouble()
                is Optional<*> -> (value.orElse(null) as? Number)?.toDouble()
                else -> null
            }
        }.getOrNull()?.takeIf { it.isFinite() && it in 0.0..1.0 }

        val presence = optional("presence")
        val visibility = optional("visibility")
        return when {
            presence != null && visibility != null -> minOf(presence, visibility)
            presence != null -> presence
            visibility != null -> visibility
            else -> handScore
        }
    }

    companion object {
        private const val TAG = "TIP-HandLandmarker"
        private const val MODEL_ASSET = "hand_landmarker.task"
        private const val MIN_INPUT_INTERVAL_NS = 66_666_667L // 15 Hz maximum; only one frame may be in flight.
        private const val MIN_VISIBLE_LANDMARKS = 16
        private const val MIN_LANDMARK_CONFIDENCE = 0.2
        private const val DEFAULT_CONFIDENCE = 0.5
        private val LANDMARK_NAMES = listOf(
            "wrist",
            "thumb_cmc", "thumb_mcp", "thumb_ip", "thumb_tip",
            "index_mcp", "index_pip", "index_dip", "index_tip",
            "middle_mcp", "middle_pip", "middle_dip", "middle_tip",
            "ring_mcp", "ring_pip", "ring_dip", "ring_tip",
            "pinky_mcp", "pinky_pip", "pinky_dip", "pinky_tip",
        )
        private val COORDINATE_FRAME = CoordinateFrameMetadata(
            frameId = "tip.camera.image.v1",
            version = 1,
            units = "normalized_image",
            description = "Unrotated Camera2 image coordinates, x right/y down in [0,1]; z is model-relative only",
        )
    }
}
