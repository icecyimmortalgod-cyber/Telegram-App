package com.example.telegramstorage.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns

/** Finds the folder a picked file lives in and turns it into a [SourceTag]. Never throws: no tag is fine. */
object SourceTagResolver {

    fun forUri(context: Context, uri: Uri): String? = try {
        val (folder, name) = folderAndName(context, uri)
        SourceTag.resolve(folder, name)
    } catch (e: Exception) {
        null
    }

    private fun folderAndName(context: Context, uri: Uri): Pair<String?, String?> {
        val resolver = context.contentResolver
        if (uri.authority == MediaStore.AUTHORITY) {
            val clean = uri.buildUpon().clearQuery().build()
            val projection = if (Build.VERSION.SDK_INT >= 29) {
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME)
            } else {
                @Suppress("DEPRECATION")
                arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME)
            }
            resolver.query(clean, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val first = c.getString(0)
                    val folder = if (Build.VERSION.SDK_INT >= 29) first else first?.substringBeforeLast('/', "")
                    return folder to c.getString(1)
                }
            }
            return null to null
        }
        if (DocumentsContract.isDocumentUri(context, uri)) {
            val folder = SourceTag.folderOfDocumentId(DocumentsContract.getDocumentId(uri))
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            return folder to name
        }
        return null to null
    }
}
