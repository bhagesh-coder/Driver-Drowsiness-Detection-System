package com.safeDrive.face

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.framework.image.MPImage

class FaceLandmarkerHelper(
    private val listener: FaceLandmarkerListener
) {

    private val TAG = "FaceLandmarkerHelper"
    private var faceLandmarker: FaceLandmarker? = null

    fun setupFaceLandmarker(context: Context) {
        try {
            val baseOptions = BaseOptions.builder()
                .setDelegate(Delegate.CPU)
                .setModelAssetPath("face_landmarker_with_blendshapes.task")
                .build()

            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setNumFaces(1)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setResultListener { result: FaceLandmarkerResult, input: MPImage ->
                    processFaceLandmarkerResult(result)
                }
                .setErrorListener { e ->
                    Log.e(TAG, "MediaPipe error: $e")
                }
                .build()

            faceLandmarker = FaceLandmarker.createFromOptions(context, options)

            listener.onStatusUpdate("Ready", "Landmarker Loaded Successfully")

        } catch (e: Exception) {
            Log.e(TAG, "Landmarker init failed: ${e.message}")
            listener.onStatusUpdate("ERROR", "Init Failed: ${e.message}")
        }
    }

    private fun processFaceLandmarkerResult(result: FaceLandmarkerResult) {
        listener.onResults(result)
    }

    interface FaceLandmarkerListener {
        fun onResults(result: FaceLandmarkerResult)
        fun onStatusUpdate(status: String, message: String)
    }
}
