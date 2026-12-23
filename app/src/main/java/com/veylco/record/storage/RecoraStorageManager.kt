package com.veylco.record.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object RecoraStorageManager {

    fun createVideoFile(context: Context): Pair<ParcelFileDescriptor, Uri> {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "Screen_Recording_$timeStamp.mp4"

        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Screen recordings")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: throw IllegalStateException("Failed to create MediaStore entry")

        val pfd = try {
            resolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Failed to open file descriptor for MediaStore URI")
        } catch (e: Exception) {
            deletePendingFile(context, uri)
            throw e
        }

        return Pair(pfd, uri)
    }

    fun finalizeVideoFile(context: Context, uri: Uri) {
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.IS_PENDING, 0)
        }
        try {
            context.contentResolver.update(uri, contentValues, null, null)
        } catch (_: Exception) {}
    }

    fun deletePendingFile(context: Context, uri: Uri) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {}
    }
}
