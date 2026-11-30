package com.paperscanner.app

import com.paperscanner.app.data.ScanItem
import com.paperscanner.app.data.ScanRepository
import com.paperscanner.app.ocr.NumberOcr
import com.paperscanner.app.util.ShareHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NumberOcrAndSortTest {

    @Test
    fun sortsScansNumericallyAscending() {
        val unsorted = listOf("105", "7", "42", "1002", "9").map { num ->
            ScanItem(number = num, file = File("$num.jpg"), savedAtMillis = 0L)
        }
        val sorted = unsorted.sortedWith(ScanRepository.NumericScanComparator).map { it.number }
        assertEquals(listOf("7", "9", "42", "105", "1002"), sorted)
    }

    @Test
    fun extractsDigitsAndPrefersPureNumericLine() {
        assertEquals("4207", NumberOcr.extractSerialDigits("No. 42-07"))
        assertEquals("839", NumberOcr.extractSerialDigits("839
Daily Chronicle Vol 12"))
        assertNull(NumberOcr.extractSerialDigits("Daily Chronicle"))
    }

    @Test
    fun relaxedPredicateCapturesDimWarmRedInkWithoutMatchingPaper() {
        // Warm-lit faded red ballpoint (r/g = 1.23 < 1.3) and dim maroon (r = 84 < 90)
        assertTrue(NumberOcr.isRelaxedRedInkRgb(150, 122, 120))
        assertFalse(NumberOcr.isRedInkRgb(150, 122, 120))
        assertTrue(NumberOcr.isRelaxedRedInkRgb(84, 58, 56))
        assertFalse(NumberOcr.isRedInkRgb(84, 58, 56))
        // Cream paper background and dark black newsprint must still be rejected
        assertFalse(NumberOcr.isRelaxedRedInkRgb(242, 236, 224))
        assertFalse(NumberOcr.isRelaxedRedInkRgb(28, 26, 25))
    }

    @Test
    fun downscalesOversizedImagesTo2000PxMaxEdge() {
        assertEquals(2000 to 1500, ScanRepository.computeDownscaledSize(4000, 3000))
        assertEquals(1000 to 2000, ScanRepository.computeDownscaledSize(1500, 3000))
        assertEquals(1200 to 1600, ScanRepository.computeDownscaledSize(1200, 1600))
    }

    @Test
    fun detectsMimeTypesForSingleAndBulkSharing() {
        assertEquals("image/*", ShareHelper.detectMimeType(File("42.jpg")))
        assertEquals("image/*", ShareHelper.detectMimeType(File("42.png")))
        assertEquals("image/*", ShareHelper.detectMimeType(File("42.webp")))
        assertEquals("application/pdf", ShareHelper.detectMimeType(File("42.pdf")))

        assertEquals(
            "image/*",
            ShareHelper.detectBulkMimeType(listOf(File("7.jpg"), File("42.png"), File("105.webp")))
        )
        assertEquals(
            "application/pdf",
            ShareHelper.detectBulkMimeType(listOf(File("7.pdf"), File("42.pdf")))
        )
        assertEquals(
            "*/*",
            ShareHelper.detectBulkMimeType(listOf(File("7.jpg"), File("42.pdf")))
        )
    }
}
