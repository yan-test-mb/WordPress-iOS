package org.wordpress.android.port

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

class MediaShareProvider : FileProvider()

internal object MediaShare {
    private val client = OkHttpClient.Builder().followSslRedirects(false).build()
    private val authenticatedClient = client.newBuilder().followRedirects(false).build()

    suspend fun prepare(
        context: Context,
        items: List<MediaItem>,
        authorization: (HttpUrl) -> String? = { null },
    ): Intent = withContext(Dispatchers.IO) {
        val root = File(context.cacheDir, "media-share")
        root.mkdirs()
        val expiry = System.currentTimeMillis() - 86_400_000
        root.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.deleteRecursively() }
        val output = createTempDirectory(root.toPath(), "share-").toFile()
        try {
            val streams = items.mapIndexed { index, item ->
                ensureActive()
                val name = item.fileName.substringAfterLast('/').substringAfterLast('\\').take(180)
                    .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "attachment"
                val directory = File(output, index.toString()).apply { mkdir() }
                val target = File(directory, name)
                val local = item.thumbnail?.let(Uri::parse)?.takeIf { it.scheme == "content" }
                if (local != null) {
                    val stream = context.contentResolver.openInputStream(local) ?: throw IOException("Media unavailable")
                    stream.use { input -> target.outputStream().use { input.copyTo(it) } }
                } else {
                    val url = item.sourceUrl?.toHttpUrlOrNull()?.takeIf {
                        it.isHttps && it.username.isEmpty() && it.password.isEmpty()
                    } ?: throw IOException("Media unavailable")
                    val auth = authorization(url)
                    val request = Request.Builder().url(url).apply {
                        if (auth != null) header("Authorization", auth)
                    }.build()
                    (if (auth == null) client else authenticatedClient).newCall(request).execute().use { response ->
                        val body = response.body
                        if (!response.isSuccessful || body == null) throw IOException("Media unavailable")
                        body.byteStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                    }
                }
                FileProvider.getUriForFile(context, "${context.packageName}.media-share", target)
            }
            createIntent(items.map(MediaItem::mimeType), streams)
        } catch (error: Exception) {
            output.deleteRecursively()
            throw error
        }
    }

    internal fun shareMimeType(types: List<String>): String {
        val normalized = types.map { it.ifBlank { "application/octet-stream" } }.distinct()
        val group = normalized.map { it.substringBefore('/') }.distinct().singleOrNull()
        return normalized.singleOrNull() ?: group?.let { "$it/*" } ?: "*/*"
    }

    private fun createIntent(types: List<String>, streams: List<Uri>): Intent {
        val single = streams.size == 1
        return Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = shareMimeType(types)
            if (single) putExtra(Intent.EXTRA_STREAM, streams.single())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(streams))
            clipData = ClipData.newRawUri("Media", streams.first()).apply {
                streams.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
