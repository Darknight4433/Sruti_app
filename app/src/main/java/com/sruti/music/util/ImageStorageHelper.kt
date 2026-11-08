package com.sruti.music.util

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object ImageStorageHelper {
    private const val TAG = "ImageStorageHelper"

    /**
     * Copies an image from a transient content:// or file:// URI (from photo picker or gallery)
     * directly into the app's permanent private internal storage directory:
     * filesDir/covers/{prefix}_{timestamp}.jpg
     *
     * Returns the permanent Uri string ("file:///data/user/0/.../covers/...jpg").
     *
     * Because the file resides in the app's internal sandbox:
     * - Android will never revoke read permissions after app restart or reboot.
     * - Coil / Glide will always be able to load it permanently.
     * - The cover page will always stay intact.
     */
    suspend fun saveImagePermanently(
        context: Context,
        sourceUri: Uri,
        prefix: String = "cover"
    ): String? = withContext(Dispatchers.IO) {
        try {
            // Already a permanent app internal file
            val sourceStr = sourceUri.toString()
            if (sourceStr.startsWith("file://") && sourceStr.contains(context.packageName)) {
                return@withContext sourceStr
            }

            val coversDir = File(context.filesDir, "covers").apply {
                if (!exists()) mkdirs()
            }

            val sanitizedPrefix = prefix.replace(Regex("[^a-zA-Z0-9_]"), "_")
            val fileName = "${sanitizedPrefix}_${System.currentTimeMillis()}.jpg"
            val destFile = File(coversDir, fileName)

            val inputStream = context.contentResolver.openInputStream(sourceUri)
                ?: return@withContext null

            inputStream.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }

            val permanentUri = Uri.fromFile(destFile).toString()
            Log.d(TAG, "Successfully saved permanent cover image to: $permanentUri")
            permanentUri
        } catch (e: Exception) {
            Log.e(TAG, "Failed to permanently save image from $sourceUri: ${e.message}", e)
            null
        }
    }
}
