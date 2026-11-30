package com.paperscanner.app.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * Shares single or multiple saved scans (JPG, PNG, WebP, PDF) via Android's built-in
 * FileProvider + Intent chooser (Gmail, WhatsApp, Google Docs, Telegram, etc.).
 * Never deletes or moves files.
 */
object ShareHelper {

    fun detectMimeType(file: File): String {
        val lower = file.name.lowercase()
        return when {
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".jpg") ||
                lower.endsWith(".jpeg") ||
                lower.endsWith(".png") ||
                lower.endsWith(".webp") -> "image/*"
            else -> "*/*"
        }
    }

    fun detectBulkMimeType(files: List<File>): String {
        if (files.isEmpty()) return "*/*"
        val distinctTypes = files.map { detectMimeType(it) }.toSet()
        return if (distinctTypes.size == 1) distinctTypes.first() else "*/*"
    }

    fun shareSingle(context: Context, file: File) {
        if (!file.exists() || !file.isFile) {
            Toast.makeText(context, "File not found to share", Toast.LENGTH_SHORT).show()
            return
        }

        val uri: Uri = try {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "Unable to prepare file for sharing", Toast.LENGTH_SHORT).show()
            return
        }

        val mimeType = detectMimeType(file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooser = Intent.createChooser(sendIntent, "Share via").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No app available to share this file", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareMultiple(context: Context, files: List<File>) {
        val validFiles = files.filter { it.exists() && it.isFile }
        if (validFiles.isEmpty()) {
            Toast.makeText(context, "No files selected to share", Toast.LENGTH_SHORT).show()
            return
        }

        if (validFiles.size == 1) {
            shareSingle(context, validFiles.first())
            return
        }

        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<Uri>(validFiles.size)
        for (file in validFiles) {
            try {
                uris.add(FileProvider.getUriForFile(context, authority, file))
            } catch (_: IllegalArgumentException) {
                // Skip unreachable files
            }
        }

        if (uris.isEmpty()) {
            Toast.makeText(context, "Unable to prepare files for sharing", Toast.LENGTH_SHORT).show()
            return
        }

        val mimeType = detectBulkMimeType(validFiles)
        val clip = ClipData.newRawUri(validFiles.first().name, uris.first()).apply {
            for (i in 1 until uris.size) {
                addItem(ClipData.Item(uris[i]))
            }
        }

        val sendIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "${validFiles.size} PaperScanner scans")
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooser = Intent.createChooser(sendIntent, "Share via").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No app available to share these files", Toast.LENGTH_SHORT).show()
        }
    }
}
