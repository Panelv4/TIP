package dev.tip.spatial.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import android.util.Range
import android.util.Size
import dev.tip.core.camera.CameraFacing
import dev.tip.core.tracking.CameraTimestampDomain
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ln

/** Camera2 capture, runtime capability inspection, and efficient luma-frame delivery. */
class Camera2Engine(
    context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onCameraConfigured(info: CameraRuntimeInfo)
        fun onGrayFrame(frame: GrayCameraFrame)
        fun onCameraError(message: String)

        /** Throttled hand-analysis input; return true only when the lifecycle-managed detector has a free slot. */
        fun shouldAnalyzeHandFrame(cameraTimestampNs: Long): Boolean = false

        /** The listener owns this bitmap lease and must call [CameraHandFrame.release] when finished. */
        fun onHandFrame(frame: CameraHandFrame) {
            frame.release()
        }
    }

    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val cameraThread = HandlerThread("TIP-Camera").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val analysisThread = HandlerThread("TIP-ImageAnalysis").apply { start() }
    private val analysisHandler = Handler(analysisThread.looper)
    private val handFrameThread = HandlerThread("TIP-HandFrames").apply { start() }
    private val handFrameHandler = Handler(handFrameThread.looper)
    private val handConversionInProgress = AtomicBoolean(false)
    @Volatile private var closed = false
    private val requestGeneration = AtomicInteger(0)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null

    fun open(
        surfaceTexture: SurfaceTexture,
        viewWidth: Int,
        viewHeight: Int,
        displayRotationDegrees: Int,
        lensFacing: CameraFacing = CameraFacing.BACK,
    ) {
        if (closed) return
        val generation = requestGeneration.incrementAndGet()
        cameraHandler.post {
            if (closed || generation != requestGeneration.get()) return@post
            closeResources()
            try {
                if (appContext.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    reportError("Camera permission is not granted")
                    return@post
                }
                val cameraId = chooseCameraId(lensFacing)
                    ?: throw IllegalStateException("No ${lensFacing.name.lowercase()}-facing Camera2 device is available")
                val characteristics = cameraManager.getCameraCharacteristics(cameraId)
                val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?: throw IllegalStateException("Camera2 stream configuration map is unavailable")
                val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                val relativeRotation = lensFacing.relativeDisplayRotationDegrees(sensorOrientation, displayRotationDegrees)
                val targetRawAspect = if (relativeRotation == 90 || relativeRotation == 270) {
                    viewHeight.toDouble() / viewWidth.coerceAtLeast(1)
                } else {
                    viewWidth.toDouble() / viewHeight.coerceAtLeast(1)
                }
                val size = chooseOutputSize(streamMap, targetRawAspect)
                surfaceTexture.setDefaultBufferSize(size.width, size.height)
                val rotateAndCropModes = if (Build.VERSION.SDK_INT >= 31) {
                    characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES)?.toList().orEmpty()
                } else {
                    emptyList()
                }
                // TIP applies the sensor/display rotation in its shared image-to-view transform.
                // Disable HAL auto-rotation/cropping where supported to avoid applying it twice.
                val rotateAndCropMode = if (
                    rotateAndCropModes.contains(CaptureRequest.SCALER_ROTATE_AND_CROP_NONE)
                ) CaptureRequest.SCALER_ROTATE_AND_CROP_NONE else null
                val distortionModes = if (Build.VERSION.SDK_INT >= 28) {
                    characteristics.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)?.toList().orEmpty()
                } else {
                    emptyList()
                }
                val distortionCorrectionMode = when {
                    distortionModes.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_OFF) -> CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
                    distortionModes.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_FAST) -> CaptureRequest.DISTORTION_CORRECTION_MODE_FAST
                    distortionModes.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY) -> CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
                    else -> null
                }
                val distortionCorrectionOff = distortionCorrectionMode == CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
                val modelSelection = CameraModelFactory.select(
                    characteristics,
                    size,
                    targetRawAspect,
                    distortionCorrectionOff,
                )
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
                imageReader = reader
                reader.setOnImageAvailableListener({ source -> drainLatestImage(source, generation) }, analysisHandler)
                val outputSurface = Surface(surfaceTexture)
                previewSurface = outputSurface

                val timestampSource = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
                val timestampDomain = if (timestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
                    CameraTimestampDomain.REALTIME
                } else {
                    CameraTimestampDomain.UNKNOWN
                }
                val focusModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?.toList().orEmpty()
                val fpsRange = chooseFpsRange(characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES))
                val hardwareLevel = hardwareLevelName(
                    characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL),
                )
                val distortionCorrectionName = when (distortionCorrectionMode) {
                    CaptureRequest.DISTORTION_CORRECTION_MODE_OFF -> "OFF"
                    CaptureRequest.DISTORTION_CORRECTION_MODE_FAST -> "FAST"
                    CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY -> "HIGH_QUALITY"
                    else -> if (Build.VERSION.SDK_INT >= 28) "default / unavailable" else "not exposed"
                }
                val rotateAndCropName = when (rotateAndCropMode) {
                    CaptureRequest.SCALER_ROTATE_AND_CROP_NONE -> "NONE"
                    else -> if (Build.VERSION.SDK_INT >= 31) "default / unavailable" else "not exposed"
                }
                val runtimeInfo = CameraRuntimeInfo(
                    cameraId = cameraId,
                    lensFacing = lensFacing,
                    outputSize = size,
                    sensorOrientationDegrees = sensorOrientation,
                    displayRotationDegrees = displayRotationDegrees,
                    relativeDisplayRotationDegrees = relativeRotation,
                    timestampDomain = timestampDomain,
                    distortionCorrectionMode = distortionCorrectionName,
                    rotateAndCropMode = rotateAndCropName,
                    intrinsics = modelSelection.intrinsics,
                    hardwareLevel = hardwareLevel,
                    autofocusAvailable = focusModes.any { it != CaptureRequest.CONTROL_AF_MODE_OFF },
                    targetFpsRange = fpsRange?.toString() ?: "camera auto",
                    selectedLensFocalLengthMm = modelSelection.focalLengthMm,
                    physicalSensorSizeMm = modelSelection.physicalSensorSizeMm,
                    availableFocusModes = focusModes,
                )

                cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (closed || generation != requestGeneration.get()) {
                            device.close()
                            return
                        }
                        cameraDevice = device
                        createSession(
                            device,
                            reader,
                            outputSurface,
                            modelSelection.cropRegion,
                            fpsRange,
                            distortionCorrectionMode,
                            rotateAndCropMode,
                            runtimeInfo,
                            generation,
                        )
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                        if (cameraDevice === device) cameraDevice = null
                        if (generation == requestGeneration.get()) reportError("Camera disconnected")
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        if (cameraDevice === device) cameraDevice = null
                        if (generation == requestGeneration.get()) reportError("Camera2 error $error")
                    }
                }, cameraHandler)
            } catch (security: SecurityException) {
                reportError("Camera permission/security error: ${security.message ?: "denied"}")
            } catch (error: Exception) {
                reportError("Unable to configure Camera2: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    fun close() {
        if (closed) return
        requestGeneration.incrementAndGet()
        cameraHandler.post { closeResources() }
    }

    fun shutdown() {
        if (closed) return
        closed = true
        requestGeneration.incrementAndGet()
        cameraHandler.post {
            closeResources()
            cameraThread.quitSafely()
        }
        analysisThread.quitSafely()
        handFrameThread.quitSafely()
    }

    private fun createSession(
        device: CameraDevice,
        reader: ImageReader,
        preview: Surface,
        crop: Rect,
        fpsRange: Range<Int>?,
        distortionCorrectionMode: Int?,
        rotateAndCropMode: Int?,
        runtimeInfo: CameraRuntimeInfo,
        generation: Int,
    ) {
        device.createCaptureSession(
            listOf(preview, reader.surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (closed || generation != requestGeneration.get() || cameraDevice !== device) {
                        session.close()
                        return
                    }
                    captureSession = session
                    try {
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(preview)
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                            val afMode = when {
                                runtimeInfo.availableFocusModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                runtimeInfo.availableFocusModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                runtimeInfo.availableFocusModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) -> CaptureRequest.CONTROL_AF_MODE_AUTO
                                else -> CaptureRequest.CONTROL_AF_MODE_OFF
                            }
                            set(CaptureRequest.CONTROL_AF_MODE, afMode)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            set(CaptureRequest.SCALER_CROP_REGION, crop)
                            if (Build.VERSION.SDK_INT >= 28) {
                                distortionCorrectionMode?.let { set(CaptureRequest.DISTORTION_CORRECTION_MODE, it) }
                            }
                            if (Build.VERSION.SDK_INT >= 31) {
                                rotateAndCropMode?.let { set(CaptureRequest.SCALER_ROTATE_AND_CROP, it) }
                            }
                            fpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                        }.build()
                        session.setRepeatingRequest(request, null, cameraHandler)
                        runOnMain {
                            if (!closed && generation == requestGeneration.get()) listener.onCameraConfigured(runtimeInfo)
                        }
                    } catch (error: Exception) {
                        reportError("Could not start repeating preview request: ${error.message ?: error.javaClass.simpleName}")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    session.close()
                    if (generation == requestGeneration.get()) reportError("Camera2 rejected the preview + YUV stream combination")
                }
            },
            cameraHandler,
        )
    }

    private fun isCurrentGeneration(generation: Int): Boolean =
        !closed && generation == requestGeneration.get()

    private fun drainLatestImage(source: ImageReader, generation: Int) {
        if (!isCurrentGeneration(generation)) return
        var imageToClose: Image? = null
        try {
            val image = source.acquireLatestImage() ?: return
            imageToClose = image
            if (!isCurrentGeneration(generation)) return
            val plane = image.planes.firstOrNull() ?: return
            val bytes = copyLumaPlane(plane.buffer, plane.rowStride, plane.pixelStride, image.width, image.height)
            val arrivalElapsedRealtimeNs = SystemClock.elapsedRealtimeNanos()
            val frame = GrayCameraFrame(
                width = image.width,
                height = image.height,
                luma = bytes,
                cameraTimestampNs = image.timestamp,
                arrivalElapsedRealtimeNs = arrivalElapsedRealtimeNs,
            )
            if (!isCurrentGeneration(generation)) return
            listener.onGrayFrame(frame)

            // The feature tracker owns the Camera2 analysis thread. Retain at most one Image and
            // convert it on a separate handler so hand RGB work cannot extend the VO callback.
            if (handConversionInProgress.compareAndSet(false, true)) {
                val wantsHand = isCurrentGeneration(generation) &&
                    runCatching { listener.shouldAnalyzeHandFrame(image.timestamp) }.getOrDefault(false)
                if (wantsHand) {
                    imageToClose = null // ownership moves to the hand-frame worker
                    val queued = handFrameHandler.post {
                        var convertedBitmap: android.graphics.Bitmap? = null
                        var deliveredFrame: CameraHandFrame? = null
                        try {
                            convertedBitmap = Yuv420BitmapConverter.convert(image)
                            convertedBitmap?.let { bitmap ->
                                val handFrame = CameraHandFrame(
                                    bitmap = bitmap,
                                    sourceWidth = image.width,
                                    sourceHeight = image.height,
                                    cameraTimestampNs = image.timestamp,
                                    arrivalElapsedRealtimeNs = arrivalElapsedRealtimeNs,
                                    releaseStorage = { Yuv420BitmapConverter.release(bitmap) },
                                )
                                deliveredFrame = handFrame
                                convertedBitmap = null // the frame now owns the bitmap lease
                                if (isCurrentGeneration(generation)) {
                                    listener.onHandFrame(handFrame)
                                } else {
                                    handFrame.release()
                                }
                                deliveredFrame = null // ownership was transferred or explicitly released
                            }
                        } catch (error: Exception) {
                            deliveredFrame?.release()
                            convertedBitmap?.let(Yuv420BitmapConverter::release)
                            android.util.Log.w("Camera2Engine", "Hand-analysis frame was rejected", error)
                        } finally {
                            runCatching { image.close() }
                            handConversionInProgress.set(false)
                        }
                    }
                    if (!queued) {
                        runCatching { image.close() }
                        handConversionInProgress.set(false)
                    }
                } else {
                    handConversionInProgress.set(false)
                }
            }
        } catch (error: Exception) {
            if (isCurrentGeneration(generation)) {
                reportError("Camera frame read failed: ${error.message ?: error.javaClass.simpleName}")
            }
        } finally {
            imageToClose?.close()
        }
    }

    private fun copyLumaPlane(
        source: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        width: Int,
        height: Int,
    ): ByteArray {
        val buffer = source.duplicate()
        val base = buffer.position()
        val result = ByteArray(width * height)
        if (pixelStride == 1 && rowStride == width) {
            buffer.get(result)
            return result
        }
        for (row in 0 until height) {
            val sourceRow = base + row * rowStride
            val destinationRow = row * width
            for (column in 0 until width) {
                result[destinationRow + column] = buffer.get(sourceRow + column * pixelStride)
            }
        }
        return result
    }

    private fun chooseCameraId(lensFacing: CameraFacing): String? {
        val requestedFacing = when (lensFacing) {
            CameraFacing.BACK -> CameraCharacteristics.LENS_FACING_BACK
            CameraFacing.FRONT -> CameraCharacteristics.LENS_FACING_FRONT
        }
        return cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == requestedFacing
        }
    }

    private fun chooseOutputSize(streamMap: StreamConfigurationMap, targetAspect: Double): Size {
        val yuv = streamMap.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val texture = streamMap.getOutputSizes(SurfaceTexture::class.java)?.toSet().orEmpty()
        val compatible = yuv.filter { it in texture && maxOf(it.width, it.height) <= 1280 }
            .ifEmpty { yuv.filter { maxOf(it.width, it.height) <= 1280 } }
            .ifEmpty { yuv }
        if (compatible.isEmpty()) throw IllegalStateException("No YUV_420_888 output sizes are reported")
        val preferredArea = 640.0 * 480.0
        return compatible.minByOrNull { size ->
            val area = size.width.toDouble() * size.height
            val aspect = size.width.toDouble() / size.height
            val aspectCost = abs(ln(aspect / targetAspect))
            // Penalize undersized modes strongly enough that a tiny exact-aspect stream such as
            // 160x96 cannot beat a useful 640x360/640x480 preview and VO input.
            val areaCost = abs(ln(area / preferredArea)) * 0.35
            aspectCost + areaCost
        } ?: throw IllegalStateException("No usable camera output size")
    }

    private fun chooseFpsRange(ranges: Array<Range<Int>>?): Range<Int>? {
        val available = ranges?.toList().orEmpty()
        return available.filter { it.upper <= 30 && it.lower <= 30 }
            .maxByOrNull { it.upper * 100 + it.lower }
            ?: available.minByOrNull { abs(it.upper - 30) * 100 + abs(it.lower - 15) }
    }

    private fun closeResources() {
        try { captureSession?.stopRepeating() } catch (_: Exception) { }
        try { captureSession?.abortCaptures() } catch (_: Exception) { }
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        previewSurface?.release()
        previewSurface = null
    }

    private fun reportError(message: String) = runOnMain { listener.onCameraError(message) }

    private fun runOnMain(action: () -> Unit) {
        Handler(appContext.mainLooper).post(action)
    }

    private fun hardwareLevelName(level: Int?): String = when (level) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN"
    }
}
