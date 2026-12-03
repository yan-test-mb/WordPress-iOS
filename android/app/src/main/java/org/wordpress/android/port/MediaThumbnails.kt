package org.wordpress.android.port

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun videoFrameHeaders(item: MediaItem, authorization: (HttpUrl) -> String?): Map<String, String> {
    if (item.kind != MediaKind.Video) return emptyMap()
    val url = (item.sourceUrl ?: item.thumbnail)?.previewUrl() ?: return emptyMap()
    return buildMap {
        put("android-allow-cross-domain-redirect", "0")
        authorization(url)?.let { put("Authorization", it) }
    }
}

private fun String.previewUrl() =
    toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }

internal object MediaThumbnails {
    private const val MAX_DOWNLOAD = 12L * 1024 * 1024
    private const val IMAGE_SIZE = 640
    private val client = OkHttpClient.Builder().followRedirects(false).build()
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cached(item: MediaItem, fullSize: Boolean, videoHeaders: Map<String, String>): Bitmap? {
        val size = previewSize(fullSize)
        return when (item.kind) {
            MediaKind.Image -> imageSources(item, fullSize).firstNotNullOfOrNull { cache.get("image:$size:$it") }
            MediaKind.Video -> poster(item)?.let { cache.get("image:$size:$it") }
                ?: videoSource(item)?.takeUnless { "Authorization" in videoHeaders }?.let { cache.get("video:$size:$it") }
            else -> null
        }
    }

    fun load(context: Context, item: MediaItem, fullSize: Boolean, videoHeaders: Map<String, String>): Bitmap? {
        val resolver = context.contentResolver
        val size = previewSize(fullSize)
        return when (item.kind) {
            MediaKind.Image -> imageSources(item, fullSize).firstNotNullOfOrNull { loadImage(resolver, it, size) }
            MediaKind.Video -> poster(item)?.let { loadImage(resolver, it, size) }
                ?: videoSource(item)?.let { source ->
                    try {
                        loadVideoFrame(context, source, size, videoHeaders)
                    } catch (_: RuntimeException) {
                        null
                    } catch (_: IOException) {
                        null
                    }
                }
            else -> null
        }
    }

    private fun imageSources(item: MediaItem, fullSize: Boolean) =
        (if (fullSize) listOf(item.sourceUrl, item.thumbnail) else listOf(item.thumbnail, item.sourceUrl))
            .filterNotNull().distinct()

    private fun poster(item: MediaItem) =
        item.thumbnail?.takeUnless { it == item.sourceUrl || Uri.parse(it).scheme == "content" }

    private fun videoSource(item: MediaItem) = item.sourceUrl ?: item.thumbnail

    fun loadImageUrl(resolver: ContentResolver, source: String): Bitmap? =
        source.trim().takeIf(String::isNotEmpty)?.let { loadImage(resolver, it, IMAGE_SIZE) }

    private fun previewSize(fullSize: Boolean) = if (fullSize) 1024 else IMAGE_SIZE

    private fun loadImage(resolver: ContentResolver, source: String, size: Int): Bitmap? {
        val key = "image:$size:$source"
        return cache.get(key) ?: try {
            val uri = Uri.parse(source)
            val decoded = if (uri.scheme == "content") loadLocal(resolver, uri, size) else loadRemote(source, size)
            decoded?.also { cache.put(key, it) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun loadLocal(resolver: ContentResolver, uri: Uri, size: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return resolver.loadThumbnail(uri, Size(size, size), null)
            } catch (_: IOException) {
            }
        }
        return sample(size) { options ->
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }
    }

    private fun loadVideoFrame(context: Context, source: String, size: Int, headers: Map<String, String>): Bitmap? {
        val key = "video:$size:$source".takeUnless { "Authorization" in headers }
        key?.let { cache.get(it) }?.let { return it }
        val uri = Uri.parse(source)
        val local = uri.scheme == "content"
        val remote = source.previewUrl()
        if (!local && remote == null) return null
        val retriever = MediaMetadataRetriever()
        val frame = try {
            if (local) retriever.setDataSource(context, uri)
            else retriever.setDataSource(remote.toString(), headers)
            if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
            } else {
                retriever.frameAtTime
            }
        } finally {
            retriever.release()
        }
        return frame?.also { if (key != null) cache.put(key, it) }
    }

    private fun loadRemote(source: String, size: Int): Bitmap? {
        val url = source.previewUrl() ?: return null
        return client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val data = response.body?.source() ?: return@use null
            if (!response.isSuccessful || data.request(MAX_DOWNLOAD + 1)) return@use null
            val bytes = data.readByteArray()
            sample(size) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
        }
    }

    private inline fun sample(target: Int, decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(size)
        if (size.outWidth <= 0 || size.outHeight <= 0) return null
        var factor = 1
        while (maxOf(size.outWidth, size.outHeight) / factor > 2 * target) factor *= 2
        return decode(BitmapFactory.Options().apply { inSampleSize = factor })
    }
}
