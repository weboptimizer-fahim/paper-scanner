package com.paperscanner.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import kotlin.math.max

data class ScanItem(
    val number: String,
    val file: File,
    val savedAtMillis: Long
)

/**
 * Manages scans in one consistent app-internal folder:
 * <filesDir>/Documents/PaperScanner/<number>.png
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
            file.isFile && file.name.endsWith(".png", ignoreCase = true)
        } ?: return@withContext emptyList()

        files.mapNotNull { file ->
            val number = file.nameWithoutExtension.trim()
            if (number.isEmpty()) null
            else ScanItem(
                number = number,
                file = file,
                savedAtMillis = file.lastModified()
            )
        }.sortedWith(NumericScanComparator)
    }

    suspend fun saveScan(serialNumber: String, bitmap: Bitmap): File = withContext(Dispatchers.IO) {
        val cleanNumber = serialNumber.trim().filter { it.isDigit() }
        require(cleanNumber.isNotEmpty()) { "Serial number must contain digits." }

        val targetFile = File(getScansDirectory(), "$cleanNumber.png")
        FileOutputStream(targetFile).use { output ->
            val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            if (!ok) {
                throw IllegalStateException("Failed to write scan PNG to disk.")
            }
            output.flush()
        }
        targetFile
    }

    fun getScanFile(serialNumber: String): File {
        val clean = serialNumber.trim()
        return File(getScansDirectory(), "$clean.png")
    }

    suspend fun deleteScan(serialNumber: String): Boolean = withContext(Dispatchers.IO) {
        val file = getScanFile(serialNumber)
        if (file.exists()) file.delete() else false
    }

    suspend fun loadDisplayBitmap(serialNumber: String, maxDimension: Int = 2048): Bitmap? =
        withContext(Dispatchers.IO) {
            val file = getScanFile(serialNumber)
            if (!file.exists() || file.length() == 0L) return@withContext null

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

    companion object {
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
