package com.paperscanner.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class OcrScanResult(
    val orientedBitmap: Bitmap,
    val detectedNumber: String?
)

/**
 * Fully offline OCR utility for extracting handwritten red-ink serial numbers.
 * Pipeline:
 *  1. Decode & downsample large bitmaps safely to keep memory usage modest.
 *  2. Apply EXIF orientation (both camera files and gallery content URIs).
 *  3. Detect red-ink pixels across the full image: r > 90 && r > g * 1.3f && r > b * 1.3f.
 *  4. Compute bounding box with 25% horizontal & 50% vertical padding clamped to bounds;
 *     fall back to top-right corner (right 25% width, top 15% height) if no red ink is found.
 *  5. Isolate red ink (red -> black, everything else -> white) to eliminate dark newsprint text.
 *  6. Upscale processed crop 3x.
 *  7. Run offline ML Kit TextRecognition, extract digits, and always close the recognizer.
 */
object NumberOcr {

    private const val MAX_PROCESSING_DIMENSION = 1800
    private const val MIN_RED_PIXELS = 12
    private const val UPSCALE_FACTOR = 3

    fun isRedInkPixel(pixel: Int): Boolean {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        return r > 90 && r > g * 1.3f && r > b * 1.3f
    }

    suspend fun processCameraFile(file: File): OcrScanResult = withContext(Dispatchers.Default) {
        val orientation = readExifOrientationFromFile(file)
        val decoded = decodeSampledBitmapFromFile(file, MAX_PROCESSING_DIMENSION)
            ?: throw IllegalStateException("Could not decode captured photo.")
        val oriented = applyExifOrientation(decoded, orientation)
        val detected = recognizeSerialNumber(oriented)
        OcrScanResult(orientedBitmap = oriented, detectedNumber = detected)
    }

    suspend fun processGalleryUri(context: Context, uri: Uri): OcrScanResult =
        withContext(Dispatchers.Default) {
            val orientation = readExifOrientationFromUri(context, uri)
            val decoded = decodeSampledBitmapFromUri(context, uri, MAX_PROCESSING_DIMENSION)
                ?: throw IllegalStateException("Could not decode selected gallery image.")
            val oriented = applyExifOrientation(decoded, orientation)
            val detected = recognizeSerialNumber(oriented)
            OcrScanResult(orientedBitmap = oriented, detectedNumber = detected)
        }

    suspend fun recognizeSerialNumber(bitmap: Bitmap): String? = withContext(Dispatchers.Default) {
        val cropRect = computeRedInkCropRect(bitmap)
        val isolated = isolateRedInkCrop(bitmap, cropRect)
        val upscaled = Bitmap.createScaledBitmap(
            isolated,
            max(1, isolated.width * UPSCALE_FACTOR),
            max(1, isolated.height * UPSCALE_FACTOR),
            true
        )
        if (isolated != upscaled) {
            isolated.recycle()
        }

        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val inputImage = InputImage.fromBitmap(upscaled, 0)
            val rawText = suspendCancellableCoroutine<String> { continuation ->
                recognizer.process(inputImage)
                    .addOnSuccessListener { visionText ->
                        if (continuation.isActive) {
                            continuation.resume(visionText.text)
                        }
                    }
                    .addOnFailureListener { error ->
                        if (continuation.isActive) {
                            continuation.resumeWithException(error)
                        }
                    }
            }
            extractSerialDigits(rawText)
        } catch (_: Exception) {
            null
        } finally {
            recognizer.close()
            upscaled.recycle()
        }
    }

    fun extractSerialDigits(recognizedText: String): String? {
        val digits = recognizedText.filter { it.isDigit() }
        return digits.ifEmpty { null }
    }

    internal fun computeRedInkCropRect(bitmap: Bitmap): Rect {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        var redCount = 0

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                if (isRedInkPixel(pixels[rowOffset + x])) {
                    redCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val rawW = maxX - minX + 1
        val rawH = maxY - minY + 1
        if (redCount < MIN_RED_PIXELS || rawW < 4 || rawH < 6) {
            // Fallback: top-right corner (right 25% of width, top 15% of height)
            val fallbackW = max(1, (width * 0.25f).roundToInt())
            val fallbackH = max(1, (height * 0.15f).roundToInt())
            return Rect(max(0, width - fallbackW), 0, width, fallbackH)
        }

        val padX = max(8, (rawW * 0.25f).roundToInt())
        val padY = max(8, (rawH * 0.50f).roundToInt())

        val left = max(0, minX - padX)
        val top = max(0, minY - padY)
        val right = min(width, maxX + 1 + padX)
        val bottom = min(height, maxY + 1 + padY)
        return Rect(left, top, max(left + 1, right), max(top + 1, bottom))
    }

    private fun isolateRedInkCrop(source: Bitmap, cropRect: Rect): Bitmap {
        val cropW = cropRect.width()
        val cropH = cropRect.height()
        val srcPixels = IntArray(cropW * cropH)
        source.getPixels(srcPixels, 0, cropW, cropRect.left, cropRect.top, cropW, cropH)

        val processed = IntArray(cropW * cropH) { idx ->
            if (isRedInkPixel(srcPixels[idx])) Color.BLACK else Color.WHITE
        }

        return Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888).apply {
            setPixels(processed, 0, cropW, 0, 0, cropW, cropH)
        }
    }

    private fun readExifOrientationFromFile(file: File): Int {
        return try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun readExifOrientationFromUri(context: Context, uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }

        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    private fun decodeSampledBitmapFromFile(file: File, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private fun decodeSampledBitmapFromUri(
        context: Context,
        uri: Uri,
        maxDimension: Int
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }

    internal fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var inSampleSize = 1
        val largest = max(width, height)
        while (largest / inSampleSize > maxDimension) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
