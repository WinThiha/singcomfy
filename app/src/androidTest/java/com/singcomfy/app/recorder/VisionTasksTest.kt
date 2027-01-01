package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the real JNI library and bundled models without a camera or a person's image. */
class VisionTasksTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun model(name: String) = BaseOptions.builder().setModelAssetPath("vision/$name").build()
    private fun frame() = BitmapImageBuilder(
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) },
    ).build()

    @Test fun faceAndClapModelsCanProcessCpuFrames() {
        val face = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(model("face_landmarker.task")).setRunningMode(RunningMode.VIDEO).build()
        FaceLandmarker.createFromOptions(context, face).use { detector ->
            frame().use { assertTrue(detector.detectForVideo(it, 1L).faceLandmarks().isEmpty()) }
        }
        val hand = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(model("hand_landmarker.task")).setRunningMode(RunningMode.VIDEO).setNumHands(2).build()
        HandLandmarker.createFromOptions(context, hand).use { detector ->
            frame().use { assertTrue(detector.detectForVideo(it, 1L).landmarks().isEmpty()) }
        }
    }

    @Test fun selfieModelReturnsAFiniteCpuMask() {
        val options = ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(model("selfie_segmenter.tflite")).setRunningMode(RunningMode.VIDEO)
            .setOutputConfidenceMasks(true).setOutputCategoryMask(false).build()
        ImageSegmenter.createFromOptions(context, options).use { segmenter ->
            frame().use { image ->
                val masks = segmenter.segmentForVideo(image, 1L).confidenceMasks().get()
                try {
                    val mask = masks.first()
                    val values = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    assertTrue(mask.width > 0 && mask.height > 0)
                    assertTrue((0 until mask.width * mask.height).all { values.get(it).isFinite() })
                } finally {
                    masks.forEach { it.close() }
                }
            }
        }
    }
}
