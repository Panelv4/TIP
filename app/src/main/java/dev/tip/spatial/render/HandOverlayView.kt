package dev.tip.spatial.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import dev.tip.core.camera.ImageToViewTransform
import dev.tip.core.input.HandFrame
import dev.tip.core.input.HandTrackingStatus
import dev.tip.core.math.Vec2
import dev.tip.core.camera.CameraFacing
import dev.tip.spatial.camera.CameraRuntimeInfo

/** Draws MediaPipe's normalized image-space hand skeleton over the identically cropped camera view. */
class HandOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    @Volatile private var frame: HandFrame? = null
    @Volatile private var cameraInfo: CameraRuntimeInfo? = null
    @Volatile private var receivedAtElapsedMs = 0L
    @Volatile private var pinchActive = false

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD54F.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF34D399.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
    }

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    fun setCameraInfo(cameraInfo: CameraRuntimeInfo?) {
        this.cameraInfo = cameraInfo
        postInvalidateOnAnimation()
    }

    fun updateHand(frame: HandFrame, cameraInfo: CameraRuntimeInfo?, pinchActive: Boolean) {
        this.frame = frame
        this.cameraInfo = cameraInfo
        this.pinchActive = pinchActive
        receivedAtElapsedMs = SystemClock.elapsedRealtime()
        postInvalidateOnAnimation()
    }

    fun clear() {
        frame = null
        cameraInfo = null
        pinchActive = false
        receivedAtElapsedMs = 0L
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val hand = frame ?: return
        val info = cameraInfo ?: return
        if (hand.status == HandTrackingStatus.LOST || SystemClock.elapsedRealtime() - receivedAtElapsedMs > MAX_RESULT_AGE_MS) return
        if (width <= 0 || height <= 0) return

        val transform = ImageToViewTransform.create(
            imageWidth = info.intrinsics.imageWidth,
            imageHeight = info.intrinsics.imageHeight,
            rotationDegrees = info.relativeDisplayRotationDegrees,
            viewWidth = width,
            viewHeight = height,
            mirrorHorizontally = info.lensFacing == CameraFacing.FRONT,
        )
        val byId = hand.landmarks.associateBy { it.id }
        val points = byId.mapNotNull { (id, landmark) ->
            if (!landmark.visible || landmark.confidence < MIN_DRAW_CONFIDENCE) return@mapNotNull null
            val imagePixel = Vec2(
                landmark.x * info.intrinsics.imageWidth,
                landmark.y * info.intrinsics.imageHeight,
            )
            id to transform.imageToView(imagePixel)
        }.toMap()

        BONES.forEach { (from, to) ->
            val a = points[from] ?: return@forEach
            val b = points[to] ?: return@forEach
            canvas.drawLine(a.x.toFloat(), a.y.toFloat(), b.x.toFloat(), b.y.toFloat(), bonePaint)
        }
        points.values.forEach { point ->
            canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), JOINT_RADIUS_DP * resources.displayMetrics.density, jointPaint)
        }
        if (pinchActive) {
            val thumb = points["thumb_tip"]
            val index = points["index_tip"]
            val pinch = if (thumb != null && index != null) {
                Vec2((thumb.x + index.x) * 0.5, (thumb.y + index.y) * 0.5)
            } else {
                index ?: points["wrist"]
            }
            if (pinch != null) {
                canvas.drawCircle(pinch.x.toFloat(), pinch.y.toFloat(), PINCH_RADIUS_DP * resources.displayMetrics.density, cursorPaint)
            }
        }
    }

    companion object {
        private const val MAX_RESULT_AGE_MS = 500L
        private const val MIN_DRAW_CONFIDENCE = 0.2
        private const val JOINT_RADIUS_DP = 3.0f
        private const val PINCH_RADIUS_DP = 18.0f
        private val BONES = listOf(
            "wrist" to "thumb_cmc", "thumb_cmc" to "thumb_mcp", "thumb_mcp" to "thumb_ip", "thumb_ip" to "thumb_tip",
            "wrist" to "index_mcp", "index_mcp" to "index_pip", "index_pip" to "index_dip", "index_dip" to "index_tip",
            "wrist" to "middle_mcp", "middle_mcp" to "middle_pip", "middle_pip" to "middle_dip", "middle_dip" to "middle_tip",
            "wrist" to "ring_mcp", "ring_mcp" to "ring_pip", "ring_pip" to "ring_dip", "ring_dip" to "ring_tip",
            "wrist" to "pinky_mcp", "pinky_mcp" to "pinky_pip", "pinky_pip" to "pinky_dip", "pinky_dip" to "pinky_tip",
            "index_mcp" to "middle_mcp", "middle_mcp" to "ring_mcp", "ring_mcp" to "pinky_mcp",
        )
    }
}
