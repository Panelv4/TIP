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
import dev.tip.core.apps.CalculatorSpatialApp
import dev.tip.core.apps.FileSpatialAppAuditStore
import dev.tip.core.apps.FileSpatialAppStore
import dev.tip.core.apps.SpatialAppInputEvent
import dev.tip.core.apps.SpatialAppLifecycle
import dev.tip.core.apps.SpatialAppRuntime
import dev.tip.core.apps.SpatialInputSource
import dev.tip.core.apps.SpatialKeyboardController
import dev.tip.core.apps.SpatialKeyboardKey
import dev.tip.core.apps.SpatialUiComponentType
import dev.tip.core.math.Quaternion
import dev.tip.core.math.RayPlaneIntersection
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec2
import dev.tip.core.math.Vec3
import dev.tip.core.input.HandFrame
import dev.tip.core.input.HandTrackingListener
import dev.tip.core.input.HandTrackingStatus
import dev.tip.core.input.PinchGestureGate
import dev.tip.core.tracking.PoseHistory
import dev.tip.core.tracking.TimedPose
import dev.tip.core.tracking.TrackingState
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import dev.tip.spatial.camera.Camera2Engine
import dev.tip.core.camera.CameraFacing
import dev.tip.spatial.camera.CameraHandFrame
import dev.tip.spatial.camera.CameraRuntimeInfo
import dev.tip.spatial.camera.GrayCameraFrame
import dev.tip.spatial.render.HandOverlayView
import dev.tip.spatial.render.SpatialAppSurfaceHit
import dev.tip.spatial.render.SpatialGlView
import dev.tip.spatial.sensors.MotionSensorEngine
import dev.tip.spatial.tracking.MediaPipeHandTrackingProvider
import dev.tip.spatial.tracking.TrackerDiagnostics
import dev.tip.spatial.tracking.TrackingCoordinator
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

class MainActivity : Activity(), Camera2Engine.Listener {
    private enum class InteractionMode { PLACE, SELECT }

    private lateinit var glView: SpatialGlView
    private lateinit var diagnosticsText: TextView
    private lateinit var modeText: TextView
    private lateinit var cameraEngine: Camera2Engine
    private lateinit var handProvider: MediaPipeHandTrackingProvider
    private lateinit var handOverlay: HandOverlayView
    private lateinit var sensorEngine: MotionSensorEngine
    private lateinit var workspace: WorkspaceState
    private lateinit var appRuntime: SpatialAppRuntime
    private lateinit var spatialKeyboard: SpatialKeyboardController
    private var spatialKeyboardDialog: android.app.AlertDialog? = null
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
    @Volatile private var lastHandResultElapsedMs = 0L
    @Volatile private var handStaleCleanupDone = false
    @Volatile private var lastHandDiagnosticsUiElapsedMs = 0L
    private var interactionMode = InteractionMode.PLACE
    private var selectedObjectId: String? = null
    private var selectedAppInstanceId: String? = null
    private val activitySuspendedAppIds = mutableSetOf<String>()
    private var selectedText: TextView? = null
    private var cameraSwitchButton: Button? = null
    private var requestedCameraFacing = CameraFacing.BACK
    private val handPinchGate = PinchGestureGate()
    private var handGrabbedObjectId: String? = null
    private var handGrabbedAppId: String? = null
    private var handPinchConsumed = false
    private var handGrabPlanePoint = Vec3.ZERO
    private var handGrabPlaneNormal = Vec3.UNIT_Z
    private var handGrabOffset = Vec3.ZERO

    private var touchAppGestureId: String? = null
    private var touchAppGestureMoved = false
    private var touchAppStartPose: RigidPose? = null
    private var touchAppStartWidth = 0.0
    private var touchAppStartHeight = 0.0
    private var touchAppPlanePoint = Vec3.ZERO
    private var touchAppPlaneNormal = Vec3.UNIT_Z
    private var touchAppGrabOffset = Vec3.ZERO
    private var touchAppPinchDistance = 0.0

    private val handFrameListener = HandTrackingListener { frame ->
        val receivedAt = SystemClock.elapsedRealtime()
        runOnUiThread {
            if (isResumed) handleHandFrame(frame, receivedAt)
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var gestureObjectId: String? = null
    private var gestureStartHitId: String? = null
    private var gestureMoved = false
    private var gestureHandled = false
    private var gesturePlanePoint = Vec3.ZERO
    private var gesturePlaneNormal = Vec3.UNIT_Z
    private var gestureGrabOffset = Vec3.ZERO
    private var gestureStartPose: RigidPose? = null
    private var gestureStartScale: Vec3? = null
    private var gesturePinchDistance = 0.0
    private var gesturePinchAngle = 0.0
    private var gestureRotationAxis = Vec3.UNIT_Z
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
        appRuntime = SpatialAppRuntime(
            appStore = FileSpatialAppStore(File(filesDir, "spatial-apps.bin")),
            auditStore = FileSpatialAppAuditStore(File(filesDir, "spatial-app-audit.bin")),
        )
        spatialKeyboard = SpatialKeyboardController(appRuntime)
        selectedAppInstanceId = appRuntime.snapshot().firstOrNull()?.instanceId
        poseHistory = PoseHistory()
        handProvider = MediaPipeHandTrackingProvider(this)
        handProvider.onDiagnostics = {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHandDiagnosticsUiElapsedMs >= 500L) {
                lastHandDiagnosticsUiElapsedMs = now
                runOnUiThread {
                    refreshDiagnosticsText()
                }
            }
        }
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
        glView.spatialRenderer.setSpatialApps(appRuntime.snapshot())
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
        activitySuspendedAppIds.toList().forEach { appId -> appRuntime.resumeInstance(appId) }
        activitySuspendedAppIds.clear()
        syncSpatialApps()
        refreshWorkspaceUi()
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
        val rotation = current.lensFacing.relativeDisplayRotationDegrees(
            current.sensorOrientationDegrees,
            displayRotation,
        )
        if (rotation != current.relativeDisplayRotationDegrees || displayRotation != current.displayRotationDegrees) {
            val updated = current.copy(
                displayRotationDegrees = displayRotation,
                relativeDisplayRotationDegrees = rotation,
            )
            cameraInfo = updated
            glView.spatialRenderer.setCameraInfo(updated)
            if (::handOverlay.isInitialized) handOverlay.setCameraInfo(updated)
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
        closeSpatialKeyboard()
        appRuntime.snapshot().filter { it.lifecycle == SpatialAppLifecycle.ACTIVE }.forEach { instance ->
            if (appRuntime.suspendInstance(instance.instanceId).accepted) activitySuspendedAppIds += instance.instanceId
        }
        syncSpatialApps()
        handProvider.stop()
        releaseHandGrab()
        handPinchGate.reset()
        lastHandResultElapsedMs = 0L
        handStaleCleanupDone = false
        handOverlay.clear()
        cameraEngine.close()
        sensorEngine.stop()
        trackingCoordinator.disconnectCamera()
        refreshWorkspaceUi()
        cameraInfo = null
        glView.spatialRenderer.setCameraInfo(null)
        handOverlay.setCameraInfo(null)
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshDiagnostics)
        handProvider.close()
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
        requestedCameraFacing = info.lensFacing
        openingCamera = false
        glView.spatialRenderer.setCameraInfo(info)
        handOverlay.setCameraInfo(info)
        trackingCoordinator.configure(info)
        // Hand input is default-on for every configured camera session; there is no user toggle.
        handProvider.start(handFrameListener)
        updateCameraSwitchButton()
        refreshWorkspaceUi()
        refreshDiagnosticsText()
    }

    override fun onGrayFrame(frame: GrayCameraFrame) {
        if (isResumed) trackingCoordinator.onFrame(frame)
    }

    override fun shouldAnalyzeHandFrame(cameraTimestampNs: Long): Boolean =
        isResumed && handProvider.shouldAnalyzeFrame(cameraTimestampNs)

    override fun onHandFrame(frame: CameraHandFrame) {
        if (!isResumed) {
            frame.release()
            return
        }
        handProvider.submitFrame(frame)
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
        handOverlay = HandOverlayView(this)
        handOverlay.setCameraInfo(cameraInfo)
        root.addView(handOverlay, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)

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
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(4), dp(3))
        }
        toolbar.addView(modeText, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        selectedText = TextView(this).apply {
            setTextColor(0xFFB8C5CE.toInt())
            textSize = 10f
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        toolbar.addView(selectedText, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        val cameraControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val cameraButton = actionButton("Camera: Back · tap to switch") { switchCameraFacing() }
        cameraSwitchButton = cameraButton
        cameraControls.addView(cameraButton, weightParams())
        toolbar.addView(cameraControls, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        val workflowButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        workflowButtons.addView(actionButton("Place") { setInteractionMode(InteractionMode.PLACE) }, weightParams())
        workflowButtons.addView(actionButton("Select / move") { setInteractionMode(InteractionMode.SELECT) }, weightParams())
        workflowButtons.addView(actionButton("Delete") { deleteSelectedObject() }, weightParams())
        workflowButtons.addView(actionButton("Clear") { clearWorkspace() }, weightParams())
        toolbar.addView(workflowButtons, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        val objectButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        objectButtons.addView(actionButton("Cube") { setObjectMode(SpatialObjectKind.CUBE) }, weightParams())
        objectButtons.addView(actionButton("Panel") { setObjectMode(SpatialObjectKind.PANEL) }, weightParams())
        objectButtons.addView(actionButton("Smaller") { resizeSelectedObject(0.85) }, weightParams())
        objectButtons.addView(actionButton("Larger") { resizeSelectedObject(1.18) }, weightParams())
        objectButtons.addView(actionButton("Rotate −") { rotateSelectedObject(-15.0) }, weightParams())
        objectButtons.addView(actionButton("Rotate +") { rotateSelectedObject(15.0) }, weightParams())
        objectButtons.addView(actionButton("Reinit") { reinitializeTracking() }, weightParams())
        toolbar.addView(objectButtons, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        val appButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        appButtons.addView(actionButton("New Calculator") { createCalculatorApp() }, weightParams())
        appButtons.addView(actionButton("Open / Place App") { chooseAndOpenSpatialApp() }, weightParams())
        appButtons.addView(actionButton("Suspend / Resume") { toggleSelectedSpatialApp() }, weightParams())
        appButtons.addView(actionButton("Keyboard") { showSpatialKeyboard() }, weightParams())
        appButtons.addView(actionButton("Close App") { terminateSelectedSpatialApp() }, weightParams())
        toolbar.addView(appButtons, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        refreshWorkspaceUi()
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

    private fun setInteractionMode(mode: InteractionMode) {
        interactionMode = mode
        refreshWorkspaceUi()
    }

    private fun updateCameraSwitchButton() {
        val facing = cameraInfo?.lensFacing ?: requestedCameraFacing
        val label = if (facing == CameraFacing.BACK) "Back" else "Front"
        cameraSwitchButton?.text = "Camera: $label · tap to switch"
    }

    private fun switchCameraFacing() {
        val currentFacing = cameraInfo?.lensFacing ?: requestedCameraFacing
        requestedCameraFacing = if (currentFacing == CameraFacing.BACK) CameraFacing.FRONT else CameraFacing.BACK
        cameraError = null
        updateCameraSwitchButton()
        Toast.makeText(this, "Switching cameras resets the tracking map and clears session objects", Toast.LENGTH_SHORT).show()
        if (!::cameraEngine.isInitialized) return

        openingCamera = false
        releaseHandGrab()
        handPinchGate.reset()
        lastHandResultElapsedMs = 0L
        handStaleCleanupDone = false
        handOverlay.clear()
        if (::handProvider.isInitialized) handProvider.stop()
        cameraEngine.close()
        cameraInfo = null
        glView.spatialRenderer.setCameraInfo(null)
        handOverlay.setCameraInfo(null)
        if (::trackingCoordinator.isInitialized) trackingCoordinator.disconnectCamera()
        if (isResumed) maybeOpenCamera()
        refreshWorkspaceUi()
        refreshDiagnosticsText()
    }

    private fun setObjectMode(kind: SpatialObjectKind) {
        objectMode = kind
        interactionMode = InteractionMode.PLACE
        refreshWorkspaceUi()
    }

    private fun createCalculatorApp() {
        val pose = appPlacementFromCurrentCamera()
        if (pose == null) {
            Toast.makeText(this, "Wait for camera tracking before creating a spatial app", Toast.LENGTH_SHORT).show()
            return
        }
        val created = appRuntime.createInstance(CalculatorSpatialApp.spec())
        val instance = created.instance
        if (!created.accepted || instance == null) {
            Toast.makeText(this, created.message, Toast.LENGTH_LONG).show()
            return
        }
        val placed = appRuntime.moveInstance(instance.instanceId, pose)
        if (!placed.accepted) {
            appRuntime.terminateInstance(instance.instanceId)
            Toast.makeText(this, placed.message, Toast.LENGTH_LONG).show()
            return
        }
        selectSpatialApp(instance.instanceId)
        if (workspace.snapshot().selectedObjectId != null) selectObject(null)
        syncSpatialApps()
        refreshWorkspaceUi()
        Toast.makeText(this, "Calculator app opened in the spatial scene", Toast.LENGTH_SHORT).show()
    }

    private fun chooseAndOpenSpatialApp() {
        val instances = appRuntime.snapshot()
        if (instances.isEmpty()) {
            Toast.makeText(this, "No saved spatial apps yet", Toast.LENGTH_SHORT).show()
            return
        }
        if (instances.size == 1) {
            selectSpatialApp(instances.single().instanceId)
            openSelectedSpatialApp()
            return
        }
        val labels = instances.map { instance ->
            "${instance.spec.name} · ${instance.lifecycle.name.lowercase()} · ${instance.instanceId.take(8)}"
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Choose a spatial app")
            .setItems(labels) { _, index ->
                selectSpatialApp(instances[index].instanceId)
                openSelectedSpatialApp()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openSelectedSpatialApp() {
        val instance = selectedAppInstanceId?.let(appRuntime::instance)
            ?: appRuntime.snapshot().firstOrNull()?.also { selectSpatialApp(it.instanceId) }
        if (instance == null) {
            Toast.makeText(this, "No saved spatial app to open", Toast.LENGTH_SHORT).show()
            return
        }
        var current = instance
        if (current.lifecycle != SpatialAppLifecycle.ACTIVE) {
            val resumed = appRuntime.resumeInstance(current.instanceId)
            if (!resumed.accepted) {
                syncSpatialApps()
                Toast.makeText(this, resumed.message, Toast.LENGTH_LONG).show()
                return
            }
            current = resumed.instance ?: current
        }
        if (current.placement == null) {
            val pose = appPlacementFromCurrentCamera()
            if (pose == null) {
                syncSpatialApps()
                refreshWorkspaceUi()
                Toast.makeText(this, "Wait for camera tracking before placing the app", Toast.LENGTH_SHORT).show()
                return
            }
            val placed = appRuntime.moveInstance(current.instanceId, pose)
            if (!placed.accepted) {
                syncSpatialApps()
                Toast.makeText(this, placed.message, Toast.LENGTH_LONG).show()
                return
            }
        }
        if (workspace.snapshot().selectedObjectId != null) selectObject(null)
        syncSpatialApps()
        refreshWorkspaceUi()
    }

    private fun appPlacementFromCurrentCamera(): RigidPose? {
        val sample = glView.spatialRenderer.currentPose()?.takeIf { it.positionValid && it.orientationValid }
            ?: return null
        if (trackerDiagnostics?.status?.state != TrackingState.TRACKING) return null
        return RigidPose(sample.pose.transformPoint(Vec3(0.0, 0.0, 1.0)), sample.pose.orientation.normalized())
    }

    private fun showSpatialKeyboard() {
        val instance = selectedAppInstanceId?.let(appRuntime::instance)
        if (instance == null || instance.lifecycle != SpatialAppLifecycle.ACTIVE) {
            Toast.makeText(this, "Open an active spatial app first", Toast.LENGTH_SHORT).show()
            return
        }
        val textComponents = instance.spec.components.filter { it.type == SpatialUiComponentType.TEXT_FIELD }
        if (textComponents.isEmpty()) {
            Toast.makeText(this, "This spatial app has no text fields", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = textComponents.map { component ->
            val label = component.label.ifBlank { component.id }
            val value = component.stateKey?.let { instance.state[it] }.orEmpty()
            val shownValue = if (component.secure) "•".repeat(value.length.coerceAtMost(24)) else value.take(24)
            if (shownValue.isEmpty()) label else "$label · $shownValue"
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Choose a spatial text field")
            .setItems(labels) { _, index ->
                val component = textComponents[index]
                val bound = spatialKeyboard.bind(instance.instanceId, component.id, SpatialInputSource.VIRTUAL_KEYBOARD)
                if (!bound.accepted) {
                    Toast.makeText(this, bound.message, Toast.LENGTH_LONG).show()
                    return@setItems
                }
                syncSpatialApps()
                showSpatialKeyboardKeys()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSpatialKeyboardKeys() {
        if (spatialKeyboardDialog?.isShowing == true) return
        fun character(label: String, value: String = label) = label to SpatialKeyboardKey.Character(value)
        val rows = listOf(
            listOf(character("7"), character("8"), character("9"), character("÷", "/")),
            listOf(character("4"), character("5"), character("6"), character("×", "*")),
            listOf(character("1"), character("2"), character("3"), character("−", "-")),
            listOf(character("0"), character("."), character("+"), character("(")),
            listOf(character(")"), "⌫" to SpatialKeyboardKey.Backspace),
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        rows.forEach { keys ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            keys.forEach { (label, key) ->
                val button = Button(this).apply {
                    text = label
                    textSize = 16f
                    isAllCaps = false
                    minWidth = dp(52)
                    setOnClickListener {
                        val updated = spatialKeyboard.dispatch(key)
                        if (updated.accepted) syncSpatialApps()
                        else Toast.makeText(this@MainActivity, updated.message, Toast.LENGTH_LONG).show()
                    }
                }
                row.addView(button, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    setMargins(dp(3), dp(2), dp(3), dp(2))
                })
            }
            content.addView(row, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Spatial calculator keyboard")
            .setView(content)
            .setNegativeButton("Done") { _, _ -> clearSpatialKeyboardFocus() }
            .create()
        dialog.setOnCancelListener { clearSpatialKeyboardFocus() }
        dialog.setOnDismissListener {
            if (spatialKeyboardDialog === dialog) spatialKeyboardDialog = null
        }
        spatialKeyboardDialog = dialog
        dialog.show()
    }

    private fun selectSpatialApp(instanceId: String?) {
        if (selectedAppInstanceId != instanceId) closeSpatialKeyboard()
        selectedAppInstanceId = instanceId
    }

    private fun clearSpatialKeyboardFocus() {
        if (!::spatialKeyboard.isInitialized) return
        spatialKeyboard.clearFocus()
        syncSpatialApps()
    }

    private fun closeSpatialKeyboard() {
        val dialog = spatialKeyboardDialog
        spatialKeyboardDialog = null
        clearSpatialKeyboardFocus()
        dialog?.dismiss()
    }

    private fun toggleSelectedSpatialApp() {
        val app = selectedAppInstanceId?.let(appRuntime::instance)
        if (app == null) {
            chooseAndOpenSpatialApp()
            return
        }
        if (app.lifecycle == SpatialAppLifecycle.ACTIVE) {
            closeSpatialKeyboard()
            val result = appRuntime.suspendInstance(app.instanceId)
            if (result.accepted) activitySuspendedAppIds.remove(app.instanceId)
            syncSpatialApps()
            refreshWorkspaceUi()
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
        } else {
            openSelectedSpatialApp()
        }
    }

    private fun terminateSelectedSpatialApp() {
        val id = selectedAppInstanceId ?: return
        closeSpatialKeyboard()
        val result = appRuntime.terminateInstance(id)
        if (!result.accepted) {
            Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
            return
        }
        activitySuspendedAppIds.remove(id)
        selectSpatialApp(appRuntime.snapshot().firstOrNull()?.instanceId)
        syncSpatialApps()
        refreshWorkspaceUi()
    }

    private fun syncSpatialApps() {
        if (::glView.isInitialized && ::appRuntime.isInitialized) {
            glView.spatialRenderer.setSpatialApps(appRuntime.snapshot())
        }
    }

    private fun refreshWorkspaceUi() {
        if (!::modeText.isInitialized || !::workspace.isInitialized) return
        val snapshot = workspace.snapshot()
        selectedObjectId = snapshot.selectedObjectId
        val selected = snapshot.objects.firstOrNull { it.id == selectedObjectId }
        val selectedApp = selectedAppInstanceId?.let(appRuntime::instance)
        val modeInstruction = if (selectedApp?.placement != null) {
            "APP · tap a control, drag the surface to move, pinch to resize"
        } else when (interactionMode) {
            InteractionMode.PLACE -> "PLACE · tap empty space to add a ${objectMode.name.lowercase()} · units are arbitrary"
            InteractionMode.SELECT -> "SELECT / MOVE · tap an object, drag to move, pinch to resize, twist to rotate"
        }
        val handInstruction = when {
            selectedApp?.placement != null && interactionMode == InteractionMode.PLACE ->
                "hand pinch: activate app controls or move content; empty space places ${objectMode.name.lowercase()}"
            selectedApp?.placement != null -> "hand pinch: activate controls or grab/move objects and surfaces"
            interactionMode == InteractionMode.PLACE -> "hand pinch: place ${objectMode.name.lowercase()} in empty space or grab existing content"
            else -> "hand pinch: activate controls or grab/move objects and surfaces"
        }
        modeText.text = "$modeInstruction · $handInstruction"
        updateCameraSwitchButton()
        selectedText?.text = selected?.let {
            "Selected: ${it.name} · ${it.kind.name.lowercase()} · scale " +
                "${format("%.2f", it.scale.x)} × ${format("%.2f", it.scale.y)} × ${format("%.2f", it.scale.z)}"
        } ?: selectedApp?.let {
            "App: ${it.spec.name} · ${it.lifecycle.name.lowercase()} · ${if (it.placement == null) "not placed" else "in scene"}"
        } ?: "${snapshot.objects.size} object${if (snapshot.objects.size == 1) "" else "s"} · ${appRuntime.snapshot().size} spatial app${if (appRuntime.snapshot().size == 1) "" else "s"}"
        glView.requestRender()
    }

    private fun selectObject(objectId: String?) {
        val result = workspace.selectObject(objectId)
        if (!result.accepted) return
        selectedObjectId = result.snapshot.selectedObjectId
        refreshWorkspaceUi()
    }

    private fun commandEnvelope(command: WorkspaceCommand) = AgentCommandEnvelope(
        protocolVersion = WORKSPACE_PROTOCOL_VERSION,
        requestId = "local-${UUID.randomUUID()}",
        issuedAtNs = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L),
        command = command,
    )

    private fun applyWorkspaceCommand(command: WorkspaceCommand): Boolean {
        val result = workspace.apply(commandEnvelope(command))
        if (result.accepted) {
            selectedObjectId = result.snapshot.selectedObjectId
            glView.requestRender()
        }
        return result.accepted
    }

    private fun deleteSelectedObject() {
        val id = workspace.snapshot().selectedObjectId
        if (id == null) {
            Toast.makeText(this, "Select an object first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!applyWorkspaceCommand(WorkspaceCommand.DeleteObject(id))) {
            Toast.makeText(this, "Could not delete the selected object", Toast.LENGTH_SHORT).show()
        }
        refreshWorkspaceUi()
    }

    private fun resizeSelectedObject(factor: Double) {
        val selected = workspace.snapshot().objects.firstOrNull { it.id == workspace.snapshot().selectedObjectId }
        if (selected == null) {
            Toast.makeText(this, "Select an object to resize", Toast.LENGTH_SHORT).show()
            return
        }
        val scale = Vec3(
            (selected.scale.x * factor).coerceIn(0.05, 20.0),
            (selected.scale.y * factor).coerceIn(0.05, 20.0),
            (selected.scale.z * factor).coerceIn(0.05, 20.0),
        )
        if (applyWorkspaceCommand(WorkspaceCommand.ResizeObject(selected.id, scale))) refreshWorkspaceUi()
    }

    private fun rotateSelectedObject(degrees: Double) {
        val snapshot = workspace.snapshot()
        val selected = snapshot.objects.firstOrNull { it.id == snapshot.selectedObjectId }
        if (selected == null) {
            val app = selectedAppInstanceId?.let(appRuntime::instance)
            val placement = app?.placement
            if (app == null || placement == null || app.lifecycle != SpatialAppLifecycle.ACTIVE) {
                Toast.makeText(this, "Select an object or placed app to rotate", Toast.LENGTH_SHORT).show()
                return
            }
            val viewOrientation = glView.spatialRenderer.currentPose()?.pose?.orientation ?: placement.orientation
            val worldForward = viewOrientation.rotate(Vec3.UNIT_Z).normalized()
            val delta = Quaternion.fromAxisAngle(worldForward, degrees * PI / 180.0)
            val result = appRuntime.moveInstance(
                app.instanceId,
                placement.copy(orientation = (delta * placement.orientation).normalized()),
            )
            if (result.accepted) {
                syncSpatialApps()
                refreshWorkspaceUi()
            } else {
                Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val viewOrientation = glView.spatialRenderer.currentPose()?.pose?.orientation ?: selected.pose.orientation
        val worldForward = viewOrientation.rotate(Vec3.UNIT_Z).normalized()
        val delta = Quaternion.fromAxisAngle(worldForward, degrees * PI / 180.0)
        val updated = selected.pose.copy(orientation = (delta * selected.pose.orientation).normalized())
        if (applyWorkspaceCommand(WorkspaceCommand.MoveObject(selected.id, updated))) refreshWorkspaceUi()
    }

    private fun clearWorkspace() {
        applyWorkspaceCommand(WorkspaceCommand.ClearWorkspace)
        refreshWorkspaceUi()
        refreshDiagnosticsText()
    }

    private fun reinitializeTracking() {
        trackingCoordinator.reinitialize()
        refreshWorkspaceUi()
        refreshDiagnosticsText()
    }

    private fun handleHandFrame(frame: HandFrame, receivedAtElapsedMs: Long) {
        if (!isResumed || isFinishing || isDestroyed) return
        lastHandResultElapsedMs = receivedAtElapsedMs
        handStaleCleanupDone = false
        val info = cameraInfo
        if (info == null || glView.width <= 0 || glView.height <= 0) {
            handPinchGate.reset()
            releaseHandGrab(resetPinchConsumption = false)
            handOverlay.clear()
            return
        }

        when (frame.status) {
            HandTrackingStatus.LOST -> {
                handPinchGate.reset()
                releaseHandGrab(resetPinchConsumption = false)
                handOverlay.clear()
                return
            }
            HandTrackingStatus.DEGRADED -> {
                handPinchGate.reset()
                releaseHandGrab(resetPinchConsumption = false)
                handOverlay.updateHand(frame, info, pinchActive = false)
                return
            }
            HandTrackingStatus.TRACKING -> Unit
        }

        val pinchState = pinchState(frame, info)
        if (pinchState == null) handPinchGate.reset()
        val pinching = pinchState == true
        val pinchImagePoint = handPinchPoint(frame, info)
        val wristImagePoint = handWristPoint(frame, info)
        val wasGrabbing = handGrabbedObjectId != null || handGrabbedAppId != null
        val handPose = handPoseAt(frame.timestampNs)
        val pinchViewPoint = pinchImagePoint?.let(glView.spatialRenderer::imagePointToView)
        val wristViewPoint = wristImagePoint?.let(glView.spatialRenderer::imagePointToView)

        if (pinching && !handPinchConsumed && pinchViewPoint != null && wristViewPoint != null && handPose != null) {
            handPinchConsumed = true
            beginHandInteraction(
                pinchViewPoint.x.toFloat(),
                pinchViewPoint.y.toFloat(),
                wristViewPoint.x.toFloat(),
                wristViewPoint.y.toFloat(),
                frame.timestampNs,
                handPose,
            )
        }
        if (pinching && (handGrabbedObjectId != null || handGrabbedAppId != null)) {
            if (wristViewPoint != null && handPose != null) {
                moveHandGrab(wristViewPoint.x.toFloat(), wristViewPoint.y.toFloat(), handPose)
            } else {
                releaseHandGrab()
            }
        } else if (!pinching && wasGrabbing) {
            releaseHandGrab()
        } else if (!pinching) {
            handPinchConsumed = false
        }
        handOverlay.updateHand(frame, info, pinching)
    }

    private fun pinchState(frame: HandFrame, info: CameraRuntimeInfo): Boolean? {
        val points = frame.landmarks.associateBy { it.id }
        val scale = minOf(1.0, MAX_HAND_INPUT_DIMENSION.toDouble() / maxOf(info.intrinsics.imageWidth, info.intrinsics.imageHeight))
        val inputWidth = (info.intrinsics.imageWidth * scale).roundToInt().coerceAtLeast(1)
        val inputHeight = (info.intrinsics.imageHeight * scale).roundToInt().coerceAtLeast(1)
        fun inputPoint(id: String): Vec2? = points[id]
            ?.takeIf { it.visible && it.confidence >= MIN_INTERACTION_CONFIDENCE }
            ?.let { Vec2(it.x * inputWidth, it.y * inputHeight) }
        val thumbTip = inputPoint("thumb_tip") ?: return null
        val indexTip = inputPoint("index_tip") ?: return null
        val indexMcp = inputPoint("index_mcp") ?: return null
        val pinkyMcp = inputPoint("pinky_mcp") ?: return null
        return handPinchGate.update(thumbTip, indexTip, indexMcp, pinkyMcp)
    }

    private fun handPinchPoint(frame: HandFrame, info: CameraRuntimeInfo): Vec2? {
        val points = frame.landmarks.associateBy { it.id }
        fun imagePoint(id: String): Vec2? = points[id]
            ?.takeIf { it.visible && it.confidence >= MIN_INTERACTION_CONFIDENCE }
            ?.let { Vec2(it.x * info.intrinsics.imageWidth, it.y * info.intrinsics.imageHeight) }
        val thumb = imagePoint("thumb_tip") ?: return null
        val index = imagePoint("index_tip") ?: return null
        return Vec2((thumb.x + index.x) * 0.5, (thumb.y + index.y) * 0.5)
    }

    private fun handWristPoint(frame: HandFrame, info: CameraRuntimeInfo): Vec2? {
        val wrist = frame.landmarks.firstOrNull { it.id == "wrist" }
            ?.takeIf { it.visible && it.confidence >= MIN_INTERACTION_CONFIDENCE }
            ?: return null
        return Vec2(wrist.x * info.intrinsics.imageWidth, wrist.y * info.intrinsics.imageHeight)
    }

    private fun handPoseAt(timestampNs: Long): TimedPose? =
        poseHistory.nearest(timestampNs, maxDeltaNs = 120_000_000L)
            ?.takeIf { it.positionValid && it.orientationValid && it.state == TrackingState.TRACKING }

    private fun beginHandInteraction(
        pinchViewX: Float,
        pinchViewY: Float,
        wristViewX: Float,
        wristViewY: Float,
        timestampNs: Long,
        pose: TimedPose,
    ) {
        val appHit = glView.spatialRenderer.hitTestSpatialApp(pinchViewX, pinchViewY, timestampNs)
        if (appHit != null) {
            selectSpatialApp(appHit.instanceId)
            if (workspace.snapshot().selectedObjectId != null) selectObject(null)
            if (appHit.componentId != null) {
                appRuntime.dispatch(
                    appHit.instanceId,
                    SpatialAppInputEvent.Activate(
                        expectedComponentId = appHit.componentId,
                        normalizedX = appHit.normalizedX,
                        normalizedY = appHit.normalizedY,
                        source = SpatialInputSource.HAND,
                    ),
                )
                syncSpatialApps()
                refreshWorkspaceUi()
                return
            }
            val app = appRuntime.instance(appHit.instanceId) ?: return
            val placement = app.placement ?: return
            handGrabPlanePoint = placement.position
            handGrabPlaneNormal = placement.orientation.rotate(Vec3.UNIT_Z).normalized()
            val ray = worldRayAt(wristViewX, wristViewY, pose) ?: return
            val intersection = RayPlaneIntersection.intersect(ray.first, ray.second, handGrabPlanePoint, handGrabPlaneNormal) ?: return
            handGrabbedAppId = appHit.instanceId
            handGrabOffset = placement.position - intersection
            refreshWorkspaceUi()
            return
        }
        val hit = glView.spatialRenderer.hitTestObject(
            pinchViewX,
            pinchViewY,
            minimumRadiusPx = dp(30).toDouble(),
            poseTimestampNs = timestampNs,
        )
        if (hit == null) {
            if (interactionMode == InteractionMode.PLACE) {
                placeObjectFromHand(pinchViewX, pinchViewY, wristViewX, wristViewY, pose)
            }
            return
        }
        val selected = workspace.snapshot().objects.firstOrNull { it.id == hit } ?: return
        selectObject(hit)
        handGrabPlanePoint = selected.pose.position
        handGrabPlaneNormal = pose.pose.orientation.rotate(Vec3.UNIT_Z).normalized()
        val ray = worldRayAt(wristViewX, wristViewY, pose) ?: return
        val intersection = RayPlaneIntersection.intersect(ray.first, ray.second, handGrabPlanePoint, handGrabPlaneNormal) ?: return
        handGrabbedObjectId = hit
        handGrabOffset = selected.pose.position - intersection
    }

    private fun placeObjectFromHand(
        pinchViewX: Float,
        pinchViewY: Float,
        wristViewX: Float,
        wristViewY: Float,
        handPose: TimedPose,
    ) {
        if (handPose.state != TrackingState.TRACKING || !handPose.positionValid || !handPose.orientationValid) return
        val ray = worldRayAt(pinchViewX, pinchViewY, handPose) ?: return
        val direction = ray.second.normalized()
        if (!direction.isFinite() || direction.norm() <= 1e-9) return
        val orientation = handPose.pose.orientation.normalized()
        // One map unit is a placement convenience, not an estimated metric hand depth.
        val objectPose = RigidPose(ray.first + direction, orientation)
        val placed = workspace.createObject(
            kind = objectMode,
            pose = objectPose,
            createdAtNs = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L),
        )
        if (placed == null) {
            Toast.makeText(this, "Could not place ${objectMode.name.lowercase()} from hand", Toast.LENGTH_SHORT).show()
            return
        }

        selectObject(placed.id)
        handGrabPlanePoint = objectPose.position
        handGrabPlaneNormal = orientation.rotate(Vec3.UNIT_Z).normalized()
        val wristRay = worldRayAt(wristViewX, wristViewY, handPose)
        val wristIntersection = wristRay?.let {
            RayPlaneIntersection.intersect(it.first, it.second, handGrabPlanePoint, handGrabPlaneNormal)
        }
        if (wristIntersection != null) {
            handGrabbedObjectId = placed.id
            handGrabOffset = objectPose.position - wristIntersection
        }
        refreshWorkspaceUi()
    }

    private fun moveHandGrab(viewX: Float, viewY: Float, pose: TimedPose) {
        val appId = handGrabbedAppId
        if (appId != null) {
            val ray = worldRayAt(viewX, viewY, pose) ?: return
            val intersection = RayPlaneIntersection.intersect(ray.first, ray.second, handGrabPlanePoint, handGrabPlaneNormal) ?: return
            val current = appRuntime.instance(appId)?.placement ?: run {
                releaseHandGrab()
                return
            }
            val result = appRuntime.moveInstance(appId, current.copy(position = intersection + handGrabOffset))
            if (result.accepted) syncSpatialApps()
            return
        }
        val id = handGrabbedObjectId ?: return
        val ray = worldRayAt(viewX, viewY, pose) ?: return
        val intersection = RayPlaneIntersection.intersect(ray.first, ray.second, handGrabPlanePoint, handGrabPlaneNormal) ?: return
        val current = workspace.snapshot().objects.firstOrNull { it.id == id } ?: run {
            releaseHandGrab()
            return
        }
        val updated = current.pose.copy(position = intersection + handGrabOffset)
        applyWorkspaceCommand(WorkspaceCommand.MoveObject(id, updated))
    }

    /** Cancels movement; tracking-loss callers can keep the same pinch gesture consumed until release. */
    private fun releaseHandGrab(resetPinchConsumption: Boolean = true) {
        handGrabbedObjectId = null
        handGrabbedAppId = null
        if (resetPinchConsumption) handPinchConsumed = false
        handGrabOffset = Vec3.ZERO
        handGrabPlanePoint = Vec3.ZERO
        handGrabPlaneNormal = Vec3.UNIT_Z
    }

    private fun handleSceneTouch(event: MotionEvent): Boolean {
        if (handGrabbedObjectId != null || handGrabbedAppId != null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                gestureMoved = false
                gestureHandled = false
                val appHit = glView.spatialRenderer.hitTestSpatialApp(event.x, event.y)
                if (appHit != null) {
                    touchAppGestureId = appHit.instanceId
                    touchAppGestureMoved = false
                    beginTouchAppGesture(appHit, event.x, event.y)
                    return true
                }
                clearTouchAppGesture()
                gestureStartHitId = glView.spatialRenderer.hitTestObject(event.x, event.y, dp(26).toDouble())
                gestureObjectId = if (interactionMode == InteractionMode.SELECT) gestureStartHitId else null
                gestureStartPose = null
                gestureStartScale = null
                if (gestureObjectId != null) {
                    beginObjectGesture(gestureObjectId!!, event.x, event.y)
                } else if (gestureStartHitId != null) {
                    selectObject(gestureStartHitId)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (touchAppGestureId != null && event.pointerCount >= 2) {
                    beginTouchAppPinch(event)
                } else if (event.pointerCount >= 2 && gestureObjectId != null) {
                    beginPinchGesture(event)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val appId = touchAppGestureId
                if (appId != null && event.pointerCount >= 2) {
                    updateTouchAppPinch(event, appId)
                    return true
                }
                if (appId != null) {
                    val movement = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                    if (movement > dp(7).toDouble()) touchAppGestureMoved = true
                    if (touchAppGestureMoved) moveSpatialAppWithPointer(appId, event.x, event.y)
                    return true
                }
                val id = gestureObjectId
                if (id != null && event.pointerCount >= 2) {
                    updatePinchGesture(event, id)
                    return true
                }
                if (id != null) {
                    val movement = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                    if (movement > dp(7).toDouble()) gestureMoved = true
                    if (gestureMoved) {
                        moveObjectWithPointer(id, event.x, event.y)
                        gestureHandled = true
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (touchAppGestureId != null) {
                    touchAppGestureMoved = true
                } else {
                    gestureMoved = true
                    gestureHandled = true
                    gestureObjectId = null
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (touchAppGestureId != null) {
                    val movement = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                    if (!touchAppGestureMoved && movement <= dp(18).toDouble()) {
                        activateSpatialAppAt(event.x, event.y, touchAppGestureId!!)
                    }
                    finishTouchAppGesture()
                    return true
                }
                val movement = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                if (!gestureHandled && movement <= dp(18).toDouble()) {
                    if (gestureStartHitId != null) {
                        selectObject(gestureStartHitId)
                    } else if (interactionMode == InteractionMode.PLACE) {
                        placeObjectAt(event.x, event.y)
                    } else {
                        selectObject(null)
                    }
                } else if (gestureStartHitId != null) {
                    refreshWorkspaceUi()
                }
                finishSceneGesture()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (touchAppGestureId != null) finishTouchAppGesture() else finishSceneGesture()
                return true
            }
            else -> return true
        }
    }

    private fun beginTouchAppGesture(hit: SpatialAppSurfaceHit, viewX: Float, viewY: Float) {
        val instance = appRuntime.instance(hit.instanceId) ?: return
        val placement = instance.placement ?: return
        selectSpatialApp(instance.instanceId)
        if (workspace.snapshot().selectedObjectId != null) selectObject(null)
        touchAppStartPose = placement
        touchAppStartWidth = instance.spec.surfaceWidthUnits
        touchAppStartHeight = instance.spec.surfaceHeightUnits
        touchAppPlanePoint = placement.position
        touchAppPlaneNormal = placement.orientation.rotate(Vec3.UNIT_Z).normalized()
        val ray = worldRayAt(viewX, viewY)
        val point = ray?.let {
            RayPlaneIntersection.intersect(it.first, it.second, touchAppPlanePoint, touchAppPlaneNormal)
        }
        touchAppGrabOffset = point?.let { placement.position - it } ?: Vec3.ZERO
        refreshWorkspaceUi()
    }

    private fun activateSpatialAppAt(viewX: Float, viewY: Float, expectedInstanceId: String) {
        val hit = glView.spatialRenderer.hitTestSpatialApp(viewX, viewY)
        if (hit == null || hit.instanceId != expectedInstanceId || hit.componentId == null) return
        selectSpatialApp(hit.instanceId)
        val result = appRuntime.dispatch(
            hit.instanceId,
            SpatialAppInputEvent.Activate(
                expectedComponentId = hit.componentId,
                normalizedX = hit.normalizedX,
                normalizedY = hit.normalizedY,
                source = SpatialInputSource.TOUCH,
            ),
        )
        if (!result.accepted && result.message != "Focus target did not match spatial hit test") {
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
        }
        syncSpatialApps()
        refreshWorkspaceUi()
    }

    private fun moveSpatialAppWithPointer(instanceId: String, viewX: Float, viewY: Float) {
        val startPose = touchAppStartPose ?: return
        val ray = worldRayAt(viewX, viewY) ?: return
        val intersection = RayPlaneIntersection.intersect(ray.first, ray.second, touchAppPlanePoint, touchAppPlaneNormal) ?: return
        val updated = startPose.copy(position = intersection + touchAppGrabOffset)
        val result = appRuntime.moveInstance(instanceId, updated)
        if (result.accepted) syncSpatialApps()
    }

    private fun beginTouchAppPinch(event: MotionEvent) {
        val id = touchAppGestureId ?: return
        val instance = appRuntime.instance(id) ?: return
        val distance = pointerDistance(event)
        if (distance <= 1.0) return
        touchAppPinchDistance = distance
        touchAppStartWidth = instance.spec.surfaceWidthUnits
        touchAppStartHeight = instance.spec.surfaceHeightUnits
        touchAppGestureMoved = true
    }

    private fun updateTouchAppPinch(event: MotionEvent, instanceId: String) {
        if (touchAppPinchDistance <= 1.0) return
        val ratio = (pointerDistance(event) / touchAppPinchDistance).coerceIn(0.2, 5.0)
        val result = appRuntime.resizeInstance(
            instanceId,
            (touchAppStartWidth * ratio).coerceIn(0.1, 5.0),
            (touchAppStartHeight * ratio).coerceIn(0.1, 5.0),
        )
        if (result.accepted) syncSpatialApps()
    }

    private fun finishTouchAppGesture() {
        clearTouchAppGesture()
        syncSpatialApps()
        refreshWorkspaceUi()
    }

    private fun clearTouchAppGesture() {
        touchAppGestureId = null
        touchAppGestureMoved = false
        touchAppStartPose = null
        touchAppStartWidth = 0.0
        touchAppStartHeight = 0.0
        touchAppPlanePoint = Vec3.ZERO
        touchAppPlaneNormal = Vec3.UNIT_Z
        touchAppGrabOffset = Vec3.ZERO
        touchAppPinchDistance = 0.0
    }

    private fun beginObjectGesture(objectId: String, viewX: Float, viewY: Float) {
        val selected = workspace.snapshot().objects.firstOrNull { it.id == objectId } ?: return
        selectObject(objectId)
        val sample = glView.spatialRenderer.currentPose() ?: return
        gestureStartPose = selected.pose
        gestureStartScale = selected.scale
        gesturePlanePoint = selected.pose.position
        gesturePlaneNormal = sample.pose.orientation.rotate(Vec3.UNIT_Z).normalized()
        val ray = worldRayAt(viewX, viewY)
        val hit = ray?.let {
            RayPlaneIntersection.intersect(it.first, it.second, gesturePlanePoint, gesturePlaneNormal)
        }
        gestureGrabOffset = hit?.let { selected.pose.position - it } ?: Vec3.ZERO
    }

    private fun moveObjectWithPointer(objectId: String, viewX: Float, viewY: Float) {
        val startPose = gestureStartPose ?: return
        val ray = worldRayAt(viewX, viewY) ?: return
        val point = RayPlaneIntersection.intersect(ray.first, ray.second, gesturePlanePoint, gesturePlaneNormal) ?: return
        val updated = startPose.copy(position = point + gestureGrabOffset)
        applyWorkspaceCommand(WorkspaceCommand.MoveObject(objectId, updated))
    }

    private fun worldRayAt(viewX: Float, viewY: Float): Pair<Vec3, Vec3>? {
        val sample = glView.spatialRenderer.currentPose()?.takeIf { it.positionValid && it.orientationValid } ?: return null
        return worldRayAt(viewX, viewY, sample)
    }

    private fun worldRayAt(viewX: Float, viewY: Float, sample: TimedPose): Pair<Vec3, Vec3>? {
        val info = cameraInfo ?: return null
        if (!sample.positionValid || !sample.orientationValid) return null
        val pixel = glView.spatialRenderer.imagePixelForView(viewX, viewY) ?: return null
        val direction = sample.pose.orientation.rotate(info.intrinsics.rayForPixel(pixel)).normalized()
        if (!direction.isFinite() || direction.norm() <= 1e-9) return null
        return sample.pose.position to direction
    }

    private fun beginPinchGesture(event: MotionEvent) {
        val id = gestureObjectId ?: return
        val current = workspace.snapshot().objects.firstOrNull { it.id == id } ?: return
        val distance = pointerDistance(event)
        if (distance <= 1.0) return
        gesturePinchDistance = distance
        gesturePinchAngle = pointerAngle(event)
        gestureStartScale = current.scale
        gestureStartPose = current.pose
        gestureRotationAxis = (glView.spatialRenderer.currentPose()?.pose?.orientation ?: current.pose.orientation)
            .rotate(Vec3.UNIT_Z).normalized()
        gestureMoved = true
        gestureHandled = true
    }

    private fun updatePinchGesture(event: MotionEvent, objectId: String) {
        val startScale = gestureStartScale ?: return
        val startPose = gestureStartPose ?: return
        if (gesturePinchDistance <= 1.0) return
        val current = workspace.snapshot().objects.firstOrNull { it.id == objectId } ?: return
        val ratio = (pointerDistance(event) / gesturePinchDistance).coerceIn(0.2, 5.0)
        val scale = Vec3(
            (startScale.x * ratio).coerceIn(0.05, 20.0),
            (startScale.y * ratio).coerceIn(0.05, 20.0),
            (startScale.z * ratio).coerceIn(0.05, 20.0),
        )
        val deltaAngle = normalizeRadians(pointerAngle(event) - gesturePinchAngle)
        val turn = Quaternion.fromAxisAngle(gestureRotationAxis, deltaAngle)
        val pose = RigidPose(current.pose.position, (turn * startPose.orientation).normalized())
        applyWorkspaceCommand(WorkspaceCommand.ResizeObject(objectId, scale))
        applyWorkspaceCommand(WorkspaceCommand.MoveObject(objectId, pose))
    }

    private fun pointerDistance(event: MotionEvent): Double = hypot(
        (event.getX(1) - event.getX(0)).toDouble(),
        (event.getY(1) - event.getY(0)).toDouble(),
    )

    private fun pointerAngle(event: MotionEvent): Double = atan2(
        (event.getY(1) - event.getY(0)).toDouble(),
        (event.getX(1) - event.getX(0)).toDouble(),
    )

    private fun normalizeRadians(value: Double): Double {
        var angle = value
        while (angle > PI) angle -= 2.0 * PI
        while (angle < -PI) angle += 2.0 * PI
        return angle
    }

    private fun finishSceneGesture() {
        gestureObjectId = null
        gestureStartHitId = null
        gestureStartPose = null
        gestureStartScale = null
        gesturePinchDistance = 0.0
        gestureMoved = false
        gestureHandled = false
        refreshWorkspaceUi()
    }

    private fun placeObjectAt(viewX: Float, viewY: Float) {
        val info = cameraInfo
        val sample = glView.spatialRenderer.currentPose()
        val trackerState = trackerDiagnostics?.status?.state
        if (info == null || sample == null || !sample.positionValid || !sample.orientationValid ||
            trackerState != TrackingState.TRACKING
        ) {
            Toast.makeText(this, "Wait for camera tracking to reach TRACKING before placing objects", Toast.LENGTH_SHORT).show()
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
            selectedObjectId = placed.id
            refreshWorkspaceUi()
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
        cameraEngine.open(
            texture,
            width,
            height,
            glView.displayRotationDegrees(),
            lensFacing = requestedCameraFacing,
        )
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
            "${it.cameraId} ${it.lensFacing.name.lowercase(Locale.ROOT)} ${it.outputSize.width}×${it.outputSize.height} · ${it.hardwareLevel} · $focus · f $focalLength · lens ${it.distortionCorrectionMode} · ${it.timestampDomain.name}"
        } ?: "not configured"
        val fpsRange = camera?.targetFpsRange ?: "—"
        val processing = tracker.processingMs?.let { format("%.1f ms", it) } ?: "—"
        val cpu = cpuPercent?.let { format("%.0f%%", it) } ?: "measuring…"
        val heap = heapUsedMb?.let { format("%.0f MB", it) } ?: "measuring…"
        val thermal = thermalStatus()
        val cameraFps = if (tracker.cameraFps > 0.0) format("%.1f", tracker.cameraFps) else "—"
        val trackingFps = if (tracker.trackingFps > 0.0) format("%.1f", tracker.trackingFps) else "—"
        val renderFps = if (glView.spatialRenderer.renderFps > 0.0) format("%.1f", glView.spatialRenderer.renderFps) else "—"
        val hand = handProvider.diagnostics()
        val handResultStale = lastHandResultElapsedMs > 0L &&
            now - lastHandResultElapsedMs > MAX_HAND_RESULT_AGE_MS
        if (handResultStale && !handStaleCleanupDone) {
            handStaleCleanupDone = true
            handPinchGate.reset()
            releaseHandGrab(resetPinchConsumption = false)
            handOverlay.clear()
        }
        val handState = if (handResultStale) "STALE" else hand.state
        val handAge = if (lastHandResultElapsedMs > 0L) {
            "${(now - lastHandResultElapsedMs).coerceAtLeast(0L)} ms"
        } else {
            "—"
        }
        val handError = hand.error?.let { " · ${it.take(72)}" }.orEmpty()
        val errorLine = cameraError?.let { "\nCamera error: $it" }.orEmpty()
        val nativeLine = if (!tracker.openCvReady) "\nOpenCV native runtime: unavailable" else ""
        val appStoreLine = appRuntime.storageDiagnostic?.let { "\nApp runtime: $it" }.orEmpty()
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
            append("\nHand ").append(handState).append(" · ").append(hand.delegate)
                .append(" · result ").append(if (hand.resultFps > 0.0) format("%.1f Hz", hand.resultFps) else "—")
                .append(" · infer/callback ").append(hand.detectorLatencyMs?.let { format("%.1f ms", it) } ?: "—")
                .append(" · frame→result ").append(hand.frameToResultMs?.let { format("%.1f ms", it) } ?: "—")
                .append(" · age ").append(handAge).append(" · dropped ").append(hand.droppedFrames).append(handError)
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
            append(nativeLine).append(errorLine).append(appStoreLine)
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
        private const val MIN_INTERACTION_CONFIDENCE = 0.30
        private const val MAX_HAND_RESULT_AGE_MS = 750L
        private const val MAX_HAND_INPUT_DIMENSION = 320
    }
}
