package com.autorefresh.drama.vision

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.tasks.await

/**
 * 100% offline bundled Chinese OCR engine (Google ML Kit text-recognition-chinese:16.0.1).
 * Zero network calls, zero Google Play Services dependency.
 */
class OfflineOcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    suspend fun recognizeLines(
        bitmap: Bitmap,
        cropTopRatio: Float,
        cropHeightRatio: Float
    ): List<OcrLine> {
        val h = bitmap.height.toFloat().coerceAtLeast(1f)
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = runCatching { recognizer.process(image).await() }.getOrNull() ?: return emptyList()
        val lines = mutableListOf<OcrLine>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val text = line.text.trim()
                if (text.isEmpty()) continue
                val box = line.boundingBox
                val localCenterY = if (box != null) box.exactCenterY() / h else 0.5f
                val globalCenterY = cropTopRatio + localCenterY * cropHeightRatio
                lines.add(OcrLine(text = text, centerYRatio = globalCenterY))
            }
        }
        return lines
    }

    fun close() {
        runCatching { recognizer.close() }
    }
}
