package com.paperscanner.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

enum class ScanFormat(val extension: String, val label: String) {
    JPG("jpg", "JPG"),
    PNG("png", "PNG"),
    WEBP("webp", "WebP"),
    PDF("pdf", "PDF")
}

enum class ScanFilter(val label: String) {
    ORIGINAL("Original"),
    ENHANCED("Enhanced"),
    GRAY("Gray"),
    BW("B&W")
}

data class ScanItem(
    val number: String,
    val file: File,
    val savedAtMillis: Long,
    val sizeBytes: Long = file.length()
)

/**
 * Manages scans in one consistent app-internal folder:
 * <filesDir>/Documents/PaperScanner/<number>.<jpg|png|webp|pdf>
 * Applies downscaling (max 2000px longest side) and JPEG/WebP quality 82 compression
 * so saved and shared files stay sharp while keeping file size small.
 */
class ScanRepository(private val context: Context) {

    fun getScansDirectory(): File {
        val dir = File(context.filesDir, "Documents/PaperScanner")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    suspend fun listScans(): List<ScanItem> = withContext(Dispatchers.IO) {
        val dir = getScansDirectory()
        val files = dir.listFiles { file ->
            file.isFile && SUPPORTED_EXTENSIONS.any { ext ->
                file.name.endsWith(ext, ignoreCase = true)
            }
        } ?: return@withContext emptyList()

        files.mapNotNull { file ->
            val number = file.nameWithoutExtension.trim()
            if (number.isEmpty()) null
            else ScanItem(
                number = number,
                file = file,
                savedAtMillis = file.lastModified(),
                sizeBytes = file.length()
            )
        }.sortedWith(NumericScanComparator)
    }

    suspend fun saveScan(
        serialNumber: String,
        bitmap: Bitmap,
        format: ScanFormat = ScanFormat.JPG,
        filter: ScanFilter = ScanFilter.ORIGINAL
    ): File = withContext(Dispatchers.IO) {
        val cleanNumber = serialNumber.trim().filter { it.isDigit() }
        require(cleanNumber.isNotEmpty()) { "Serial number must contain digits." }

        // Remove any previous file with the same serial number in a different extension
        getScanFile(cleanNumber)?.delete()

        val scaled = downscaleIfOversized(bitmap, MAX_EXPORT_EDGE_PX)
        val filtered = applyFilter(scaled, filter)
        if (scaled != bitmap && scaled != filtered) {
            scaled.recycle()
        }

        try {
            when (format) {
                ScanFormat.JPG -> writeCompressedJpeg(cleanNumber, filtered)
                ScanFormat.WEBP -> writeCompressedWebp(cleanNumber, filtered)
                ScanFormat.PNG -> writeCompactPngOrJpegFallback(cleanNumber, filtered)
                ScanFormat.PDF -> writeCompressedPdf(cleanNumber, filtered)
            }
        } finally {
            if (filtered != bitmap) {
                filtered.recycle()
            }
        }
    }

    fun getScanFile(serialNumber: String): File? {
        val clean = serialNumber.trim()
        val dir = getScansDirectory()
        for (ext in SUPPORTED_EXTENSIONS) {
            val candidate = File(dir, "$clean$ext")
            if (candidate.exists()) return candidate
        }
        return null
    }

    suspend fun deleteScan(serialNumber: String): Boolean = withContext(Dispatchers.IO) {
        val file = getScanFile(serialNumber)
        if (file != null && file.exists()) file.delete() else false
    }

    suspend fun loadDisplayBitmap(serialNumber: String, maxDimension: Int = 2000): Bitmap? =
        withContext(Dispatchers.IO) {
            val file = getScanFile(serialNumber) ?: return@withContext null
            if (!file.exists() || file.length() == 0L) return@withContext null

            if (file.name.endsWith(".pdf", ignoreCase = true)) {
                return@withContext renderFirstPdfPage(file, maxDimension)
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var inSampleSize = 1
            val largest = max(bounds.outWidth, bounds.outHeight)
            while (largest / inSampleSize > maxDimension) {
                inSampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
        }

    private fun writeCompressedJpeg(cleanNumber: String, bitmap: Bitmap): File {
        val target = File(getScansDirectory(), "$cleanNumber.jpg")
        FileOutputStream(target).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, EXPORT_QUALITY, out)
            out.flush()
        }
        return target
    }

    @Suppress("DEPRECATION")
    private fun writeCompressedWebp(cleanNumber: String, bitmap: Bitmap): File {
        val target = File(getScansDirectory(), "$cleanNumber.webp")
        val webpFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        FileOutputStream(target).use { out ->
            bitmap.compress(webpFormat, EXPORT_QUALITY, out)
            out.flush()
        }
        return target
    }

    private fun writeCompactPngOrJpegFallback(cleanNumber: String, bitmap: Bitmap): File {
        val pngBuffer = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, pngBuffer)
        val pngBytes = pngBuffer.toByteArray()

        // Avoid huge multi-megabyte PNGs: if above threshold, save as compressed JPEG
        if (pngBytes.size > MAX_PNG_BYTES) {
            return writeCompressedJpeg(cleanNumber, bitmap)
        }

        val target = File(getScansDirectory(), "$cleanNumber.png")
        FileOutputStream(target).use { out ->
            out.write(pngBytes)
            out.flush()
        }
        return target
    }

    private fun writeCompressedPdf(cleanNumber: String, bitmap: Bitmap): File {
        // Compress bitmap via JPEG quality 82 first so embedded PDF stays small & crisp
        val jpegStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, EXPORT_QUALITY, jpegStream)
        val jpegBytes = jpegStream.toByteArray()
        val compressedBitmap = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
            ?: bitmap

        // Scale PDF page to reasonable A4-proportioned width (max 595pt)
        val scale = minOf(1f, 595f / max(1, compressedBitmap.width).toFloat())
        val pageWidth = max(72, (compressedBitmap.width * scale).roundToInt())
        val pageHeight = max(72, (compressedBitmap.height * scale).roundToInt())

        val document = PdfDocument()
        val target = File(getScansDirectory(), "$cleanNumber.pdf")
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val page = document.startPage(pageInfo)
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawBitmap(
                compressedBitmap,
                null,
                Rect(0, 0, pageWidth, pageHeight),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            document.finishPage(page)

            FileOutputStream(target).use { out ->
                document.writeTo(out)
                out.flush()
            }
        } finally {
            document.close()
            if (compressedBitmap != bitmap) {
                compressedBitmap.recycle()
            }
        }
        return target
    }

    private fun renderFirstPdfPage(file: File, maxDimension: Int): Bitmap? {
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount == 0) return null
                    renderer.openPage(0).use { page ->
                        val scale = minOf(
                            2f,
                            maxDimension.toFloat() / max(1, max(page.width, page.height)).toFloat()
                        )
                        val outW = max(1, (page.width * scale).roundToInt())
                        val outH = max(1, (page.height * scale).roundToInt())
                        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun applyFilter(source: Bitmap, filter: ScanFilter): Bitmap {
        if (filter == ScanFilter.ORIGINAL) return source
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint()

        val matrix = ColorMatrix()
        when (filter) {
            ScanFilter.GRAY -> matrix.setSaturation(0f)
            ScanFilter.ENHANCED -> {
                val contrast = 1.25f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 10f
                matrix.set(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            }
            ScanFilter.BW -> {
                matrix.setSaturation(0f)
                val contrast = 2.6f
                val translate = (-0.5f * contrast + 0.5f) * 255f
                matrix.postConcat(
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
            ScanFilter.ORIGINAL -> Unit
        }
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(source, 0f, 0f, paint)
        return result
    }

    companion object {
        const val MAX_EXPORT_EDGE_PX = 2000
        const val EXPORT_QUALITY = 82
        const val MAX_PNG_BYTES = 600 * 1024
        private val SUPPORTED_EXTENSIONS = listOf(".jpg", ".jpeg", ".png", ".webp", ".pdf")

        fun computeDownscaledSize(width: Int, height: Int, maxEdge: Int = MAX_EXPORT_EDGE_PX): Pair<Int, Int> {
            val longest = max(width, height)
            if (longest <= maxEdge || width <= 0 || height <= 0) return width to height
            val scale = maxEdge.toFloat() / longest.toFloat()
            return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
        }

        fun downscaleIfOversized(bitmap: Bitmap, maxEdge: Int = MAX_EXPORT_EDGE_PX): Bitmap {
            val (targetW, targetH) = computeDownscaledSize(bitmap.width, bitmap.height, maxEdge)
            if (targetW == bitmap.width && targetH == bitmap.height) return bitmap
            return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        }

        val NumericScanComparator: Comparator<ScanItem> = Comparator { a, b ->
            val aNum = a.number.toBigIntegerOrNull()
            val bNum = b.number.toBigIntegerOrNull()
            when {
                aNum != null && bNum != null -> {
                    val cmp = aNum.compareTo(bNum)
                    if (cmp != 0) cmp else a.number.length.compareTo(b.number.length)
                }
                aNum != null -> -1
                bNum != null -> 1
                else -> a.number.compareTo(b.number)
            }
        }
    }
}
