package org.wordpress.android.port

import android.content.SharedPreferences
import java.io.IOException
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal class LocalPostEdits(private val storage: SharedPreferences) {
    fun list(site: String): List<LocalPostEdit> {
        val data = JSONArray(storage.getString(site, "[]"))
        return List(data.length()) { LocalPostEdit.decode(data.getJSONObject(it)) }
    }

    fun put(site: String, edit: LocalPostEdit) =
        write(site, list(site).filterNot { it.id == edit.id } + edit)

    fun remove(site: String, id: Long) =
        write(site, list(site).filterNot { it.id == id })

    private fun write(site: String, edits: List<LocalPostEdit>) {
        val data = storage.edit()
        if (edits.isEmpty()) data.remove(site) else data.putString(site, JSONArray(edits.map { it.encode() }).toString())
        check(data.commit()) { "Couldn't save offline changes to this device." }
    }
}

internal data class LocalPostEdit(
    val id: Long,
    val title: String,
    val body: String,
    val status: String,
    val options: PostSaveOptions,
    val settings: PostSaveOptions,
    val baseSettings: PostSaveOptions?,
    val baseTitle: String?,
    val baseBody: String?,
    val baseModifiedGmt: Instant?,
    val modifiedGmt: Instant,
    val validationError: String? = null,
    val creationToken: String? = null,
) {
    fun asPost() = Post(
        id, title, body, status,
        dateGmt = settings.dateGmt,
        excerpt = settings.excerpt.orEmpty(),
        slug = settings.slug.orEmpty(),
        sticky = settings.sticky ?: false,
        format = settings.format ?: "standard",
        commentStatus = settings.commentStatus ?: "open",
        pingStatus = settings.pingStatus ?: "open",
        password = settings.password.orEmpty(),
        categoryIds = settings.categoryIds.orEmpty(),
        tagIds = settings.tagIds.orEmpty(),
        authorId = settings.authorId,
        modifiedGmt = modifiedGmt,
        hasOfflineChanges = true,
        featuredMediaId = settings.featuredMediaId ?: 0L,
    )

    fun conflictsWith(remote: Post): Boolean =
        remote.modifiedGmt != baseModifiedGmt && (
            competingChange(baseTitle, title, remote.title) ||
                competingChange(baseBody, body, remote.body) ||
                competingChange(baseSettings?.categoryIds.orEmpty().toSet(), options.categoryIds?.toSet(), remote.categoryIds.toSet()) ||
                competingChange(baseSettings?.tagIds.orEmpty().toSet(), options.tagIds?.toSet(), remote.tagIds.toSet()) ||
                competingChange(baseSettings?.authorId, options.authorId, remote.authorId)
            )

    fun matchesUpload(remote: Post): Boolean {
        val settings = remote.offlineSettings()
        val uploadedOptions = options.copy(slug = options.slug?.takeUnless(String::isBlank))
        return title == remote.title && body == remote.body && status == remote.status &&
            settings.overlay(uploadedOptions).copy(clearDateGmt = false, explicitlySticksWithPassword = false) == settings
    }

    fun upload(posts: Posts, remote: Post?): Post {
        val uploadOptions = if (remote != null && baseSettings != null &&
            options.dateGmt != null && options.dateGmt == baseSettings.dateGmt
        ) {
            options.copy(dateGmt = remote.dateGmt)
        } else {
            options
        }
        return posts.save(
            remote,
            if (remote != null && title == baseTitle) remote.title else title,
            if (remote != null && body == baseBody) remote.body else body,
            uploadOptions,
        )
    }

    fun encode() = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("body", body)
        .put("status", status)
        .put("options", options.encode())
        .put("settings", settings.encode())
        .put("baseSettings", baseSettings?.encode())
        .put("baseTitle", baseTitle)
        .put("baseBody", baseBody)
        .put("baseModifiedGmt", baseModifiedGmt?.toString())
        .put("modifiedGmt", modifiedGmt.toString())
        .put("validationError", validationError)
        .put("creationToken", creationToken)

    companion object {
        private fun <T> competingChange(base: T?, local: T?, remote: T?): Boolean =
            local != null && local != base && remote != base && remote != local

        fun decode(data: JSONObject) = LocalPostEdit(
            data.getLong("id"),
            data.getString("title"),
            data.getString("body"),
            data.getString("status"),
            data.optJSONObject("options")?.decodePostOptions()
                ?: PostSaveOptions(status = data.optionalString("requestedStatus")),
            data.optJSONObject("settings")?.decodePostOptions() ?: PostSaveOptions(),
            data.optJSONObject("baseSettings")?.decodePostOptions(),
            data.optionalString("baseTitle"),
            data.optionalString("baseBody"),
            data.optionalString("baseModifiedGmt")?.let(Instant::parse),
            Instant.parse(data.getString("modifiedGmt")),
            data.optionalString("validationError"),
            data.optionalString("creationToken"),
        )
    }
}

data class PostConflict(val local: Post, val remote: Post)

internal data class PostSyncResult(val post: Post, val conflict: PostConflict? = null, val validationError: String? = null)

internal data class OfflinePostPage(
    val page: PostPage,
    val conflicts: List<PostConflict> = emptyList(),
    val fromOfflineCache: Boolean = false,
)

internal class OfflinePostSync(
    private val edits: LocalPostEdits,
    private val recordedCreation: (String) -> Long? = { null },
    private val recordCreation: (String, Long) -> Unit = { _, _ -> },
) {
    fun hasPending(posts: Posts): Boolean = posts.offlineEditsKey?.let { edits.list(it).isNotEmpty() } == true

    fun list(posts: Posts, page: Int, fallback: PostPage? = null, allowEmptyOfflineFallback: Boolean = false): OfflinePostPage {
        val pending = posts.offlineEditsKey?.let(edits::list).orEmpty()
        val listed = try {
            posts.list(page)
        } catch (error: IOException) {
            if (!error.isConnectionFailure() || page != 1 || (pending.isEmpty() && !allowEmptyOfflineFallback)) throw error
            val cached = fallback ?: PostPage(emptyList())
            return OfflinePostPage(
                cached.copy(posts = merge(cached.posts, pending.map { it.asPost() })),
                fromOfflineCache = true,
            )
        }
        if (page != 1 || pending.isEmpty()) return OfflinePostPage(listed)
        val synced = pending.map { edit ->
            try {
                sync(posts, edit)
            } catch (_: WordPressRequestException) {
                PostSyncResult(edit.asPost())
            }
        }
        val updated = synced.map { it.post }
        val remaining = updated.filter(Post::hasOfflineChanges)
        val conflicts = synced.mapNotNull { it.conflict }
        val refreshed = if (remaining.size == updated.size) listed else try {
            posts.list(1)
        } catch (error: IOException) {
            if (!error.isConnectionFailure()) throw error
            return OfflinePostPage(listed.copy(posts = merge(listed.posts, updated), hasMore = false), conflicts)
        }
        return OfflinePostPage(
            refreshed.copy(posts = merge(refreshed.posts, remaining)),
            conflicts,
        )
    }

    fun search(posts: Posts, page: Int, term: String, cachedResults: List<Post> = emptyList()): PostPage {
        val pending = posts.offlineEditsKey?.let(edits::list).orEmpty().map(LocalPostEdit::asPost)
        val listed = try {
            posts.list(page, term)
        } catch (error: IOException) {
            if (!error.isConnectionFailure() || page != 1 ||
                pending.none { edit -> edit.matchesSearch(term) || cachedResults.any { it.id == edit.id } }
            ) {
                throw error
            }
            PostPage(cachedResults)
        }
        if (pending.isEmpty()) return listed
        val local = pending.associateBy(Post::id)
        val found = listed.posts.map { local[it.id] ?: it }.filter { it.id !in local || it.matchesSearch(term) }
        val added = if (page == 1) pending.filter { post -> post.matchesSearch(term) && found.none { it.id == post.id } } else emptyList()
        return listed.copy(posts = added + found)
    }

    fun open(posts: Posts, id: Long): PostSyncResult {
        val edit = pending(posts, id)
        return if (edit == null) PostSyncResult(posts.open(id)) else sync(posts, edit)
    }

    fun queuedCreation(posts: Posts, token: String): Post? =
        posts.offlineEditsKey?.let(edits::list)?.firstOrNull { it.creationToken == token }?.asPost()

    fun queuedCreationToken(posts: Posts, id: Long): String? = pending(posts, id)?.creationToken

    fun queuedPost(posts: Posts, id: Long): Post? = pending(posts, id)?.asPost()

    fun save(
        posts: Posts,
        previous: Post?,
        title: String,
        body: String,
        options: PostSaveOptions,
        creationToken: String? = null,
    ): PostSyncResult {
        val key = posts.offlineEditsKey ?: return PostSyncResult(posts.save(previous, title, body, options))
        val stored = previous?.let { pending(posts, it.id) }
        val previousSettings = previous?.offlineSettings() ?: PostSaveOptions()
        val baseSettings = if (stored == null) previousSettings else stored.baseSettings
        val settings = (stored?.settings ?: previousSettings).overlay(options)
        val edit = LocalPostEdit(
            id = previous?.id ?: ((edits.list(key).minOfOrNull { it.id } ?: 0L).coerceAtMost(0L) - 1L),
            title = title,
            body = body,
            status = options.status ?: previous?.status ?: "draft",
            options = if (baseSettings != null) {
                settings.changesFrom(baseSettings)
            } else {
                checkNotNull(stored).options.overlay(options.changesFrom(previousSettings))
            },
            settings = settings,
            baseSettings = baseSettings,
            baseTitle = if (stored != null) stored.baseTitle else previous?.title,
            baseBody = if (stored != null) stored.baseBody else previous?.body,
            baseModifiedGmt = if (stored != null) stored.baseModifiedGmt else previous?.modifiedGmt,
            modifiedGmt = Instant.now(),
            creationToken = stored?.creationToken ?: creationToken,
        )
        if (stored != null) {
            edits.put(key, edit)
            return sync(posts, edit)
        }
        return try {
            PostSyncResult(posts.save(previous, title, body, options))
        } catch (error: IOException) {
            if (!error.isConnectionFailure()) throw error
            edits.put(key, edit)
            PostSyncResult(edit.asPost())
        }
    }

    fun resolve(posts: Posts, conflict: PostConflict, keepLocal: Boolean): PostSyncResult {
        val edit = checkNotNull(pending(posts, conflict.local.id))
        val chosen = if (keepLocal) {
            val remote = posts.open(checkNotNull(remoteId(edit)))
            if (remote.modifiedGmt != conflict.remote.modifiedGmt) {
                val local = edit.asPost()
                return PostSyncResult(local, PostConflict(local, remote))
            }
            if (!remote.isEditable) throw WordPressRequestException(403)
            edit.upload(posts, remote)
        } else {
            conflict.remote
        }
        edits.remove(checkNotNull(posts.offlineEditsKey), edit.id)
        return PostSyncResult(chosen)
    }

    private fun sync(posts: Posts, edit: LocalPostEdit): PostSyncResult {
        edit.validationError?.let { return PostSyncResult(edit.asPost(), validationError = it) }
        return try {
            val remoteId = remoteId(edit)
            val remote = try {
                remoteId?.let(posts::open)
            } catch (error: WordPressRequestException) {
                if (error.status != 404 && error.status != 410) throw error
                return PostSyncResult(edit.asPost())
            }
            if (edit.id < 0 && remote != null) {
                if (!edit.matchesUpload(remote)) return PostSyncResult(edit.asPost(), PostConflict(edit.asPost(), remote))
                edits.remove(checkNotNull(posts.offlineEditsKey), edit.id)
                return PostSyncResult(remote)
            }
            if (remote?.isEditable == false) throw WordPressRequestException(403)
            if (edit.id >= 0 && remote != null && edit.conflictsWith(remote)) {
                val local = edit.asPost()
                return PostSyncResult(local, PostConflict(local, remote))
            }
            val saved = try {
                edit.upload(posts, remote)
            } catch (error: WordPressRequestException) {
                val message = error.validationMessage?.takeIf { it.isNotBlank() } ?: throw error
                edits.put(checkNotNull(posts.offlineEditsKey), edit.copy(validationError = message))
                return PostSyncResult(edit.asPost(), validationError = message)
            }
            if (remoteId == null) edit.creationToken?.let { recordCreation(it, saved.id) }
            edits.remove(checkNotNull(posts.offlineEditsKey), edit.id)
            PostSyncResult(saved)
        } catch (error: IOException) {
            if (!error.isConnectionFailure()) throw error
            PostSyncResult(edit.asPost())
        }
    }

    private fun remoteId(edit: LocalPostEdit): Long? =
        edit.id.takeIf { it > 0 } ?: edit.creationToken?.let(recordedCreation)

    private fun pending(posts: Posts, id: Long): LocalPostEdit? =
        posts.offlineEditsKey?.let(edits::list)?.firstOrNull { it.id == id }

    private fun merge(listed: List<Post>, updated: List<Post>): List<Post> {
        val byId = updated.associateBy(Post::id)
        val listedIds = listed.mapTo(mutableSetOf(), Post::id)
        return updated.filterNot { it.id in listedIds } + listed.map { byId[it.id] ?: it }
    }
}

private fun IOException.isConnectionFailure(): Boolean =
    this !is WordPressRequestException && this !is WordPressComAuthException
