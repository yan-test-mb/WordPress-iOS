package org.wordpress.android.port

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DemoPostsTest {
    @Test
    fun retryPersistsFirstSaveEvenWhenFailedCommitUpdatedMemory() {
        val preferences = FailingPreferences()
        val posts = DemoPosts(preferences.storage)

        assertThrows(IllegalStateException::class.java) {
            posts.create("new-draft", "Draft title", "Draft content", "draft")
        }
        val id = checkNotNull(posts.createdPostId("new-draft"))

        val saved = posts.create("new-draft", "Draft title", "Draft content", "draft")
        val restartedPosts = DemoPosts(preferences.restart())

        assertEquals(id, saved.id)
        assertEquals(saved, restartedPosts.open(id))
        assertEquals(listOf(id), restartedPosts.list(1).posts.filter { it.title == "Draft title" }.map(Post::id))
    }

    @Test
    fun searchMatchesTitleOrTextIgnoringCaseAndMarkup() {
        val posts = DemoPosts(FailingPreferences().storage)

        assertEquals(listOf("Hello, WordPress!"), posts.list(1, " HELLO ").posts.map(Post::title))
        assertEquals(listOf("Your first draft"), posts.list(1, "ready to edit").posts.map(Post::title))
        assertEquals(emptyList<Post>(), posts.list(1, "<p>").posts)
        assertEquals(2, posts.list(1, " ").posts.size)
    }

    private class FailingPreferences {
        private val memory = mutableMapOf<String, Any?>()
        private val disk = mutableMapOf<String, Any?>()
        private var failNextCommit = true
        val storage = preferences(memory)

        fun restart(): SharedPreferences = preferences(disk.toMutableMap())

        private fun preferences(values: MutableMap<String, Any?>): SharedPreferences =
            proxy(SharedPreferences::class.java) { method, args ->
                when (method) {
                    "getString", "getLong" -> values.getOrDefault(args[0] as String, args[1])
                    "edit" -> editor(values)
                    else -> error("Unexpected preference method: $method")
                }
            }

        private fun editor(values: MutableMap<String, Any?>): SharedPreferences.Editor {
            val changes = mutableMapOf<String, Any?>()
            lateinit var editor: SharedPreferences.Editor
            editor = proxy(SharedPreferences.Editor::class.java) { method, args ->
                when (method) {
                    "putString", "putLong" -> {
                        changes[args[0] as String] = args[1]
                        editor
                    }
                    "commit" -> {
                        values.putAll(changes)
                        if (failNextCommit) {
                            failNextCommit = false
                            false
                        } else {
                            disk.putAll(values)
                            true
                        }
                    }
                    else -> error("Unexpected editor method: $method")
                }
            }
            return editor
        }
    }

    private companion object {
        fun <T : Any> proxy(type: Class<T>, invoke: (String, Array<out Any?>) -> Any?): T =
            checkNotNull(type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                invoke(method.name, args.orEmpty())
            }))
    }
}
