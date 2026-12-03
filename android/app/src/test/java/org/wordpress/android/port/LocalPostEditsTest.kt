package org.wordpress.android.port

import android.content.SharedPreferences
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPostEditsTest {
    private val storage = preferences()
    private val edits = LocalPostEdits(storage)
    private val sync = OfflinePostSync(edits)
    private val posts = RemotePosts()

    @Test
    fun coldRestoreFindsPendingEditsForTheVerifiedAccountWithoutNetwork() {
        val client = OkHttpClient.Builder().addInterceptor {
            check(it.request().url.encodedPath.endsWith("/posts"))
            throw IOException("Offline")
        }.build()
        val credentials = SelfHostedCredentials("https://example.org/wp-json/", "writer", "password", 42)
        val connected = WordPressPosts.restore(credentials, client)
        val pending = sync.save(connected, null, "Offline draft", "Stored body", draft).post
        val restored = WordPressPosts.restore(SelfHostedCredentials.decode(credentials.encode()), client)
        val restarted = OfflinePostSync(LocalPostEdits(storage))

        assertEquals(listOf(pending), restarted.list(restored, 1).page.posts)
        assertTrue(edits.list("https://example.org/wp-json/:user:43").isEmpty())
        assertEquals(null, SelfHostedCredentials.decode(
            """{"siteRoot":"https://example.org/wp-json/","username":"writer","password":"password"}""",
        ).userId)
    }

    @Test
    fun legacySessionCanVerifyAfterAnOfflineRestoreAndRecoverPendingEdits() {
        var online = false
        var stored = SelfHostedCredentials.decode(
            """{"siteRoot":"https://example.org/wp-json/","username":"writer","password":"password"}""",
        )
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (!online) throw IOException("Offline")
            val request = chain.request()
            check(request.url.encodedPath.endsWith("/users/me"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""{"id":42}""".toResponseBody()).build()
        }.build()
        val knownAccount = SelfHostedCredentials(stored.siteRoot, stored.username, stored.password, 42)
        val pending = sync.save(WordPressPosts.restore(knownAccount, client), null, "Pending", "Body", draft).post
        val restored = WordPressPosts.restore(stored, client)
        assertTrue(restored.needsSelfHostedUserId)
        assertThrows(IOException::class.java) { stored.verifyAccount(restored) { stored = it } }
        assertEquals(null, stored.userId)

        online = true
        val verified = stored.verifyAccount(restored) { stored = it }
        assertEquals(42L, stored.userId)
        assertFalse(verified.needsSelfHostedUserId)
        online = false
        assertEquals(listOf(pending), OfflinePostSync(LocalPostEdits(storage)).list(verified, 1).page.posts)
    }

    @Test
    fun searchShowsPendingLocalEditsInsteadOfTheServerCopy() {
        val original = posts.server.getValue(7)
        posts.failure = IOException()
        val edited = sync.save(posts, original, "Renamed locally", "Edited body", draft).post
        val created = sync.save(posts, null, "Offline renamed note", "Body", draft).post
        posts.failure = null

        assertEquals(listOf(created, edited), sync.search(posts, 1, "renamed").posts)
        assertTrue(sync.search(posts, 1, "Original").posts.isEmpty())
        posts.server[9] = Post(9, "Excerpt only", "Body", excerpt = "Summary keyword", modifiedGmt = Instant.EPOCH)
        posts.failure = IOException()
        val excerpted = sync.save(posts, posts.server.getValue(9), "Excerpt only edited", "Body", PostSaveOptions(status = "draft", excerpt = "Summary keyword")).post
        posts.failure = null
        assertEquals(listOf(excerpted), sync.search(posts, 1, "keyword").posts.filter { it.id == 9L })
        assertEquals(0, posts.uploads)
    }

    @Test
    fun offlineNewDraftsAreSiteScopedAndUploadOnceWithRealIds() {
        posts.failure = IOException()
        val first = sync.save(posts, null, "First draft", "First content", draft).post
        val second = sync.save(posts, null, "Second draft", "Second content", draft).post
        assertTrue(first.id < 0)
        assertNotEquals(first.id, second.id)
        assertTrue(edits.list("another site").isEmpty())

        val restarted = OfflinePostSync(LocalPostEdits(storage))
        assertEquals(first, restarted.open(posts, first.id).post)
        assertEquals(listOf(first, second), restarted.list(posts, 1).page.posts)
        posts.failure = null
        val uploaded = restarted.list(posts, 1).page.posts
        assertEquals(setOf(7L, 8L, 9L), uploaded.map(Post::id).toSet())
        assertTrue(uploaded.none(Post::hasOfflineChanges))
        assertEquals(uploaded.toSet(), restarted.list(posts, 1).page.posts.toSet())
        assertEquals(2, posts.uploads)
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun replayedCreationCannotOverwriteAPublishedServerVersion() {
        val token = "creation"
        posts.failure = IOException()
        val queued = sync.save(posts, null, "Queued title", "Queued body", draft, token).post
        posts.failure = null
        val published = Post(8L, "Newer title", "Newer body", status = "publish", modifiedGmt = newer)
        posts.server[published.id] = published
        val restarted = OfflinePostSync(edits, recordedCreation = { published.id.takeIf { _ -> it == token } })

        val result = restarted.list(posts, 1)

        assertEquals(published, posts.server[published.id])
        assertEquals(0, posts.uploads)
        assertEquals(PostConflict(queued, published), result.conflicts.single())
        assertEquals(published, restarted.resolve(posts, result.conflicts.single(), keepLocal = false).post)
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun replayedPublishAcceptsTheServerGeneratedSlug() {
        val token = "creation"
        posts.failure = IOException()
        sync.save(posts, null, "Queued title", "Queued body", PostSaveOptions(status = "publish", slug = ""), token)
        posts.failure = null
        val published = Post(8L, "Queued title", "Queued body", status = "publish", slug = "queued-title")
        posts.server[published.id] = published
        val restarted = OfflinePostSync(edits, recordedCreation = { published.id.takeIf { _ -> it == token } })

        val result = restarted.list(posts, 1)

        assertTrue(result.conflicts.isEmpty())
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
        assertEquals(0, posts.uploads)
        assertEquals(published, posts.server[published.id])
    }

    @Test
    fun publishingQueuedEditRefreshesScheduledPagesWithoutSkippingTheTwentyFirstPost() {
        val start = Instant.parse("2099-01-01T00:00:00Z")
        val server = (1L..22L).associateWith { id ->
            JSONObject()
                .put("id", id)
                .put("title", JSONObject().put("raw", "Post $id").put("rendered", "Post $id"))
                .put("content", JSONObject().put("raw", "Body").put("rendered", "Body"))
                .put("status", if (id == 22L) "draft" else "future")
                .put("date_gmt", start.plusSeconds(if (id == 22L) 0 else id).toString())
        }
        var offline = false
        val listedPages = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (offline) throw IOException("Offline")
            val request = chain.request()
            var totalPages = 1
            val body = if (request.url.encodedPath.endsWith("/posts/1")) {
                val post = server.getValue(1)
                if (request.method == "POST") post.put("status", "publish")
                post.toString()
            } else {
                check(request.url.encodedPath.endsWith("/posts"))
                val status = request.url.queryParameter("status")
                val page = checkNotNull(request.url.queryParameter("page")).toInt()
                listedPages += "$status:$page"
                val ordered = when (status) {
                    "future" -> server.values.filter { it.getString("status") == "future" }
                    "any" -> server.values.sortedByDescending { it.getString("date_gmt") }
                    else -> error("Unexpected status: $status")
                }
                totalPages = (ordered.size + 19) / 20
                ordered.drop((page - 1) * 20).take(20).joinToString(",", "[", "]")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("X-WP-TotalPages", totalPages.toString()).body(body.toResponseBody()).build()
        }.build()
        val repository = WordPressPosts.restore(
            SelfHostedCredentials("https://example.org/wp-json/", "writer", "password", 42), client,
        )
        val base = repository.open(1)
        offline = true
        assertTrue(sync.save(repository, base, base.title, base.body, PostSaveOptions(status = "publish")).post.hasOfflineChanges)
        offline = false

        val first = sync.list(repository, 1).page
        assertTrue(first.hasMore)
        assertEquals((2L..21L).toList(), first.posts.map(Post::id))
        assertEquals(listOf(1L, 22L), sync.list(repository, 2).page.posts.map(Post::id))
        assertEquals(listOf("any:1", "future:1", "any:1", "future:1", "any:2"), listedPages)
        assertTrue(edits.list(checkNotNull(repository.offlineEditsKey)).isEmpty())
    }

    @Test
    fun listsPageOnceWhenThereAreNoQueuedEdits() {
        assertEquals(listOf(7L), sync.list(posts, 1).page.posts.map(Post::id))
        assertEquals(1, posts.listCalls)
    }

    @Test
    fun lostConnectionAfterUploadKeepsTheSavedPostWithoutUsingStalePagination() {
        posts.failure = IOException()
        sync.save(posts, null, "Pending", "Body", draft)
        posts.failure = null
        posts.failListAfterUpload = true

        val page = sync.list(posts, 1).page

        assertEquals(listOf("Pending", "Original"), page.posts.map(Post::title))
        assertTrue(page.posts.none(Post::hasOfflineChanges))
        assertFalse(page.hasMore)
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun editsMergeUnlessBothChangedTheSameFieldDifferently() {
        val original = posts.open(7)
        posts.failure = IOException()
        val first = sync.save(posts, original, original.title, "First local body", PostSaveOptions()).post
        val latest = sync.save(posts, first, original.title, "Latest local body", PostSaveOptions()).post
        val stored = edits.list(posts.offlineEditsKey).single()
        assertEquals(original.modifiedGmt, stored.baseModifiedGmt)
        assertEquals(latest.body, stored.body)
        assertFalse(stored.conflictsWith(original))
        assertFalse(stored.conflictsWith(original.copy(body = latest.body, modifiedGmt = newer)))
        assertTrue(stored.conflictsWith(original.copy(body = "Another body", modifiedGmt = newer)))

        posts.failure = null
        posts.server[7] = original.copy(title = "Updated remotely", modifiedGmt = newer)
        val synced = sync.open(posts, 7).post
        assertEquals("Updated remotely", synced.title)
        assertEquals(latest.body, synced.body)
        assertFalse(synced.hasOfflineChanges)
    }

    @Test
    fun conflictingOrganizationEditsOpenTheConflictResolver() {
        val original = posts.open(7).copy(categoryIds = listOf(1), tagIds = listOf(2), authorId = 3)
        posts.server[7] = original
        posts.failure = IOException()
        val options = PostSaveOptions(categoryIds = emptyList(), tagIds = listOf(4, 5), authorId = 6)
        sync.save(posts, original, original.title, original.body, options)
        posts.failure = null
        val local = original.copy(categoryIds = emptyList(), tagIds = listOf(5, 4), authorId = 6, modifiedGmt = newer)
        val competing = listOf(local.copy(categoryIds = listOf(7)), local.copy(tagIds = listOf(8)), local.copy(authorId = 9))
        for (remote in competing) {
            posts.server[7] = remote
            assertEquals(remote, sync.open(posts, 7).conflict?.remote)
        }
        posts.server[7] = local
        assertNull(sync.open(posts, 7).conflict)
    }

    @Test
    fun httpSaveFailureIsNotReportedAsAnOfflineSave() {
        posts.failure = WordPressRequestException(403)
        assertThrows(WordPressRequestException::class.java) {
            sync.save(posts, null, "Denied", "Denied content", draft)
        }
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun rejectedOfflinePostReopensWithoutRetryUntilTheEditIsSavedAgain() {
        val original = posts.open(7).copy(password = "protected")
        posts.server[7] = original
        posts.failure = IOException()
        sync.save(posts, original, "Local title", "Local body", PostSaveOptions(sticky = true))
        posts.failure = null
        val message = "Sorry, you cannot stick a private post."
        posts.saveFailure = WordPressRequestException(400, validationMessage = message)

        sync.list(posts, 1)
        assertEquals(true, posts.uploadedOptions?.sticky)
        posts.uploadedOptions = null
        val reopened = OfflinePostSync(LocalPostEdits(storage)).open(posts, 7)
        assertEquals(message, reopened.validationError)
        assertEquals("Local body", reopened.post.body)
        assertTrue(reopened.post.hasOfflineChanges)
        assertNull(posts.uploadedOptions)

        posts.saveFailure = null
        val corrected = sync.save(posts, reopened.post, reopened.post.title, reopened.post.body, PostSaveOptions(sticky = false))
        assertNull(corrected.validationError)
        assertFalse(corrected.post.hasOfflineChanges)
        assertEquals(1, posts.uploads)
    }

    @Test
    fun openingAMissingRemotePostKeepsThePendingEdit() {
        val original = posts.open(7)
        posts.failure = IOException()
        val local = sync.save(posts, original, "Local title", "Local body", PostSaveOptions()).post

        for (status in listOf(404, 410)) {
            posts.failure = WordPressRequestException(status)
            assertEquals(PostSyncResult(local), sync.open(posts, 7))
            assertEquals(local, edits.list(posts.offlineEditsKey).single().asPost())
        }
        assertEquals(0, posts.uploads)
        assertThrows(WordPressRequestException::class.java) { sync.open(posts, 8) }
        posts.failure = WordPressRequestException(403)
        assertThrows(WordPressRequestException::class.java) { sync.open(posts, 7) }
    }

    @Test
    fun failedConflictUploadDoesNotDiscardTheLocalVersion() {
        val original = posts.open(7)
        posts.failure = IOException()
        val local = sync.save(posts, original, "Local title", "Local body", PostSaveOptions()).post
        posts.failure = null
        posts.server[7] = original.copy(title = "Remote title", body = "Remote body", modifiedGmt = newer)
        val conflict = checkNotNull(sync.open(posts, 7).conflict)
        posts.saveFailure = IOException()
        assertThrows(IOException::class.java) { sync.resolve(posts, conflict, keepLocal = true) }
        posts.failure = IOException()
        assertEquals(local, sync.open(posts, 7).post)
    }

    @Test
    fun keepingLocalRequiresApprovalOfTheLatestRemoteRevision() {
        val original = posts.open(7)
        posts.failure = IOException()
        val local = sync.save(posts, original, original.title, "Local body", PostSaveOptions()).post
        posts.failure = null
        posts.server[7] = original.copy(body = "Remote body", modifiedGmt = newer)
        val conflict = checkNotNull(sync.open(posts, 7).conflict)
        val latest = original.copy(title = "Latest title", body = "Latest body", modifiedGmt = newer.plusSeconds(1))
        posts.server[7] = latest

        val refreshed = sync.resolve(posts, conflict, keepLocal = true)
        assertEquals(PostConflict(local, latest), refreshed.conflict)
        assertEquals(0, posts.uploads)
        assertEquals(local, edits.list(posts.offlineEditsKey).single().asPost())

        val resolved = sync.resolve(posts, checkNotNull(refreshed.conflict), keepLocal = true)
        assertEquals(null, resolved.conflict)
        assertEquals(latest.title, resolved.post.title)
        assertEquals(local.body, resolved.post.body)
        assertEquals(1, posts.uploads)
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun retryRechecksTheRemoteBeforeDiscardingTheLocalEdit() {
        val original = posts.open(7)
        posts.failure = IOException()
        sync.save(posts, original, original.title, "Local body", draft)
        posts.failure = null
        val firstRemote = original.copy(body = "First remote edit", modifiedGmt = newer)
        posts.server[7] = firstRemote
        assertEquals(firstRemote, sync.open(posts, 7).conflict?.remote)

        val latestRemote = firstRemote.copy(body = "Latest remote edit", modifiedGmt = newer.plusSeconds(1))
        posts.server[7] = latestRemote
        val refreshed = checkNotNull(sync.open(posts, 7).conflict)
        val chosen = sync.resolve(posts, refreshed, keepLocal = false)

        assertEquals(PostSyncResult(latestRemote), chosen)
        assertEquals(0, posts.uploads)
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun publishingOptionsSurviveReloadAndSubsequentOfflineEdits() {
        val original = posts.open(7).copy(sticky = true, dateGmt = newer)
        posts.server[7] = original
        posts.failure = IOException()
        val options = PostSaveOptions(
            status = "publish", clearDateGmt = true, excerpt = "Excerpt", slug = "new-slug",
            sticky = true, format = "quote", commentStatus = "closed", pingStatus = "closed", password = "example",
            featuredMediaId = 42L,
        )
        sync.save(posts, original, original.title, "First edit", options)
        val restarted = OfflinePostSync(LocalPostEdits(storage))
        val preview = restarted.open(posts, 7).post
        assertEquals(
            options.copy(dateGmt = null, clearDateGmt = false, categoryIds = emptyList(), tagIds = emptyList()),
            preview.offlineSettings(),
        )
        restarted.save(posts, preview, preview.title, "Second edit", PostSaveOptions(excerpt = ""))
        posts.server[7] = original.copy(sticky = false)
        posts.failure = null
        restarted.open(posts, 7)
        assertEquals(options.copy(excerpt = null, sticky = null), posts.uploadedOptions)
    }

    @Test
    fun unchangedEmptyTaxonomiesAreNotUploadedAfterOfflineEdit() {
        val original = posts.open(7)
        posts.failure = IOException()
        sync.save(
            posts, original, original.title, "Local edit",
            PostSaveOptions(categoryIds = emptyList(), tagIds = emptyList()),
        )
        posts.failure = null
        posts.server[7] = original.copy(categoryIds = listOf(2), tagIds = listOf(3), modifiedGmt = newer)
        assertFalse(sync.open(posts, 7).post.hasOfflineChanges)
        assertEquals(PostSaveOptions(), posts.uploadedOptions)
    }

    @Test
    fun revertedOfflineSettingsDoNotOverwriteRemoteChanges() {
        val original = posts.open(7)
        posts.failure = IOException()
        val first = sync.save(
            posts, original, original.title, "Local edit",
            PostSaveOptions(status = "future", dateGmt = newer, slug = "changed"),
        ).post
        val restarted = OfflinePostSync(LocalPostEdits(storage))
        restarted.save(
            posts, first, first.title, first.body,
            PostSaveOptions(status = original.status, clearDateGmt = true, slug = original.slug),
        )
        posts.server[7] = original.copy(status = "publish", dateGmt = newer, slug = "remote")
        posts.failure = null

        restarted.open(posts, 7)
        assertEquals(PostSaveOptions(), posts.uploadedOptions)
    }

    @Test
    fun queuedPublishKeepsRestoredFutureDate() {
        val scheduledDate = Instant.parse("2999-01-01T12:00:00Z")
        val original = posts.open(7).copy(status = "future", dateGmt = scheduledDate)
        posts.server[7] = original
        posts.failure = IOException()
        val rescheduled = sync.save(
            posts, original, original.title, original.body,
            PostSaveOptions(status = "future", dateGmt = scheduledDate.plusSeconds(3600)),
        ).post
        sync.save(
            posts, rescheduled, rescheduled.title, rescheduled.body,
            PostSaveOptions(status = "publish", dateGmt = scheduledDate),
        )
        posts.failure = null

        OfflinePostSync(LocalPostEdits(storage)).open(posts, 7)

        assertEquals(PostSaveOptions(status = "publish", dateGmt = scheduledDate), posts.uploadedOptions)
    }

    @Test
    fun queuedPublishDoesNotRestoreTheScheduleOfARemotelyPublishedPost() {
        val scheduledDate = Instant.parse("2999-01-01T12:00:00Z")
        val original = posts.open(7).copy(status = "future", dateGmt = scheduledDate)
        posts.server[7] = original
        posts.failure = IOException()
        sync.save(
            posts, original, original.title, "Local edit",
            PostSaveOptions(status = "publish", dateGmt = scheduledDate),
        )
        posts.failure = null
        posts.server[7] = original.copy(status = "publish", dateGmt = newer, modifiedGmt = newer)

        OfflinePostSync(LocalPostEdits(storage)).open(posts, 7)

        assertEquals(PostSaveOptions(status = "publish", dateGmt = newer), posts.uploadedOptions)
    }

    @Test
    fun readsOfflineEditsWrittenBeforeTheBlockEditor() {
        val editor = storage.edit()
        editor.putString(posts.offlineEditsKey, """
            [{"id":-1,"title":"Pending","body":"Body","status":"draft","requestedStatus":"draft",
              "modifiedGmt":"2025-06-02T09:00:00Z"}]
        """.trimIndent())
        check(editor.commit())
        assertEquals("Pending", edits.list(posts.offlineEditsKey).single().title)
        sync.open(posts, -1)
        assertEquals(draft, posts.uploadedOptions)
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    private class RemotePosts : Posts {
        override val offlineEditsKey = "test site"
        val server = mutableMapOf(7L to Post(7, "Original", "Original body", modifiedGmt = Instant.EPOCH))
        var failure: IOException? = null
        var saveFailure: IOException? = null
        var failListAfterUpload = false
        var listCalls = 0
        var uploads = 0
        var uploadedOptions: PostSaveOptions? = null

        override fun list(page: Int, search: String) = online {
            listCalls++
            if (failListAfterUpload && uploads > 0) throw IOException("Offline")
            PostPage(server.values.toList(), hasMore = failListAfterUpload)
        }
        override fun open(id: Long) = online { server.getValue(id) }
        override fun save(previous: Post?, title: String, body: String, options: PostSaveOptions): Post = online {
            uploadedOptions = options
            save(previous, title, body, options.status)
        }

        override fun save(previous: Post?, title: String, body: String, status: String?) = online {
            saveFailure?.let { throw it }
            val id = previous?.id ?: server.keys.max() + 1
            uploads++
            Post(id, title, body, status ?: previous?.status ?: "draft", modifiedGmt = newer).also { server[id] = it }
        }

        private fun <T> online(action: () -> T): T {
            failure?.let { throw it }
            return action()
        }
    }

    private companion object {
        val newer: Instant = Instant.parse("2025-06-02T09:00:00Z")
        val draft = PostSaveOptions(status = "draft")

        fun preferences(): SharedPreferences {
            val disk = mutableMapOf<String, String>()
            return proxy(SharedPreferences::class.java) { method, args ->
                when (method) {
                    "getString" -> disk[args[0] as String] ?: args[1]
                    "edit" -> {
                        val changes = mutableMapOf<String, String?>()
                        proxy(SharedPreferences.Editor::class.java) { editorMethod, editorArgs ->
                            when (editorMethod) {
                                "putString", "remove" -> {
                                    changes[editorArgs[0] as String] = editorArgs.getOrNull(1) as String?
                                    null
                                }
                                "commit" -> {
                                    changes.forEach { (key, value) ->
                                        if (value == null) disk.remove(key) else disk[key] = value
                                    }
                                    true
                                }
                                else -> error("Unexpected editor method: $editorMethod")
                            }
                        }
                    }
                    else -> error("Unexpected preferences method: $method")
                }
            }
        }

        fun <T : Any> proxy(type: Class<T>, invoke: (String, Array<out Any?>) -> Any?): T =
            checkNotNull(type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                invoke(method.name, args.orEmpty())
            }))
    }
}
