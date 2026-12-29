package dev.tip.spatial

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
import dev.tip.core.workspace.PanelContent
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import dev.tip.spatial.camera.Camera2Engine
import dev.tip.core.camera.CameraFacing
import dev.tip.core.agent.RuleBasedSpatialModelProvider
import dev.tip.core.agent.SpatialAction
import dev.tip.core.agent.SpatialAgent
import dev.tip.core.agent.SpatialAgentApproval
import dev.tip.core.agent.SpatialAgentCancellation
import dev.tip.core.agent.SpatialAgentCancellationToken
import dev.tip.core.agent.SpatialAgentConfig
import dev.tip.core.agent.SpatialAgentMemory
import dev.tip.core.agent.SpatialAgentObservation
import dev.tip.core.agent.SpatialAgentRunResult
import dev.tip.core.agent.SpatialAgentRunStatus
import dev.tip.core.agent.SpatialModelProvider
import dev.tip.spatial.agent.OpenAiCompatibleSpatialModelProvider
import dev.tip.spatial.agent.SharedPreferencesSpatialAgentMemory
import dev.tip.spatial.agent.SpatialAgentSettingsStore
import dev.tip.spatial.camera.CameraHandFrame
import dev.tip.spatial.camera.CameraRuntimeInfo
import dev.tip.spatial.camera.GrayCameraFrame
import dev.tip.core.voice.VoiceCommand
import dev.tip.core.voice.VoiceCommandRouter
import dev.tip.spatial.render.HandOverlayView
import dev.tip.spatial.render.SpatialGlView
import dev.tip.spatial.voice.TipVoiceBus
import dev.tip.spatial.voice.TipVoiceSettings
import dev.tip.spatial.voice.TipWakeWordService
import dev.tip.spatial.virtual.CalculatorPanelView
import dev.tip.spatial.virtual.YoutubePanelView
import dev.tip.spatial.sensors.MotionSensorEngine
import dev.tip.spatial.tracking.MediaPipeHandTrackingProvider
import dev.tip.spatial.tracking.TrackerDiagnostics
import dev.tip.spatial.tracking.TrackingCoordinator
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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
    private lateinit var poseHistory: PoseHistory
    private lateinit var trackingCoordinator: TrackingCoordinator
    private lateinit var spatialAgentSettingsStore: SpatialAgentSettingsStore
    private lateinit var spatialAgentMemory: SpatialAgentMemory

    private val agentWorker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "TIP-Spatial-Agent") }
    @Volatile private var activeAgentCancellation: SpatialAgentCancellationToken? = null
    private var agentConsoleDialog: AlertDialog? = null
    private var agentTaskEditText: EditText? = null
    private var agentOutputText: TextView? = null
    private var agentRunButton: Button? = null
    private var agentCancelButton: Button? = null
    private var voiceInputConsentGranted = false
    private var speechOutputEnabled = false
    private var speechOutputGeneration = 0L
    private var textToSpeech: TextToSpeech? = null
    private var speechOutputReady = false
    private var pendingSpeechText: String? = null
    private var speechOutputButton: Button? = null
    private var statusPill: TextView? = null
    private var micOrbButton: Button? = null
    private var panelLayer: FrameLayout? = null
    private var activePanelView: View? = null
    private var activePanelObjectId: String? = null
    private var activePanelSource: String? = null
    private var activeYoutubeView: YoutubePanelView? = null
    private var hiddenPanelObjectId: String? = null
    private var wakeToggleButton: Button? = null
    private var diagnosticsVisible = false
    private var speakNextAgentResult = false
    private var panelTickRunning = false
    private var pendingMicAction: (() -> Unit)? = null
    private var pendingMicWantsNotifications = false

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
    @Volatile private var lastCameraFrameArrivalElapsedNs = 0L
    @Volatile private var lastTrackerUpdateElapsedNs = 0L
    @Volatile private var lastRenderedMapPoints: List<dev.tip.core.math.Vec3>? = null
    @Volatile private var surfaceTexture: android.graphics.SurfaceTexture? = null
    @Volatile private var isResumed = false
    @Volatile private var openingCamera = false
    @Volatile private var objectMode = SpatialObjectKind.CUBE
    @Volatile private var lastHandResultElapsedMs = 0L
    @Volatile private var lastHandDiagnosticsUiElapsedMs = 0L
    private var interactionMode = InteractionMode.PLACE
    private var selectedObjectId: String? = null
    private var selectedText: TextView? = null
    private var cameraSwitchButton: Button? = null
    private var requestedCameraFacing = CameraFacing.BACK
    private val handPinchGate = PinchGestureGate()
    private var handGrabbedObjectId: String? = null
    private var handGrabPlanePoint = Vec3.ZERO
    private var handGrabPlaneNormal = Vec3.UNIT_Z
    private var handGrabOffset = Vec3.ZERO

    private val handFrameListener = HandTrackingListener { frame ->
        val receivedAt = SystemClock.elapsedRealtime()
        runOnUiThread {
            if (isResumed) handleHandFrame(frame, receivedAt)
        }
    }

    private val tipVoiceBusListener = object : TipVoiceBus.Listener {
        override fun onCommand(command: String) {
            runOnUiThread { if (isResumed) handleVoiceTranscript(command) }
        }

        override fun onPartial(text: String) {
            runOnUiThread { setMicOrbLabel(text.take(18)) }
        }

        override fun onError(message: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                refreshMicOrbLabel()
            }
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

    /** Keeps the anchored virtual-screen overlay glued to its GL panel while it is shown. */
    private val panelTick = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || activePanelView == null) {
                panelTickRunning = false
                return
            }
            updateVirtualPanelTransform()
            mainHandler.postDelayed(this, 100L)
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
        spatialAgentSettingsStore = SpatialAgentSettingsStore(this)
        spatialAgentMemory = SharedPreferencesSpatialAgentMemory(this)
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
            lastTrackerUpdateElapsedNs = SystemClock.elapsedRealtimeNanos()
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
        handProvider.start(handFrameListener)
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
        activeAgentCancellation?.cancel()
        textToSpeech?.stop()
        pendingSpeechText = null
        handProvider.stop()
        releaseHandGrab()
        handPinchGate.reset()
        lastHandResultElapsedMs = 0L
        lastCameraFrameArrivalElapsedNs = 0L
        handOverlay.clear()
        cameraEngine.close()
        sensorEngine.stop()
        trackingCoordinator.disconnectCamera()
        lastTrackerUpdateElapsedNs = 0L
        refreshWorkspaceUi()
        cameraInfo = null
        glView.spatialRenderer.setCameraInfo(null)
        handOverlay.setCameraInfo(null)
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshDiagnostics)
        mainHandler.removeCallbacks(panelTick)
        if (TipVoiceBus.listener === tipVoiceBusListener) TipVoiceBus.listener = null
        activeYoutubeView?.destroyView()
        activeYoutubeView = null
        activePanelView = null
        activeAgentCancellation?.cancel()
        agentWorker.shutdownNow()
        speechOutputEnabled = false
        speechOutputGeneration++
        pendingSpeechText = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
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
        handProvider.start(handFrameListener)
        updateCameraSwitchButton()
        refreshWorkspaceUi()
        refreshDiagnosticsText()
    }

    override fun onGrayFrame(frame: GrayCameraFrame) {
        if (isResumed) {
            lastCameraFrameArrivalElapsedNs = frame.arrivalElapsedRealtimeNs
            trackingCoordinator.onFrame(frame)
        }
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
        if (requestCode == MIC_PERMISSION_REQUEST) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted) {
                onMicPermissionReady()
            } else {
                pendingMicAction = null
                pendingMicWantsNotifications = false
                Toast.makeText(this, "Microphone permission denied — voice input is unavailable", Toast.LENGTH_LONG).show()
                refreshMicOrbLabel()
            }
            return
        }
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            // Optional permission: only affects whether the wake-service controls are shown.
            onMicPermissionReady(force = true)
            return
        }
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

        // Layer for anchored virtual-screen content views (calculator / YouTube panels).
        panelLayer = FrameLayout(this).apply { isClickable = false }
        root.addView(panelLayer, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)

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
        diagnosticsParams.setMargins(dp(10), dp(52), dp(10), dp(8))
        diagnosticsText.visibility = View.GONE
        root.addView(diagnosticsText, diagnosticsParams)

        // Minimal tracking status pill; tapping toggles the full diagnostics block.
        statusPill = TextView(this).apply {
            text = "● STARTING"
            textSize = 11f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(0xCC12171D.toInt())
                setStroke(dp(1), 0xFF3E7C8C.toInt())
            }
            setOnClickListener {
                diagnosticsVisible = !diagnosticsVisible
                diagnosticsText.visibility = if (diagnosticsVisible) View.VISIBLE else View.GONE
            }
        }
        val pillParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        pillParams.setMargins(0, dp(10), 0, 0)
        root.addView(statusPill, pillParams)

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

        // One primary row only; everything else lives in the More sheet (showMoreSheet),
        // and most manipulation can be done hands-free by voice.
        val primaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        primaryRow.addView(actionButton("Cube +") { setObjectMode(SpatialObjectKind.CUBE) }, weightParams())
        primaryRow.addView(actionButton("Panel +") { setObjectMode(SpatialObjectKind.PANEL) }, weightParams())
        primaryRow.addView(actionButton("Move") { setInteractionMode(InteractionMode.SELECT) }, weightParams())
        primaryRow.addView(actionButton("Ask TIP") { showSpatialAgentConsole() }, weightParams())
        primaryRow.addView(actionButton("More") { showMoreSheet() }, weightParams())
        toolbar.addView(primaryRow, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        // Mic orb: tap-to-talk entry point (also works when wake mode is off).
        micOrbButton = Button(this).apply {
            text = "TALK"
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xE61F7A6D.toInt())
                setStroke(dp(2), 0xFFBFEFE6.toInt())
            }
            setOnClickListener { onMicOrbTapped() }
        }
        val orbParams = FrameLayout.LayoutParams(dp(84), dp(84), Gravity.BOTTOM or Gravity.END)
        orbParams.setMargins(0, 0, dp(18), dp(150))
        root.addView(micOrbButton, orbParams)
        refreshWorkspaceUi()
        val toolbarParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        toolbarParams.setMargins(dp(10), dp(8), dp(10), dp(10))
        root.addView(toolbar, toolbarParams)

        setContentView(root)
    }

    // --------------------------------------------------------------------------------------------
    // Voice navigation (wake word + tap-to-talk) and the More sheet.
    // --------------------------------------------------------------------------------------------

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    private fun withMicPermission(wantsNotifications: Boolean, action: () -> Unit) {
        pendingMicAction = action
        pendingMicWantsNotifications = wantsNotifications
        if (hasMicPermission()) {
            onMicPermissionReady()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_PERMISSION_REQUEST)
        }
    }

    private fun onMicPermissionReady(force: Boolean = false) {
        if (!force && pendingMicWantsNotifications && needsNotificationPermission()) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
            return
        }
        val action = pendingMicAction
        pendingMicAction = null
        pendingMicWantsNotifications = false
        action?.invoke()
    }

    private fun onMicOrbTapped() {
        if (!voiceInputConsentGranted) {
            showVoiceConsentDialog { onMicOrbTapped() }
            return
        }
        withMicPermission(wantsNotifications = false) {
            if (SpeechRecognizer.isRecognitionAvailable(this)) {
                setMicOrbLabel("LISTENING")
                TipWakeWordService.talk(this)
            } else {
                launchVoiceRecognition()
            }
        }
    }

    private fun showVoiceConsentDialog(onAgree: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Voice input")
            .setMessage("TIP uses Android's speech recognizer in-process. Depending on this device, recognition may process audio over the network; TIP itself makes and stores no recording. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ ->
                voiceInputConsentGranted = true
                onAgree()
            }
            .show()
    }

    private fun enableWakeMode() {
        if (!TipVoiceSettings.hasContinuousListeningConsent(this)) {
            AlertDialog.Builder(this)
                .setTitle("Always-on listening")
                .setMessage("\"Hey TIP\" keeps the microphone recognizer looping in a foreground service so TIP can hear the wake phrase in the background. Depending on this device, recognition may process audio over the network; TIP itself makes and stores no recording. A notification with Stop stays visible while listening is on, and battery/network use will increase. Turn this on?")
                .setNegativeButton("Cancel") { _, _ -> updateWakeToggleButton() }
                .setPositiveButton("Turn on") { _, _ ->
                    TipVoiceSettings.setContinuousListeningConsent(this, true)
                    enableWakeMode()
                }
                .show()
            return
        }
        withMicPermission(wantsNotifications = true) {
            TipVoiceSettings.setWakeEnabled(this, true)
            TipWakeWordService.startWake(this)
            refreshMicOrbLabel()
            updateWakeToggleButton()
            Toast.makeText(this, "Say \"Hey TIP\" followed by a command", Toast.LENGTH_LONG).show()
        }
    }

    private fun disableWakeMode() {
        TipVoiceSettings.setWakeEnabled(this, false)
        TipWakeWordService.stop(this)
        refreshMicOrbLabel()
        updateWakeToggleButton()
    }

    private fun updateWakeToggleButton() {
        val enabled = TipVoiceSettings.isWakeEnabled(this) && hasMicPermission()
        wakeToggleButton?.text = if (enabled) "\"Hey TIP\" wake word: on" else "\"Hey TIP\" wake word: off"
    }

    private fun setMicOrbLabel(text: String) {
        micOrbButton?.text = text
    }

    private fun refreshMicOrbLabel() {
        val orb = micOrbButton ?: return
        orb.text = if (TipVoiceSettings.isWakeEnabled(this) && hasMicPermission()) "HEY TIP" else "TALK"
    }

    /** Entry point for every recognized command (tap-orb, wake word, or service launch). */
    private fun handleVoiceTranscript(command: String) {
        if (isFinishing || isDestroyed) return
        when (val routed = VoiceCommandRouter.route(command, wakeRequired = false)) {
            VoiceCommand.WakeOnly -> setMicOrbLabel("SPEAK…")
            VoiceCommand.NotForTip -> Unit
            VoiceCommand.OpenVirtualCalculator -> submitVoiceTask("open virtual calculator")
            is VoiceCommand.PlayOnVirtualScreen -> submitVoiceTask(
                if (routed.query == null) "open youtube on virtual screen" else "play youtube ${routed.query}",
            )
            is VoiceCommand.VirtualScreenQuestion -> submitVoiceTask(routed.task)
            is VoiceCommand.SpatialTask -> submitVoiceTask(routed.task)
        }
    }

    private fun submitVoiceTask(task: String) {
        val clean = task.trim()
        if (clean.isEmpty()) return
        if (activeAgentCancellation != null) {
            Toast.makeText(this, "TIP is busy with the previous task", Toast.LENGTH_SHORT).show()
            return
        }
        speakNextAgentResult = true
        setMicOrbLabel("WORKING")
        if (agentConsoleDialog?.isShowing == true) {
            agentTaskEditText?.setText(clean)
            agentTaskEditText?.setSelection(clean.length)
        }
        runSpatialAgent(clean)
    }

    private fun showMoreSheet() {
        if (agentConsoleDialog?.isShowing == true) return
        var dialog: AlertDialog? = null
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        fun sheetButton(label: String, dismiss: Boolean = true, action: () -> Unit): Button =
            Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 14f
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener {
                    if (dismiss) dialog?.dismiss()
                    action()
                }
            }.also { button ->
                panel.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(0, dp(3), 0, dp(3))
                })
            }

        val cameraButton = sheetButton("Camera · tap to switch", dismiss = false) { switchCameraFacing() }
        cameraSwitchButton = cameraButton
        updateCameraSwitchButton()

        val wakeButton = sheetButton("\"Hey TIP\" wake word: off", dismiss = false) {
            if (TipVoiceSettings.isWakeEnabled(this@MainActivity)) disableWakeMode() else enableWakeMode()
        }
        wakeToggleButton = wakeButton
        updateWakeToggleButton()

        val speechButton = sheetButton(if (speechOutputEnabled) "Voice replies: on" else "Voice replies: off", dismiss = false) {
            toggleSpeechOutput()
        }
        speechOutputButton = speechButton

        sheetButton("Diagnostics: tap to show / hide", dismiss = false) {
            diagnosticsVisible = !diagnosticsVisible
            diagnosticsText.visibility = if (diagnosticsVisible) View.VISIBLE else View.GONE
        }

        panel.addView(TextView(this).apply {
            text = "Selected object"
            textSize = 12f
            setTextColor(0xFF5A6B75.toInt())
            setPadding(0, dp(12), 0, dp(2))
        })
        val objectRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        objectRow.addView(actionButton("Smaller") { resizeSelectedObject(0.85) }, weightParams())
        objectRow.addView(actionButton("Larger") { resizeSelectedObject(1.18) }, weightParams())
        objectRow.addView(actionButton("Rotate −") { rotateSelectedObject(-15.0) }, weightParams())
        objectRow.addView(actionButton("Rotate +") { rotateSelectedObject(15.0) }, weightParams())
        objectRow.addView(actionButton("Delete") { deleteSelectedObject() }, weightParams())
        panel.addView(objectRow)

        sheetButton("Hide / show virtual screen") {
            val selected = workspace.snapshot().objects.firstOrNull {
                it.id == workspace.snapshot().selectedObjectId && it.kind == SpatialObjectKind.VIRTUAL_SCREEN
            }
            if (selected == null) {
                Toast.makeText(this@MainActivity, "Select a virtual screen first", Toast.LENGTH_SHORT).show()
            } else {
                hiddenPanelObjectId = if (hiddenPanelObjectId == selected.id) null else selected.id
                refreshVirtualPanel()
            }
        }
        sheetButton("Clear workspace") { clearWorkspace() }
        sheetButton("Reinitialize tracking") { reinitializeTracking() }
        sheetButton("Provider & privacy") { showSpatialAgentSettings() }

        dialog = AlertDialog.Builder(this)
            .setTitle("More")
            .setView(ScrollView(this).apply { addView(panel) })
            .create()
        dialog.setOnDismissListener {
            if (cameraSwitchButton === cameraButton) cameraSwitchButton = null
            if (wakeToggleButton === wakeButton) wakeToggleButton = null
            if (speechOutputButton === speechButton) speechOutputButton = null
        }
        dialog.show()
    }

    // --------------------------------------------------------------------------------------------
    // Virtual-screen overlay host: anchors calculator / YouTube views over their GL panels.
    // --------------------------------------------------------------------------------------------

    private fun refreshVirtualPanel() {
        val layer = panelLayer ?: return
        if (!::workspace.isInitialized) return
        val snapshot = workspace.snapshot()
        val selected = snapshot.objects.firstOrNull { it.id == snapshot.selectedObjectId }
        val panel = selected?.takeIf {
            it.kind == SpatialObjectKind.VIRTUAL_SCREEN && it.panelContent != null && it.id != hiddenPanelObjectId
        }
        if (panel == null) {
            hideVirtualPanelView()
            return
        }
        val content = panel.panelContent ?: return
        if (activePanelObjectId != panel.id || activePanelView == null) {
            hideVirtualPanelView()
            val view: View = when (content) {
                PanelContent.CALCULATOR -> CalculatorPanelView(this) { closeVirtualPanel(panel.id) }
                PanelContent.YOUTUBE -> YoutubePanelView(this) { closeVirtualPanel(panel.id) }
                    .also { activeYoutubeView = it }
            }
            activePanelView = view
            activePanelObjectId = panel.id
            activePanelSource = panel.panelSource
            layer.addView(view, FrameLayout.LayoutParams(dp(560), dp(360)))
            view.measure(
                View.MeasureSpec.makeMeasureSpec(dp(560), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(360), View.MeasureSpec.EXACTLY),
            )
        }
        if (content == PanelContent.YOUTUBE) {
            activeYoutubeView?.loadSource(panel.panelSource)
            activePanelSource = panel.panelSource
        }
        updateVirtualPanelTransform()
        startPanelTick()
    }

    private fun closeVirtualPanel(objectId: String) {
        if (hiddenPanelObjectId == objectId) hiddenPanelObjectId = null
        if (applyWorkspaceCommand(WorkspaceCommand.DeleteObject(objectId))) {
            refreshWorkspaceUi()
        }
    }

    private fun hideVirtualPanelView() {
        val view = activePanelView ?: return
        panelLayer?.removeView(view)
        activeYoutubeView?.destroyView()
        activeYoutubeView = null
        activePanelView = null
        activePanelObjectId = null
        activePanelSource = null
    }

    private fun startPanelTick() {
        if (panelTickRunning) return
        panelTickRunning = true
        mainHandler.post(panelTick)
    }

    private fun updateVirtualPanelTransform() {
        val view = activePanelView ?: return
        val objectId = activePanelObjectId ?: return
        val poseState = glView.spatialRenderer.currentPose()?.state
        val corners = if (poseState == TrackingState.TRACKING) {
            glView.spatialRenderer.projectObjectCorners(objectId)
        } else {
            null
        }
        if (corners == null || corners.size < 4) {
            if (view.visibility == View.VISIBLE) {
                view.visibility = View.INVISIBLE
                activeYoutubeView?.pausePlayback()
            }
            return
        }
        val topLeft = corners[0]
        val topRight = corners[1]
        val bottomRight = corners[2]
        val bottomLeft = corners[3]
        val width = (hypot(topRight.x - topLeft.x, topRight.y - topLeft.y) +
            hypot(bottomRight.x - bottomLeft.x, bottomRight.y - bottomLeft.y)) * 0.5
        val height = (hypot(bottomLeft.x - topLeft.x, bottomLeft.y - topLeft.y) +
            hypot(bottomRight.x - topRight.x, bottomRight.y - topRight.y)) * 0.5
        if (width < 120.0 || height < 80.0) {
            if (view.visibility == View.VISIBLE) {
                view.visibility = View.INVISIBLE
                activeYoutubeView?.pausePlayback()
            }
            return
        }
        val baseWidth = view.layoutParams?.width?.takeIf { it > 0 } ?: dp(560)
        val baseHeight = view.layoutParams?.height?.takeIf { it > 0 } ?: dp(360)
        val centerX = (topLeft.x + topRight.x + bottomRight.x + bottomLeft.x) * 0.25
        val centerY = (topLeft.y + topRight.y + bottomRight.y + bottomLeft.y) * 0.25
        val angleDegrees = atan2(topRight.y - topLeft.y, topRight.x - topLeft.x) * 180.0 / PI
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
            activeYoutubeView?.resumePlayback()
        }
        view.translationX = (centerX - baseWidth * 0.5).toFloat()
        view.translationY = (centerY - baseHeight * 0.5).toFloat()
        view.rotation = angleDegrees.toFloat()
        view.scaleX = (width / baseWidth).toFloat().coerceIn(0.25f, 3f)
        view.scaleY = (height / baseHeight).toFloat().coerceIn(0.25f, 3f)
    }

    private fun showSpatialAgentConsole() {
        if (agentConsoleDialog?.isShowing == true) return
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "Spatial agent"
            textSize = 20f
            setTextColor(0xFF18232A.toInt())
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            text = "Provider & privacy"
            isAllCaps = false
            setOnClickListener { showSpatialAgentSettings() }
        })
        panel.addView(header)
        panel.addView(TextView(this).apply {
            text = "Ask TIP to place or manipulate this session's virtual objects, or open a virtual calculator / YouTube screen. Placement uses the current tracked camera pose and arbitrary map units."
            textSize = 12f
            setTextColor(0xFF48565F.toInt())
            setPadding(0, dp(4), 0, dp(6))
        })

        val outputScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(0xFFF1F4F5.toInt())
        }
        val outputLabel = TextView(this).apply {
            text = "Local spatial assistant is ready. Try: ‘Place a cube’, ‘Open a virtual calculator’, ‘Play lo-fi beats on YouTube’, or ‘List objects’. Or just say “Hey TIP” followed by a command."
            textSize = 13f
            setTextColor(0xFF162027.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setTextIsSelectable(true)
        }
        agentOutputText = outputLabel
        outputScroll.addView(outputLabel, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        panel.addView(outputScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val taskInput = EditText(this).apply {
            hint = "Type a task — or tap Voice input and speak…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 3
            showSoftInputOnFocus = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        agentTaskEditText = taskInput
        panel.addView(taskInput, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        // The system keyboard is used now; voice input covers hands-free entry.

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        controls.addView(Button(this).apply {
            text = "Voice input"
            isAllCaps = false
            setOnClickListener { requestVoiceInput() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        val speechButton = Button(this).apply {
            text = if (speechOutputEnabled) "Voice replies: on" else "Voice replies: off"
            isAllCaps = false
            setOnClickListener { toggleSpeechOutput() }
        }
        speechOutputButton = speechButton
        controls.addView(speechButton, LinearLayout.LayoutParams(0, dp(44), 1.2f))
        val runButton = Button(this).apply {
            text = "Run task"
            isAllCaps = false
            setOnClickListener { runSpatialAgent(agentTaskEditText?.text?.toString().orEmpty()) }
        }
        agentRunButton = runButton
        controls.addView(runButton, LinearLayout.LayoutParams(0, dp(44), 1.2f))
        val stopButton = Button(this).apply {
            text = "Stop"
            isAllCaps = false
            isEnabled = false
            setOnClickListener { cancelSpatialAgent() }
        }
        agentCancelButton = stopButton
        controls.addView(stopButton, LinearLayout.LayoutParams(0, dp(44), 0.8f))
        panel.addView(controls)

        val dialog = AlertDialog.Builder(this)
            .setView(panel)
            .create()
        agentConsoleDialog = dialog
        dialog.setOnDismissListener {
            activeAgentCancellation?.cancel()
            agentConsoleDialog = null
            agentTaskEditText = null
            agentOutputText = null
            agentRunButton = null
            agentCancelButton = null
            speechOutputButton = null
        }
        dialog.setOnShowListener {
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.96).toInt(),
                (resources.displayMetrics.heightPixels * 0.90).toInt(),
            )
            agentTaskEditText?.requestFocus()
        }
        dialog.show()
    }


    private fun showSpatialAgentSettings() {
        val current = spatialAgentSettingsStore.load()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(4))
        }
        val remoteProvider = CheckBox(this).apply {
            text = "Use a configured remote HTTPS model (default: local assistant)"
            isChecked = current.useRemoteProvider
        }
        content.addView(remoteProvider)
        val endpoint = EditText(this).apply {
            hint = "https://provider.example/v1/chat/completions"
            setText(current.endpoint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        content.addView(endpoint)
        val model = EditText(this).apply {
            hint = "Model name"
            setText(current.model)
            setSingleLine(true)
        }
        content.addView(model)
        val apiKey = EditText(this).apply {
            hint = if (current.apiKey.isNullOrBlank()) "Optional provider API key" else "API key stored encrypted · blank keeps it"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        content.addView(apiKey)
        val clearKey = CheckBox(this).apply { text = "Remove stored API key" }
        content.addView(clearKey)
        val privacyText = TextView(this).apply {
            text = "Remote-data consent (off by default): when enabled, TIP sends the task and recent action history; object IDs/names and map-space poses/scales; tracking confidence/state and coarse hand-tracking status; a camera pose only when recent; and local memory notes to this configured endpoint. Camera frames/video, raw sensor streams, and raw hand landmarks are never sent. The provider may retain submitted text; review its policy. HTTPS is required; credentials are encrypted at rest with Android Keystore and never shown in diagnostics."
            textSize = 12f
            setTextColor(0xFF39474F.toInt())
            setPadding(0, dp(8), 0, dp(4))
        }
        content.addView(privacyText)
        val consent = CheckBox(this).apply {
            text = "I explicitly allow this provider to receive spatial workspace context"
            isChecked = current.allowRemoteSpatialContext
        }
        endpoint.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) {
                if (value?.toString()?.trim() != current.endpoint.trim()) consent.isChecked = false
            }
            override fun afterTextChanged(value: Editable?) = Unit
        })
        content.addView(consent)
        val scroll = ScrollView(this).apply { addView(content) }
        AlertDialog.Builder(this)
            .setTitle("Spatial model and privacy")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                try {
                    spatialAgentSettingsStore.save(
                        useRemoteProvider = remoteProvider.isChecked,
                        endpoint = endpoint.text.toString(),
                        model = model.text.toString(),
                        newApiKey = apiKey.text.toString().takeIf { it.isNotBlank() },
                        allowRemoteSpatialContext = consent.isChecked,
                        clearApiKey = clearKey.isChecked,
                    )
                    Toast.makeText(this, "Spatial-agent settings saved on this device", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) {
                    Toast.makeText(this, "Could not save settings: ${error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun runSpatialAgent(task: String) {
        val cleanTask = task.trim()
        if (cleanTask.isBlank()) {
            Toast.makeText(this, "Type a spatial task first", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeAgentCancellation != null) {
            Toast.makeText(this, "A spatial-agent task is already running", Toast.LENGTH_SHORT).show()
            return
        }
        val settings = spatialAgentSettingsStore.load()
        val provider: SpatialModelProvider = try {
            if (settings.useRemoteProvider) {
                OpenAiCompatibleSpatialModelProvider(
                    endpoint = settings.endpoint,
                    model = settings.model,
                    apiKey = settings.apiKey,
                    remoteSpatialContextConsent = settings.allowRemoteSpatialContext,
                )
            } else {
                RuleBasedSpatialModelProvider()
            }
        } catch (_: Exception) {
            appendSpatialAgentOutput("Provider settings are invalid. Open Provider & privacy to review the HTTPS endpoint and model name.")
            return
        }
        val cancellation = SpatialAgentCancellationToken()
        activeAgentCancellation = cancellation
        agentRunButton?.isEnabled = false
        agentCancelButton?.isEnabled = true
        appendSpatialAgentOutput("Task: $cleanTask\nProvider: ${provider.displayName}\n")
        val agent = SpatialAgent(
            provider = provider,
            workspace = workspace,
            observe = {
                val diagnostics = trackerDiagnostics ?: trackingCoordinator.currentDiagnostics()
                val status = diagnostics.status
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val lastFrameNs = lastCameraFrameArrivalElapsedNs
                val frameAgeNs = nowNs - lastFrameNs
                val cameraFrameFresh = lastFrameNs > 0L && frameAgeNs in 0L..MAX_AGENT_SPATIAL_OBSERVATION_AGE_NS
                val lastTrackerNs = lastTrackerUpdateElapsedNs
                val trackerAgeNs = nowNs - lastTrackerNs
                val trackerUpdateFresh = lastTrackerNs > 0L && trackerAgeNs in 0L..MAX_AGENT_SPATIAL_OBSERVATION_AGE_NS
                val pose = if (cameraFrameFresh && trackerUpdateFresh) poseHistory.latest()?.takeIf {
                    status.state == TrackingState.TRACKING && it.positionValid && it.orientationValid && it.state == TrackingState.TRACKING
                }?.pose else null
                SpatialAgentObservation(
                    trackingState = status.state,
                    trackingConfidence = status.confidence,
                    cameraPose = pose,
                    handTrackingState = handProvider.diagnostics().state,
                    workspace = workspace.snapshot(),
                    memoryNotes = spatialAgentMemory.notes(),
                    mapScaleStatus = "ARBITRARY_MAP_UNITS",
                )
            },
            memory = spatialAgentMemory,
            approval = SpatialAgentApproval { action, token -> requestSpatialActionApproval(action, token) },
            config = SpatialAgentConfig(allowRemoteSpatialContext = settings.allowRemoteSpatialContext),
            onProgress = ::appendSpatialAgentOutput,
        )
        agentWorker.execute {
            val result = try {
                agent.run(cleanTask, cancellation)
            } catch (error: Exception) {
                null
            }
            runOnUiThread {
                if (activeAgentCancellation === cancellation) activeAgentCancellation = null
                agentRunButton?.isEnabled = true
                agentCancelButton?.isEnabled = false
                if (result != null) {
                    showSpatialAgentResult(result)
                } else {
                    appendSpatialAgentOutput("Spatial agent stopped after an internal error. Sensitive provider details are not shown.\n")
                }
            }
        }
    }

    private fun showSpatialAgentResult(result: SpatialAgentRunResult) {
        val label = when (result.status) {
            SpatialAgentRunStatus.COMPLETED -> "Complete"
            SpatialAgentRunStatus.NEEDS_USER_INPUT -> "Needs your input"
            SpatialAgentRunStatus.NEEDS_APPROVAL -> "Approval required"
            SpatialAgentRunStatus.CANCELLED -> "Stopped"
            SpatialAgentRunStatus.FAILED -> "Not completed"
            SpatialAgentRunStatus.LIMIT_REACHED -> "Limit reached"
        }
        val summary = buildString {
            append("\n").append(label).append(": ").append(result.message)
            result.steps.forEach { step ->
                append("\n").append(step.index).append(". ").append(step.actionName)
                    .append(if (step.verified) " · verified" else " · not verified")
                    .append(" · ").append(step.message)
            }
            append("\n")
        }
        appendSpatialAgentOutput(summary)
        val shouldSpeak = speakNextAgentResult || agentConsoleDialog?.isShowing == true
        speakNextAgentResult = false
        refreshMicOrbLabel()
        if (shouldSpeak) speakSpatialAgentReply(result.message)
        if (agentConsoleDialog?.isShowing != true) {
            Toast.makeText(this, "$label: ${result.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun appendSpatialAgentOutput(message: String) {
        runOnUiThread {
            val output = agentOutputText ?: return@runOnUiThread
            val combined = (output.text.toString() + message + "\n").takeLast(MAX_AGENT_TRANSCRIPT_CHARS)
            output.text = combined
            (output.parent as? ScrollView)?.post { (output.parent as? ScrollView)?.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun cancelSpatialAgent() {
        val token = activeAgentCancellation
        if (token == null) {
            Toast.makeText(this, "No agent task is running", Toast.LENGTH_SHORT).show()
            return
        }
        token.cancel()
        appendSpatialAgentOutput("Stop requested.\n")
    }

    private fun requestSpatialActionApproval(
        action: SpatialAction,
        cancellation: SpatialAgentCancellation,
    ): Boolean {
        val latch = CountDownLatch(1)
        val approved = AtomicBoolean(false)
        val expired = AtomicBoolean(false)
        val dialogRef = AtomicReference<AlertDialog?>(null)
        val approvalDeadlineMs = SystemClock.elapsedRealtime() + MAX_AGENT_APPROVAL_WAIT_MS
        val registration = cancellation.onCancel {
            runOnUiThread {
                dialogRef.get()?.dismiss()
                latch.countDown()
            }
        }
        runOnUiThread {
            if (cancellation.isCancelled() || expired.get() || SystemClock.elapsedRealtime() >= approvalDeadlineMs) {
                expired.set(true)
                latch.countDown()
                return@runOnUiThread
            }
            val description = when (action) {
                is SpatialAction.DeleteObject -> "Delete object ${action.objectId}? This cannot be undone in the current session."
                SpatialAction.ClearWorkspace -> "Delete all virtual objects and local anchors in the current workspace? This cannot be undone in the current session."
                else -> "Approve this spatial action?"
            }
            val dialog = AlertDialog.Builder(this)
                .setTitle("Confirm destructive spatial action")
                .setMessage(description)
                .setPositiveButton("Approve once") { _, _ ->
                    if (!expired.get() && SystemClock.elapsedRealtime() < approvalDeadlineMs && !cancellation.isCancelled()) {
                        approved.set(true)
                    }
                    latch.countDown()
                }
                .setNegativeButton("Reject") { _, _ -> latch.countDown() }
                .setOnCancelListener { latch.countDown() }
                .create()
            dialog.setOnDismissListener { latch.countDown() }
            dialogRef.set(dialog)
            dialog.show()
        }
        try {
            while (!cancellation.isCancelled()) {
                val remainingMs = approvalDeadlineMs - SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) {
                    expired.set(true)
                    break
                }
                if (latch.await(minOf(150L, remainingMs), TimeUnit.MILLISECONDS)) break
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            registration.close()
            runOnUiThread { dialogRef.get()?.takeIf { it.isShowing }?.dismiss() }
        }
        return approved.get() && !cancellation.isCancelled()
    }

    private fun toggleSpeechOutput() {
        if (speechOutputEnabled) {
            speechOutputEnabled = false
            speechOutputGeneration++
            pendingSpeechText = null
            textToSpeech?.stop()
            textToSpeech?.shutdown()
            textToSpeech = null
            speechOutputReady = false
            speechOutputButton?.text = "Voice replies: off"
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Voice replies privacy")
            .setMessage("TIP can read its short replies aloud. The selected Android text-to-speech engine may use network processing; spoken replies may also be audible to nearby people. Enable voice replies for this session?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Enable") { _, _ ->
                speechOutputEnabled = true
                val generation = ++speechOutputGeneration
                speechOutputButton?.text = "Voice replies: on"
                textToSpeech = TextToSpeech(this) { status ->
                    mainHandler.post {
                        if (generation != speechOutputGeneration || !speechOutputEnabled) return@post
                        val engine = textToSpeech ?: return@post
                        if (status == TextToSpeech.SUCCESS) {
                            val languageStatus = engine.setLanguage(Locale.getDefault())
                            speechOutputReady = languageStatus != TextToSpeech.LANG_MISSING_DATA &&
                                languageStatus != TextToSpeech.LANG_NOT_SUPPORTED
                            if (speechOutputReady) {
                                val pending = pendingSpeechText
                                pendingSpeechText = null
                                if (pending != null) speakSpatialAgentReply(pending)
                            } else {
                                Toast.makeText(this, "Android text-to-speech does not support this language", Toast.LENGTH_LONG).show()
                            }
                        } else {
                            speechOutputReady = false
                            Toast.makeText(this, "Android text-to-speech is unavailable", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .show()
    }

    private fun speakSpatialAgentReply(value: String) {
        if (!isResumed || !speechOutputEnabled) return
        val text = value.trim().take(500)
        if (text.isBlank()) return
        if (!speechOutputReady) {
            pendingSpeechText = text
            return
        }
        val engine = textToSpeech ?: return
        engine.speak(text, TextToSpeech.QUEUE_ADD, null, "tip-agent-${SystemClock.elapsedRealtime()}")
    }

    private fun requestVoiceInput() {
        if (!voiceInputConsentGranted) {
            showVoiceConsentDialog { requestVoiceInput() }
            return
        }
        withMicPermission(wantsNotifications = false) {
            if (SpeechRecognizer.isRecognitionAvailable(this)) {
                // In-TIP session: the transcript arrives via TipVoiceBus and runs directly.
                TipWakeWordService.talk(this)
            } else {
                launchVoiceRecognition()
            }
        }
    }

    private fun launchVoiceRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak a spatial task for TIP")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            startActivityForResult(intent, VOICE_INPUT_REQUEST)
        } catch (_: Exception) {
            Toast.makeText(this, "No compatible Android speech recognizer is available", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != VOICE_INPUT_REQUEST || resultCode != RESULT_OK) return
        val transcript = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        if (transcript.isNotBlank()) {
            agentTaskEditText?.setText(transcript)
            agentTaskEditText?.setSelection(transcript.length)
        }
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
        lastCameraFrameArrivalElapsedNs = 0L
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

    private fun refreshWorkspaceUi() {
        if (!::modeText.isInitialized || !::workspace.isInitialized) return
        val snapshot = workspace.snapshot()
        selectedObjectId = snapshot.selectedObjectId
        val selected = snapshot.objects.firstOrNull { it.id == selectedObjectId }
        val modeInstruction = when (interactionMode) {
            InteractionMode.PLACE -> "PLACE · tap empty space to add a ${objectMode.name.lowercase()} · units are arbitrary"
            InteractionMode.SELECT -> "SELECT / MOVE · tap an object, drag to move, pinch to resize, twist to rotate"
        }
        modeText.text = "$modeInstruction · hand: pinch to grab, move wrist, release"
        updateCameraSwitchButton()
        selectedText?.text = selected?.let {
            "Selected: ${it.name} · ${it.kind.name.lowercase()} · scale " +
                "${format("%.2f", it.scale.x)} × ${format("%.2f", it.scale.y)} × ${format("%.2f", it.scale.z)}"
        } ?: "${snapshot.objects.size} object${if (snapshot.objects.size == 1) "" else "s"} · tap an object to select it"
        glView.requestRender()
        refreshVirtualPanel()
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
            Toast.makeText(this, "Select an object to rotate", Toast.LENGTH_SHORT).show()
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
        val info = cameraInfo
        if (info == null || glView.width <= 0 || glView.height <= 0) {
            handPinchGate.reset()
            releaseHandGrab()
            handOverlay.clear()
            return
        }

        when (frame.status) {
            HandTrackingStatus.LOST -> {
                handPinchGate.reset()
                releaseHandGrab()
                handOverlay.clear()
                return
            }
            HandTrackingStatus.DEGRADED -> {
                handPinchGate.reset()
                releaseHandGrab()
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
        val wasGrabbing = handGrabbedObjectId != null
        val handPose = handPoseAt(frame.timestampNs)
        val pinchViewPoint = pinchImagePoint?.let(glView.spatialRenderer::imagePointToView)
        val wristViewPoint = wristImagePoint?.let(glView.spatialRenderer::imagePointToView)

        if (pinching && !wasGrabbing && pinchViewPoint != null && wristViewPoint != null && handPose != null) {
            beginHandGrab(
                pinchViewPoint.x.toFloat(),
                pinchViewPoint.y.toFloat(),
                wristViewPoint.x.toFloat(),
                wristViewPoint.y.toFloat(),
                frame.timestampNs,
                handPose,
            )
        }
        if (pinching && handGrabbedObjectId != null) {
            if (wristViewPoint != null && handPose != null) {
                moveHandGrab(wristViewPoint.x.toFloat(), wristViewPoint.y.toFloat(), handPose)
            } else {
                releaseHandGrab()
            }
        } else if (!pinching && wasGrabbing) {
            releaseHandGrab()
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

    private fun beginHandGrab(
        pinchViewX: Float,
        pinchViewY: Float,
        wristViewX: Float,
        wristViewY: Float,
        timestampNs: Long,
        pose: TimedPose,
    ) {
        if (interactionMode != InteractionMode.SELECT) {
            interactionMode = InteractionMode.SELECT
            refreshWorkspaceUi()
        }
        val hit = glView.spatialRenderer.hitTestObject(
            pinchViewX,
            pinchViewY,
            minimumRadiusPx = dp(30).toDouble(),
            poseTimestampNs = timestampNs,
        ) ?: return
        val selected = workspace.snapshot().objects.firstOrNull { it.id == hit } ?: return
        selectObject(hit)
        handGrabPlanePoint = selected.pose.position
        handGrabPlaneNormal = pose.pose.orientation.rotate(Vec3.UNIT_Z).normalized()
        val ray = worldRayAt(wristViewX, wristViewY, pose) ?: return
        val intersection = RayPlaneIntersection.intersect(ray.first, ray.second, handGrabPlanePoint, handGrabPlaneNormal) ?: return
        handGrabbedObjectId = hit
        handGrabOffset = selected.pose.position - intersection
    }

    private fun moveHandGrab(viewX: Float, viewY: Float, pose: TimedPose) {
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

    private fun releaseHandGrab() {
        handGrabbedObjectId = null
        handGrabOffset = Vec3.ZERO
        handGrabPlanePoint = Vec3.ZERO
        handGrabPlaneNormal = Vec3.UNIT_Z
    }

    private fun handleSceneTouch(event: MotionEvent): Boolean {
        if (handGrabbedObjectId != null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                gestureMoved = false
                gestureHandled = false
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
                if (event.pointerCount >= 2 && gestureObjectId != null) beginPinchGesture(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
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
                gestureMoved = true
                gestureHandled = true
                gestureObjectId = null
                return true
            }
            MotionEvent.ACTION_UP -> {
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
                finishSceneGesture()
                return true
            }
            else -> return true
        }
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
        lastCameraFrameArrivalElapsedNs = 0L
        lastTrackerUpdateElapsedNs = 0L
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
        statusPill?.apply {
            text = "● ${status.state.name}"
            setTextColor(
                if (status.state == TrackingState.TRACKING) 0xFF7DFFC4.toInt() else Color.WHITE,
            )
        }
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
        if (handResultStale) {
            handPinchGate.reset()
            releaseHandGrab()
            handOverlay.clear()
            lastHandResultElapsedMs = 0L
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
        const val EXTRA_VOICE_COMMAND = "dev.tip.spatial.extra.VOICE_COMMAND"
        private const val CAMERA_PERMISSION_REQUEST = 4101
        private const val VOICE_INPUT_REQUEST = 4102
        private const val MIC_PERMISSION_REQUEST = 4103
        private const val NOTIFICATION_PERMISSION_REQUEST = 4104
        private const val MAX_AGENT_TRANSCRIPT_CHARS = 12_000
        private const val MAX_AGENT_APPROVAL_WAIT_MS = 60_000L
        private const val MAX_AGENT_SPATIAL_OBSERVATION_AGE_NS = 500_000_000L
        private const val MIN_INTERACTION_CONFIDENCE = 0.30
        private const val MAX_HAND_RESULT_AGE_MS = 750L
        private const val MAX_HAND_INPUT_DIMENSION = 320
    }
}
