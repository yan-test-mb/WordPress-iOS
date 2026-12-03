package org.wordpress.android.port

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WordPressPostsTest {
    @Test
    fun disconnectDuringDiscoveryDoesNotStartMetadataRequest() {
        assertNoFollowUpRequestAfterDisconnect("/wp-json/wp/v2/types")
    }

    @Test
    fun disconnectDuringSettingsLookupDoesNotStartMetadataFallback() {
        assertNoFollowUpRequestAfterDisconnect("/wp-json/wp/v2/settings")
    }

    private fun assertNoFollowUpRequestAfterDisconnect(blockedPath: String) = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseRequest = CountDownLatch(1)
        val followUpRequests = AtomicInteger()
        val client = transport { request ->
            when (request.url.encodedPath) {
                blockedPath -> {
                    requestStarted.countDown()
                    check(releaseRequest.await(5, SECONDS)) { "Timed out waiting for disconnect" }
                    reply(request, 403, "{}")
                }
                "/wp-json/wp/v2/types" -> reply(request, 200, "{}")
                else -> {
                    followUpRequests.incrementAndGet()
                    reply(request, 200, """{"title":"Site","timezone":"UTC"}""")
                }
            }
        }
        val posts = WordPressPosts.restore(SelfHostedCredentials("https://example.org/wp-json/", "writer", "token", 1), client)
        val discovery = launch(Dispatchers.IO) { posts.discoverSiteDetails(refreshSiteDetails = true) }
        try {
            assertTrue("The request did not start", requestStarted.await(5, SECONDS))
            discovery.cancel()
        } finally {
            releaseRequest.countDown()
        }
        discovery.join()
        assertEquals("No new request may start after disconnect", 0, followUpRequests.get())
    }

    @Test
    fun assigningAuthorsRequiresEditOthersPosts() {
        for (allowed in listOf(true, false)) {
            val transport = transport { request ->
                assertEquals("/wp-json/wp/v2/users/me", request.url.encodedPath)
                assertEquals("edit", request.url.queryParameter("context"))
                reply(request, 200, """{"id":1,"capabilities":{"edit_others_posts":$allowed}}""")
            }
            val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
            assertEquals(allowed, posts.organization.canAssignAuthor())
        }
    }

    @Test
    fun listsAndCreatesPostTermsAndSavesOrganizationChanges() {
        val original = JSONObject(draft).put("categories", JSONArray(listOf(2L)))
            .put("tags", JSONArray(listOf(3L))).put("author", 4).put("link", "https://example.org/post")
        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp-json/wp/v2/categories" -> if (request.url.queryParameter("page") == "1") {
                    assertEquals("id,name,parent", request.url.queryParameter("_fields"))
                    reply(request, 200, """[{"id":2,"name":"News"},{"id":8,"name":"Engineering","parent":2}]""", pages = "2")
                } else {
                    assertEquals("2", request.url.queryParameter("page"))
                    reply(request, 200, """[{"id":5,"name":"Engineering"}]""", pages = "2")
                }
                "/wp-json/wp/v2/tags" -> {
                    assertEquals("POST", request.method)
                    val body = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                    assertEquals("Parity", JSONObject(body).getString("name"))
                    reply(request, 201, """{"id":6,"name":"Parity"}""")
                }
                "/wp-json/wp/v2/users" -> {
                    assertEquals("authors", request.url.queryParameter("who"))
                    reply(request, 200, """[{"id":7,"name":"Author"}]""")
                }
                "/wp-json/wp/v2/posts/7" -> {
                    if (request.method == "GET") reply(request, 200, original.toString())
                    else {
                        val body = JSONObject(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
                        assertEquals(listOf(5L), body.getJSONArray("categories").ids())
                        assertEquals(emptyList<Long>(), body.getJSONArray("tags").ids())
                        assertEquals(7L, body.getLong("author"))
                        reply(request, 200, original.put("categories", body.getJSONArray("categories"))
                            .put("tags", body.getJSONArray("tags")).put("author", 7).toString())
                    }
                }
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        val categories = posts.organization.choices(PostChoiceKind.Categories)
        assertEquals(listOf(PostChoice(2, "News"), PostChoice(8, "Engineering", 2), PostChoice(5, "Engineering")), categories)
        assertEquals(listOf(2L to 0, 8L to 1, 5L to 0), categories.categoryHierarchy().map { (choice, depth) ->
            choice.id to depth
        })
        assertEquals(PostChoice(6, "Parity"), posts.organization.add(PostChoiceKind.Tags, "Parity"))
        assertEquals(listOf(PostChoice(7, "Author")), posts.organization.choices(PostChoiceKind.Author))

        val opened = posts.open(7)
        assertEquals(listOf(2L), opened.categoryIds)
        assertEquals(listOf(3L), opened.tagIds)
        assertEquals(4L, opened.authorId)
        assertEquals("https://example.org/post", opened.link)
        val saved = posts.save(opened, opened.title, opened.body, PostSaveOptions(categoryIds = listOf(5), tagIds = emptyList(), authorId = 7))
        assertEquals(listOf(5L), saved.categoryIds)
        assertEquals(emptyList<Long>(), saved.tagIds)
        assertEquals(7L, saved.authorId)
    }

    @Test
    fun unpinsSavedStickyPostBeforeWritingPasswordAndOtherEdits() {
        val writes = mutableListOf<JSONObject>()
        var unpinResponse = 403
        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp-json/wp/v2/posts/7" -> {
                    assertEquals("POST", request.method)
                    assertEquals("edit", request.url.queryParameter("context"))
                    val body = JSONObject(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
                    writes.add(body)
                    if (body.has("sticky")) reply(request, unpinResponse, "{}")
                    else reply(request, 200, """{"id":7,"status":"publish","sticky":false,"password":"post-password","title":{"raw":"Edited title","rendered":"Edited title"},"content":{"raw":"","rendered":""}}""")
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        val previous = Post(id = 7, title = "Sticky post", body = "", sticky = true)
        val options = PostSaveOptions(sticky = false, password = "post-password")

        val error = assertThrows(WordPressRequestException::class.java) {
            posts.save(previous, "Edited title", previous.body, options)
        }
        assertEquals(403, error.status)
        assertEquals(1, writes.size)
        assertEquals(setOf("sticky"), writes.single().keys().asSequence().toSet())
        assertFalse(writes.single().getBoolean("sticky"))

        writes.clear()
        unpinResponse = 200
        val saved = posts.save(previous, "Edited title", previous.body, options)
        assertEquals(2, writes.size)
        assertEquals(setOf("sticky"), writes[0].keys().asSequence().toSet())
        assertFalse(writes[0].getBoolean("sticky"))
        assertEquals(setOf("title", "password"), writes[1].keys().asSequence().toSet())
        assertEquals("Edited title", writes[1].getString("title"))
        assertEquals("post-password", writes[1].getString("password"))
        assertFalse(saved.sticky)
        assertEquals("post-password", saved.password)
    }

    @Test
    fun showsPostWriteValidationMessageOnlyWhenWordPressProvidesOne() {
        val message = "A sticky post can not be password protected."
        var response = """{"code":"rest_invalid_field","message":"$message","data":{"status":400}}"""
        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                else -> reply(request, 400, response)
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        val options = PostSaveOptions(sticky = false, password = "post-password")
        val previous = Post(id = 7, title = "Sticky post", body = "", sticky = true)

        val error = assertThrows(WordPressRequestException::class.java) {
            posts.save(previous, previous.title, previous.body, options)
        }
        assertEquals(400, error.status)
        assertEquals(message, error.message)

        val readError = assertThrows(WordPressRequestException::class.java) { posts.list(1) }
        assertEquals("WordPress couldn't complete the request (HTTP 400).", readError.message)

        response = """{"code":"rest_invalid_field","message":null}"""
        val invalidError = assertThrows(WordPressRequestException::class.java) {
            posts.save(previous, previous.title, previous.body, options)
        }
        assertEquals("WordPress couldn't complete the request (HTTP 400).", invalidError.message)
    }

    @Test
    fun customPostWritePreservesWordPressValidationMessage() {
        val message = "This book cannot be published."
        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp-json/library/v1/books/7" -> {
                    assertEquals("POST", request.method)
                    reply(request, 400, """{"code":"rest_invalid_field","message":"$message"}""")
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val site = WordPressPosts.connect("example.org", "writer", "token", transport)
        val books = site.forType(CustomPostType("book", "Books", "books", "library/v1", setOf("editor")), CustomPostFilter.All)
        val previous = Post(id = 7, title = "A book", body = "")

        val error = assertThrows(WordPressRequestException::class.java) {
            books.save(previous, previous.title, "Updated body", PostSaveOptions())
        }
        assertEquals(400, error.status)
        assertEquals(message, error.validationMessage)
    }

    @Test
    fun discoversOnlyViewableCustomTypesWithUiAndEditorSupport() {
        val eligible = JSONObject("""{"viewable":true,"visibility":{"show_ui":true},"supports":{"editor":true}}""")
        fun entry(name: String) = JSONObject(eligible.toString()).put("name", name)
        val types = JSONObject()
            .put("attachment", entry("Media"))
            .put("page", entry("Pages"))
            .put("book", entry("Books").put("rest_base", "library").put("labels", JSONObject("""{"singular_name":"Book"}""")))
            .put("album", entry("Albums").put("rest_namespace", "music/v1"))
            .put("internal", entry("Internal").put("viewable", false))
            .put("hidden", entry("Hidden").put("visibility", JSONObject("""{"show_ui":false}""")))
            .put("title_only", entry("Title only").put("supports", JSONObject("""{"title":true}""")))
            .put("invalid", entry("Invalid").put("rest_base", "../posts"))

        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp-json/wp/v2/types" -> {
                    assertEquals("edit", request.url.queryParameter("context"))
                    reply(request, 200, types.toString())
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val site = WordPressPosts.connect("example.org", "writer", "token", transport)

        assertEquals(
            listOf(
                CustomPostType("album", "Albums", "album", "music/v1", setOf("editor")),
                CustomPostType("book", "Books", "library", "wp/v2", setOf("editor"), singularName = "Book"),
            ),
            site.customPostTypes(),
        )
    }

    @Test
    fun discoversViewableCustomTypesFromWordPressBeforeVisibilityWasAdded() {
        val types = JSONObject("""
            {
              "book":{"name":"Books","slug":"book","rest_base":"books","viewable":true,"supports":{"editor":true}},
              "internal":{"name":"Internal","viewable":false,"supports":{"editor":true}}
            }
        """.trimIndent())
        val book = types.customPostTypes().single()
        assertEquals("book", book.slug)
        assertEquals("books", book.restBase)
        assertEquals("wp/v2", book.restNamespace)
    }

    @Test
    fun customListsAndWritesUseTheRestBaseAndNamespaceEvenWithPlainPermalinks() {
        val expectedQueries = listOf("any:date:desc", "publish,private:date:desc", "draft,pending:modified:desc", "future:date:asc", "trash:date:desc")
        val queries = mutableListOf<String>()
        val writes = mutableListOf<Pair<String, String>>()
        val transport = transport { request ->
            val url = request.url
            val route = checkNotNull(url.queryParameter("rest_route"))
            val body = when {
                route == "/wp/v2/users/me" -> """{"id":1}"""
                request.method == "POST" -> {
                    val status = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).getString("status")
                    writes += route to status
                    JSONObject(draft).put("status", status).toString()
                }
                route == "/library/v1/titles/7" -> draft
                route == "/library/v1/titles" -> {
                    assertEquals("edit", url.queryParameter("context"))
                    assertEquals("2", url.queryParameter("page"))
                    queries += listOf("status", "orderby", "order").joinToString(":") { url.queryParameter(it).orEmpty() }
                    "[$draft]"
                }
                else -> error("Unexpected request: $url")
            }
            reply(request, 200, body, pages = "3")
        }
        val site = WordPressPosts.connect("https://example.org/?rest_route=/", "writer", "token", transport)
        val type = CustomPostType("book", "Books", "titles", "library/v1", setOf("title", "editor"))
        for (filter in CustomPostFilter.entries) {
            assertTrue(site.forType(type, filter).list(2).hasMore)
        }
        val books = site.forType(type, CustomPostFilter.All)
        assertTrue(books.offlineEditsKey != site.offlineEditsKey)
        assertEquals(books.offlineEditsKey, site.forType(type, CustomPostFilter.Drafts).offlineEditsKey)
        val created = books.save(null, "A book", "Content", "draft")
        assertEquals(created, books.open(created.id))
        assertEquals("publish", books.save(created, created.title, created.body, "publish").status)
        assertEquals(expectedQueries, queries)
        assertEquals(listOf("/library/v1/titles" to "draft", "/library/v1/titles/7" to "publish"), writes)
    }

    @Test
    fun customSearchUsesAllStatusesAndAuthorsWithoutChangingTheFilteredList() {
        val queries = mutableListOf<List<String?>>()
        val transport = transport { request ->
            val url = request.url
            when (url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":42}""")
                "/wp-json/library/v1/books" -> {
                    queries += listOf("status", "orderby", "order", "author", "search", "page").map(url::queryParameter)
                    reply(request, 200, "[$draft]", pages = "3")
                }
                else -> error("Unexpected request: $url")
            }
        }
        val site = WordPressPosts.connect("example.org", "writer", "token", transport)
        val type = CustomPostType("book", "Books", "books", "library/v1", setOf("title", "editor", "author"))
        val mine = site.forType(type, CustomPostFilter.Drafts, authorId = site.userId)
        assertTrue(mine.list(2, "  mystery & adventure ").hasMore)
        mine.list(1)
        site.forType(type, CustomPostFilter.Drafts).list(1)
        assertEquals(
            listOf(
                listOf("any", "date", "desc", null, "mystery & adventure", "2"),
                listOf("draft,pending", "modified", "desc", "42", null, "1"),
                listOf("draft,pending", "modified", "desc", null, null, "1"),
            ),
            queries,
        )
    }

    @Test
    fun titlelessCustomPostsCanBeListedOpenedAndSaved() {
        val data = JSONObject(draft).apply { remove("title") }.toString()
        val transport = transport { request ->
            when {
                request.url.encodedPath.endsWith("/users/me") -> reply(request, 200, """{"id":1}""")
                request.method == "POST" -> {
                    val payload = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    assertFalse(payload.has("title"))
                    assertEquals("New body", payload.getString("content"))
                    reply(request, 200, data)
                }
                request.url.encodedPath.endsWith("/notes") -> reply(request, 200, "[$data]")
                request.url.encodedPath.endsWith("/notes/7") -> reply(request, 200, data)
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val site = WordPressPosts.connect("example.org", "writer", "token", transport)
        val notes = site.forType(CustomPostType("note", "Notes", "notes", "wp/v2", setOf("editor")), CustomPostFilter.All)
        assertEquals("", notes.list(1).posts.single().displayTitle)
        assertEquals("", notes.open(7).title)
        assertEquals(7L, notes.save(null, "", "New body", "draft").id)
    }

    @Test
    fun customPostWritesOnlySendSettingsSupportedByTheirType() {
        val transport = transport { request ->
            if (request.method == "GET") {
                reply(request, 200, """{"id":1}""")
            } else {
                val payload = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                assertEquals("book-slug", payload.getString("slug"))
                if (request.url.encodedPath.endsWith("/articles")) {
                    assertEquals("Excerpt", payload.getString("excerpt"))
                    assertEquals(12L, payload.getLong("featured_media"))
                } else {
                    assertFalse(payload.has("excerpt"))
                    assertFalse(payload.has("featured_media"))
                }
                for (key in listOf("sticky", "format", "comment_status", "ping_status")) assertFalse(payload.has(key))
                reply(request, 200, draft)
            }
        }
        val site = WordPressPosts.connect("example.org", "writer", "token", transport)
        val options = PostSaveOptions(
            excerpt = "Excerpt", slug = "book-slug", sticky = true, format = "aside", commentStatus = "closed", pingStatus = "closed",
            featuredMediaId = 12,
        )
        for ((slug, features) in mapOf("books" to emptySet(), "articles" to setOf("excerpt", "thumbnail"))) {
            val type = CustomPostType(slug, slug, slug, "wp/v2", features + setOf("editor", "title"))
            site.forType(type, CustomPostFilter.All).save(null, "Title", "Body", options)
        }
    }

    @Test
    fun customPostCreationUsesAuthenticatedCollectionAllowHeader() {
        val transport = transport { request ->
            when {
                request.url.encodedPath.endsWith("/users/me") -> reply(request, 200, """{"id":1}""")
                request.url.encodedPath.endsWith("/books") -> reply(request, 200, "[$draft]")
                    .newBuilder().header("Allow", "GET, POST").build()
                request.url.encodedPath.endsWith("/archives") -> reply(request, 200, "[$draft]")
                    .newBuilder().header("Allow", "GET").build()
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val site = WordPressPosts.connect("example.org", "writer", "token", transport)
        for ((slug, canCreate) in mapOf("books" to true, "archives" to false)) {
            val type = CustomPostType(slug, slug, slug, "wp/v2", setOf("editor", "title"))
            val page = site.forType(type, CustomPostFilter.All).list(1)
            assertEquals(7L, page.posts.single().id)
            assertEquals(canCreate, page.canCreatePost)
        }
    }

    @Test
    fun retainsUtcAndSiteLocalScheduledDatesForListAndPreview() {
        val future = JSONObject(draft)
            .put("status", "future")
            .put("date", "2099-12-11T01:30:00")
            .put("date_gmt", "2099-12-10T20:00:00")
        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp-json/wp/v2/posts" -> reply(request, 200, "[$future]")
                "/wp-json/wp/v2/posts/7" -> reply(request, 200, future.toString())
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)

        for (post in listOf(posts.list(1).posts.single(), posts.open(7))) {
            assertTrue(post.isScheduled)
            assertEquals(Instant.parse("2099-12-10T20:00:00Z"), post.dateGmt)
            assertEquals(LocalDateTime.parse("2099-12-11T01:30:00"), post.siteDate)
        }
    }

    @Test
    fun loadsSoonestScheduledPostsOnFirstPageWithoutLosingOtherPosts() {
        fun rows(ids: IntProgression, status: String) = ids.joinToString(",") { id ->
            JSONObject(draft).put("id", id).put("status", status)
                .put("date_gmt", Instant.parse("2099-12-10T20:00:00Z").plusSeconds(id.toLong()).toString()).toString()
        }
        val requests = mutableListOf<String>()
        val transport = transport { request ->
            if (request.url.encodedPath.endsWith("/users/me")) {
                reply(request, 200, """{"id":1}""")
            } else {
                val status = request.url.queryParameter("status")
                val page = request.url.queryParameter("page")
                val order = request.url.queryParameter("order")
                requests += "$status:$order:$page"
                assertEquals("date", request.url.queryParameter("orderby"))
                assertEquals("20", request.url.queryParameter("per_page"))
                when ("$status:$order:$page") {
                    "any:desc:1" -> reply(request, 200, "[${rows(21 downTo 2, "future")}]", pages = "3")
                    "future:asc:1" -> reply(request, 200, "[${rows(1..20, "future")}]", pages = "2")
                    "any:desc:2" -> reply(request, 200, "[${rows(1..1, "future")},${rows(-1 downTo -19, "draft")}]", pages = "3")
                    "future:asc:2" -> reply(request, 200, "[${rows(21..21, "future")}]", pages = "2")
                    "any:desc:3" -> reply(request, 200, "[${rows(-20..-20, "publish")}]", pages = "3")
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)

        val firstPage = posts.list(1)
        val secondPage = posts.list(2)
        val thirdPage = posts.list(3)
        assertEquals((1L..20L).toList(), firstPage.posts.map(Post::id))
        assertEquals(listOf(21L) + (-1L downTo -19L), secondPage.posts.map(Post::id))
        assertEquals(listOf(-20L), thirdPage.posts.map(Post::id))
        assertTrue(firstPage.hasMore)
        assertTrue(secondPage.hasMore)
        assertFalse(thirdPage.hasMore)
        assertEquals(listOf("any:desc:1", "future:asc:1", "any:desc:2", "future:asc:2", "any:desc:3"), requests)
    }

    @Test
    fun loadsOtherPostsAfterPublishingRemovesTheLastScheduledPage() {
        val future = JSONObject(draft).put("status", "future")
        val published = JSONObject(draft).put("status", "publish")
        var didPublish = false
        val transport = transport { request ->
            when {
                request.url.encodedPath.endsWith("/users/me") -> reply(request, 200, """{"id":1}""")
                request.method == "POST" && request.url.encodedPath.endsWith("/posts/7") -> {
                    didPublish = true
                    reply(request, 200, published.toString())
                }
                request.url.queryParameter("page") == "1" -> reply(request, 200, "[$future]", pages = "2")
                request.url.queryParameter("status") == "any" -> reply(request, 200, "[$published]", pages = "2")
                request.url.queryParameter("status") == "future" && didPublish ->
                    reply(request, 400, """{"code":"rest_post_invalid_page_number"}""")
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        val first = posts.list(1)
        assertTrue(first.hasMore)
        assertEquals("publish", posts.save(first.posts.single(), "Draft & preview", "Content", "publish").status)

        val next = posts.list(2)
        assertEquals("publish", next.posts.single().status)
        assertFalse(next.hasMore)
    }

    @Test
    fun skipsUnreadableScheduledPagesAndResetsScheduledPagingOnRefresh() {
        val first = JSONObject(draft).put("id", 7).put("status", "future").put("date_gmt", "2099-12-10T20:00:00")
        val second = JSONObject(draft).put("id", 8).put("status", "future").put("date_gmt", "2099-12-11T20:00:00")
        val scheduledRequests = mutableListOf<String>()
        val transport = transport { request ->
            if (request.url.encodedPath.endsWith("/users/me")) {
                reply(request, 200, """{"id":1}""")
            } else {
                val status = request.url.queryParameter("status")
                val page = requireNotNull(request.url.queryParameter("page"))
                if (status == "future") scheduledRequests += page
                when ("$status:$page") {
                    "any:1" -> reply(request, 200, "[$second,$first]", pages = "3")
                    "any:2", "any:3", "future:1" -> reply(request, 200, "[]", pages = "3")
                    "future:2" -> reply(request, 200, "[$first]", pages = "3")
                    "future:3" -> reply(request, 200, "[$second]", pages = "3")
                    else -> error("Unexpected request: ${request.url}")
                }
            }
        }
        val posts = WordPressPosts.connect("example.org", "author", "token", transport)
        assertEquals(listOf(7L), posts.list(1).posts.map(Post::id))
        assertEquals(listOf(8L), posts.list(2).posts.map(Post::id))
        assertTrue(posts.list(3).posts.isEmpty())
        assertEquals(listOf(7L), posts.list(1).posts.map(Post::id))
        assertEquals(listOf("1", "2", "3", "1", "2"), scheduledRequests)
    }

    @Test
    fun verifiesSessionAndLoadsPageAndRawPost() {
        val requests = mutableListOf<Request>()
        val listedDraft = JSONObject(draft).apply {
            getJSONObject("title").remove("raw")
            getJSONObject("content").remove("raw")
        }
        val transport = transport { request ->
            requests += request
            when (request.url.encodedPath) {
                "/blog/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/blog/wp-json/wp/v2/posts" -> {
                    if (request.url.queryParameter("status") == "future") reply(request, 200, "[]", pages = "0")
                    else reply(request, 200, "[$listedDraft]", pages = "3")
                }
                "/blog/wp-json/wp/v2/posts/7" -> reply(request, 200, draft)
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org/blog", "writer", "abcd efgh", transport)

        assertEquals("/blog/wp-json/wp/v2/users/me", requests.single().url.encodedPath)
        assertEquals("https://example.org/blog/wp-json/:user:1", posts.offlineEditsKey)
        val page = posts.list(2)
        assertTrue(page.hasMore)
        assertEquals(listOf(7L), page.posts.map(Post::id))
        assertEquals("2", requests[1].url.queryParameter("page"))
        assertEquals("any", requests[1].url.queryParameter("status"))
        assertEquals("view", requests[1].url.queryParameter("context"))
        val opened = posts.open(7)
        assertEquals("Draft & preview", opened.title)
        assertEquals(Instant.parse("2025-06-02T09:00:00Z"), opened.modifiedGmt)
        assertTrue(opened.isEditable)
        assertEquals("Draft &amp; preview", page.posts.single().displayTitle)
        assertEquals("<!-- wp:paragraph --><p>Hello</p><!-- /wp:paragraph -->", opened.body)
        assertEquals("<p>Hello</p>", page.posts.single().preview)
        assertTrue(requests.all {
            it.url.isHttps && it.url.host == "example.org" &&
                it.header("Authorization") == Credentials.basic("writer", "abcdefgh")
        })
    }

    @Test
    fun sendsTrimmedSearchTermOnlyWhenSearching() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            if (request.url.encodedPath.endsWith("/users/me")) reply(request, 200, """{"id":1}""")
            else reply(request, 200, "[]")
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)

        fun postRequestsDuring(block: () -> Unit): List<Request> {
            val start = requests.size
            block()
            return requests.drop(start).filter { it.url.encodedPath.endsWith("/posts") }
        }

        assertTrue(postRequestsDuring { posts.list(1) }.all { it.url.queryParameter("search") == null })
        val searched = postRequestsDuring { posts.list(2, "  café & co ") }.single()
        assertEquals("café & co", searched.url.queryParameter("search"))
        assertEquals("2", searched.url.queryParameter("page"))
        assertEquals("any", searched.url.queryParameter("status"))
        assertTrue(postRequestsDuring { posts.list(1, "   ") }.all { it.url.queryParameter("search") == null })
    }

    @Test
    fun opensRenderedReadOnlyPostWhenEditContextIsForbidden() {
        for (status in listOf(401, 403)) {
            val contexts = mutableListOf<String?>()
            val transport = transport { request ->
                if (request.url.encodedPath.endsWith("/users/me")) {
                    reply(request, 200, """{"id":1}""")
                } else {
                    val context = request.url.queryParameter("context")
                    contexts += context
                    when (context) {
                        "edit" -> reply(request, status, "")
                        "view" -> reply(request, 200, """
                            {"id":7,"status":"publish","title":{"rendered":"Public post"},
                            "content":{"rendered":"<p>Public content</p>"}}
                        """.trimIndent())
                        else -> error("Unexpected context: $context")
                    }
                }
            }
            val post = WordPressPosts.connect("https://example.org", "writer", "token", transport).open(7)

            assertEquals(listOf("edit", "view"), contexts)
            assertFalse(post.isEditable)
            assertEquals("Public post", post.displayTitle)
            assertEquals("<p>Public content</p>", post.preview)
        }
    }

    @Test
    fun distinguishesCredentialRejectionFromOtherClientErrors() {
        fun forbiddenStatus(status: Int) =
            """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":$status}}}}}"""

        for ((status, body, rejected) in listOf(
            Triple(400, """{"code":"incorrect_password"}""", true),
            Triple(401, """{"code":"incorrect_password"}""", true),
            Triple(400, forbiddenStatus(401), true),
            Triple(400, forbiddenStatus(403), false),
            Triple(400, """{"code":"rest_invalid_param"}""", false),
            Triple(400, "Bad Request", false),
            Triple(403, """{"code":"rest_forbidden"}""", false),
        )) {
            val transport = transport { request ->
                if (request.url.encodedPath.endsWith("/users/me")) {
                    reply(request, 200, """{"id":1}""")
                } else {
                    reply(request, status, body)
                }
            }
            val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
            val error = assertThrows(WordPressRequestException::class.java) { posts.list(1) }
            assertEquals(status, error.status)
            assertEquals(rejected, error.credentialsRejected)
        }
    }

    @Test
    fun checksCurrentUserWhenWordPress56OmitsStatusErrorDetails() {
        for ((userStatus, userResponse, rejected) in listOf(
            Triple(401, """{"code":"rest_not_logged_in"}""", true),
            Triple(200, """{"id":1}""", false),
            Triple(403, """{"code":"rest_forbidden"}""", false),
            Triple(503, "", false),
        )) {
            val routes = mutableListOf<String>()
            val transport = transport { request ->
                val route = request.url.encodedPath
                routes += route
                when (route) {
                    "/wp-json/wp/v2/users/me" -> if (routes.size == 1) {
                        reply(request, 200, """{"id":1}""")
                    } else {
                        reply(request, userStatus, userResponse)
                    }
                    "/wp-json/wp/v2/posts" -> reply(
                        request,
                        400,
                        """{"code":"rest_invalid_param","data":{"status":400,"params":{"status":"Status is forbidden."}}}""",
                    )
                    else -> error("Unexpected route: $route")
                }
            }
            val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
            val error = assertThrows(WordPressRequestException::class.java) { posts.list(1) }
            assertEquals(400, error.status)
            assertEquals(rejected, error.credentialsRejected)
            val firstAttempt = listOf("/wp-json/wp/v2/users/me", "/wp-json/wp/v2/posts", "/wp-json/wp/v2/users/me")
            assertEquals(if (rejected) firstAttempt else firstAttempt + "/wp-json/wp/v2/posts", routes)
        }
    }

    @Test
    fun createsDraftPreservesStatusOnEditAndPublishesOnlyWhenRequested() {
        val writes = mutableListOf<Pair<String, JSONObject>>()
        val transport = transport { request ->
            if (request.method == "GET") {
                reply(request, 200, """{"id":1}""")
            } else {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += request.url.encodedPath to JSONObject(buffer.readUtf8())
                reply(request, 200, draft)
            }
        }
        val posts = WordPressPosts.connect("https://example.org/wp-json", "writer", "token", transport)
        val previous = Post(7, "First", "Original body")
        posts.save(null, "First", "Original body", null)
        posts.save(previous, "Edited", "<!-- wp:paragraph --><p>Changed</p><!-- /wp:paragraph -->", null)
        posts.save(previous, "Edited", "Changed", "publish")

        assertEquals("/wp-json/wp/v2/posts", writes[0].first)
        assertEquals("draft", writes[0].second.getString("status"))
        assertFalse(writes[0].second.has("date_gmt"))
        assertEquals("/wp-json/wp/v2/posts/7", writes[1].first)
        assertFalse(writes[1].second.has("status"))
        assertFalse(writes[1].second.has("date_gmt"))
        assertEquals("Edited", writes[1].second.getString("title"))
        assertEquals("<!-- wp:paragraph --><p>Changed</p><!-- /wp:paragraph -->", writes[1].second.getString("content"))
        assertEquals("publish", writes[2].second.getString("status"))
        assertTrue(writes[2].second.has("date_gmt"))
        assertTrue(writes[2].second.isNull("date_gmt"))
    }

    @Test
    fun publishingPreservesPastDateButResetsFutureAndFloatingDates() {
        val writes = mutableListOf<JSONObject>()
        val fixtures = listOf("2000-01-01T12:00:00", "2999-01-01T12:00:00", JSONObject.NULL)
        var currentDate: Any = fixtures.first()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            val response = if (request.url.encodedPath.endsWith("/users/me")) {
                """{"id":1}"""
            } else {
                JSONObject(draft).put("date_gmt", currentDate).toString()
            }
            reply(request, 200, response)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        for (date in fixtures) {
            currentDate = date
            val previous = posts.open(7)
            posts.save(previous, previous.title, previous.body, "publish")
        }

        assertEquals(listOf("publish", "publish", "publish"), writes.map { it.getString("status") })
        assertFalse(writes[0].has("date_gmt"))
        for (params in writes.drop(1)) {
            assertTrue(params.has("date_gmt"))
            assertTrue(params.isNull("date_gmt"))
        }
    }

    @Test
    fun editingOnlyTitleDoesNotResendTheOldBodyAndEmptyEditsAreIncluded() {
        val writes = mutableListOf<JSONObject>()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            reply(request, 200, if (request.url.encodedPath.endsWith("/users/me")) """{"id":1}""" else draft)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        val previous = posts.open(7)

        posts.save(previous, "New title", previous.body, null)
        posts.save(previous, previous.title, "", null)
        posts.save(previous, previous.title, previous.body, null)

        assertEquals(2, writes.size)
        assertEquals("New title", writes[0].getString("title"))
        assertFalse(writes[0].has("content"))
        assertFalse(writes[1].has("title"))
        assertEquals("", writes[1].getString("content"))
    }

    @Test
    fun parsesAndSavesPublishingOptionsWithMinimalDiff() {
        val writes = mutableListOf<JSONObject>()
        val richPost = """
            {
              "id": 9,
              "status": "draft",
              "title": {"raw": "My Post", "rendered": "My Post"},
              "content": {"raw": "<!-- wp:paragraph --><p>Body</p><!-- /wp:paragraph -->", "rendered": "<p>Body</p>"},
              "excerpt": {"raw": "Initial excerpt", "rendered": "<p>Initial excerpt</p>"},
              "slug": "my-post",
              "sticky": false,
              "format": "standard",
              "comment_status": "open",
              "ping_status": "open",
              "password": ""
            }
        """.trimIndent()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            reply(request, 200, if (request.url.encodedPath.endsWith("/users/me")) """{"id":1}""" else richPost)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        val opened = posts.open(9)
        assertEquals("Initial excerpt", opened.excerpt)
        assertEquals("my-post", opened.slug)
        assertFalse(opened.sticky)

        val scheduledAt = java.time.Instant.parse("2027-01-15T14:30:00Z")
        posts.save(
            opened,
            opened.title,
            opened.body,
            PostSaveOptions(
                status = "future",
                dateGmt = scheduledAt,
                excerpt = "Updated excerpt",
                slug = "my-post",
                sticky = true,
                format = "quote",
                commentStatus = "closed",
                pingStatus = "open",
                password = "secret",
            ),
        )

        assertEquals(1, writes.size)
        val payload = writes.single()
        assertEquals("future", payload.getString("status"))
        assertEquals("2027-01-15T14:30:00", payload.getString("date_gmt"))
        assertEquals("Updated excerpt", payload.getString("excerpt"))
        assertFalse(payload.has("slug"))
        assertTrue(payload.getBoolean("sticky"))
        assertEquals("quote", payload.getString("format"))
        assertEquals("closed", payload.getString("comment_status"))
        assertFalse(payload.has("ping_status"))
        assertEquals("secret", payload.getString("password"))
    }

    @Test
    fun parsesSetsAndClearsFeaturedMediaWithMinimalDiff() {
        val writes = mutableListOf<JSONObject>()
        var currentFeatured = 15L
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                val body = JSONObject(buffer.readUtf8())
                writes += body
                if (body.has("featured_media")) {
                    currentFeatured = body.getLong("featured_media")
                }
            }
            val response = if (request.url.encodedPath.endsWith("/users/me")) {
                """{"id":1}"""
            } else {
                """
                {
                  "id": 9,
                  "status": "draft",
                  "title": {"raw": "My Post", "rendered": "My Post"},
                  "content": {"raw": "<!-- wp:paragraph --><p>Body</p><!-- /wp:paragraph -->", "rendered": "<p>Body</p>"},
                  "featured_media": $currentFeatured
                }
                """.trimIndent()
            }
            reply(request, 200, response)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        val opened = posts.open(9)
        assertEquals(15L, opened.featuredMediaId)

        // Saving with the same featured_media omits the field
        posts.save(opened, "Renamed", opened.body, PostSaveOptions(featuredMediaId = 15L))
        assertEquals(1, writes.size)
        assertFalse(writes[0].has("featured_media"))

        // Replacing featured_media sends the new media ID
        val updated = posts.save(opened, opened.title, opened.body, PostSaveOptions(featuredMediaId = 42L))
        assertEquals(2, writes.size)
        assertEquals(42L, writes[1].getLong("featured_media"))
        assertEquals(42L, updated.featuredMediaId)

        // Removing featured_media sends 0 explicitly
        val cleared = posts.save(updated, updated.title, updated.body, PostSaveOptions(featuredMediaId = 0L))
        assertEquals(3, writes.size)
        assertEquals(0L, writes[2].getLong("featured_media"))
        assertEquals(0L, cleared.featuredMediaId)
    }

    @Test
    fun fallsBackToQueryStyleRestRootForSubdirectorySite() {
        val routes = mutableListOf<String?>()
        val transport = transport { request ->
            val route = request.url.queryParameter("rest_route")
            routes += route
            when (route) {
                null -> reply(request, 404, "")
                "/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp/v2/posts" -> reply(request, 200, "[]")
                else -> error("Unexpected route: $route")
            }
        }
        val posts = WordPressPosts.connect("https://example.org/blog/", "writer", "token", transport)

        assertFalse(posts.list(1).hasMore)
        assertEquals(listOf(null, "/wp/v2/users/me", "/wp/v2/posts", "/wp/v2/posts"), routes)
    }

    @Test
    fun rejectsAnOversizedRestIndexEvenIfItLooksValid() {
        val transport = transport { request ->
            if (request.url.encodedPath == "/wp-json/") {
                reply(request, 200, """{"namespaces":["wp/v2"]}""" + " ".repeat(4 * 1024 * 1024))
            } else reply(request, 200, "<html>WordPress site</html>")
        }
        assertEquals("The site's WordPress REST response is too large.", assertThrows(SiteSignInException::class.java) {
            WordPressPosts.discoverSite("https://example.org", transport)
        }.message)
    }

    @Test
    fun discoversRestBeforeSignInAndKeepsTheWorkingRestRoot() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            when (request.url.encodedPath to request.url.queryParameter("rest_route")) {
                "/blog/" to null -> reply(request, 200, """<link rel="https://api.w.org/" href="?rest_route=/">""")
                "/blog/" to "/" -> reply(request, 200, """{"namespaces":["wp/v2"]}""")
                "/blog/" to "/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val root = WordPressPosts.discoverSite("https://example.org/blog/", transport)
        assertEquals("https://example.org/blog/?rest_route=%2F", root)
        assertEquals(listOf("/blog/", "/blog/"), requests.map { it.url.encodedPath })
        assertEquals(listOf(null, "/"), requests.map { it.url.queryParameter("rest_route") })
        assertTrue(requests.all { it.header("Authorization") == null })
        val posts = WordPressPosts.connect(root, "writer", "token", transport)
        assertEquals("https://example.org/blog/", posts.siteAddress)
        assertEquals("https://example.org/blog/?rest_route=%2F:user:1", posts.offlineEditsKey)
        assertEquals(posts.offlineEditsKey, WordPressPosts.restore(posts.credentials("token")).offlineEditsKey)
        assertEquals("/wp/v2/users/me", requests.last().url.queryParameter("rest_route"))
        assertEquals(Credentials.basic("writer", "token"), requests.last().header("Authorization"))
    }

    @Test
    fun discoveryFallsBackToTheExplicitRestRootWhenTheAdvertisedRootFails() {
        val paths = mutableListOf<String>()
        val transport = transport { request ->
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/blog/" -> reply(request, 200, """<link rel="https://api.w.org/" href="/other/wp-json/">""")
                "/other/wp-json/" -> reply(request, 404, """{"code":"rest_no_route","message":"No route found."}""")
                "/blog/wp-json/" -> reply(request, 200, """{"namespaces":["wp/v2"]}""")
                else -> error("Unexpected route: ${request.url}")
            }
        }
        assertEquals("https://example.org/blog/wp-json/", WordPressPosts.discoverSite("example.org/blog/wp-json", transport))
        assertEquals(listOf("/blog/", "/other/wp-json/", "/blog/wp-json/"), paths)
    }

    @Test
    fun surfacesAProtectedRestIndexAsADiscoveryFailureLikeIos() {
        val message = "You must be logged in to use the REST API."
        val transport = transport { request ->
            assertEquals(null, request.header("Authorization"))
            if (request.url.encodedPath == "/wp-json/") {
                reply(request, 401, """{"code":"rest_login_required","message":"$message"}""")
            } else reply(request, 200, """<link rel="https://api.w.org/" href="/wp-json/">""")
        }
        assertEquals(message, assertThrows(SiteSignInException::class.java) {
            WordPressPosts.discoverSite("https://example.org", transport)
        }.message)
    }

    @Test
    fun distinguishesSiteDiscoveryErrors() {
        val unavailable = "The site's REST API is disabled. Please update your site settings to enable REST API."
        val advertised = """<link rel="https://api.w.org/" href="/wp-json/">"""
        val restOff = """{"code":"rest_disabled","message":"The REST API is disabled on this site."}"""
        for ((home, rest, expected) in listOf(
            Triple(advertised, 403 to restOff, "The REST API is disabled on this site."),
            Triple(advertised, 404 to "Not found", unavailable),
            Triple("""<meta name="generator" content="WordPress">""", 404 to "Not found", unavailable),
            Triple("<html>A regular website</html>", 404 to "Not found",
                "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled."),
        )) {
            val transport = transport { request ->
                check(request.url.query == null) { "iOS does not guess a query-form REST root" }
                if (request.url.encodedPath == "/") reply(request, 200, home)
                else reply(request, rest.first, rest.second)
            }
            assertEquals(expected, assertThrows(SiteSignInException::class.java) {
                WordPressPosts.discoverSite("https://example.org", transport)
            }.message)
        }
    }

    @Test
    fun distinguishesDisabledRestFromWordPressPermissionErrors() {
        val disabled = transport { request -> reply(request, 403, """{"code":"rest_disabled"}""") }
        assertEquals(
            "This site's WordPress REST API is disabled. Enable it to connect; XML-RPC-only sites aren't supported.",
            assertThrows(SiteSignInException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", disabled)
            }.message,
        )

        for ((status, code) in listOf(401 to "incorrect_password", 403 to "rest_forbidden_context")) {
            val rejected = transport { request -> reply(request, status, """{"code":"$code"}""") }
            assertEquals(status, assertThrows(WordPressRequestException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", rejected)
            }.status)
        }
    }

    @Test
    fun distinguishesMissingWordPressRestFromMissingSignInRoute() {
        for (status in listOf(200, 404)) {
            val nonWordPress = transport { request -> reply(request, status, "<html>A regular website</html>") }
            assertEquals(
                "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled.",
                assertThrows(SiteSignInException::class.java) {
                    WordPressPosts.connect("https://example.org", "writer", "token", nonWordPress)
                }.message,
            )
        }
        val noSignInRoute = transport { request ->
            val body = if (request.url.queryParameter("rest_route") == null) {
                """{"code":"rest_no_route"}"""
            } else {
                "<html>Not found</html>"
            }
            reply(request, 404, body)
        }
        assertEquals(
            "The site's WordPress REST API does not provide the sign-in endpoint.",
            assertThrows(SiteSignInException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", noSignInRoute)
            }.message,
        )
    }

    @Test
    fun distinguishesDnsTimeoutConnectionAndTlsFailures() {
        for ((failure, message) in listOf(
            UnknownHostException() to "The site's hostname could not be found. Check the site address.",
            SocketTimeoutException() to "The connection to the site timed out. Try again.",
            ConnectException() to "Couldn't reach the site. Check the address and your connection.",
            SSLHandshakeException("test") to "Couldn't establish a secure connection to the site. Check its HTTPS certificate.",
        )) {
            assertEquals(message, assertThrows(SiteSignInException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", transport { throw failure })
            }.message)
        }
    }

    @Test
    fun restoresTheDiscoveredRestRootAndCredentialsWithoutProbingForItAgain() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            reply(request, 200, "[]")
        }

        val credentials = SelfHostedCredentials("https://example.org/blog/?rest_route=/", "writer", "abcd efgh")
        val posts = WordPressPosts.restore(credentials, transport)
        assertTrue(requests.isEmpty())

        posts.list(1)
        assertEquals(listOf("any", "future"), requests.map { it.url.queryParameter("status") })
        for (request in requests) {
            assertEquals("/blog/", request.url.encodedPath)
            assertEquals("/wp/v2/posts", request.url.queryParameter("rest_route"))
            assertEquals(Credentials.basic("writer", "abcdefgh"), request.header("Authorization"))
        }
    }

    @Test
    fun creatingPostSendsExplicitOpenDiscussionSettings() {
        val writes = mutableListOf<JSONObject>()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            val response = if (request.url.encodedPath.endsWith("/users/me")) """{"id":1}""" else draft
            reply(request, 200, response)
        }
        val posts = WordPressPosts.connect("https://example.org/wp-json", "writer", "token", transport)
        posts.save(
            previous = null,
            title = "Discussion post",
            body = "Hello",
            options = PostSaveOptions(status = "draft", commentStatus = "open", pingStatus = "open"),
        )

        assertEquals(1, writes.size)
        assertEquals("open", writes[0].getString("comment_status"))
        assertEquals("open", writes[0].getString("ping_status"))
    }

    @Test
    fun refusesHttpAndDoesNotFollowRedirectWithCredentials() {
        assertThrows(IllegalArgumentException::class.java) {
            WordPressPosts.connect("http://example.org", "writer", "token")
        }
        val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()
        val transport = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .build()
        MockWebServer().use { site ->
            site.useHttps(serverCertificates.sslSocketFactory(), false)
            MockWebServer().use { otherOrigin ->
                otherOrigin.useHttps(serverCertificates.sslSocketFactory(), false)
                otherOrigin.enqueue(MockResponse().setBody("""{"id":1}"""))
                site.enqueue(MockResponse().setResponseCode(301).addHeader("Location", otherOrigin.url("/")))

                assertEquals(301, assertThrows(WordPressRequestException::class.java) {
                    WordPressPosts.connect(site.url("/").toString(), "writer", "token", transport)
                }.status)
                assertEquals(1, site.requestCount)
                assertEquals(0, otherOrigin.requestCount)
            }
        }
    }

    @Test
    fun normalizesSiteIdentityAcrossRestRootFormatsButDistinguishesSubdirectories() {
        val transport = transport { request -> reply(request, 200, """{"id":1}""") }
        val addresses = listOf(
            "EXAMPLE.org/blog",
            "https://example.org/blog/wp-json/",
            "https://example.org/blog/?rest_route=/",
            "https://example.org/blog/index.php?rest_route=/",
        )

        assertTrue(addresses.all {
            WordPressPosts.connect(it, "writer", "token", transport).siteAddress == "https://example.org/blog/"
        })
        assertEquals(
            "https://example.org/another/",
            WordPressPosts.connect("example.org/another", "writer", "token", transport).siteAddress,
        )
    }

    @Test
    fun preservesExplicitIndexPhpForApiRequestsButNotAsThePublicSiteAddress() {
        val transport = transport { request ->
            assertEquals("/index.php", request.url.encodedPath)
            assertEquals("/wp/v2/users/me", request.url.queryParameter("rest_route"))
            reply(request, 200, """{"id":1}""")
        }
        val posts = WordPressPosts.connect("example.org/index.php?rest_route=/", "writer", "token", transport)
        assertEquals("https://example.org/", posts.siteAddress)
    }

    @Test
    fun readsSiteSettingsAndOnlySavesChangedFields() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            when (request.url.queryParameter("rest_route")) {
                "/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp/v2/settings" -> reply(request, 200, if (request.method == "GET") {
                    """{"title":"My site","description":"Old tagline"}"""
                } else {
                    """{"title":"My site","description":""}"""
                })
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org/blog/?rest_route=/", "writer", "token", transport)
        val settings = posts.settings()
        assertEquals(SiteSettings("My site", "Old tagline"), settings)
        assertEquals(settings, posts.saveSettings(settings, settings))
        val updated = settings.copy(tagline = "")
        assertEquals(updated, posts.saveSettings(settings, updated))
        assertEquals(listOf("GET", "GET", "POST"), requests.map { it.method })
        val body = requestBody(requests.last())
        assertEquals(setOf("description"), body.keys().asSequence().toSet())
        assertEquals("", body.getString("description"))
    }

    @Test
    fun readsAndUpdatesTheAuthenticatedAccountWithoutSendingUsername() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            assertEquals("/wp-json/wp/v2/users/me", request.url.encodedPath)
            assertEquals("edit", request.url.queryParameter("context"))
            assertEquals(Credentials.basic("writer", "token"), request.header("Authorization"))
            reply(request, 200, if (request.method == "GET") {
                """{"id":1,"username":"writer","name":"Writer","email":"writer@example.org"}"""
            } else {
                """{"id":1,"username":"writer","name":"New Name","email":"writer@example.org"}"""
            })
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        val account = posts.account()
        assertEquals(SiteAccount("writer", "Writer", "writer@example.org"), account)
        val updated = account.copy(displayName = "New Name")
        assertEquals(updated, posts.saveAccount(account, updated))
        assertEquals(listOf("GET", "GET", "POST"), requests.map { it.method })
        val body = requestBody(requests.last())
        assertEquals(setOf("name"), body.keys().asSequence().toSet())
        assertEquals("New Name", body.getString("name"))
    }

    @Test
    fun keepsEmailSignInAuthenticatedAfterChangingAccountEmail() {
        val oldEmail = "writer@example.org"
        val newEmail = "new@example.org"
        var email = oldEmail
        var signedIn = false
        val transport = transport { request ->
            val authorization = Credentials.basic(if (signedIn) "writer" else oldEmail, "token")
            assertEquals(authorization, request.header("Authorization"))
            signedIn = true
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> {
                    if (request.method == "POST") email = requestBody(request).getString("email")
                    reply(request, 200, """{"id":1,"username":"writer","name":"Writer","email":"$email"}""")
                }
                "/wp-json/wp/v2/posts" -> reply(request, 200, "[]")
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", oldEmail, "token", transport)
        val account = posts.account()
        assertEquals(newEmail, posts.saveAccount(account, account.copy(email = newEmail)).email)
        assertTrue(posts.list(1).posts.isEmpty())
        val restored = WordPressPosts.restore(posts.credentials("token"), transport)
        assertEquals(posts.siteAddress, restored.siteAddress)
        assertTrue(restored.list(1).posts.isEmpty())
    }

    @Test
    fun onlyDefinitiveSettingsDenialsHideSiteSettingsAndAccountRemainsAvailable() {
        for ((status, canManage) in listOf(200 to true, 403 to false, 404 to false, 503 to true)) {
            val transport = transport { request ->
                when (request.url.encodedPath) {
                    "/wp-json/wp/v2/users/me" ->
                        reply(request, 200, """{"id":1,"username":"writer","name":"Writer","email":"writer@example.org"}""")
                    "/wp-json/wp/v2/settings" -> {
                        assertEquals("title,timezone", request.url.queryParameter("_fields"))
                        reply(request, status, """{"title":"My site","timezone":"America/Los_Angeles"}""")
                    }
                    "/wp-json/" -> {
                        assertEquals("name,timezone_string,gmt_offset", request.url.queryParameter("_fields"))
                        reply(request, 200, """{"name":"Alpha","gmt_offset":5.5}""")
                    }
                    else -> error("Unexpected route: ${request.url}")
                }
            }
            val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
            val zone = java.time.ZoneId.of(if (status == 200) "America/Los_Angeles" else "+05:30")
            assertEquals(SiteMetadata(if (status == 200) "My site" else "Alpha", canManage, zone), posts.siteMetadata())
            assertEquals("writer", posts.account().username)
        }
    }

    @Test
    fun siteMetadataUsesFixedOffsetWhenSettingsHaveTitleButNoNamedZone() {
        val transport = transport { request ->
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp-json/wp/v2/settings" -> reply(request, 200, """{"title":"Settings title","timezone":""}""")
                "/wp-json/" -> reply(request, 200, """{"name":"Index title","timezone_string":"","gmt_offset":"-3.5"}""")
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        assertEquals(SiteMetadata("Settings title", true, java.time.ZoneOffset.ofHoursMinutes(-3, -30)), posts.siteMetadata())
    }

    @Test
    fun retriesInterruptedReadsButWritesStartOnAFreshTlsConnectionAndAreNotRetried() {
        val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()
        val transport = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .build()
        MockWebServer().use { site ->
            site.useHttps(serverCertificates.sslSocketFactory(), false)
            site.enqueue(MockResponse().setBody("""{"id":1}"""))
            site.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            site.enqueue(MockResponse().setBody("""{"title":"Alpha","description":"A site"}"""))
            site.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val posts = WordPressPosts.connect(site.url("/").toString(), "writer", "token", transport)

            val settings = posts.settings()
            assertEquals(SiteSettings("Alpha", "A site"), settings)
            assertThrows(IOException::class.java) {
                posts.saveSettings(settings, settings.copy(title = "Beta"))
            }
            assertEquals(4, site.requestCount)
            val requests = List(4) { site.takeRequest() }
            assertEquals(listOf(0, 1, 0, 0), requests.map { it.sequenceNumber })
            assertEquals(listOf("GET", "GET", "GET", "POST"), requests.map { it.method })
        }
    }

    private fun requestBody(request: Request): JSONObject {
        val buffer = Buffer()
        checkNotNull(request.body).writeTo(buffer)
        return JSONObject(buffer.readUtf8())
    }

    private fun transport(reply: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()

    private fun reply(request: Request, status: Int, json: String, pages: String = "1"): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message(status.toString())
            .header("X-WP-TotalPages", pages)
            .body(json.toResponseBody())
            .build()

    private val draft = """
        {
          "id":7,
          "status":"draft",
          "modified_gmt":"2025-06-02T09:00:00",
          "title":{"raw":"Draft & preview","rendered":"Draft &amp; preview"},
          "content":{"raw":"<!-- wp:paragraph --><p>Hello</p><!-- /wp:paragraph -->","rendered":"<p>Hello</p>"}
        }
    """.trimIndent()
}
