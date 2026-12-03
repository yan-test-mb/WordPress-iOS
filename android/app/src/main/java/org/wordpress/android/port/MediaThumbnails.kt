package org.wordpress.android.port

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal object MediaThumbnails {
    private const val MAX_DOWNLOAD = 12L * 1024 * 1024
    private const val IMAGE_SIZE = 640
    private val client = OkHttpClient.Builder().followRedirects(false).build()
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun load(resolver: ContentResolver, item: MediaItem, fullSize: Boolean = false): Bitmap? {
        if (item.kind != MediaKind.Image && item.kind != MediaKind.Video) return null
        val thumbnail = item.thumbnail
        val source = if (fullSize && item.kind == MediaKind.Image) item.sourceUrl ?: thumbnail else thumbnail
        source ?: return null
        val size = if (fullSize) 1024 else IMAGE_SIZE
        val result = loadSource(resolver, source, item.kind, item.sourceUrl, size)
        return result ?: thumbnail?.takeIf { it != source }?.let {
            loadSource(resolver, it, item.kind, item.sourceUrl, IMAGE_SIZE)
        }
    }

    fun loadImageUrl(resolver: ContentResolver, source: String): Bitmap? {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return null
        return loadSource(resolver, trimmed, MediaKind.Image, trimmed, IMAGE_SIZE)
    }

    private fun loadSource(resolver: ContentResolver, source: String, kind: MediaKind, sourceUrl: String?, size: Int): Bitmap? {
        val key = "$size:$source"
        return cache.get(key) ?: try {
            val uri = Uri.parse(source)
            val decoded = if (uri.scheme == "content") loadLocal(resolver, uri, kind, size) else {
                if (kind == MediaKind.Video && source == sourceUrl) null else loadRemote(source, size)
            }
            decoded?.also { cache.put(key, it) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun loadLocal(resolver: ContentResolver, uri: Uri, kind: MediaKind, size: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return resolver.loadThumbnail(uri, Size(size, size), null)
            } catch (_: IOException) {
                if (kind != MediaKind.Image) return null
            }
        }
        if (kind != MediaKind.Image) return null
        return sample(size) { options ->
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }
    }

    private fun loadRemote(source: String, size: Int): Bitmap? {
        val url = source.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?: return null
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
