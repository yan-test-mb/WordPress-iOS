package org.wordpress.android.port

import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
        api = WordPressNotifications({ "test-token" }, server.url("/rest/v1.1/"))
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun listParsesReadStateAndCommentCapabilitiesWithLargeNoteIds() {
        respond(
            """
            {"notes":[
              {"id":4937363362,"type":"comment","read":0,"title":"Comment","timestamp":"2025-03-30T10:40:23+02:00",
               "subject":[{"text":"Someone commented"},{"text":"A question"}],
               "body":[{"type":"user","text":"Someone"},{"type":"comment","text":"A question",
                 "meta":{"ids":{"site":181977606,"comment":2}},
                 "actions":{"approve-comment":false,"like-comment":true,"replyto-comment":true,
                            "trash-comment":false,"spam-comment":false}}]},
              {"id":"4937363649","type":"like","read":1,"subject":[{"text":"Someone liked a post"}]},
              {"id":4937367020,"type":"follow","unread":true,"timestamp":"invalid"},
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
        assertEquals(NotificationComment(181977606, 2, true, false, true, true, true), notes[0].comment)
        assertEquals(Instant.parse("2025-03-30T08:40:23Z"), notes[0].timestamp)
        assertFalse(notes[1].unread)
        assertTrue(notes[2].unread)
        assertNull(notes[2].timestamp)
        assertNull(notes[3].comment)
        assertEquals(NotificationComment(181977606, 3, null, null, false), notes[4].comment)
    }

    @Test
    fun dateSectionsUseLocalCalendarDaysAndKeepTheOrderWithinEachBucket() {
        val zone = ZoneId.of("America/Los_Angeles")
        val today = LocalDate.of(2025, 3, 31)
        val base = DemoNotifications().list().first()
        fun note(id: String, date: LocalDate) =
            base.copy(id = id, timestamp = date.atTime(23, 30).atZone(zone).toInstant())
        val groups = NotificationDateSection.group(
            listOf(
                note("1", today),
                note("2", today.minusDays(1)),
                note("3", today.minusDays(2)),
                note("4", today.minusDays(6)),
                note("5", today.minusDays(7)),
                note("6", today.minusDays(30)),
                note("7", today.minusMonths(1)),
                base.copy(id = "8", timestamp = null),
            ),
            zone,
            today,
        )
        assertEquals(NotificationDateSection.entries, groups.keys.toList())
        assertEquals(listOf(listOf("1", "8"), listOf("2"), listOf("3", "4"), listOf("5", "6"), listOf("7")),
            groups.values.map { notes -> notes.map(InboxNotification::id) })
    }

    @Test
    fun demoModerationKeepsTheCommentInTheInboxAndCanBeReversed() {
        for (moderation in CommentModeration.entries) {
            val demo = DemoNotifications()
            val original = demo.list()
            val note = original.single { it.comment != null }
            val comment = checkNotNull(note.comment)
            assertTrue(moderation.isAllowed(comment))
            demo.moderate(comment, moderation)
            val updatedComment = comment.copy(approved = false, moderation = moderation)
            assertEquals(original.map { if (it == note) note.copy(comment = updatedComment) else it }, demo.list())
            demo.setApproved(updatedComment, true)
            assertEquals(original, demo.list())
        }
    }

    @Test
    fun recentlyReadNotesStayVisibleInUnreadUntilItsCacheClears() {
        val note = DemoNotifications().list().first().copy(unread = false)
        val state = NotificationsState(
            notes = listOf(note), filter = NotificationFilter.Unread, recentlyReadIds = setOf(note.id),
        )
        assertEquals(listOf(note), state.visibleNotes)
        assertTrue(state.copy(recentlyReadIds = emptySet()).visibleNotes.isEmpty())
    }

    @Test
    fun filtersMatchIosCategoriesAndKeepUnknownKindsInAll() {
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
    fun demoReadChangesAreVisibleWhenTheInboxIsReloaded() {
        val demo = DemoNotifications()
        val notes = demo.list()
        demo.setRead(listOf(notes[0].id), true)
        demo.setRead(listOf(notes[1].id), false)
        assertEquals(listOf(notes[1].id, notes[2].id, notes[3].id), demo.list().filter(NotificationFilter.Unread::includes).map { it.id })
    }

    @Test
    fun readWritesUseSignedCountsAndRequireAcknowledgement() {
        respond("""{"success":true}""")
        respond("""{"success":false}""")
        api.setRead(listOf("4937363362", "4937363649"), true)
        assertThrows(IOException::class.java) { api.setRead(listOf("4937363362"), false) }
        val markRead = nextPost("/rest/v1.1/notifications/read").getJSONObject("counts")
        assertEquals(9999, markRead.getInt("4937363362"))
        assertEquals(9999, markRead.getInt("4937363649"))
        val markUnread = nextPost("/rest/v1.1/notifications/read").getJSONObject("counts")
        assertEquals(-9999, markUnread.getInt("4937363362"))
    }

    @Test
    fun commentActionsUseTheNotificationCommentAndSiteIds() {
        repeat(2) { respond("{}") }
        respond("""{"status":"approved"}""")
        respond("""{"status":"pending"}""")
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
    fun approvalRequiresTheServerToAcknowledgeTheRequestedStatus() {
        val comment = NotificationComment(181977606, 2, false, false, true)
        respond("""{"status":"unapproved"}""")
        assertThrows(IOException::class.java) { api.setApproved(comment, true) }
        respond("{}")
        assertThrows(IOException::class.java) { api.setApproved(comment, false) }
    }

    @Test
    fun trashAndSpamPostTheirStatusToTheCommentAndReportFailures() {
        respond("""{"status":"trash"}""")
        server.enqueue(MockResponse().setResponseCode(403))
        val comment = NotificationComment(181977606, 2, false, false, true)
        val path = "/rest/v1.1/sites/181977606/comments/2"
        api.moderate(comment, CommentModeration.Trash)
        val trash = nextPost(path)
        assertEquals("trash", trash.getString("status"))
        assertEquals("edit", trash.getString("context"))
        assertEquals(403, assertThrows(WordPressRequestException::class.java) {
            api.moderate(comment, CommentModeration.Spam)
        }.status)
        val spam = nextPost(path)
        assertEquals("spam", spam.getString("status"))
        assertEquals("edit", spam.getString("context"))
    }

    @Test
    fun moderationRejectsSuccessfulHttpResponsesWithoutTheRequestedStatus() {
        val comment = NotificationComment(181977606, 2, false, false, true)
        for (response in listOf("""{"status":"approved"}""", "{}")) {
            respond(response)
            assertThrows(IOException::class.java) { api.moderate(comment, CommentModeration.Spam) }
        }
        respond("""{"status":"spam"}""")
        api.moderate(comment, CommentModeration.Spam)
    }

    @Test
    fun fetchCommentStatusReadsTheCurrentStatusWithoutFallingBackToLocalState() {
        val comment = NotificationComment(181977606, 2, false, true, true)
        for ((wireStatus, expected) in mapOf("trash" to CommentStatus.Trash, "spam" to CommentStatus.Spam)) {
            respond("""{"status":"$wireStatus"}""")
            assertEquals(expected, api.fetchCommentStatus(comment))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/rest/v1.1/sites/181977606/comments/2", request.requestUrl?.encodedPath)
            assertEquals("edit", request.requestUrl?.queryParameter("context"))
        }
        respond("""{"status":"approved"}""")
        assertEquals(CommentStatus.Approved, api.fetchCommentStatus(comment))
        respond("""{"status":"unapproved"}""")
        assertEquals(CommentStatus.Pending, api.fetchCommentStatus(comment))
        server.enqueue(MockResponse().setResponseCode(403))
        assertNull(api.fetchCommentStatus(comment))
    }

    @Test
    fun notificationCommentUsesAnExplicitServerStatusBeforeItsApprovalFlag() {
        respond(
            """
            {"notes":[{"id":1,"type":"comment","body":[
              {"type":"comment","status":"spam","meta":{"ids":{"site":1,"comment":2}},
               "actions":{"approve-comment":true,"spam-comment":false}}
            ]}]}
            """,
        )
        val comment = checkNotNull(api.list().single().comment)
        assertEquals(CommentModeration.Spam, comment.moderation)
        assertEquals(false, comment.approved)
    }

    @Test
    fun authenticationFailureIsNotAnEmptyInbox() {
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(401, assertThrows(WordPressRequestException::class.java, api::list).status)
    }

    @Test
    fun requestsReadTheCurrentSessionToken() {
        var token = "first-test-token"
        val authenticated = WordPressNotifications({ token }, server.url("/rest/v1.1/"))
        respond("""{"notes":[]}""")
        respond("""{"notes":[]}""")

        authenticated.list()
        token = "second-test-token"
        authenticated.list()

        assertEquals("Bearer first-test-token", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer second-test-token", server.takeRequest().getHeader("Authorization"))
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
