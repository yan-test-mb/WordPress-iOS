package org.wordpress.android.port

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WordPressNotificationsTest {
    private lateinit var server: MockWebServer
    private lateinit var api: WordPressNotifications

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        api = WordPressNotifications("test-token", server.url("/rest/v1.1/"))
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun listParsesReadStateAndCommentCapabilitiesWithLargeNoteIds() = runBlocking {
        respond(
            """
            {"notes":[
              {"id":4937363362,"type":"comment","read":0,"title":"Comment",
               "subject":[{"text":"Someone commented"},{"text":"A question"}],
               "body":[{"type":"user","text":"Someone"},{"type":"comment","text":"A question",
                 "meta":{"ids":{"site":181977606,"comment":2}},
                 "actions":{"approve-comment":false,"like-comment":true,"replyto-comment":true}}]},
              {"id":"4937363649","type":"like","read":1,"subject":[{"text":"Someone liked a post"}]},
              {"id":4937367020,"type":"follow","unread":true},
              {"id":4937367021,"type":"comment","meta":{"ids":{"site":181977606}},
               "body":[{"type":"comment","actions":{"replyto-comment":true}}]},
              {"id":4937367022,"type":"comment","meta":{"ids":{"site":181977606,"comment":3}},
               "body":[{"type":"comment","actions":{"replyto-comment":false}}]},
              {"type":"comment"}
            ]}
            """,
        )
        val notes = api.list()
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/rest/v1.1/notifications/", request.requestUrl?.encodedPath)
        assertEquals("100", request.requestUrl?.queryParameter("number"))
        assertEquals("id,note_hash,type,unread,body,subject,timestamp,meta", request.requestUrl?.queryParameter("fields"))
        assertEquals("Bearer test-token", request.getHeader("Authorization"))
        assertEquals(5, notes.size)
        assertEquals("4937363362", notes[0].id)
        assertTrue(notes[0].unread)
        assertEquals("Someone commented", notes[0].subject)
        assertEquals("A question", notes[0].preview)
        assertEquals("Comment", notes[0].title)
        assertEquals(listOf("Someone", "A question"), notes[0].body)
        assertEquals(NotificationComment(181977606, 2, true, false, true), notes[0].comment)
        assertFalse(notes[1].unread)
        assertTrue(notes[2].unread)
        assertNull(notes[3].comment)
        assertEquals(NotificationComment(181977606, 3, null, null, false), notes[4].comment)
    }

    @Test
    fun filtersMatchIosCategoriesAndKeepUnknownKindsInAll() = runBlocking {
        val notes = DemoNotifications().list()
        val commentLike = notes[0].copy(id = "6", type = "comment_like")
        val state = NotificationsState(notes = notes + commentLike)
        fun types(filter: NotificationFilter) = state.copy(filter = filter).visibleNotes.map(InboxNotification::type)
        assertEquals(6, types(NotificationFilter.All).size)
        assertEquals(listOf("like", "new_post", "follow", "comment_like"), types(NotificationFilter.Unread))
        assertEquals(listOf("comment"), types(NotificationFilter.Comments))
        assertEquals(listOf("follow"), types(NotificationFilter.Follows))
        assertEquals(listOf("like", "comment_like"), types(NotificationFilter.Likes))
    }

    @Test
    fun demoReadChangesAreVisibleWhenTheInboxIsReloaded() = runBlocking {
        val demo = DemoNotifications()
        val notes = demo.list()
        demo.setRead(listOf(notes[0].id), true)
        demo.setRead(listOf(notes[1].id), false)
        assertEquals(listOf(notes[1].id, notes[2].id, notes[3].id), demo.list().filter(NotificationFilter.Unread::includes).map { it.id })
    }

    @Test
    fun readWritesUseSignedCountsAndRequireAcknowledgement() = runBlocking {
        respond("""{"success":true}""")
        respond("""{"success":false}""")
        api.setRead(listOf("4937363362", "4937363649"), true)
        assertThrows(IOException::class.java) { runBlocking { api.setRead(listOf("4937363362"), false) } }
        val markRead = nextPost("/rest/v1.1/notifications/read").getJSONObject("counts")
        assertEquals(9999, markRead.getInt("4937363362"))
        assertEquals(9999, markRead.getInt("4937363649"))
        val markUnread = nextPost("/rest/v1.1/notifications/read").getJSONObject("counts")
        assertEquals(-9999, markUnread.getInt("4937363362"))
    }

    @Test
    fun commentActionsUseTheNotificationCommentAndSiteIds() = runBlocking {
        repeat(4) { respond("{}") }
        respond("""{"ID":3}""")
        val comment = NotificationComment(181977606, 2, false, false, true)
        api.setLiked(comment, true)
        api.setLiked(comment, false)
        api.setApproved(comment, true)
        api.setApproved(comment, false)
        api.reply(comment, "Thanks!")
        val path = "/rest/v1.1/sites/181977606/comments/2"
        nextPost("$path/likes/new")
        nextPost("$path/likes/mine/delete")
        assertEquals("approved", nextPost(path).getString("status"))
        assertEquals("unapproved", nextPost(path).getString("status"))
        val reply = nextPost("$path/replies/new")
        assertEquals("Thanks!", reply.getString("content"))
        assertEquals("edit", reply.getString("context"))
    }

    @Test
    fun authenticationFailureIsNotAnEmptyInbox() {
        server.enqueue(MockResponse().setResponseCode(401))
        val error = assertThrows(WordPressRequestException::class.java) { runBlocking { api.list() } }
        assertEquals(401, error.status)
    }

    @Test
    fun signOutCancelsPendingNotificationMutationBeforeSwitchingBearer() = runBlocking {
        val pendingMutation = CompletableDeferred<Call>()
        val releaseMutation = CountDownLatch(1)
        val finishMutation = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().method != "POST") return@addInterceptor chain.proceed(chain.request())
            pendingMutation.complete(chain.call())
            try {
                check(releaseMutation.await(5, TimeUnit.SECONDS))
                chain.proceed(chain.request())
            } finally {
                finishMutation.countDown()
            }
        }.build()
        val inbox = NotificationsViewModel(this) { token ->
            WordPressNotifications(token, server.url("/rest/v1.1/"), client)
        }
        suspend fun awaitInbox() = withTimeout(5000) {
            while (inbox.state.busy) delay(5)
        }
        respond("""{"notes":[{"id":1,"type":"follow","read":0}]}""")
        respond("""{"notes":[]}""")
        var token = "first-test-token"
        val readToken = { token }
        try {
            inbox.enter(false, readToken)
            awaitInbox()
            assertEquals(1, inbox.state.notes.count(InboxNotification::unread))
            inbox.markAllRead()
            val call = withTimeout(5000) { pendingMutation.await() }
            assertEquals("Bearer first-test-token", call.request().header("Authorization"))

            inbox.close()
            token = "second-test-token"
            assertTrue(call.isCanceled())
            releaseMutation.countDown()
            assertTrue(finishMutation.await(5, TimeUnit.SECONDS))
            inbox.enter(false, readToken)
            awaitInbox()

            for (bearer in listOf("Bearer first-test-token", "Bearer second-test-token")) {
                val request = server.takeRequest(5, TimeUnit.SECONDS)
                assertEquals("GET", request?.method)
                assertEquals(bearer, request?.getHeader("Authorization"))
            }
            assertEquals(2, server.requestCount)
        } finally {
            releaseMutation.countDown()
            inbox.close()
        }
    }

    private fun respond(json: String) = server.enqueue(MockResponse().setBody(json.trimIndent()))

    private fun nextPost(path: String): JSONObject {
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals(path, request.requestUrl?.encodedPath)
        assertEquals("Bearer test-token", request.getHeader("Authorization"))
        return JSONObject(request.body.readUtf8())
    }
}
