package com.autorefresh.drama.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build

object FrameRegionExtractor {

    const val BOTTOM_ROI_TOP_RATIO = 0.72f
    const val BOTTOM_ROI_HEIGHT_RATIO = 0.28f

    const val VIDEO_THUMB_TOP_RATIO = 0.15f
    const val VIDEO_THUMB_HEIGHT_RATIO = 0.60f

    fun decodeBounds(pngBytes: ByteArray): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, opts)
        return opts.outWidth to opts.outHeight
    }

    fun decodeFullBitmap(pngBytes: ByteArray, sampleSize: Int = 2): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching {
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, opts)
        }.getOrNull()
    }

    /** Crops a normalized vertical band directly from an in-memory Bitmap (used by Accessibility engine). */
    fun cropRegionFromBitmap(
        source: Bitmap,
        topRatio: Float,
        heightRatio: Float,
        sampleSize: Int = 1,
        exclusionRectScreen: Rect? = null,
        screenWidth: Int = 0,
        screenHeight: Int = 0
    ): Bitmap? {
        val fullW = source.width
        val fullH = source.height
        if (fullW <= 0 || fullH <= 0) return null
        val scale = sampleSize.coerceAtLeast(1)
        val topPx = (fullH * topRatio).toInt().coerceIn(0, fullH - 1)
        val bottomPx = (fullH * (topRatio + heightRatio)).toInt().coerceIn(topPx + 1, fullH)
        val cropRect = Rect(0, topPx, fullW, bottomPx)
        val outW = (fullW / scale).coerceAtLeast(1)
        val outH = (cropRect.height() / scale).coerceAtLeast(1)

        return runCatching {
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawBitmap(source, cropRect, Rect(0, 0, outW, outH), null)
            if (exclusionRectScreen != null && screenWidth > 0 && screenHeight > 0) {
                maskExclusionRect(out, cropRect, exclusionRectScreen, fullW, fullH, screenWidth, screenHeight)
            }
            out
        }.getOrNull()
    }

    /** Allocates a fresh downsampled ARGB_8888 copy so recycling source never invalidates the result. */
    fun scaleDownBitmap(source: Bitmap, sampleSize: Int = 2): Bitmap? {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return null
        val s = sampleSize.coerceAtLeast(1)
        val outW = (w / s).coerceAtLeast(1)
        val outH = (h / s).coerceAtLeast(1)
        return runCatching {
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(source, Rect(0, 0, w, h), Rect(0, 0, outW, outH), null)
            out
        }.getOrNull()
    }

    fun decodeRegion(
        pngBytes: ByteArray,
        topRatio: Float,
        heightRatio: Float,
        sampleSize: Int,
        exclusionRectScreen: Rect? = null,
        screenWidth: Int = 0,
        screenHeight: Int = 0
    ): Bitmap? {
        val (fullW, fullH) = decodeBounds(pngBytes)
        if (fullW <= 0 || fullH <= 0) return null

        val topPx = (fullH * topRatio).toInt().coerceIn(0, fullH - 1)
        val bottomPx = (fullH * (topRatio + heightRatio)).toInt().coerceIn(topPx + 1, fullH)
        val rect = Rect(0, topPx, fullW, bottomPx)

        val decoder = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(pngBytes, 0, pngBytes.size)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(pngBytes, 0, pngBytes.size, false)
            }
        }.getOrNull() ?: return null

        return try {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            }
            val bmp = decoder.decodeRegion(rect, opts) ?: return null
            val mutable = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
            if (exclusionRectScreen != null && screenWidth > 0 && screenHeight > 0) {
                maskExclusionRect(mutable, rect, exclusionRectScreen, fullW, fullH, screenWidth, screenHeight)
            }
            mutable
        } finally {
            runCatching { decoder.recycle() }
        }
    }

    fun maskExclusionRect(
        cropBitmap: Bitmap,
        cropRectInFull: Rect,
        exclusionScreen: Rect,
        fullW: Int,
        fullH: Int,
        screenW: Int,
        screenH: Int,
        paddingPx: Int = 12
    ) {
        val scaleX = fullW.toFloat() / screenW.toFloat()
        val scaleY = fullH.toFloat() / screenH.toFloat()

        val exFull = Rect(
            ((exclusionScreen.left - paddingPx) * scaleX).toInt(),
            ((exclusionScreen.top - paddingPx) * scaleY).toInt(),
            ((exclusionScreen.right + paddingPx) * scaleX).toInt(),
            ((exclusionScreen.bottom + paddingPx) * scaleY).toInt()
        )
        val intersect = Rect()
        if (!intersect.setIntersect(cropRectInFull, exFull)) return

        val bmpScaleX = cropBitmap.width.toFloat() / cropRectInFull.width().toFloat()
        val bmpScaleY = cropBitmap.height.toFloat() / cropRectInFull.height().toFloat()

        val paint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
        val canvas = Canvas(cropBitmap)
        canvas.drawRect(
            (intersect.left - cropRectInFull.left) * bmpScaleX,
            (intersect.top - cropRectInFull.top) * bmpScaleY,
            (intersect.right - cropRectInFull.left) * bmpScaleX,
            (intersect.bottom - cropRectInFull.top) * bmpScaleY,
            paint
        )
    }

    /** Samples average luminance [0..255] of the bottom strip of the cropped bottom ROI. */
    fun computeBottomBarLuma(bottomRoiBitmap: Bitmap): Float {
        val w = bottomRoiBitmap.width
        val h = bottomRoiBitmap.height
        if (w <= 0 || h <= 0) return 255f
        val startY = (h * 0.25f).toInt().coerceIn(0, h - 1)
        val endY = (h * 0.90f).toInt().coerceIn(startY + 1, h)
        var sum = 0.0
        var count = 0
        val stepX = (w / 32).coerceAtLeast(1)
        val stepY = ((endY - startY) / 16).coerceAtLeast(1)
        var y = startY
        while (y < endY) {
            var x = 0
            while (x < w) {
                val px = bottomRoiBitmap.getPixel(x, y)
                sum += 0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px)
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 255f else (sum / count).toFloat()
    }

    /** Extracts a compact grayscale array from a center-video thumbnail bitmap for frame-diff detection. */
    fun extractLumaArray(bitmap: Bitmap): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        val targetW = 36
        val targetH = 48
        val stepX = (w / targetW).coerceAtLeast(1)
        val stepY = (h / targetH).coerceAtLeast(1)
        val out = IntArray(targetW * targetH)
        var idx = 0
        for (ty in 0 until targetH) {
            val y = (ty * stepY).coerceAtMost(h - 1)
            for (tx in 0 until targetW) {
                val x = (tx * stepX).coerceAtMost(w - 1)
                val px = bitmap.getPixel(x, y)
                out[idx++] = (0.299f * Color.red(px) + 0.587f * Color.green(px) + 0.114f * Color.blue(px)).toInt()
            }
        }
        return out
    }
}
