package com.example.arduinoreceiver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

class DrowsinessProcessor(private val listener: DrowsinessListener) : ImageAnalysis.Analyzer {

    private var earThreshold = 0.22f
    private val drowsinessFrameLimit = 70
    private val tag = "DrowsinessProcessor"

    private var drowsyFramesCount = 0
    private var faceLandmarker: FaceLandmarker? = null

    private var emaEar = -1f
    private val emaAlpha = 0.20f
    private val minValidEAR = 0.03f

    // --- Convert ImageProxy to Bitmap ---
    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val yBuffer = image.planes[0].buffer
            val uBuffer = image.planes[1].buffer
            val vBuffer = image.planes[2].buffer

            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()

            val nv21 = ByteArray(ySize + uSize + vSize)
            yBuffer.get(nv21, 0, ySize)
            vBuffer.get(nv21, ySize, vSize)
            uBuffer.get(nv21, ySize + vSize, uSize)

            val yuvImage = android.graphics.YuvImage(
                nv21, android.graphics.ImageFormat.NV21,
                image.width, image.height, null
            )
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(android.graphics.Rect(0, 0, image.width, image.height), 90, out)
            val imageBytes = out.toByteArray()
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
        } catch (e: Exception) {
            Log.e(tag, "Bitmap conversion failed", e)
            null
        }
    }

    // --- Rotate & mirror bitmap for front camera ---
    private fun rotateBitmap(bitmap: Bitmap, rotation: Int, mirror: Boolean = true): Bitmap {
        val matrix = Matrix()
        if (rotation != 0) matrix.postRotate(rotation.toFloat())
        if (mirror) matrix.postScale(-1f, 1f, bitmap.width / 2f, bitmap.height / 2f)
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun bitmapToMPImage(bitmap: Bitmap): MPImage = BitmapImageBuilder(bitmap).build()

    fun initialize(context: Context) {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("face_landmarker.task")
                .build()

            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.VIDEO)
                .setNumFaces(1)
                .build()

            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
            listener.onStatusUpdate("Ready", "Face detection active")
        } catch (e: Exception) {
            Log.e(tag, "Initialization failed", e)
            listener.onStatusUpdate("ERROR", "Init failed: ${e.message}")
        }
    }

    override fun analyze(image: ImageProxy) {
        if (faceLandmarker == null) {
            image.close()
            return
        }

        val bitmap = imageProxyToBitmap(image) ?: run { image.close(); return }
        val rotated = rotateBitmap(bitmap, image.imageInfo.rotationDegrees)
        val mpImage = bitmapToMPImage(rotated)

        try {
            val result = faceLandmarker!!.detectForVideo(mpImage, System.currentTimeMillis())
            processResult(result)
        } catch (e: Exception) {
            Log.e(tag, "detectForVideo() failed", e)
        } finally {
            image.close()
        }
    }

    private fun processResult(result: FaceLandmarkerResult) {
        val landmarksList = result.faceLandmarks()
        if (landmarksList.isEmpty() || landmarksList[0].isEmpty()) {
            resetDrowsiness("No face")
            return
        }

        val face = landmarksList[0]

        // Eye indices
        val leftEye = listOf(33, 160, 158, 133, 153, 144)
        val rightEye = listOf(362, 385, 387, 263, 373, 380)

        val left = leftEye.mapNotNull { face.getOrNull(it) }
        val right = rightEye.mapNotNull { face.getOrNull(it) }

        if (left.size < 6 || right.size < 6) {
            resetDrowsiness("Eyes not visible")
            return
        }

        val earLeft = calculateEAR(left)
        val earRight = calculateEAR(right)

        val leftValid = earLeft in minValidEAR..1.0f
        val rightValid = earRight in minValidEAR..1.0f

        val chosenEar = when {
            leftValid && rightValid -> (earLeft + earRight) / 2f
            leftValid -> earLeft
            rightValid -> earRight
            else -> 1f
        }

        // EMA update: only if EAR decreases or first frame
        emaEar = if (emaEar < 0f || chosenEar < emaEar) {
            emaAlpha * chosenEar + (1f - emaAlpha) * emaEar
        } else {
            emaEar * (1f - emaAlpha) + emaAlpha * chosenEar
        }

        val facingCamera = isFacingCamera(face)

        Log.d(tag, "EAR L: %.3f | R: %.3f | Smoothed: %.3f | Thresh: %.2f | Facing: %s"
            .format(earLeft, earRight, emaEar, earThreshold, facingCamera))

        if (emaEar < earThreshold && facingCamera) {
            drowsyFramesCount++
            listener.onStatusUpdate(
                "Drowsy",
                "EAR: %.2f (%d/%d)".format(emaEar, drowsyFramesCount, drowsinessFrameLimit)
            )
            if (drowsyFramesCount >= drowsinessFrameLimit) {
                Handler(Looper.getMainLooper()).post {
                    try {
                        listener.onDrowsinessDetected()
                    } catch (e: Exception) {
                        Log.e(tag, "onDrowsinessDetected failed", e)
                    }
                }
                drowsyFramesCount = 0
                emaEar = earThreshold + 0.05f
            }
        } else {
            resetDrowsiness(if (facingCamera) "Awake" else "Look Forward")
        }
    }

    private fun resetDrowsiness(status: String) {
        drowsyFramesCount = 0
        listener.onStatusUpdate(status, "EAR: %.2f".format(emaEar.coerceAtLeast(0f)))
    }

    private fun calculateEAR(eye: List<NormalizedLandmark>): Float {
        val v1 = dist(eye[1], eye[5])
        val v2 = dist(eye[2], eye[4])
        val h = dist(eye[0], eye[3])
        return if (h < 1e-5f) 1f else (v1 + v2) / (2.0f * h)
    }

    private fun dist(p1: NormalizedLandmark, p2: NormalizedLandmark): Float {
        val dx = p1.x() - p2.x()
        val dy = p1.y() - p2.y()
        return sqrt(dx * dx + dy * dy)
    }

    private fun isFacingCamera(face: List<NormalizedLandmark>): Boolean {
        if (face.size < 10) return false
        val leftEyeCenter = listOf(33, 133).map { face[it] }.averageBy { it.x() }
        val rightEyeCenter = listOf(362, 263).map { face[it] }.averageBy { it.x() }
        val noseTip = face[1]
        val midEyeX = (leftEyeCenter + rightEyeCenter) / 2
        val offset = abs(noseTip.x() - midEyeX)
        return offset < 0.09f
    }

    private fun List<NormalizedLandmark>.averageBy(selector: (NormalizedLandmark) -> Float): Float {
        if (this.isEmpty()) return 0f
        return this.map(selector).average().toFloat()
    }

    fun close() {
        faceLandmarker?.close()
        faceLandmarker = null
    }
}
