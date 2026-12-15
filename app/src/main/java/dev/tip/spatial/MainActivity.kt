package dev.tip.spatial

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Build
import android.os.PowerManager
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.tip.core.math.RigidPose
import dev.tip.core.tracking.PoseHistory
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import dev.tip.spatial.camera.Camera2Engine
import dev.tip.spatial.camera.CameraRuntimeInfo
import dev.tip.spatial.camera.GrayCameraFrame
import dev.tip.spatial.render.SpatialGlView
import dev.tip.spatial.sensors.MotionSensorEngine
import dev.tip.spatial.tracking.TrackerDiagnostics
import dev.tip.spatial.tracking.TrackingCoordinator
import java.util.Locale
import kotlin.math.hypot

class MainActivity : Activity(), Camera2Engine.Listener {
    private lateinit var glView: SpatialGlView
    private lateinit var diagnosticsText: TextView
    private lateinit var modeText: TextView
    private lateinit var cameraEngine: Camera2Engine
    private lateinit var sensorEngine: MotionSensorEngine
    private lateinit var workspace: WorkspaceState
    private lateinit var poseHistory: PoseHistory
    private lateinit var trackingCoordinator: TrackingCoordinator

    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager by lazy { getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    private var displayListenerRegistered = false
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (::glView.isInitialized && glView.display?.displayId == displayId) updateCameraRotation()
        }
    }
    @Volatile private var trackerDiagnostics: TrackerDiagnostics? = null
    @Volatile private var cameraError: String? = null
    @Volatile private var cameraInfo: CameraRuntimeInfo? = null
    @Volatile private var lastHudUpdateNs = 0L
    @Volatile private var lastRenderedMapPoints: List<dev.tip.core.math.Vec3>? = null
    @Volatile private var surfaceTexture: android.graphics.SurfaceTexture? = null
    @Volatile private var isResumed = false
    @Volatile private var openingCamera = false
    @Volatile private var objectMode = SpatialObjectKind.CUBE

    private var downX = 0f
    private var downY = 0f
    private var cpuSampleTimeMs = 0L
    private var cpuSampleElapsedMs = 0L
    private var cpuPercent: Double? = null
    private var lastHeapSampleElapsedMs = 0L
    private var heapUsedMb: Double? = null

    private val refreshDiagnostics = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            refreshDiagnosticsText()
            mainHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )

        workspace = WorkspaceState()
        poseHistory = PoseHistory()
        sensorEngine = MotionSensorEngine(this)
        trackingCoordinator = TrackingCoordinator(
            sensors = sensorEngine,
            workspace = workspace,
            poseHistory = poseHistory,
        ) { snapshot ->
            trackerDiagnostics = snapshot
            if (lastRenderedMapPoints !== snapshot.mapPoints) {
                lastRenderedMapPoints = snapshot.mapPoints
                glView.spatialRenderer.setMapPoints(snapshot.mapPoints)
            }
            val nowNs = SystemClock.elapsedRealtimeNanos()
            if (nowNs - lastHudUpdateNs >= 250_000_000L) {
                lastHudUpdateNs = nowNs
                runOnUiThread { refreshDiagnosticsText() }
            }
        }

        glView = SpatialGlView(this)
        glView.spatialRenderer.setWorkspace(workspace)
        glView.spatialRenderer.setPoseHistory(poseHistory)
        glView.spatialRenderer.setMapPoints(emptyList())
        glView.spatialRenderer.setCameraSurfaceListener { texture ->
            surfaceTexture = texture
            runOnUiThread { maybeOpenCamera() }
        }
        glView.setOnTouchListener { _, event -> handleSceneTouch(event) }
        cameraEngine = Camera2Engine(this, this)
        createOverlayUi()
        mainHandler.post(refreshDiagnostics)
        requestCameraPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        if (!displayListenerRegistered) {
            displayManager.registerDisplayListener(displayListener, mainHandler)
            displayListenerRegistered = true
        }
        glView.onResume()
        sensorEngine.start()
        maybeOpenCamera()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateCameraRotation()
    }

    private fun updateCameraRotation() {
        val current = cameraInfo ?: return
        if (!::glView.isInitialized) return
        val displayRotation = glView.displayRotationDegrees()
        val rotation = ((current.sensorOrientationDegrees - displayRotation) % 360 + 360) % 360
        if (rotation != current.relativeDisplayRotationDegrees || displayRotation != current.displayRotationDegrees) {
            val updated = current.copy(
                displayRotationDegrees = displayRotation,
                relativeDisplayRotationDegrees = rotation,
            )
            cameraInfo = updated
            glView.spatialRenderer.setCameraInfo(updated)
            refreshDiagnosticsText()
        }
    }

    override fun onPause() {
        if (displayListenerRegistered) {
            displayManager.unregisterDisplayListener(displayListener)
            displayListenerRegistered = false
        }
        isResumed = false
        openingCamera = false
        cameraEngine.close()
        sensorEngine.stop()
        trackingCoordinator.reinitialize()
        cameraInfo = null
        glView.spatialRenderer.setCameraInfo(null)
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshDiagnostics)
        trackingCoordinator.close()
        cameraEngine.shutdown()
        sensorEngine.shutdown()
        super.onDestroy()
    }

    override fun onCameraConfigured(info: CameraRuntimeInfo) {
        if (!isResumed) {
            cameraEngine.close()
            return
        }
        cameraError = null
        cameraInfo = info
        openingCamera = false
        glView.spatialRenderer.setCameraInfo(info)
        trackingCoordinator.configure(info)
        refreshDiagnosticsText()
    }

    override fun onGrayFrame(frame: GrayCameraFrame) {
        if (isResumed) trackingCoordinator.onFrame(frame)
    }

    override fun onCameraError(message: String) {
        openingCamera = false
        cameraError = message
        runOnUiThread {
            refreshDiagnosticsText()
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                cameraError = null
                maybeOpenCamera()
            } else {
                cameraError = "Camera permission denied. Grant it in Android app settings to run TIP."
                refreshDiagnosticsText()
            }
        }
    }

    private fun createOverlayUi() {
        val root = FrameLayout(this)
        root.addView(glView, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)

        diagnosticsText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xD012171D.toInt())
            text = "TIP 0.1 · starting spatial pipeline…"
            isClickable = false
        }
        val diagnosticsParams = FrameLayout.LayoutParams(dp(440), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        diagnosticsParams.setMargins(dp(10), dp(10), dp(10), dp(8))
        root.addView(diagnosticsText, diagnosticsParams)

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(8))
            setBackgroundColor(0xD012171D.toInt())
        }
        modeText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            text = "Tap the camera view to place a ${objectMode.name.lowercase()} · map units are arbitrary"
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }
        toolbar.addView(modeText, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        buttons.addView(actionButton("Cube") { setObjectMode(SpatialObjectKind.CUBE) }, weightParams())
        buttons.addView(actionButton("Panel") { setObjectMode(SpatialObjectKind.PANEL) }, weightParams())
        buttons.addView(actionButton("Clear") { clearWorkspace() }, weightParams())
        buttons.addView(actionButton("Reinitialize") { trackingCoordinator.reinitialize(); refreshDiagnosticsText() }, weightParams())
        toolbar.addView(buttons, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val toolbarParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        toolbarParams.setMargins(dp(10), dp(8), dp(10), dp(10))
        root.addView(toolbar, toolbarParams)

        setContentView(root)
    }

    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun weightParams() = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
        setMargins(dp(3), 0, dp(3), 0)
    }

    private fun setObjectMode(kind: SpatialObjectKind) {
        objectMode = kind
        modeText.text = "Tap the camera view to place a ${kind.name.lowercase()} · map units are arbitrary"
        glView.requestRender()
    }

    private fun clearWorkspace() {
        val now = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
        workspace.apply(
            AgentCommandEnvelope(
                WORKSPACE_PROTOCOL_VERSION,
                "local-clear-$now",
                now,
                WorkspaceCommand.ClearWorkspace,
            ),
        )
        glView.requestRender()
        refreshDiagnosticsText()
    }

    private fun handleSceneTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                val movement = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                if (movement <= dp(18).toDouble()) placeObjectAt(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
            else -> return true
        }
    }

    private fun placeObjectAt(viewX: Float, viewY: Float) {
        val info = cameraInfo
        val sample = glView.spatialRenderer.currentPose()
        if (info == null || sample == null || !sample.positionValid || !sample.orientationValid) {
            Toast.makeText(this, "Place objects after the tracker reports TRACKING", Toast.LENGTH_SHORT).show()
            return
        }
        val pixel = glView.spatialRenderer.imagePixelForView(viewX, viewY)
        if (pixel == null) return
        val cameraRay = info.intrinsics.rayForPixel(pixel)
        val worldDirection = sample.pose.orientation.rotate(cameraRay).normalized()
        // The 1.0 distance is a map-space convenience, not a metre measurement.
        val objectPose = RigidPose(sample.pose.position + worldDirection, sample.pose.orientation)
        val placed = workspace.createObject(
            kind = objectMode,
            pose = objectPose,
            createdAtNs = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L),
        )
        if (placed == null) {
            Toast.makeText(this, "Could not create the workspace object", Toast.LENGTH_SHORT).show()
        } else {
            modeText.text = "Placed ${objectMode.name.lowercase()} at 1.0 arbitrary map unit · tap to add more"
            glView.requestRender()
        }
    }

    private fun maybeOpenCamera() {
        if (!isResumed || openingCamera || !::cameraEngine.isInitialized) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestCameraPermissionIfNeeded()
            return
        }
        val texture = surfaceTexture ?: return
        openingCamera = true
        val width = glView.width.coerceAtLeast(1)
        val height = glView.height.coerceAtLeast(1)
        cameraEngine.open(texture, width, height, glView.displayRotationDegrees())
    }

    private fun requestCameraPermissionIfNeeded() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
        }
    }

    private fun refreshDiagnosticsText() {
        if (!::diagnosticsText.isInitialized || !::glView.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        sampleProcessMetrics(now)
        val tracker = trackerDiagnostics ?: trackingCoordinator.currentDiagnostics()
        val camera = cameraInfo ?: tracker.cameraInfo
        val sensors = sensorEngine.snapshot()
        val gyroDescription = sensors.sensors.firstOrNull { it.type == Sensor.TYPE_GYROSCOPE }
        val accelDescription = sensors.sensors.firstOrNull { it.type == Sensor.TYPE_ACCELEROMETER }
        val status = tracker.status
        val pose = tracker.lastPose
        val calibration = camera?.intrinsics?.source?.name ?: "—"
        val syncText = tracker.sensorSkewMs?.let { format("%.2f ms", it) }
            ?: if (camera?.timestampDomain?.name == "UNKNOWN") "— (camera clock unknown)" else "—"
        val positionText = if (pose != null && pose.positionValid) {
            val p = pose.pose.position
            format("%.3f, %.3f, %.3f map units", p.x, p.y, p.z)
        } else "invalid / unavailable"
        val rotationText = if (pose?.orientationValid == true) {
            val q = pose.pose.orientation
            format("q %.2f %.2f %.2f %.2f", q.w, q.x, q.y, q.z)
        } else "unavailable"
        val cameraText = camera?.let {
            val focalLength = it.selectedLensFocalLengthMm?.let { mm -> format("%.1fmm", mm) } ?: "—"
            val focus = if (it.autofocusAvailable) "AF" else "fixed"
            "${it.cameraId} ${it.outputSize.width}×${it.outputSize.height} · ${it.hardwareLevel} · $focus · f $focalLength · lens ${it.distortionCorrectionMode} · ${it.timestampDomain.name}"
        } ?: "not configured"
        val fpsRange = camera?.targetFpsRange ?: "—"
        val processing = tracker.processingMs?.let { format("%.1f ms", it) } ?: "—"
        val cpu = cpuPercent?.let { format("%.0f%%", it) } ?: "measuring…"
        val heap = heapUsedMb?.let { format("%.0f MB", it) } ?: "measuring…"
        val thermal = thermalStatus()
        val cameraFps = if (tracker.cameraFps > 0.0) format("%.1f", tracker.cameraFps) else "—"
        val trackingFps = if (tracker.trackingFps > 0.0) format("%.1f", tracker.trackingFps) else "—"
        val renderFps = if (glView.spatialRenderer.renderFps > 0.0) format("%.1f", glView.spatialRenderer.renderFps) else "—"
        val errorLine = cameraError?.let { "\nCamera error: $it" }.orEmpty()
        val nativeLine = if (!tracker.openCvReady) "\nOpenCV native runtime: unavailable" else ""
        val text = buildString {
            append("TIP 0.1  ·  ").append(status.state.name).append("  ·  conf ").append(format("%.2f", status.confidence))
            append("\nCamera: ").append(cameraText).append(" · target ").append(fpsRange)
            append("\nCamera rotation: sensor ")
                .append(camera?.sensorOrientationDegrees?.let { "${it}°" } ?: "—")
                .append(" · display ").append(camera?.displayRotationDegrees?.let { "${it}°" } ?: "—")
                .append(" · preview ").append(camera?.relativeDisplayRotationDegrees?.let { "${it}°" } ?: "—")
                .append(" · HAL req ").append(camera?.rotateAndCropMode ?: "—")
            append("\nIntrinsics: ").append(calibration).append(if (camera?.intrinsics?.isApproximate == true) " (approximate)" else "")
            append("\nFPS  camera ").append(cameraFps).append(" · tracking ").append(trackingFps).append(" · render ").append(renderFps)
            append("\nFeatures ").append(status.features).append(" · matches ").append(status.matches)
            append(" · inliers ").append(status.inliers).append(" · map ").append(tracker.mapPoints.size).append(" pts")
            append("\nPose position: ").append(positionText)
            append("\nPose attitude: ").append(rotationText)
            append("\nGyro: ").append(gyroDescription?.name?.take(22) ?: "not available")
            append(" @ ").append(if (sensors.measuredGyroRateHz > 0.0) format("%.1f Hz", sensors.measuredGyroRateHz) else "measuring…")
            append(" · accuracy ").append(accuracyName(sensors.gyro?.accuracy))
            append("\nAccel: ").append(accelDescription?.name?.take(22) ?: "not available")
            append(" @ ").append(if (sensors.measuredAccelerometerRateHz > 0.0) format("%.1f Hz", sensors.measuredAccelerometerRateHz) else "measuring…")
            append(" · min ").append(accelDescription?.minimumDelayUs?.let { "${it}µs" } ?: "—")
            append(" · acc ").append(accuracyName(sensors.accelerometer?.accuracy))
            append(" · linear ").append(if (sensors.linearAccelerationAvailable) "yes" else "no")
            append(" @ ").append(if (sensors.measuredLinearAccelerationRateHz > 0.0) format("%.1f Hz", sensors.measuredLinearAccelerationRateHz) else "—")
            append("\nSensor/camera timestamp delta: ").append(syncText)
            append(" · CV ").append(processing).append(" · CPU ").append(cpu)
            append(" · heap+native ").append(heap).append(" · thermal ").append(thermal)
            append("\nLoss events ").append(status.lossEvents).append(" · recoveries ").append(status.recoveryEvents)
            append("\nScale: ARBITRARY · map/anchors: current session only")
            append("\nState: ").append(status.message)
            append("\nEngine: ").append(tracker.lastMessage)
            append(nativeLine).append(errorLine)
        }
        diagnosticsText.text = text
    }

    private fun sampleProcessMetrics(nowElapsedMs: Long) {
        val cpuNow = Process.getElapsedCpuTime()
        val wallNow = nowElapsedMs
        if (cpuSampleTimeMs > 0L && wallNow > cpuSampleElapsedMs) {
            cpuPercent = (cpuNow - cpuSampleTimeMs).toDouble() / (wallNow - cpuSampleElapsedMs) * 100.0
        }
        cpuSampleTimeMs = cpuNow
        cpuSampleElapsedMs = wallNow
        if (nowElapsedMs - lastHeapSampleElapsedMs >= 1000L) {
            val runtime = Runtime.getRuntime()
            heapUsedMb = (runtime.totalMemory() - runtime.freeMemory() + Debug.getNativeHeapAllocatedSize()) / (1024.0 * 1024.0)
            lastHeapSampleElapsedMs = nowElapsedMs
        }
    }

    private fun thermalStatus(): String {
        if (Build.VERSION.SDK_INT < 29) return "not exposed"
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "—"
        return when (power.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
            else -> "unknown"
        }
    }

    private fun accuracyName(value: Int?): String = when (value) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "high"
        SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "medium"
        SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "low"
        SensorManager.SENSOR_STATUS_UNRELIABLE -> "unreliable"
        else -> "—"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun format(pattern: String, vararg values: Any): String = String.format(Locale.US, pattern, *values)

    companion object {
        private const val CAMERA_PERMISSION_REQUEST = 4101
    }
}
