package dev.tip.spatial.tracking

import android.hardware.SensorManager
import android.os.SystemClock
import dev.tip.core.diagnostics.FrameRateCounter
import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.CameraImuTransform
import dev.tip.core.tracking.CameraTimestampDomain
import dev.tip.core.tracking.PoseHistory
import dev.tip.core.tracking.TimedPose
import dev.tip.core.tracking.TimestampAlignment
import dev.tip.core.tracking.TrackingState
import dev.tip.core.tracking.TrackingStateMachine
import dev.tip.core.tracking.TrackingStatus
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import dev.tip.spatial.camera.CameraRuntimeInfo
import dev.tip.spatial.camera.GrayCameraFrame
import dev.tip.spatial.sensors.MotionSensorEngine
import org.opencv.android.OpenCVLoader

/** Immutable diagnostics snapshot for UI and logs. Values are measured or explicitly unavailable. */
data class TrackerDiagnostics(
    val cameraInfo: CameraRuntimeInfo?,
    val status: TrackingStatus,
    val cameraFps: Double,
    val trackingFps: Double,
    val processingMs: Double?,
    val sensorSkewMs: Double?,
    val gyroPriorAvailable: Boolean,
    val mapLandmarks: Int,
    val mapPoints: List<Vec3>,
    val lastMessage: String,
    val lastPose: TimedPose?,
    val openCvReady: Boolean,
)

/** Owns the OpenCV state on Camera2's serial analysis callback and publishes pose history. */
class TrackingCoordinator(
    private val sensors: MotionSensorEngine,
    private val workspace: WorkspaceState,
    val poseHistory: PoseHistory,
    private val onDiagnostics: (TrackerDiagnostics) -> Unit,
) : AutoCloseable {
    private val stateMachine = TrackingStateMachine()
    private val cameraRate = FrameRateCounter()
    private val trackingRate = FrameRateCounter()
    @Volatile private var odometry: OpenCvVisualOdometry? = null
    @Volatile private var cameraInfo: CameraRuntimeInfo? = null
    @Volatile private var mapPoints: List<Vec3> = emptyList()
    @Volatile private var diagnostics = TrackerDiagnostics(
        cameraInfo = null,
        status = stateMachine.waitingForCamera(),
        cameraFps = 0.0,
        trackingFps = 0.0,
        processingMs = null,
        sensorSkewMs = null,
        gyroPriorAvailable = false,
        mapLandmarks = 0,
        mapPoints = emptyList(),
        lastMessage = "Waiting for camera",
        lastPose = null,
        openCvReady = false,
    )
    private var deviceOrientationAtOrigin: Quaternion? = null
    private var deviceFromCamera = Quaternion.IDENTITY
    private var lastPose = RigidPose.IDENTITY
    @Volatile private var closed = false

    @Synchronized
    fun configure(info: CameraRuntimeInfo) {
        if (closed) return
        odometry?.close()
        cameraInfo = info
        cameraRate.reset()
        trackingRate.reset()
        poseHistory.clear()
        mapPoints = emptyList()
        clearWorkspace()
        workspace.updateTracking(TrackingState.INITIALIZING, 0.0)
        deviceOrientationAtOrigin = null
        lastPose = RigidPose.IDENTITY
        deviceFromCamera = CameraImuTransform.deviceFromCamera(
            sensorOrientationDegrees = info.sensorOrientationDegrees,
            facing = info.lensFacing,
        )
        stateMachine.beginSession()
        val ready = OpenCVLoader.initLocal()
        odometry = if (ready) OpenCvVisualOdometry(info.intrinsics) else null
        diagnostics = diagnostics.copy(
            cameraInfo = info,
            status = stateMachine.current().copy(
                state = TrackingState.INITIALIZING,
                message = if (ready) "OpenCV ready; initializing visual map" else "OpenCV native runtime unavailable",
            ),
            cameraFps = 0.0,
            trackingFps = 0.0,
            processingMs = null,
            sensorSkewMs = null,
            gyroPriorAvailable = false,
            mapLandmarks = 0,
            mapPoints = mapPoints,
            lastMessage = if (ready) "OpenCV ready; initializing visual map" else "OpenCV native runtime unavailable",
            lastPose = null,
            openCvReady = ready,
        )
        onDiagnostics(diagnostics)
    }

    @Synchronized
    fun onFrame(frame: GrayCameraFrame) {
        if (closed) return
        val configuredInfo = cameraInfo ?: return
        val tracker = odometry
        if (tracker == null) {
            publishOpenCvUnavailable(frame)
            return
        }

        val arrivalNs = SystemClock.elapsedRealtimeNanos()
        val cameraFps = cameraRate.record(frame.cameraTimestampNs)
        val trackingFps = trackingRate.record(arrivalNs)
        val result = try {
            tracker.process(frame)
        } catch (error: Exception) {
            publishFailure(frame, cameraFps, trackingFps, error.message ?: "Tracking exception")
            return
        }

        result.mapPointsUpdate?.let { mapPoints = it }
        val imuEstimate = if (configuredInfo.timestampDomain == CameraTimestampDomain.REALTIME) {
            sensors.orientationAt(frame.cameraTimestampNs)
                ?.takeIf { it.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE }
        } else {
            null
        }
        if (deviceOrientationAtOrigin == null && imuEstimate != null) {
            deviceOrientationAtOrigin = imuEstimate.worldFromDevice
        }
        val imuCameraOrientation = if (imuEstimate != null && deviceOrientationAtOrigin != null) {
            CameraImuTransform.cameraOrientationFromDeviceSamples(
                worldFromDeviceAtOrigin = deviceOrientationAtOrigin!!,
                worldFromDeviceAtTime = imuEstimate.worldFromDevice,
                deviceFromCamera = deviceFromCamera,
            )
        } else {
            null
        }

        val visualPose = result.pose
        val fusedPose = when {
            visualPose != null && result.orientationValid && imuCameraOrientation != null -> {
                val visualWeight = if (result.inliers >= 60) 0.88 else 0.75
                RigidPose(
                    position = visualPose.position,
                    orientation = imuCameraOrientation.slerp(visualPose.orientation, visualWeight),
                )
            }
            visualPose != null -> visualPose
            imuCameraOrientation != null -> RigidPose(lastPose.position, imuCameraOrientation)
            else -> null
        }
        if (fusedPose != null) lastPose = fusedPose

        val status = stateMachine.update(
            features = result.features,
            matches = result.matches,
            inliers = result.inliers,
            poseValid = result.positionValid,
            orientationValid = result.orientationValid || imuCameraOrientation != null,
            initializationComplete = result.initialized,
        )
        workspace.updateTracking(status.state, status.confidence)
        val timedPose = TimedPose(
            timestampNs = frame.cameraTimestampNs,
            pose = fusedPose ?: lastPose,
            positionValid = status.positionValid && result.positionValid,
            orientationValid = result.orientationValid || imuCameraOrientation != null,
            confidence = status.confidence,
            state = status.state,
        ).also(poseHistory::add)

        val latestSensorTimestamp = sensors.latestGyroTimestampNs()
        val sensorSkewMs = if (configuredInfo.timestampDomain == CameraTimestampDomain.REALTIME && latestSensorTimestamp != null) {
            TimestampAlignment.compareCameraAndSensor(
                frame.cameraTimestampNs,
                latestSensorTimestamp,
                configuredInfo.timestampDomain,
            ).skewNs?.div(1_000_000.0)
        } else {
            null
        }
        diagnostics = TrackerDiagnostics(
            cameraInfo = configuredInfo,
            status = status,
            cameraFps = cameraFps,
            trackingFps = trackingFps,
            processingMs = result.processingMs,
            sensorSkewMs = sensorSkewMs,
            gyroPriorAvailable = imuCameraOrientation != null,
            mapLandmarks = result.mapLandmarks,
            mapPoints = mapPoints,
            lastMessage = result.message,
            lastPose = timedPose ?: poseHistory.latest(),
            openCvReady = true,
        )
        onDiagnostics(diagnostics)
    }

    @Synchronized
    fun disconnectCamera() {
        if (closed) return
        odometry?.close()
        odometry = null
        cameraInfo = null
        cameraRate.reset()
        trackingRate.reset()
        poseHistory.clear()
        mapPoints = emptyList()
        deviceOrientationAtOrigin = null
        deviceFromCamera = Quaternion.IDENTITY
        lastPose = RigidPose.IDENTITY
        val status = stateMachine.waitingForCamera()
        clearWorkspace()
        workspace.updateTracking(status.state, status.confidence)
        diagnostics = diagnostics.copy(
            cameraInfo = null,
            status = status,
            cameraFps = 0.0,
            trackingFps = 0.0,
            processingMs = null,
            sensorSkewMs = null,
            gyroPriorAvailable = false,
            mapLandmarks = 0,
            mapPoints = mapPoints,
            lastMessage = status.message,
            lastPose = null,
        )
        onDiagnostics(diagnostics)
    }

    @Synchronized
    fun reinitialize() {
        if (closed) return
        odometry?.reset()
        poseHistory.clear()
        mapPoints = emptyList()
        deviceOrientationAtOrigin = null
        lastPose = RigidPose.IDENTITY
        stateMachine.beginSession()
        clearWorkspace()
        diagnostics = diagnostics.copy(
            status = stateMachine.current().copy(state = TrackingState.INITIALIZING, message = "Reinitializing"),
            lastMessage = "Reinitializing visual map",
            lastPose = null,
            mapLandmarks = 0,
            mapPoints = mapPoints,
            processingMs = null,
        )
        onDiagnostics(diagnostics)
    }

    fun currentDiagnostics(): TrackerDiagnostics = diagnostics

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        odometry?.close()
        odometry = null
        poseHistory.clear()
    }

    private fun clearWorkspace() {
        val now = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
        workspace.apply(
            AgentCommandEnvelope(
                protocolVersion = WORKSPACE_PROTOCOL_VERSION,
                requestId = "local-session-reset-$now",
                issuedAtNs = now,
                command = WorkspaceCommand.ClearWorkspace,
            ),
        )
    }

    private fun publishOpenCvUnavailable(frame: GrayCameraFrame) {
        val status = stateMachine.update(0, 0, 0, poseValid = false)
        workspace.updateTracking(status.state, 0.0)
        TimedPose(frame.cameraTimestampNs, lastPose, false, false, 0.0, status.state).also(poseHistory::add)
        diagnostics = diagnostics.copy(
            status = status,
            lastPose = poseHistory.latest(),
            lastMessage = "OpenCV native runtime unavailable",
            processingMs = null,
        )
        onDiagnostics(diagnostics)
    }

    private fun publishFailure(frame: GrayCameraFrame, cameraFps: Double, trackingFps: Double, message: String) {
        val status = stateMachine.update(0, 0, 0, poseValid = false)
        workspace.updateTracking(status.state, 0.0)
        TimedPose(frame.cameraTimestampNs, lastPose, false, false, 0.0, status.state).also(poseHistory::add)
        diagnostics = diagnostics.copy(
            status = status,
            lastPose = poseHistory.latest(),
            cameraFps = cameraFps,
            trackingFps = trackingFps,
            processingMs = null,
            lastMessage = message,
        )
        onDiagnostics(diagnostics)
    }
}
