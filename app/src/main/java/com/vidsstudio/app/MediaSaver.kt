package com.vidsstudio.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.InputStream

/** حفظ الملفات في معرض الجهاز داخل مجلد VidsStudio (أندرويد 10+، بدون أذونات) */
object MediaSaver {
    private const val FOLDER = "VidsStudio"

    fun saveVideo(ctx: Context, name: String, mime: String, input: InputStream): Uri? =
        save(ctx, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            Environment.DIRECTORY_MOVIES, name, mime, input)

    fun saveImage(ctx: Context, name: String, mime: String, input: InputStream): Uri? =
        save(ctx, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            Environment.DIRECTORY_PICTURES, name, mime, input)

    fun saveDownload(ctx: Context, name: String, mime: String, input: InputStream): Uri? = when {
        mime.startsWith("video/") || name.endsWith(".mp4", true) -> saveVideo(ctx, name, "video/mp4".takeIf { !mime.startsWith("video/") } ?: mime, input)
        mime.startsWith("image/") -> saveImage(ctx, name, mime, input)
        else -> save(ctx, MediaStore.Downloads.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_DOWNLOADS, name, mime, input)
    }

    private fun save(
        ctx: Context, collection: Uri, dir: String, name: String, mime: String, input: InputStream
    ): Uri? {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out -> input.use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
