package com.paperscanner.app

import com.paperscanner.app.data.ScanItem
import com.paperscanner.app.data.ScanRepository
import com.paperscanner.app.ocr.NumberOcr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class NumberOcrAndSortTest {

    @Test
    fun sortsScansNumericallyAscending() {
        val unsorted = listOf("105", "7", "42", "1002", "9").map { num ->
            ScanItem(number = num, file = File("$num.png"), savedAtMillis = 0L)
        }
        val sorted = unsorted.sortedWith(ScanRepository.NumericScanComparator).map { it.number }
        assertEquals(listOf("7", "9", "42", "105", "1002"), sorted)
    }

    @Test
    fun extractsDigitsAndReturnsNullWhenEmpty() {
        assertEquals("4207", NumberOcr.extractSerialDigits("No. 42-07"))
        assertNull(NumberOcr.extractSerialDigits("Daily Chronicle"))
    }

    @Test
    fun calculatesDownsampleFactorForLargePhotos() {
        assertEquals(1, NumberOcr.calculateInSampleSize(1200, 1600, 1800))
        assertEquals(2, NumberOcr.calculateInSampleSize(3000, 4000, 1800))
    }
}
