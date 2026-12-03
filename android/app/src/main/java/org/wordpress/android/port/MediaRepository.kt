package org.wordpress.android.port

import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject

internal enum class MediaKind {
    Image, Video, Audio, Document;

    companion object {
        fun fromMimeType(type: String): MediaKind = when (type.substringBefore('/').lowercase()) {
            "image" -> Image
            "video" -> Video
            "audio" -> Audio
            else -> Document
        }
    }
}

internal data class MediaMetadata(
    val title: String,
    val caption: String = "",
    val altText: String = "",
    val description: String = "",
)

internal data class MediaItem(
    val id: Long,
    val metadata: MediaMetadata,
    val fileName: String,
    val mimeType: String,
    val sourceUrl: String? = null,
    val thumbnail: String? = null,
    val uploadedAt: LocalDateTime? = null,
    val width: Int? = null,
    val height: Int? = null,
    val sizeBytes: Long? = null,
) {
    val kind: MediaKind get() = MediaKind.fromMimeType(mimeType)
    val label: String get() = metadata.title.ifBlank { fileName }
}

internal data class MediaPage(val items: List<MediaItem>, val nextOffset: Int? = null)

private const val MEDIA_PAGE_SIZE = 30

internal fun MediaKind?.queryKind(): MediaKind? = takeUnless { it == MediaKind.Document }

internal data class MediaUpload(
    val fileName: String,
    val mimeType: String,
    val open: () -> InputStream,
    val size: Long = -1,
    val localPreview: String? = null,
)

internal interface MediaRepository {
    fun mediaAuthorization(url: HttpUrl): String? = null
    fun list(offset: Int, kind: MediaKind?): MediaPage
    fun get(id: Long): MediaItem? = null
    fun update(item: MediaItem, metadata: MediaMetadata): MediaItem
    fun delete(id: Long)
    fun upload(file: MediaUpload): MediaItem
}

internal class WordPressMedia(
    private val client: OkHttpClient,
    private val authorization: String,
    private val wordpressCom: Boolean,
    private val endpoint: (String) -> HttpUrl,
) : MediaRepository {
    override fun mediaAuthorization(url: HttpUrl): String? {
        val host = url.host
        val wordpressHost = host == "wordpress.com" || host.endsWith(".wordpress.com") ||
            host == "wp.com" || host.endsWith(".wp.com")
        return authorization.takeIf {
            wordpressCom && wordpressHost && url.isHttps && url.port == 443 &&
                url.username.isEmpty() && url.password.isEmpty()
        }
    }

    override fun list(offset: Int, kind: MediaKind?): MediaPage {
        val url = endpoint("media").newBuilder()
            .addQueryParameter("context", "edit")
            .addQueryParameter("per_page", MEDIA_PAGE_SIZE.toString())
            .addQueryParameter("offset", offset.toString())
            .apply {
                kind.queryKind()?.let { addQueryParameter("media_type", it.name.lowercase()) }
            }
            .build()
        val response = request(Request.Builder().url(url))
        val items = JSONArray(response.body)
        val decoded = List(items.length()) { parseItem(items.getJSONObject(it)) }
        val end = offset + decoded.size
        val more = response.totalItems?.let { end < it } ?: (decoded.size == MEDIA_PAGE_SIZE)
        return MediaPage(decoded.filter { kind == null || kind == it.kind }, end.takeIf { more && decoded.isNotEmpty() })
    }

    override fun get(id: Long): MediaItem? = try {
        parseItem(JSONObject(request(editRequest("media/$id")).body))
    } catch (error: WordPressRequestException) {
        if (error.status == 404) null else throw error
    }

    override fun update(item: MediaItem, metadata: MediaMetadata): MediaItem {
        if (metadata == item.metadata) return item
        val params = JSONObject().apply {
            if (metadata.title != item.metadata.title) put("title", metadata.title)
            if (metadata.caption != item.metadata.caption) put("caption", metadata.caption)
            if (metadata.altText != item.metadata.altText) put("alt_text", metadata.altText)
            if (metadata.description != item.metadata.description) put("description", metadata.description)
        }
        val response = request(editRequest("media/${item.id}").post(params.toString().toRequestBody(JSON)))
        return parseItem(JSONObject(response.body))
    }

    override fun delete(id: Long) {
        val url = endpoint("media/$id").newBuilder().addQueryParameter("force", "true").build()
        request(Request.Builder().url(url).delete())
    }

    override fun upload(file: MediaUpload): MediaItem {
        val content = object : RequestBody() {
            override fun contentType() = file.mimeType.toMediaTypeOrNull() ?: BINARY
            override fun contentLength() = file.size

            override fun writeTo(sink: BufferedSink) {
                file.open().source().use { sink.writeAll(it) }
            }
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.fileName, content)
            .build()
        val response = request(editRequest("media").post(body))
        return parseItem(JSONObject(response.body))
    }

    private fun editRequest(route: String): Request.Builder =
        Request.Builder().url(endpoint(route).newBuilder().addQueryParameter("context", "edit").build())

    private fun request(builder: Request.Builder): Reply {
        val request = builder.header("Accept", "application/json").header("Authorization", authorization).build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw WordPressRequestException(response.code, wordpressCom)
            Reply(response.body?.string().orEmpty(), response.header("X-WP-Total")?.toIntOrNull())
        }
    }

    private data class Reply(val body: String, val totalItems: Int?)

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val BINARY = "application/octet-stream".toMediaType()

        private fun parseItem(data: JSONObject): MediaItem {
            val source = data.optString("source_url").takeIf(String::isNotBlank)
            val details = data.optJSONObject("media_details")
            val sizes = details?.optJSONObject("sizes")
            val thumbnail = sizes?.optJSONObject("medium")?.optString("source_url").safePreviewUrl()
                ?: sizes?.optJSONObject("thumbnail")?.optString("source_url").safePreviewUrl()
            val fileName = details?.optString("file")?.substringAfterLast('/')?.takeIf(String::isNotBlank)
                ?: source?.toHttpUrlOrNull()?.pathSegments?.lastOrNull().orEmpty()
            return MediaItem(
                id = data.getLong("id"),
                metadata = MediaMetadata(
                    title = data.optJSONObject("title")?.optString("raw").orEmpty(),
                    caption = data.optJSONObject("caption")?.optString("raw").orEmpty(),
                    altText = data.optString("alt_text"),
                    description = data.optJSONObject("description")?.optString("raw").orEmpty(),
                ),
                fileName = fileName,
                mimeType = data.optString("mime_type"),
                sourceUrl = source,
                thumbnail = thumbnail ?: source.safePreviewUrl(),
                uploadedAt = try {
                    LocalDateTime.parse(data.optString("date"))
                } catch (_: DateTimeParseException) {
                    null
                },
                width = details?.optInt("width")?.takeIf { it > 0 },
                height = details?.optInt("height")?.takeIf { it > 0 },
                sizeBytes = details?.optLong("filesize", -1)?.takeIf { it >= 0 }
                    ?: data.optLong("filesize", -1).takeIf { it >= 0 },
            )
        }

        private fun String?.safePreviewUrl(): String? =
            this?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.toString()
    }
}

internal class DemoMedia : MediaRepository {
    private val items = mutableListOf(
        MediaItem(
            id = 1,
            metadata = MediaMetadata("Site photos", "A sample image", "Sample site photo"),
            fileName = "site-photos.jpg",
            mimeType = "image/jpeg",
            sourceUrl = "https://demo.wordpress.org/wp-content/uploads/site-photos.jpg",
        ),
        MediaItem(2, MediaMetadata("Welcome video"), "welcome.mp4", "video/mp4"),
        MediaItem(3, MediaMetadata("Audio introduction"), "intro.mp3", "audio/mpeg"),
        MediaItem(4, MediaMetadata("Site guide"), "site-guide.pdf", "application/pdf"),
    )
    private var nextId = maxOf(5L, System.currentTimeMillis())

    override fun get(id: Long): MediaItem? = items.firstOrNull { it.id == id }

    override fun list(offset: Int, kind: MediaKind?): MediaPage {
        val queryKind = kind.queryKind()
        val matches = items.filter { queryKind == null || it.kind == queryKind }
        val batch = matches.drop(offset).take(MEDIA_PAGE_SIZE)
        val end = offset + batch.size
        return MediaPage(batch.filter { kind == null || kind == it.kind }, end.takeIf { it < matches.size })
    }

    override fun update(item: MediaItem, metadata: MediaMetadata): MediaItem {
        val updated = item.copy(metadata = metadata)
        items[items.indexOfFirst { it.id == item.id }] = updated
        return updated
    }

    override fun delete(id: Long) {
        items.removeAll { it.id == id }
    }

    override fun upload(file: MediaUpload): MediaItem {
        file.open().use { it.read() }
        return MediaItem(
            id = nextId++,
            metadata = MediaMetadata(file.fileName.substringBeforeLast('.')),
            fileName = file.fileName,
            mimeType = file.mimeType,
            thumbnail = file.localPreview,
            sizeBytes = file.size.takeIf { it >= 0 },
            uploadedAt = LocalDateTime.now(),
        ).also { items.add(0, it) }
    }
}
