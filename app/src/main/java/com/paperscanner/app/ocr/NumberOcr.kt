package com.paperscanner.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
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
 * Fully offline OCR utility for extracting handwritten red-ink serial numbers
 * from both CameraX captures and phone-memory / gallery image uploads.
 */
object NumberOcr {

    // Higher decode ceiling preserves fine top-right handwritten digits on 12MP+ phone photos.
    // ScanRepository still downscales saved/shared exports to <= 2000px.
    private const val MAX_PROCESSING_DIMENSION = 2400
    private const val MIN_RED_PIXELS = 12
    private const val UPSCALE_FACTOR = 3

    fun isRedInkRgb(r: Int, g: Int, b: Int): Boolean {
        return r > 90 && r > g * 1.3f && r > b * 1.3f
    }

    fun isRedInkPixel(pixel: Int): Boolean {
        return isRedInkRgb(
            (pixel ushr 16) and 0xFF,
            (pixel ushr 8) and 0xFF,
            pixel and 0xFF
        )
    }

    /**
     * Pass 1 red-ink predicate tuned for real camera & gallery photos.
     */
    fun isStrictRedInkRgb(r: Int, g: Int, b: Int): Boolean {
        val maxGB = max(g, b)
        return r > 80 && r > g * 1.25f && r > b * 1.25f && (r - maxGB) > 18
    }

    fun isStrictRedInkPixel(pixel: Int): Boolean {
        return isStrictRedInkRgb(
            (pixel ushr 16) and 0xFF,
            (pixel ushr 8) and 0xFF,
            pixel and 0xFF
        )
    }

    /**
     * Pass 2 relaxed predicate for maroon, pinkish, warm-lit, or heavily compressed
     * red ballpoint pen strokes in phone-memory gallery images.
     */
    fun isRelaxedRedInkRgb(r: Int, g: Int, b: Int): Boolean {
        val maxGB = max(g, b)
        return r > 60 && r > g * 1.12f && r > b * 1.12f && (r - maxGB) > 14
    }

    fun isRelaxedRedInkPixel(pixel: Int): Boolean {
        return isRelaxedRedInkRgb(
            (pixel ushr 16) and 0xFF,
            (pixel ushr 8) and 0xFF,
            pixel and 0xFF
        )
    }

    suspend fun processCameraFile(file: File): OcrScanResult = withContext(Dispatchers.Default) {
        processImageFile(file, allowRotationFallback = false)
    }

    /**
     * Copies the gallery/phone-memory content URI ONCE into a local cache file so
     * EXIF parsing and bitmap decoding never fail on non-reusable content provider streams
     * (Downloads, Files, SD card, WhatsApp, or OEM gallery providers), then runs the exact
     * same offline OCR pipeline with rotation fallback enabled.
     */
    suspend fun processGalleryUri(context: Context, uri: Uri): OcrScanResult =
        withContext(Dispatchers.IO) {
            val tempFile = copyUriToTempFile(context, uri)
                ?: throw IllegalStateException("Could not read selected gallery image.")
            try {
                processImageFile(tempFile, allowRotationFallback = true)
            } finally {
                tempFile.delete()
            }
        }

    private suspend fun processImageFile(
        file: File,
        allowRotationFallback: Boolean
    ): OcrScanResult = withContext(Dispatchers.Default) {
        val orientation = readExifOrientationFromFile(file)
        val decoded = decodeSampledBitmapFromFile(file, MAX_PROCESSING_DIMENSION)
            ?: throw IllegalStateException("Could not decode image.")
        var oriented = applyExifOrientation(decoded, orientation)

        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            var detected = recognizeMultiPass(oriented, recognizer, includeGrayscaleFallback = true)

            // Pass 4: Rotation fallback for EXIF-stripped gallery images (WhatsApp/downloads/screenshots)
            if (detected == null && allowRotationFallback) {
                for (degrees in floatArrayOf(90f, 270f, 180f)) {
                    val rotated = rotateBitmapCopy(oriented, degrees)
                    val rotatedHit = recognizeMultiPass(
                        rotated,
                        recognizer,
                        includeGrayscaleFallback = false
                    )
                    if (rotatedHit != null) {
                        if (oriented != rotated) {
                            oriented.recycle()
                        }
                        oriented = rotated
                        detected = rotatedHit
                        break
                    } else {
                        rotated.recycle()
                    }
                }
            }

            OcrScanResult(orientedBitmap = oriented, detectedNumber = detected)
        } finally {
            recognizer.close()
        }
    }

    suspend fun recognizeSerialNumber(bitmap: Bitmap): String? = withContext(Dispatchers.Default) {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            recognizeMultiPass(bitmap, recognizer, includeGrayscaleFallback = true)
        } finally {
            recognizer.close()
        }
    }

    private suspend fun recognizeMultiPass(
        bitmap: Bitmap,
        recognizer: TextRecognizer,
        includeGrayscaleFallback: Boolean
    ): String? {
        // Pass 1: Strict red ink in upper-right region (ignoring red clutter elsewhere)
        val strictRect = computeRedInkCropRect(bitmap, preferUpperRight = true, ::isStrictRedInkPixel)
        if (strictRect != null) {
            val rawCrop = isolateRedInkCrop(bitmap, strictRect, ::isStrictRedInkPixel, dilate = false)
            val rawHit = runMlKitOnCroppedBitmap(rawCrop, UPSCALE_FACTOR, recognizer)
            if (rawHit != null) return rawHit

            val dilatedCrop = isolateRedInkCrop(bitmap, strictRect, ::isStrictRedInkPixel, dilate = true)
            val dilatedHit = runMlKitOnCroppedBitmap(dilatedCrop, UPSCALE_FACTOR, recognizer)
            if (dilatedHit != null) return dilatedHit
        }

        // Pass 2: Relaxed red/maroon/pink ink in upper-right region + 1px dilation
        val relaxedRect = computeRedInkCropRect(bitmap, preferUpperRight = true, ::isRelaxedRedInkPixel)
        if (relaxedRect != null) {
            val relaxedCrop = isolateRedInkCrop(bitmap, relaxedRect, ::isRelaxedRedInkPixel, dilate = true)
            val relaxedHit = runMlKitOnCroppedBitmap(relaxedCrop, UPSCALE_FACTOR, recognizer)
            if (relaxedHit != null) return relaxedHit
        }

        // Pass 3: Contrast-enhanced grayscale top-right corner fallback (no red stripping)
        if (includeGrayscaleFallback) {
            val cornerRect = getWideTopRightRect(bitmap.width, bitmap.height)
            val grayCrop = createContrastGrayscaleCrop(bitmap, cornerRect)
            val grayHit = runMlKitOnCroppedBitmap(grayCrop, upscaleFactor = 2, recognizer)
            if (grayHit != null) return grayHit
        }

        return null
    }

    private suspend fun runMlKitOnCroppedBitmap(
        crop: Bitmap,
        upscaleFactor: Int,
        recognizer: TextRecognizer
    ): String? {
        val upscaled = Bitmap.createScaledBitmap(
            crop,
            max(1, crop.width * upscaleFactor),
            max(1, crop.height * upscaleFactor),
            true
        )
        if (crop != upscaled) {
            crop.recycle()
        }

        return try {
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
            upscaled.recycle()
        }
    }

    fun extractSerialDigits(recognizedText: String): String? {
        val linesWithDigits = recognizedText
            .lineSequence()
            .map { it.trim() }
            .filter { line -> line.any { it.isDigit() } }
            .toList()
        if (linesWithDigits.isEmpty()) return null
        // Prefer the cleanest numeric line (fewest alphabetic characters, e.g. handwritten serial
        // instead of surrounding newspaper masthead text).
        val bestLine = linesWithDigits.minByOrNull { line -> line.count { it.isLetter() } }
            ?: linesWithDigits.first()
        val digits = bestLine.filter { it.isDigit() }
        return digits.ifEmpty { null }
    }

    internal fun getWideTopRightRect(width: Int, height: Int): Rect {
        val cropW = max(1, (width * 0.38f).roundToInt())
        val cropH = max(1, (height * 0.22f).roundToInt())
        return Rect(max(0, width - cropW), 0, width, cropH)
    }

    /**
     * Finds the tight red-ink bounding box with 8-neighbor noise rejection.
     * Prioritizes the upper-right region (x >= 45%, y <= 45%) so red photos,
     * wooden desks, or headers elsewhere on phone-memory photos do not hijack the crop.
     */
    internal fun computeRedInkCropRect(
        bitmap: Bitmap,
        preferUpperRight: Boolean = true,
        predicate: (Int) -> Boolean = ::isRedInkPixel
    ): Rect? {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        var rawRect: Rect? = null
        if (preferUpperRight && width >= 40 && height >= 40) {
            val roiX = (width * 0.45f).toInt()
            val roiH = (height * 0.45f).roundToInt()
            rawRect = scanRedInkRegion(pixels, width, roiX, 0, width, roiH, predicate)
        }
        if (rawRect == null) {
            rawRect = scanRedInkRegion(pixels, width, 0, 0, width, height, predicate)
        }
        val hit = rawRect ?: return null

        val padX = max(8, (hit.width() * 0.25f).roundToInt())
        val padY = max(8, (hit.height() * 0.50f).roundToInt())

        val left = max(0, hit.left - padX)
        val top = max(0, hit.top - padY)
        val right = min(width, hit.right + padX)
        val bottom = min(height, hit.bottom + padY)
        return Rect(left, top, max(left + 1, right), max(top + 1, bottom))
    }

    private fun scanRedInkRegion(
        pixels: IntArray,
        imgWidth: Int,
        xStart: Int,
        yStart: Int,
        xEnd: Int,
        yEnd: Int,
        predicate: (Int) -> Boolean
    ): Rect? {
        val regW = xEnd - xStart
        val regH = yEnd - yStart
        if (regW <= 0 || regH <= 0) return null

        val mask = ByteArray(regW * regH)
        for (y in 0 until regH) {
            val imgRow = (yStart + y) * imgWidth
            val regRow = y * regW
            for (x in 0 until regW) {
                if (predicate(pixels[imgRow + xStart + x])) {
                    mask[regRow + x] = 1
                }
            }
        }

        var minX = regW
        var minY = regH
        var maxX = -1
        var maxY = -1
        var redCount = 0

        for (y in 0 until regH) {
            val regRow = y * regW
            for (x in 0 until regW) {
                if (mask[regRow + x] == 0.toByte()) continue
                var hasNeighbor = false
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= regH) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= regW) continue
                        if (mask[ny * regW + nx] == 1.toByte()) {
                            hasNeighbor = true
                            break
                        }
                    }
                    if (hasNeighbor) break
                }
                if (hasNeighbor) {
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
        if (redCount < MIN_RED_PIXELS || rawW < 4 || rawH < 6) return null
        return Rect(xStart + minX, yStart + minY, xStart + maxX + 1, yStart + maxY + 1)
    }

    private fun isolateRedInkCrop(
        source: Bitmap,
        cropRect: Rect,
        predicate: (Int) -> Boolean,
        dilate: Boolean
    ): Bitmap {
        val cropW = cropRect.width()
        val cropH = cropRect.height()
        val srcPixels = IntArray(cropW * cropH)
        source.getPixels(srcPixels, 0, cropW, cropRect.left, cropRect.top, cropW, cropH)

        val mask = ByteArray(cropW * cropH) { idx ->
            if (predicate(srcPixels[idx])) 1 else 0
        }

        val processed = IntArray(cropW * cropH) { idx ->
            val isInk = if (!dilate) {
                mask[idx] == 1.toByte()
            } else {
                val x = idx % cropW
                val y = idx / cropW
                mask[idx] == 1.toByte() ||
                    (x > 0 && mask[idx - 1] == 1.toByte()) ||
                    (x + 1 < cropW && mask[idx + 1] == 1.toByte()) ||
                    (y > 0 && mask[idx - cropW] == 1.toByte()) ||
                    (y + 1 < cropH && mask[idx + cropW] == 1.toByte())
            }
            if (isInk) Color.BLACK else Color.WHITE
        }

        return Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888).apply {
            setPixels(processed, 0, cropW, 0, 0, cropW, cropH)
        }
    }

    private fun createContrastGrayscaleCrop(source: Bitmap, cropRect: Rect): Bitmap {
        val cropW = cropRect.width()
        val cropH = cropRect.height()
        val result = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint()
        val matrix = ColorMatrix().apply {
            setSaturation(0f)
            val contrast = 1.6f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(source, cropRect, Rect(0, 0, cropW, cropH), paint)
        return result
    }

    private fun copyUriToTempFile(context: Context, uri: Uri): File? {
        return try {
            val tempFile = File.createTempFile("gallery_upload_", ".img", context.cacheDir)
            val input = context.contentResolver.openInputStream(uri) ?: run {
                tempFile.delete()
                return null
            }
            input.use { inStream ->
                FileOutputStream(tempFile).use { outStream ->
                    inStream.copyTo(outStream)
                    outStream.flush()
                }
            }
            if (tempFile.length() == 0L) {
                tempFile.delete()
                null
            } else {
                tempFile
            }
        } catch (_: Exception) {
            null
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

    private fun rotateBitmapCopy(source: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { setRotate(degrees) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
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
