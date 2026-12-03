package org.wordpress.android.port

import android.content.SharedPreferences
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPostEditsTest {
    private val storage = preferences()
    private val edits = LocalPostEdits(storage)
    private val sync = OfflinePostSync(edits)
    private val posts = RemotePosts()

    @Test
    fun offlineNewDraftsAreSiteScopedAndUploadOnceWithRealIds() {
        posts.failure = IOException()
        val first = sync.save(posts, null, "First draft", "First content", "draft").post
        val second = sync.save(posts, null, "Second draft", "Second content", "draft").post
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
    fun editsMergeUnlessBothChangedTheSameFieldDifferently() {
        val original = posts.open(7)
        posts.failure = IOException()
        val first = sync.save(posts, original, original.title, "First local body", null).post
        val latest = sync.save(posts, first, original.title, "Latest local body", null).post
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
    fun httpSaveFailureIsNotReportedAsAnOfflineSave() {
        posts.failure = WordPressRequestException(403)
        assertThrows(WordPressRequestException::class.java) {
            sync.save(posts, null, "Denied", "Denied content", "draft")
        }
        assertTrue(edits.list(posts.offlineEditsKey).isEmpty())
    }

    @Test
    fun failedConflictUploadDoesNotDiscardTheLocalVersion() {
        val original = posts.open(7)
        posts.failure = IOException()
        val local = sync.save(posts, original, "Local title", "Local body", null).post
        posts.failure = null
        posts.server[7] = original.copy(title = "Remote title", body = "Remote body", modifiedGmt = newer)
        val conflict = checkNotNull(sync.open(posts, 7).conflict)
        posts.failure = IOException()
        assertThrows(IOException::class.java) { sync.resolve(posts, conflict, keepLocal = true) }
        assertEquals(local, sync.open(posts, 7).post)
    }

    private class RemotePosts : Posts {
        override val offlineEditsKey = "test site"
        val server = mutableMapOf(7L to Post(7, "Original", "Original body", modifiedGmt = Instant.EPOCH))
        var failure: IOException? = null
        var uploads = 0

        override fun list(page: Int) = online { PostPage(server.values.toList()) }
        override fun open(id: Long) = online { server.getValue(id) }
        override fun save(previous: Post?, title: String, body: String, status: String?) = online {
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
