package mica.android

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class GalleryPhoto(val uri: Uri, val date: Long, val id: Long)

internal object LocalGalleryRepository {
    const val PAGE_SIZE = 90
    private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val id = MediaStore.Images.Media._ID
    private val date = MediaStore.Images.Media.DATE_ADDED

    suspend fun page(context: Context, after: GalleryPhoto?): List<GalleryPhoto> =
        runInterruptible(Dispatchers.IO) {
            val args = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "$date DESC, $id DESC")
                putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, PAGE_SIZE)
                if (after != null) {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "$date < ? OR ($date = ? AND $id < ?)")
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                        arrayOf(after.date.toString(), after.date.toString(), after.id.toString()))
                }
            }
            context.contentResolver.query(collection, arrayOf(id, date), args, null)?.use { cursor ->
                buildList {
                    while (size < PAGE_SIZE && cursor.moveToNext()) {
                        val mediaId = cursor.getLong(0)
                        add(GalleryPhoto(ContentUris.withAppendedId(collection, mediaId), cursor.getLong(1), mediaId))
                    }
                }
            }.orEmpty()
        }
}

internal class GalleryThumbnailLoader {
    private val slots = Semaphore(3)
    private val cache = object : LruCache<Uri, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: Uri, value: Bitmap): Int = value.allocationByteCount
    }

    suspend fun load(context: Context, uri: Uri): Bitmap? = cache.get(uri) ?: slots.withPermit {
        runInterruptible(Dispatchers.IO) {
            cache.get(uri) ?: try {
                read(context, uri)?.also { cache.put(uri, it) }
            } catch (_: OutOfMemoryError) {
                cache.evictAll()
                null
            }
        }
    }

    private fun read(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            return resolver.loadThumbnail(uri, Size(256, 256), null)
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth !in 1..32768 || options.outHeight !in 1..32768 ||
            options.outWidth.toLong() * options.outHeight > 100_000_000L) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > 512) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }
}
