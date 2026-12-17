package dev.tip.spatial.tracking

import android.os.SystemClock
import dev.tip.core.camera.CameraIntrinsics
import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.spatial.camera.GrayCameraFrame
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.DMatch
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Point3
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import kotlin.math.abs
import kotlin.math.max

/**
 * Local monocular visual odometry front end. Initialization is two-view geometry; subsequent
 * camera-to-map poses are solved with local-map PnP/RANSAC. Translation is in arbitrary map units.
 * This class does not implement loop closure, persistent mapping, metric scale, or inertial position.
 */
class OpenCvVisualOdometry(
    private val intrinsics: CameraIntrinsics,
    private val maximumLandmarks: Int = 1800,
) : AutoCloseable {
    data class Result(
        val timestampNs: Long,
        val pose: RigidPose?,
        val positionValid: Boolean,
        val orientationValid: Boolean,
        val features: Int,
        val matches: Int,
        val inliers: Int,
        val initialized: Boolean,
        val mapLandmarks: Int,
        val mapPointsUpdate: List<Vec3>?,
        val processingMs: Double,
        val message: String,
    )

    private data class FeatureFrame(
        val timestampNs: Long,
        val keypoints: Array<org.opencv.core.KeyPoint>,
        val descriptors: Mat,
        val pose: RigidPose,
    )

    private data class Landmark(val point: Vec3, val descriptor: ByteArray)
    private data class MatchResult(val matches: List<DMatch>)
    private data class RelativeGeometry(
        val rotationPreviousToCurrent: DoubleArray,
        val translationPreviousToCurrent: Vec3,
        val mask: ByteArray,
        val inlierCount: Int,
    )

    private val orb = ORB.create(900, 1.2f, 8, 20, 0, 2, ORB.HARRIS_SCORE, 31, 18)
    private val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
    private val cameraMatrix = Mat(3, 3, CvType.CV_64F)
    private val identityMatrix = Mat.eye(3, 3, CvType.CV_64F)
    private val distortionCoefficients = org.opencv.core.MatOfDouble()
    private val gray = Mat()
    private val mapLandmarks = ArrayList<Landmark>()
    private var previousFrame: FeatureFrame? = null
    private var keyframe: FeatureFrame? = null
    private var framesSinceKeyframe = 0
    private var mapRevision = 0L
    private var publishedMapRevision = -1L
    private var closed = false

    init {
        require(maximumLandmarks >= 32)
        cameraMatrix.put(
            0, 0,
            intrinsics.fx, intrinsics.skew, intrinsics.cx,
            0.0, intrinsics.fy, intrinsics.cy,
            0.0, 0.0, 1.0,
        )
        if (intrinsics.distortion.isNotEmpty()) {
            distortionCoefficients.fromArray(*intrinsics.distortion.toDoubleArray())
        }
    }

    @Synchronized
    fun process(frame: GrayCameraFrame): Result {
        check(!closed) { "Visual odometry has been closed" }
        val startNs = SystemClock.elapsedRealtimeNanos()
        if (frame.width != intrinsics.imageWidth || frame.height != intrinsics.imageHeight) {
            resetInternal()
            return result(
                timestampNs = frame.cameraTimestampNs,
                pose = null,
                positionValid = false,
                orientationValid = false,
                features = 0,
                matches = 0,
                inliers = 0,
                initialized = false,
                startNs = startNs,
                message = "Frame size changed; reinitialize",
            )
        }

        var ownedDescriptors: Mat? = null
        return try {
            gray.create(frame.height, frame.width, CvType.CV_8UC1)
            gray.put(0, 0, frame.luma)
            val keypointMat = org.opencv.core.MatOfKeyPoint()
            val descriptors = Mat()
            ownedDescriptors = descriptors
            val emptyMask = Mat()
            val keypoints = try {
                orb.detectAndCompute(gray, emptyMask, keypointMat, descriptors)
                keypointMat.toArray()
            } finally {
                emptyMask.release()
                keypointMat.release()
            }
            if (descriptors.empty() || keypoints.size < 8) {
                descriptors.release()
                ownedDescriptors = null
                failureWithoutFeatures(frame, keypoints.size, startNs)
            } else {
                val current = FeatureFrame(frame.cameraTimestampNs, keypoints, descriptors, RigidPose.IDENTITY)
                val output = if (mapLandmarks.isEmpty()) initializeFromTwoViews(current, startNs)
                else estimateFromLocalMap(current, startNs)
                // Successful paths either retain this descriptor as the rolling frame or release it.
                ownedDescriptors = null
                output
            }
        } catch (error: Exception) {
            ownedDescriptors?.release()
            Result(
                timestampNs = frame.cameraTimestampNs,
                pose = null,
                positionValid = false,
                orientationValid = false,
                features = 0,
                matches = 0,
                inliers = 0,
                initialized = mapLandmarks.isNotEmpty(),
                mapLandmarks = mapLandmarks.size,
                mapPointsUpdate = consumeMapUpdate(),
                processingMs = elapsedMs(startNs),
                message = "OpenCV frame failed: ${error.message ?: error.javaClass.simpleName}",
            )
        }
    }

    @Synchronized
    fun reset() {
        check(!closed)
        resetInternal()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        releaseFrames()
        mapLandmarks.clear()
        gray.release()
        cameraMatrix.release()
        identityMatrix.release()
        distortionCoefficients.release()
        orb.clear()
        matcher.clear()
    }

    private fun initializeFromTwoViews(current: FeatureFrame, startNs: Long): Result {
        val previous = previousFrame
        if (previous == null) {
            previousFrame = current
            return result(current, null, false, false, 0, 0, false, startNs, "Collecting initial frame pair")
        }

        val pair = ratioMatches(previous.descriptors, current.descriptors)
        if (pair.matches.size < 12) {
            replacePrevious(current)
            return result(current, null, false, false, pair.matches.size, 0, false, startNs, "Insufficient initial feature matches")
        }

        val geometry = estimateRelativeGeometry(previous, current, pair.matches)
        val parallaxPx = medianPixelFlow(previous, current, pair.matches)
        if (geometry == null || geometry.inlierCount < 18 || parallaxPx < 0.6) {
            replacePrevious(current)
            return result(
                current, null, false, false, pair.matches.size,
                geometry?.inlierCount ?: 0, false, startNs,
                "Waiting for parallax and a robust two-view solution",
            )
        }

        val pose = poseFromRelativeGeometry(geometry.rotationPreviousToCurrent, geometry.translationPreviousToCurrent)
        val origin = previous.copy(pose = RigidPose.IDENTITY, descriptors = previous.descriptors.clone())
        val pointCount = triangulateAndAdd(
            first = origin,
            second = current.copy(pose = pose),
            matches = pair.matches,
            inlierMask = geometry.mask,
            maxAdd = maximumLandmarks,
        )
        val complete = pointCount >= 16
        if (complete) {
            keyframe?.descriptors?.release()
            keyframe = origin
            replacePrevious(current.copy(pose = pose))
        } else {
            // Do not mix partial points from different arbitrary origins. Retry initialization from
            // the next pair with a fresh local origin if triangulation support is too small.
            mapLandmarks.clear()
            mapRevision++
            origin.descriptors.release()
            replacePrevious(current.copy(pose = RigidPose.IDENTITY))
        }
        framesSinceKeyframe = 0

        return result(
            current, pose, complete, true, pair.matches.size,
            geometry.inlierCount, complete, startNs,
            if (complete) "Two-view map initialized; scale is arbitrary" else "Two-view geometry found; retrying map initialization",
        )
    }

    private fun estimateFromLocalMap(current: FeatureFrame, startNs: Long): Result {
        val previous = previousFrame
        val mapDescriptors = descriptorMatrix(mapLandmarks)
        val mapMatches = try {
            ratioMatches(mapDescriptors, current.descriptors, ratio = 0.78)
        } finally {
            mapDescriptors.release()
        }
        val uniqueMatches = mapMatches.matches.distinctBy { it.trainIdx }
        var pose: RigidPose? = null
        var pnpInliers = 0
        var positionValid = false
        var orientationValid = false
        var message = "Local map has insufficient correspondences"
        var usedCurrentFeatures = emptySet<Int>()

        if (uniqueMatches.size >= 8) {
            val objectPoints = MatOfPoint3f(*uniqueMatches.map { match ->
                val p = mapLandmarks[match.queryIdx].point
                Point3(p.x, p.y, p.z)
            }.toTypedArray())
            val imagePoints = MatOfPoint2f(*uniqueMatches.map { match ->
                current.keypoints[match.trainIdx].pt
            }.toTypedArray())
            val rvec = Mat()
            val tvec = Mat()
            val inlierIndices = Mat()
            try {
                val solved = Calib3d.solvePnPRansac(
                    objectPoints,
                    imagePoints,
                    cameraMatrix,
                    distortionCoefficients,
                    rvec,
                    tvec,
                    false,
                    120,
                    3.0f,
                    0.995,
                    inlierIndices,
                    Calib3d.SOLVEPNP_EPNP,
                )
                pnpInliers = if (solved) inlierIndices.total().toInt() else 0
                if (solved && pnpInliers >= 12) {
                    pose = poseFromWorldToCamera(rvec, tvec)
                    positionValid = pose?.isFinite() == true
                    orientationValid = positionValid
                    message = if (positionValid) "Local-map PnP pose valid; scale remains arbitrary" else "PnP returned a non-finite pose"
                    val inlierIndexValues = IntArray(pnpInliers)
                    inlierIndices.get(0, 0, inlierIndexValues)
                    usedCurrentFeatures = inlierIndexValues.toList().mapNotNull { index ->
                        uniqueMatches.getOrNull(index)?.trainIdx
                    }.toSet()
                } else {
                    message = "PnP/RANSAC support below the position gate"
                }
            } finally {
                objectPoints.release()
                imagePoints.release()
                rvec.release()
                tvec.release()
                inlierIndices.release()
            }
        }

        if (positionValid && pose != null) {
            val oldKeyframe = keyframe
            if (oldKeyframe != null) {
                val keyframeMatches = ratioMatches(oldKeyframe.descriptors, current.descriptors, ratio = 0.78)
                val parallax = medianPixelFlow(oldKeyframe, current, keyframeMatches.matches)
                framesSinceKeyframe++
                val moved = pose.position.distanceTo(oldKeyframe.pose.position) > 0.08
                val aged = current.timestampNs - oldKeyframe.timestampNs > 1_200_000_000L && parallax > 4.0
                if ((moved || aged || framesSinceKeyframe >= 45) && parallax > 1.5 && keyframeMatches.matches.size >= 18) {
                    val added = triangulateAndAdd(
                        first = oldKeyframe,
                        second = current.copy(pose = pose),
                        matches = keyframeMatches.matches,
                        inlierMask = null,
                        maxAdd = (maximumLandmarks - mapLandmarks.size).coerceAtLeast(0),
                        skipCurrentFeatureIndices = usedCurrentFeatures,
                    )
                    if (added >= 8 || framesSinceKeyframe >= 45) {
                        oldKeyframe.descriptors.release()
                        keyframe = current.copy(pose = pose, descriptors = current.descriptors.clone())
                        framesSinceKeyframe = 0
                    }
                }
            }
        } else {
            val rotationPose = estimateRotationOnly(previous, current)
            if (rotationPose != null) {
                pose = rotationPose
                orientationValid = true
                message += "; visual rotation only, position invalid"
            }
        }

        val allMatches = if (uniqueMatches.isNotEmpty()) uniqueMatches else mapMatches.matches
        val finalFrame = current.copy(pose = pose ?: previous?.pose ?: RigidPose.IDENTITY)
        replacePrevious(finalFrame)
        return result(
            current,
            pose,
            positionValid,
            orientationValid,
            allMatches.size,
            pnpInliers,
            initialized = true,
            startNs = startNs,
            message = message,
        )
    }

    private fun failureWithoutFeatures(frame: GrayCameraFrame, featureCount: Int, startNs: Long): Result {
        val previous = previousFrame
        val pose = previous?.pose
        return result(
            timestampNs = frame.cameraTimestampNs,
            pose = pose,
            positionValid = false,
            orientationValid = false,
            features = featureCount,
            matches = 0,
            inliers = 0,
            initialized = mapLandmarks.isNotEmpty(),
            startNs = startNs,
            message = "No usable ORB descriptors; position invalid",
        )
    }

    private fun estimateRelativeGeometry(
        first: FeatureFrame,
        second: FeatureFrame,
        matches: List<DMatch>,
    ): RelativeGeometry? {
        val firstPixels = matches.map { first.keypoints[it.queryIdx].pt }
        val secondPixels = matches.map { second.keypoints[it.trainIdx].pt }
        val firstNormalized = undistort(firstPixels)
        val secondNormalized = undistort(secondPixels)
        val firstPoints = MatOfPoint2f(*firstNormalized)
        val secondPoints = MatOfPoint2f(*secondNormalized)
        val essentialMask = Mat()
        var essential: Mat? = null
        var rotation: Mat? = null
        var translation: Mat? = null
        var inlierMask: Mat? = null
        try {
            val essentialMatrix = Calib3d.findEssentialMat(
                firstPoints,
                secondPoints,
                identityMatrix,
                Calib3d.RANSAC,
                0.999,
                max(1.5 / intrinsics.fx, 1.5 / intrinsics.fy),
                1000,
                essentialMask,
            )
            essential = essentialMatrix
            if (essentialMatrix.empty()) return null

            val rotationMatrix = Mat()
            rotation = rotationMatrix
            val translationVector = Mat()
            translation = translationVector
            val recoverMask = essentialMask.clone()
            inlierMask = recoverMask
            val inlierCount = Calib3d.recoverPose(
                essentialMatrix,
                firstPoints,
                secondPoints,
                identityMatrix,
                rotationMatrix,
                translationVector,
                recoverMask,
            )
            val rawMask = ByteArray(matches.size)
            recoverMask.get(0, 0, rawMask)
            val maskBytes = ByteArray(matches.size) { index -> if (rawMask[index].toInt() != 0) 1 else 0 }
            return if (inlierCount >= 8) RelativeGeometry(
                rotationPreviousToCurrent = readMat3(rotationMatrix),
                translationPreviousToCurrent = Vec3(
                    translationVector.get(0, 0)[0],
                    translationVector.get(1, 0)[0],
                    translationVector.get(2, 0)[0],
                ),
                mask = maskBytes,
                inlierCount = inlierCount,
            ) else null
        } finally {
            firstPoints.release()
            secondPoints.release()
            essentialMask.release()
            essential?.release()
            rotation?.release()
            translation?.release()
            inlierMask?.release()
        }
    }

    private fun estimateRotationOnly(previous: FeatureFrame?, current: FeatureFrame): RigidPose? {
        if (previous == null) return null
        val matches = ratioMatches(previous.descriptors, current.descriptors, ratio = 0.8).matches
        if (matches.size < 12) return null
        val geometry = estimateRelativeGeometry(previous, current, matches) ?: return null
        if (geometry.inlierCount < 12) return null
        val previousOrientation = previous.pose.orientation
        val relative = Quaternion.fromRotationMatrix(geometry.rotationPreviousToCurrent)
        // recoverPose returns X_current = R * X_previous + t; camera-to-world orientation is R^T.
        val currentOrientation = (previousOrientation * relative.conjugate()).normalized()
        return RigidPose(previous.pose.position, currentOrientation)
    }

    private fun triangulateAndAdd(
        first: FeatureFrame,
        second: FeatureFrame,
        matches: List<DMatch>,
        inlierMask: ByteArray?,
        maxAdd: Int,
        skipCurrentFeatureIndices: Set<Int> = emptySet(),
    ): Int {
        if (maxAdd <= 0 || matches.isEmpty()) return 0
        val selectedIndices = matches.indices.filter { index ->
            (inlierMask == null || inlierMask.getOrNull(index) == 1.toByte()) &&
                matches[index].trainIdx !in skipCurrentFeatureIndices
        }
        if (selectedIndices.size < 8) return 0

        val selectedMatches = selectedIndices.map(matches::get)
        val firstPixels = selectedMatches.map { first.keypoints[it.queryIdx].pt }
        val secondPixels = selectedMatches.map { second.keypoints[it.trainIdx].pt }
        val normalizedFirst = undistort(firstPixels)
        val normalizedSecond = undistort(secondPixels)
        val firstPoints = MatOfPoint2f(*normalizedFirst)
        val secondPoints = MatOfPoint2f(*normalizedSecond)
        val firstExtrinsic = worldToCamera(first.pose)
        val secondExtrinsic = worldToCamera(second.pose)
        val projectionFirst = extrinsicMatrix(firstExtrinsic.first, firstExtrinsic.second)
        val projectionSecond = extrinsicMatrix(secondExtrinsic.first, secondExtrinsic.second)
        val homogeneous = Mat()
        try {
            Calib3d.triangulatePoints(projectionFirst, projectionSecond, firstPoints, secondPoints, homogeneous)
            if (homogeneous.rows() != 4 || homogeneous.cols() != selectedMatches.size) return 0
            var added = 0
            for (column in 0 until homogeneous.cols()) {
                if (added >= maxAdd || mapLandmarks.size >= maximumLandmarks) break
                val w = homogeneous.get(3, column)[0]
                if (!w.isFinite() || abs(w) < 1e-9) continue
                val point = Vec3(
                    homogeneous.get(0, column)[0] / w,
                    homogeneous.get(1, column)[0] / w,
                    homogeneous.get(2, column)[0] / w,
                )
                if (!point.isFinite()) continue
                val pointFirst = transform(firstExtrinsic.first, firstExtrinsic.second, point)
                val pointSecond = transform(secondExtrinsic.first, secondExtrinsic.second, point)
                if (pointFirst.z <= 0.05 || pointSecond.z <= 0.05) continue
                if (point.norm() > 200.0) continue

                val firstObserved = normalizedFirst[column]
                val secondObserved = normalizedSecond[column]
                val errorFirst = reprojectionErrorPx(pointFirst, firstObserved)
                val errorSecond = reprojectionErrorPx(pointSecond, secondObserved)
                if (errorFirst > 3.5 || errorSecond > 3.5) continue

                val descriptor = descriptorBytes(second.descriptors, selectedMatches[column].trainIdx) ?: continue
                mapLandmarks += Landmark(point, descriptor)
                added++
            }
            if (added > 0) mapRevision++
            return added
        } finally {
            firstPoints.release()
            secondPoints.release()
            projectionFirst.release()
            projectionSecond.release()
            homogeneous.release()
        }
    }

    private fun ratioMatches(query: Mat, train: Mat, ratio: Double = 0.76): MatchResult {
        if (query.empty() || train.empty()) return MatchResult(emptyList())
        val pairMatches = ArrayList<MatOfDMatch>()
        matcher.knnMatch(query, train, pairMatches, 2)
        val accepted = ArrayList<DMatch>()
        try {
            for (pair in pairMatches) {
                val candidates = pair.toArray()
                if (candidates.size >= 2 && candidates[0].distance < ratio * candidates[1].distance) {
                    accepted += candidates[0]
                }
            }
        } finally {
            pairMatches.forEach { it.release() }
        }
        val unique = accepted.sortedBy { it.distance }.distinctBy { it.trainIdx }
        return MatchResult(unique)
    }

    private fun medianPixelFlow(first: FeatureFrame, second: FeatureFrame, matches: List<DMatch>): Double {
        if (matches.isEmpty()) return 0.0
        val distances = matches.map { match ->
            val a = first.keypoints[match.queryIdx].pt
            val b = second.keypoints[match.trainIdx].pt
            val dx = a.x - b.x
            val dy = a.y - b.y
            kotlin.math.sqrt(dx * dx + dy * dy)
        }.sorted()
        return distances[distances.size / 2]
    }

    private fun undistort(points: List<Point>): Array<Point> {
        if (points.isEmpty()) return emptyArray()
        val input = MatOfPoint2f(*points.toTypedArray())
        val output = MatOfPoint2f()
        try {
            Calib3d.undistortPoints(input, output, cameraMatrix, distortionCoefficients)
            return output.toArray()
        } finally {
            input.release()
            output.release()
        }
    }

    private fun descriptorMatrix(landmarks: List<Landmark>): Mat {
        if (landmarks.isEmpty()) return Mat()
        val result = Mat(landmarks.size, 32, CvType.CV_8UC1)
        val bytes = ByteArray(landmarks.size * 32)
        landmarks.forEachIndexed { index, landmark ->
            System.arraycopy(landmark.descriptor, 0, bytes, index * 32, minOf(32, landmark.descriptor.size))
        }
        result.put(0, 0, bytes)
        return result
    }

    private fun descriptorBytes(descriptors: Mat, rowIndex: Int): ByteArray? {
        if (rowIndex !in 0 until descriptors.rows() || descriptors.cols() < 32) return null
        val row = descriptors.row(rowIndex)
        val bytes = ByteArray(32)
        return try {
            row.get(0, 0, bytes)
            bytes
        } finally {
            row.release()
        }
    }

    private fun poseFromRelativeGeometry(rotationPreviousToCurrent: DoubleArray, translation: Vec3): RigidPose {
        val cameraToWorldRotation = transpose(rotationPreviousToCurrent)
        val orientation = Quaternion.fromRotationMatrix(cameraToWorldRotation)
        val position = orientation.rotate(-translation)
        return RigidPose(position, orientation)
    }

    private fun poseFromWorldToCamera(rvec: Mat, tvec: Mat): RigidPose {
        val rotationMat = Mat()
        Calib3d.Rodrigues(rvec, rotationMat)
        try {
            val cameraFromWorld = readMat3(rotationMat)
            val worldFromCamera = transpose(cameraFromWorld)
            val translation = Vec3(
                tvec.get(0, 0)[0], tvec.get(1, 0)[0], tvec.get(2, 0)[0],
            )
            val orientation = Quaternion.fromRotationMatrix(worldFromCamera)
            return RigidPose(orientation.rotate(-translation), orientation)
        } finally {
            rotationMat.release()
        }
    }

    private fun worldToCamera(pose: RigidPose): Pair<DoubleArray, Vec3> {
        val cameraFromWorld = transpose(pose.orientation.toRotationMatrixRowMajor())
        val translation = multiply(cameraFromWorld, -pose.position)
        return cameraFromWorld to translation
    }

    private fun extrinsicMatrix(rotation: DoubleArray, translation: Vec3): Mat {
        val result = Mat(3, 4, CvType.CV_64F)
        for (row in 0..2) {
            for (column in 0..2) result.put(row, column, rotation[row * 3 + column])
        }
        result.put(0, 3, translation.x)
        result.put(1, 3, translation.y)
        result.put(2, 3, translation.z)
        return result
    }

    private fun transform(rotation: DoubleArray, translation: Vec3, point: Vec3): Vec3 =
        multiply(rotation, point) + translation

    private fun reprojectionErrorPx(pointCamera: Vec3, observedNormalized: Point): Double {
        if (pointCamera.z <= 1e-9) return Double.POSITIVE_INFINITY
        val x = pointCamera.x / pointCamera.z
        val y = pointCamera.y / pointCamera.z
        val dx = (x - observedNormalized.x) * intrinsics.fx
        val dy = (y - observedNormalized.y) * intrinsics.fy
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun readMat3(matrix: Mat): DoubleArray = DoubleArray(9) { index ->
        matrix.get(index / 3, index % 3)[0]
    }

    private fun transpose(matrix: DoubleArray): DoubleArray {
        require(matrix.size == 9)
        return doubleArrayOf(
            matrix[0], matrix[3], matrix[6],
            matrix[1], matrix[4], matrix[7],
            matrix[2], matrix[5], matrix[8],
        )
    }

    private fun multiply(matrix: DoubleArray, vector: Vec3): Vec3 = Vec3(
        matrix[0] * vector.x + matrix[1] * vector.y + matrix[2] * vector.z,
        matrix[3] * vector.x + matrix[4] * vector.y + matrix[5] * vector.z,
        matrix[6] * vector.x + matrix[7] * vector.y + matrix[8] * vector.z,
    )

    private fun replacePrevious(frame: FeatureFrame) {
        previousFrame?.descriptors?.release()
        previousFrame = frame
    }

    private fun result(
        frame: FeatureFrame,
        pose: RigidPose?,
        positionValid: Boolean,
        orientationValid: Boolean,
        matches: Int,
        inliers: Int,
        initialized: Boolean,
        startNs: Long,
        message: String,
    ) = result(
        timestampNs = frame.timestampNs,
        pose = pose,
        positionValid = positionValid,
        orientationValid = orientationValid,
        features = frame.keypoints.size,
        matches = matches,
        inliers = inliers.coerceAtMost(matches),
        initialized = initialized,
        startNs = startNs,
        message = message,
    )

    private fun result(
        timestampNs: Long,
        pose: RigidPose?,
        positionValid: Boolean,
        orientationValid: Boolean,
        features: Int,
        matches: Int,
        inliers: Int,
        initialized: Boolean,
        startNs: Long,
        message: String,
    ) = Result(
        timestampNs = timestampNs,
        pose = pose,
        positionValid = positionValid,
        orientationValid = orientationValid,
        features = features,
        matches = matches,
        inliers = inliers.coerceAtMost(matches),
        initialized = initialized,
        mapLandmarks = mapLandmarks.size,
        mapPointsUpdate = consumeMapUpdate(),
        processingMs = elapsedMs(startNs),
        message = message,
    )

    private fun consumeMapUpdate(): List<Vec3>? {
        if (mapRevision == publishedMapRevision) return null
        publishedMapRevision = mapRevision
        return mapLandmarks.map { it.point }
    }

    private fun elapsedMs(startNs: Long): Double = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000.0

    private fun resetInternal() {
        releaseFrames()
        mapLandmarks.clear()
        mapRevision++
        framesSinceKeyframe = 0
    }

    private fun releaseFrames() {
        previousFrame?.descriptors?.release()
        previousFrame = null
        keyframe?.descriptors?.release()
        keyframe = null
    }
}
