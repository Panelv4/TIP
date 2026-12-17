package dev.tip.spatial.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.GLSurfaceView
import android.os.SystemClock
import dev.tip.core.camera.CalibratedProjection
import dev.tip.core.camera.ImageToViewTransform
import dev.tip.core.diagnostics.FrameRateCounter
import dev.tip.core.math.RayPlaneIntersection
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec2
import dev.tip.core.math.Vec3
import dev.tip.core.apps.SpatialAppInstance
import dev.tip.core.apps.SpatialAppLifecycle
import dev.tip.core.apps.SpatialUiComponentType
import dev.tip.core.workspace.SpatialObject
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.tracking.PoseHistory
import dev.tip.core.camera.CameraFacing
import dev.tip.spatial.camera.CameraRuntimeInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

data class SpatialAppSurfaceHit(
    val instanceId: String,
    val componentId: String?,
    val normalizedX: Double,
    val normalizedY: Double,
    val worldPoint: Vec3,
    val distance: Double,
)

private data class AppTexture(var textureId: Int, var revision: Long)

/** Camera background + calibrated-pinhole virtual scene renderer. All GL calls stay on the GL thread. */
class SpatialRenderer : GLSurfaceView.Renderer {
    @Volatile private var requestRenderCallback: (() -> Unit)? = null
    @Volatile private var cameraSurfaceListener: ((SurfaceTexture) -> Unit)? = null
    @Volatile private var cameraInfo: CameraRuntimeInfo? = null
    @Volatile private var workspace: WorkspaceState? = null
    @Volatile private var spatialApps: List<SpatialAppInstance> = emptyList()
    @Volatile private var poseHistory: PoseHistory? = null
    @Volatile private var sourceMapPoints: List<Vec3>? = null
    @Volatile private var mapPointVertices: FloatArray = FloatArray(0)
    @Volatile private var mapPointColors: FloatArray = FloatArray(0)

    @Volatile private var surfaceTexture: SurfaceTexture? = null
    private var externalTextureId = 0
    @Volatile private var viewWidth = 1
    @Volatile private var viewHeight = 1
    private var cameraProgram = 0
    private var objectProgram = 0
    private var cameraPositionLocation = 0
    private var cameraTexCoordLocation = 0
    private var cameraMatrixLocation = 0
    private var cameraSamplerLocation = 0
    private var objectPositionLocation = 0
    private var objectColorLocation = 0
    private var objectMvpLocation = 0
    private var objectPointSizeLocation = 0
    private var appProgram = 0
    private var appPositionLocation = 0
    private var appTexCoordLocation = 0
    private var appMvpLocation = 0
    private var appSamplerLocation = 0
    private val appTextures = mutableMapOf<String, AppTexture>()
    private var appPositionBuffer: FloatBuffer = directFloatBuffer(12)
    private var appTexCoordBuffer: FloatBuffer = directFloatBuffer(8)
    private val stMatrix = FloatArray(16)
    private val fpsCounter = FrameRateCounter(windowNs = 1_000_000_000L)
    @Volatile private var measuredFps = 0.0
    private var positionBuffer: FloatBuffer = directFloatBuffer(36)
    private var colorBuffer: FloatBuffer = directFloatBuffer(48)
    private var cameraPositionBuffer = directFloatBuffer(12)
    private var cameraUvBuffer = directFloatBuffer(8)

    val renderFps: Double get() = measuredFps
    val currentSurfaceTexture: SurfaceTexture? get() = surfaceTexture

    fun setRequestRenderCallback(callback: () -> Unit) {
        requestRenderCallback = callback
    }

    fun setCameraSurfaceListener(listener: (SurfaceTexture) -> Unit) {
        cameraSurfaceListener = listener
        surfaceTexture?.let(listener)
    }

    fun setCameraInfo(info: CameraRuntimeInfo?) {
        cameraInfo = info
        requestRenderCallback?.invoke()
    }

    fun setWorkspace(value: WorkspaceState?) {
        workspace = value
        requestRenderCallback?.invoke()
    }

    fun setSpatialApps(value: List<SpatialAppInstance>) {
        spatialApps = value.toList()
        requestRenderCallback?.invoke()
    }

    fun setPoseHistory(value: PoseHistory?) {
        poseHistory = value
        requestRenderCallback?.invoke()
    }

    fun setMapPoints(value: List<Vec3>) {
        if (sourceMapPoints === value) return
        sourceMapPoints = value
        val vertices = FloatArray(value.size * 3)
        val colors = FloatArray(value.size * 4)
        value.forEachIndexed { index, point ->
            vertices[index * 3] = point.x.toFloat()
            vertices[index * 3 + 1] = point.y.toFloat()
            vertices[index * 3 + 2] = point.z.toFloat()
            colors[index * 4] = 0.98f
            colors[index * 4 + 1] = 0.78f
            colors[index * 4 + 2] = 0.22f
            colors[index * 4 + 3] = 0.85f
        }
        mapPointVertices = vertices
        mapPointColors = colors
        requestRenderCallback?.invoke()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.02f, 0.025f, 0.03f, 1f)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        cameraProgram = createProgram(CAMERA_VERTEX_SHADER, CAMERA_FRAGMENT_SHADER)
        objectProgram = createProgram(OBJECT_VERTEX_SHADER, OBJECT_FRAGMENT_SHADER)
        appProgram = createProgram(APP_VERTEX_SHADER, APP_FRAGMENT_SHADER)
        appPositionLocation = GLES20.glGetAttribLocation(appProgram, "aPosition")
        appTexCoordLocation = GLES20.glGetAttribLocation(appProgram, "aTexCoord")
        appMvpLocation = GLES20.glGetUniformLocation(appProgram, "uMvp")
        appSamplerLocation = GLES20.glGetUniformLocation(appProgram, "uAppTexture")
        appTextures.clear()
        cameraPositionLocation = GLES20.glGetAttribLocation(cameraProgram, "aPosition")
        cameraTexCoordLocation = GLES20.glGetAttribLocation(cameraProgram, "aTexCoord")
        cameraMatrixLocation = GLES20.glGetUniformLocation(cameraProgram, "uTextureMatrix")
        cameraSamplerLocation = GLES20.glGetUniformLocation(cameraProgram, "uCameraTexture")
        objectPositionLocation = GLES20.glGetAttribLocation(objectProgram, "aPosition")
        objectColorLocation = GLES20.glGetAttribLocation(objectProgram, "aColor")
        objectMvpLocation = GLES20.glGetUniformLocation(objectProgram, "uMvp")
        objectPointSizeLocation = GLES20.glGetUniformLocation(objectProgram, "uPointSize")

        val texture = IntArray(1)
        GLES20.glGenTextures(1, texture, 0)
        externalTextureId = texture[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surfaceTexture?.release()
        surfaceTexture = SurfaceTexture(externalTextureId).also { textureSurface ->
            textureSurface.setDefaultBufferSize(640, 480)
            textureSurface.setOnFrameAvailableListener { requestRenderCallback?.invoke() }
            cameraSurfaceListener?.invoke(textureSurface)
        }
        fpsCounter.reset()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
        requestRenderCallback?.invoke()
    }

    override fun onDrawFrame(gl: GL10?) {
        measuredFps = fpsCounter.record(SystemClock.elapsedRealtimeNanos())
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val textureSurface = surfaceTexture
        var previewTimestampNs = 0L
        if (textureSurface != null) {
            try {
                textureSurface.updateTexImage()
                textureSurface.getTransformMatrix(stMatrix)
                previewTimestampNs = textureSurface.timestamp
            } catch (_: RuntimeException) {
                // Camera lifecycle may close the producer between SurfaceTexture callbacks.
            }
            drawCameraBackground()
        }

        val info = cameraInfo ?: return
        val transform = imageToViewTransform(info, viewWidth, viewHeight)
        val history = poseHistory ?: return
        val poseSample = if (previewTimestampNs > 0L) {
            history.nearest(previewTimestampNs, maxDeltaNs = 180_000_000L)
        } else {
            history.latest()
        } ?: return
        if (!poseSample.positionValid || !poseSample.orientationValid) return

        val projection = CalibratedProjection.openGlMatrix(info.intrinsics, transform)
        val view = CalibratedProjection.viewMatrix(poseSample.pose)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        drawDebugGrid(projection, view)
        drawPointCloud(projection, view)

        val snapshot = workspace?.snapshot() ?: return
        snapshot.objects.forEach { objectValue ->
            drawObject(
                objectValue,
                projection,
                view,
                poseSample.confidence,
                selected = objectValue.id == snapshot.selectedObjectId,
            )
        }
        drawSpatialApps(spatialApps, projection, view)
    }

    fun imagePixelForView(x: Float, y: Float): Vec2? {
        val info = cameraInfo ?: return null
        val width = viewWidth
        val height = viewHeight
        if (width <= 0 || height <= 0) return null
        val transform = imageToViewTransform(info, width, height)
        return transform.viewToImage(Vec2(x.toDouble(), y.toDouble()))
    }

    /** Maps raw Camera2 image pixels through the same crop/rotation transform as the camera preview. */
    fun imagePointToView(pixel: Vec2): Vec2? {
        val info = cameraInfo ?: return null
        val width = viewWidth
        val height = viewHeight
        if (!pixel.isFinite() || width <= 0 || height <= 0) return null
        val transform = imageToViewTransform(info, width, height)
        return transform.imageToView(pixel)
    }

    fun currentPose(): dev.tip.core.tracking.TimedPose? = poseHistory?.latest()

    /** Hit-test object centers in the same calibrated viewport used for rendering. */
    fun hitTestObject(
        viewX: Float,
        viewY: Float,
        minimumRadiusPx: Double,
        poseTimestampNs: Long? = null,
    ): String? {
        if (!viewX.isFinite() || !viewY.isFinite() || !minimumRadiusPx.isFinite() || minimumRadiusPx <= 0.0) return null
        val info = cameraInfo ?: return null
        val history = poseHistory ?: return null
        val candidatePose = if (poseTimestampNs != null) {
            history.nearest(poseTimestampNs, maxDeltaNs = 120_000_000L)
        } else {
            history.latest()
        }
        val poseSample = candidatePose?.takeIf { it.positionValid && it.orientationValid } ?: return null
        val transform = imageToViewTransform(
            info,
            viewWidth.coerceAtLeast(1),
            viewHeight.coerceAtLeast(1),
        )
        val projection = CalibratedProjection.openGlMatrix(info.intrinsics, transform)
        val view = CalibratedProjection.viewMatrix(poseSample.pose)
        val viewProjection = multiply4(projection, view)
        val focalPixels = sqrt(info.intrinsics.fx * info.intrinsics.fy)
        val imageToViewScale = hypot(transform.a, transform.d)
        val maxRadius = max(minimumRadiusPx, max(viewWidth, viewHeight) * 0.25)
        val objects = workspace?.snapshot()?.objects.orEmpty()
        return objects.mapNotNull { objectValue ->
            val pointCamera = poseSample.pose.inverseTransformPoint(objectValue.pose.position)
            if (!pointCamera.isFinite() || pointCamera.z <= 0.03) return@mapNotNull null
            val center = CalibratedProjection.projectToView(
                viewProjection,
                objectValue.pose.position,
                transform,
            ) ?: return@mapNotNull null
            val distance = hypot(center.x - viewX.toDouble(), center.y - viewY.toDouble())
            val halfWidth = objectValue.dimensions.x * objectValue.scale.x * 0.5
            val halfHeight = objectValue.dimensions.y * objectValue.scale.y * 0.5
            val worldRadius = hypot(halfWidth, halfHeight)
            val projectedRadius = worldRadius * focalPixels * imageToViewScale / pointCamera.z
            val hitRadius = (projectedRadius * 0.75 + minimumRadiusPx * 0.25)
                .coerceAtLeast(minimumRadiusPx)
                .coerceAtMost(maxRadius)
            if (distance <= hitRadius) objectValue.id to distance else null
        }.minByOrNull { it.second }?.first
    }

    /** Ray/plane hit test for active declarative app surfaces, including component target resolution. */
    fun hitTestSpatialApp(
        viewX: Float,
        viewY: Float,
        poseTimestampNs: Long? = null,
    ): SpatialAppSurfaceHit? {
        if (!viewX.isFinite() || !viewY.isFinite()) return null
        val info = cameraInfo ?: return null
        val history = poseHistory ?: return null
        val sample = if (poseTimestampNs != null) {
            history.nearest(poseTimestampNs, maxDeltaNs = 120_000_000L)
        } else {
            history.latest()
        }?.takeIf { it.positionValid && it.orientationValid } ?: return null
        val transform = imageToViewTransform(info, viewWidth.coerceAtLeast(1), viewHeight.coerceAtLeast(1))
        val imagePixel = transform.viewToImage(Vec2(viewX.toDouble(), viewY.toDouble())) ?: return null
        val rayDirection = sample.pose.orientation.rotate(info.intrinsics.rayForPixel(imagePixel)).normalized()
        if (!rayDirection.isFinite() || rayDirection.norm() <= 1e-9) return null

        return spatialApps.asSequence()
            .filter { it.lifecycle == SpatialAppLifecycle.ACTIVE }
            .mapNotNull { app ->
                val placement = app.placement ?: return@mapNotNull null
                val normal = placement.orientation.rotate(Vec3.UNIT_Z).normalized()
                val point = RayPlaneIntersection.intersect(sample.pose.position, rayDirection, placement.position, normal)
                    ?: return@mapNotNull null
                val local = placement.inverseTransformPoint(point)
                val width = app.spec.surfaceWidthUnits
                val height = app.spec.surfaceHeightUnits
                if (abs(local.x) > width * 0.5 || abs(local.y) > height * 0.5) return@mapNotNull null
                val normalizedX = (local.x / width + 0.5).coerceIn(0.0, 1.0)
                val normalizedY = (local.y / height + 0.5).coerceIn(0.0, 1.0)
                val component = app.spec.components.asReversed().firstOrNull {
                    it.type != SpatialUiComponentType.TEXT && it.bounds.contains(normalizedX, normalizedY)
                }
                SpatialAppSurfaceHit(
                    instanceId = app.instanceId,
                    componentId = component?.id,
                    normalizedX = normalizedX,
                    normalizedY = normalizedY,
                    worldPoint = point,
                    distance = point.distanceTo(sample.pose.position),
                )
            }
            .minByOrNull { it.distance }
    }

    private fun imageToViewTransform(info: CameraRuntimeInfo, width: Int, height: Int): ImageToViewTransform =
        ImageToViewTransform.create(
            imageWidth = info.intrinsics.imageWidth,
            imageHeight = info.intrinsics.imageHeight,
            rotationDegrees = info.relativeDisplayRotationDegrees,
            viewWidth = width,
            viewHeight = height,
            mirrorHorizontally = info.lensFacing == CameraFacing.FRONT,
        )

    private fun drawCameraBackground() {
        val info = cameraInfo
        val transform = info?.let { imageToViewTransform(it, viewWidth, viewHeight) }
        val screenCorners = arrayOf(
            Vec2(0.0, viewHeight.toDouble()),
            Vec2(viewWidth.toDouble(), viewHeight.toDouble()),
            Vec2(0.0, 0.0),
            Vec2(viewWidth.toDouble(), 0.0),
        )
        val uv = FloatArray(8)
        if (info != null && transform != null) {
            screenCorners.forEachIndexed { index, corner ->
                val pixel = transform.viewToImage(corner) ?: Vec2(0.0, 0.0)
                uv[index * 2] = (pixel.x / info.intrinsics.imageWidth).toFloat()
                uv[index * 2 + 1] = (pixel.y / info.intrinsics.imageHeight).toFloat()
            }
        } else {
            val fallback = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
            fallback.copyInto(uv)
        }
        cameraUvBuffer = ensureCapacity(cameraUvBuffer, uv.size)
        cameraUvBuffer.clear(); cameraUvBuffer.put(uv); cameraUvBuffer.position(0)
        cameraPositionBuffer.clear()
        cameraPositionBuffer.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        cameraPositionBuffer.position(0)

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(cameraProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId)
        GLES20.glUniform1i(cameraSamplerLocation, 0)
        GLES20.glUniformMatrix4fv(cameraMatrixLocation, 1, false, stMatrix, 0)
        GLES20.glEnableVertexAttribArray(cameraPositionLocation)
        GLES20.glVertexAttribPointer(cameraPositionLocation, 2, GLES20.GL_FLOAT, false, 0, cameraPositionBuffer)
        GLES20.glEnableVertexAttribArray(cameraTexCoordLocation)
        GLES20.glVertexAttribPointer(cameraTexCoordLocation, 2, GLES20.GL_FLOAT, false, 0, cameraUvBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(cameraPositionLocation)
        GLES20.glDisableVertexAttribArray(cameraTexCoordLocation)
    }

    private fun drawPointCloud(projection: FloatArray, view: FloatArray) {
        val vertices = mapPointVertices
        val colors = mapPointColors
        if (vertices.isEmpty()) return
        drawMesh(vertices, colors, multiply4(projection, view), GLES20.GL_POINTS)
    }

    private fun drawObject(
        objectValue: SpatialObject,
        projection: FloatArray,
        view: FloatArray,
        confidence: Double,
        selected: Boolean,
    ) {
        val halfSize = if (objectValue.kind == SpatialObjectKind.CUBE) 0.5 else 1.0
        val model = modelMatrix(
            objectValue.pose,
            objectValue.dimensions.x * objectValue.scale.x * halfSize,
            objectValue.dimensions.y * objectValue.scale.y * halfSize,
            objectValue.dimensions.z * objectValue.scale.z * halfSize,
        )
        val mvp = multiply4(projection, multiply4(view, model))
        val alpha = (0.45 + confidence * 0.55).toFloat().coerceIn(0.45f, 1f)
        val (vertices, colors) = when (objectValue.kind) {
            SpatialObjectKind.CUBE -> cubeMesh(alpha, selected)
            SpatialObjectKind.PANEL -> panelMesh(alpha, selected)
        }
        drawMesh(vertices, colors, mvp, GLES20.GL_TRIANGLES)
    }

    private fun drawSpatialApps(apps: List<SpatialAppInstance>, projection: FloatArray, view: FloatArray) {
        val visible = apps.filter { it.placement != null && it.lifecycle != SpatialAppLifecycle.CREATED }
        val visibleIds = visible.mapTo(mutableSetOf()) { it.instanceId }
        val staleIds = appTextures.keys.filterNot { it in visibleIds }
        staleIds.forEach { id ->
            appTextures.remove(id)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.textureId), 0) }
        }
        visible.forEach { app ->
            val placement = app.placement ?: return@forEach
            val textureId = appTextureFor(app) ?: return@forEach
            val model = modelMatrix(
                placement,
                app.spec.surfaceWidthUnits * 0.5,
                app.spec.surfaceHeightUnits * 0.5,
                0.001,
            )
            drawAppTexture(textureId, multiply4(projection, multiply4(view, model)))
        }
    }

    private fun appTextureFor(app: SpatialAppInstance): Int? {
        var texture = appTextures[app.instanceId]
        if (texture == null) {
            val generated = IntArray(1)
            GLES20.glGenTextures(1, generated, 0)
            if (generated[0] == 0) return null
            val created = AppTexture(generated[0], Long.MIN_VALUE)
            appTextures[app.instanceId] = created
            texture = created
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, created.textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        val cached = texture ?: return null
        if (cached.revision != app.surfaceRevision) {
            val bitmap = try {
                SpatialAppSurfaceCanvas.render(app)
            } catch (_: RuntimeException) {
                return null
            }
            try {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cached.textureId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                cached.revision = app.surfaceRevision
            } catch (_: RuntimeException) {
                return null
            } finally {
                bitmap.recycle()
            }
        }
        return cached.textureId
    }

    private fun drawAppTexture(textureId: Int, mvp: FloatArray) {
        val positions = floatArrayOf(
            -1f, -1f, 0f,
             1f, -1f, 0f,
            -1f,  1f, 0f,
             1f,  1f, 0f,
        )
        // Bitmap row zero is uploaded at texture V=0; TIP's camera-local +Y points down.
        val texCoords = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        appPositionBuffer.clear(); appPositionBuffer.put(positions); appPositionBuffer.position(0)
        appTexCoordBuffer.clear(); appTexCoordBuffer.put(texCoords); appTexCoordBuffer.position(0)
        GLES20.glUseProgram(appProgram)
        GLES20.glUniformMatrix4fv(appMvpLocation, 1, false, mvp, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(appSamplerLocation, 0)
        GLES20.glEnableVertexAttribArray(appPositionLocation)
        GLES20.glVertexAttribPointer(appPositionLocation, 3, GLES20.GL_FLOAT, false, 0, appPositionBuffer)
        GLES20.glEnableVertexAttribArray(appTexCoordLocation)
        GLES20.glVertexAttribPointer(appTexCoordLocation, 2, GLES20.GL_FLOAT, false, 0, appTexCoordBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(appPositionLocation)
        GLES20.glDisableVertexAttribArray(appTexCoordLocation)
    }

    private fun drawDebugGrid(projection: FloatArray, view: FloatArray) {
        val vertices = ArrayList<Float>()
        val colors = ArrayList<Float>()
        val gridZ = 2.0f
        val extent = 1.0f
        for (i in -5..5) {
            val value = i * 0.2f
            addLine(vertices, colors, -extent, value, gridZ, extent, value, gridZ, 0.32f, 0.40f, 0.46f, 0.30f)
            addLine(vertices, colors, value, -extent, gridZ, value, extent, gridZ, 0.32f, 0.40f, 0.46f, 0.30f)
        }
        addLine(vertices, colors, 0f, 0f, 0.7f, 0.36f, 0f, 0.7f, 1.0f, 0.30f, 0.28f, 0.95f)
        addLine(vertices, colors, 0f, 0f, 0.7f, 0f, 0.36f, 0.7f, 0.28f, 0.95f, 0.48f, 0.95f)
        addLine(vertices, colors, 0f, 0f, 0.7f, 0f, 0f, 1.06f, 0.32f, 0.58f, 1.0f, 0.95f)
        val mvp = multiply4(projection, view)
        drawMesh(vertices.toFloatArray(), colors.toFloatArray(), mvp, GLES20.GL_LINES)
    }

    private fun addLine(
        vertices: MutableList<Float>, colors: MutableList<Float>,
        x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float,
        r: Float, g: Float, b: Float, a: Float,
    ) {
        vertices.addAll(listOf(x1, y1, z1, x2, y2, z2))
        repeat(2) { colors.addAll(listOf(r, g, b, a)) }
    }

    private fun cubeMesh(alpha: Float, selected: Boolean): Pair<FloatArray, FloatArray> {
        val faces = listOf(
            floatArrayOf(-1f, -1f, -1f, 1f, -1f, -1f, 1f, 1f, -1f, -1f, -1f, -1f, 1f, 1f, -1f, -1f, 1f, -1f),
            floatArrayOf(-1f, -1f, 1f, 1f, 1f, 1f, 1f, -1f, 1f, -1f, -1f, 1f, -1f, 1f, 1f, 1f, 1f, 1f),
            floatArrayOf(-1f, -1f, -1f, -1f, -1f, 1f, -1f, 1f, 1f, -1f, -1f, -1f, -1f, 1f, 1f, -1f, 1f, -1f),
            floatArrayOf(1f, -1f, -1f, 1f, 1f, 1f, 1f, -1f, 1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f),
            floatArrayOf(-1f, -1f, -1f, 1f, -1f, 1f, 1f, -1f, -1f, -1f, -1f, -1f, -1f, -1f, 1f, 1f, -1f, 1f),
            floatArrayOf(-1f, 1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f, -1f, 1f, -1f, 1f, 1f, 1f, -1f, 1f, 1f),
        )
        val vertices = faces.flatMap { face -> face.asList() }.toFloatArray()
        val colors = ArrayList<Float>(36 * 4)
        val shades = if (selected) {
            listOf(
                floatArrayOf(1.00f, 0.82f, 0.24f), floatArrayOf(0.98f, 0.62f, 0.12f),
                floatArrayOf(1.00f, 0.72f, 0.18f), floatArrayOf(0.94f, 0.48f, 0.10f),
                floatArrayOf(1.00f, 0.88f, 0.34f), floatArrayOf(0.90f, 0.58f, 0.14f),
            )
        } else {
            listOf(
                floatArrayOf(0.15f, 0.83f, 0.72f), floatArrayOf(0.11f, 0.62f, 0.76f),
                floatArrayOf(0.16f, 0.72f, 0.55f), floatArrayOf(0.24f, 0.54f, 0.82f),
                floatArrayOf(0.12f, 0.66f, 0.78f), floatArrayOf(0.30f, 0.80f, 0.67f),
            )
        }
        shades.forEach { color -> repeat(6) { colors.addAll(listOf(color[0], color[1], color[2], alpha)) } }
        return vertices to colors.toFloatArray()
    }

    private fun panelMesh(alpha: Float, selected: Boolean): Pair<FloatArray, FloatArray> {
        val vertices = floatArrayOf(
            -0.5f, -0.5f, 0f, 0.5f, -0.5f, 0f, 0.5f, 0.5f, 0f,
            -0.5f, -0.5f, 0f, 0.5f, 0.5f, 0f, -0.5f, 0.5f, 0f,
        )
        val colors = FloatArray(24).also { values ->
            for (i in 0 until 6) {
                values[i * 4] = if (selected) 0.98f else 0.23f
                values[i * 4 + 1] = if (selected) 0.76f else 0.70f
                values[i * 4 + 2] = if (selected) 0.22f else 0.92f
                values[i * 4 + 3] = alpha * 0.72f
            }
        }
        return vertices to colors
    }

    private fun drawMesh(vertices: FloatArray, colors: FloatArray, mvp: FloatArray, primitive: Int) {
        if (vertices.isEmpty()) return
        positionBuffer = ensureCapacity(positionBuffer, vertices.size)
        colorBuffer = ensureCapacity(colorBuffer, colors.size)
        positionBuffer.clear(); positionBuffer.put(vertices); positionBuffer.position(0)
        colorBuffer.clear(); colorBuffer.put(colors); colorBuffer.position(0)
        GLES20.glUseProgram(objectProgram)
        GLES20.glUniformMatrix4fv(objectMvpLocation, 1, false, mvp, 0)
        GLES20.glUniform1f(objectPointSizeLocation, if (primitive == GLES20.GL_POINTS) 4f else 1f)
        GLES20.glEnableVertexAttribArray(objectPositionLocation)
        GLES20.glVertexAttribPointer(objectPositionLocation, 3, GLES20.GL_FLOAT, false, 0, positionBuffer)
        GLES20.glEnableVertexAttribArray(objectColorLocation)
        GLES20.glVertexAttribPointer(objectColorLocation, 4, GLES20.GL_FLOAT, false, 0, colorBuffer)
        GLES20.glDrawArrays(primitive, 0, vertices.size / 3)
        GLES20.glDisableVertexAttribArray(objectPositionLocation)
        GLES20.glDisableVertexAttribArray(objectColorLocation)
    }

    private fun modelMatrix(pose: RigidPose, sx: Double, sy: Double, sz: Double): FloatArray {
        val r = pose.orientation.toRotationMatrixRowMajor()
        return floatArrayOf(
            (r[0] * sx).toFloat(), (r[3] * sx).toFloat(), (r[6] * sx).toFloat(), 0f,
            (r[1] * sy).toFloat(), (r[4] * sy).toFloat(), (r[7] * sy).toFloat(), 0f,
            (r[2] * sz).toFloat(), (r[5] * sz).toFloat(), (r[8] * sz).toFloat(), 0f,
            pose.position.x.toFloat(), pose.position.y.toFloat(), pose.position.z.toFloat(), 1f,
        )
    }

    private fun multiply4(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (column in 0..3) {
            for (row in 0..3) {
                var value = 0f
                for (k in 0..3) value += a[k * 4 + row] * b[column * 4 + k]
                out[column * 4 + row] = value
            }
        }
        return out
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        check(status[0] == GLES20.GL_TRUE) { "GL program link failed: ${GLES20.glGetProgramInfoLog(program)}" }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "GL shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun ensureCapacity(buffer: FloatBuffer, floats: Int): FloatBuffer =
        if (buffer.capacity() >= floats) buffer else directFloatBuffer(max(floats, buffer.capacity() * 2))

    private fun directFloatBuffer(floats: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    companion object {
        private const val CAMERA_VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTextureMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTextureMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """
        private const val CAMERA_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uCameraTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uCameraTexture, vTexCoord);
            }
        """
        private const val OBJECT_VERTEX_SHADER = """
            attribute vec3 aPosition;
            attribute vec4 aColor;
            uniform mat4 uMvp;
            uniform float uPointSize;
            varying vec4 vColor;
            void main() {
                gl_Position = uMvp * vec4(aPosition, 1.0);
                gl_PointSize = uPointSize;
                vColor = aColor;
            }
        """
        private const val OBJECT_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec4 vColor;
            void main() {
                gl_FragColor = vColor;
            }
        """
        private const val APP_VERTEX_SHADER = """
            attribute vec3 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uMvp;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvp * vec4(aPosition, 1.0);
                vTexCoord = aTexCoord;
            }
        """
        private const val APP_FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uAppTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uAppTexture, vTexCoord);
            }
        """
    }
}
