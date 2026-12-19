package com.fileforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import java.io.IOException

enum class ImageFormat(val extension: String, val mimeType: String) {
    PNG("png", "image/png"), JPG("jpg", "image/jpeg"), WEBP("webp", "image/webp")
}

object ImageEngine {
    fun convert(context: Context, inputUri: Uri, outputUri: Uri, format: ImageFormat, quality: Int = 92) {
        process(context, inputUri, outputUri, format, "convert", quality)
    }

    /** All operations decode and re-encode locally. Re-encoding creates a copy without source EXIF metadata. */
    fun process(
        context: Context, inputUri: Uri, outputUri: Uri, format: ImageFormat,
        operation: String, quality: Int = 85, width: Int = 0, height: Int = 0, rotation: Int = 0
    ) {
        val resolver = context.contentResolver
        val source = resolver.openInputStream(inputUri)?.use { BitmapFactory.decodeStream(it) }
            ?: throw IOException("Could not read or decode the selected image.")
        var working: Bitmap = source
        try {
            when (operation) {
                "grayscale" -> {
                    val gray = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                    }
                    Canvas(gray).drawBitmap(working, 0f, 0f, paint)
                    working = gray
                }
                "rotate" -> {
                    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                    working = Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
                }
                "resize" -> {
                    val targetW = width.coerceIn(1, 12000)
                    val targetH = height.coerceIn(1, 12000)
                    working = Bitmap.createScaledBitmap(working, targetW, targetH, true)
                }
                // compress, metadata and convert all perform a fresh encode below.
            }
            val outputBitmap = if (format == ImageFormat.JPG && working.hasAlpha()) {
                Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888).also { flattened ->
                    Canvas(flattened).apply {
                        drawColor(Color.WHITE)
                        drawBitmap(working, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                    }
                }
            } else working
            try {
                val compressFormat = when (format) {
                    ImageFormat.PNG -> Bitmap.CompressFormat.PNG
                    ImageFormat.JPG -> Bitmap.CompressFormat.JPEG
                    ImageFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                }
                val outputQuality = if (format == ImageFormat.PNG) 100 else quality.coerceIn(10, 100)
                val written = resolver.openOutputStream(outputUri, "w")?.use { outputBitmap.compress(compressFormat, outputQuality, it) } ?: false
                if (!written) throw IOException("Android could not write the processed image.")
            } finally {
                if (outputBitmap !== working) outputBitmap.recycle()
            }
        } finally {
            if (working !== source) working.recycle()
            source.recycle()
        }
    }
}
