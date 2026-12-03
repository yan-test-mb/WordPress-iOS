package org.wordpress.android.port

import java.io.IOException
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

class ReaderApiTest {
    private val server = MockWebServer()
    private lateinit var api: ReaderApi

    @Before
    fun startServer() {
        server.start()
        api = ReaderApi(root = server.url("/"))
    }

    @After
    fun stopServer() = server.shutdown()

    @Test
    fun discoverParsesPostCardsAndPassesOpaqueCursorWithoutAuthentication() {
        respond("""{"cards":[{"type":"recommended_blogs","data":[]},{"type":"post","data":$article}],
            "next_page_handle":"a+/="}""")
        val page = api.page(ReaderFeed.Discover, token = null, cursor = "a +/=")
        val request = server.takeRequest()

        assertEquals("/wpcom/v2/read/streams/discover", request.requestUrl!!.encodedPath)
        assertEquals("a +/=", request.requestUrl!!.queryParameter("page_handle"))
        assertNull(request.getHeader("Authorization"))
        assertEquals("a+/=", page.next)
        val post = page.posts.single()
        assertEquals("site:70135762:125073", post.key)
        assertEquals("Optimizing Meat 2.0", post.titleHtml)
        assertEquals("Longreads", post.siteNameHtml)
        assertEquals("Aaron Gilbreath", post.authorNameHtml)
        assertEquals("<p>Full article.</p>", post.contentHtml)
        assertTrue(post.canLike)
        assertEquals(34, post.likeCount)
    }

    @Test
    fun tagPaginationUsesTagTimestampAndStopsOnShortPage() {
        val posts = (1..20).joinToString(",") { id ->
            JSONObject(article).put("ID", id).put("tagged_on", "2026-05-20T07:30:00Z").toString()
        }
        respond("""{"posts":[$posts]}""")
        respond("""{"posts":[$article]}""")

        val feed = ReaderFeed.Tag("café-au-lait")
        val page = api.page(feed, token = null)
        val next = api.page(feed, token = null, cursor = page.next)

        assertEquals("2026-05-20T07:30:00Z", page.next)
        assertEquals("/rest/v1.2/read/tags/caf%C3%A9-au-lait/posts", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals(page.next, server.takeRequest().requestUrl!!.queryParameter("before"))
        assertNull(next.next)
    }

    @Test
    fun missingTagIsDistinguishedFromOtherNotFoundResponses() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"invalid_tag"}"""))
        server.enqueue(MockResponse().setResponseCode(404))

        val feed = ReaderFeed.Tag("no-such-tag")
        assertThrows(ReaderTagNotFound::class.java) { api.page(feed, null) }
        val unrelated = assertThrows(IOException::class.java) { api.page(feed, null) }
        assertFalse(unrelated is ReaderTagNotFound)
    }

    @Test
    fun accountStreamsRequireTokenAndUseTheReaderEndpoints() {
        assertThrows(ReaderSignInRequired::class.java) { api.page(ReaderFeed.Following, token = null) }
        assertThrows(ReaderSignInRequired::class.java) { api.page(ReaderFeed.Liked, token = " ") }
        assertEquals(0, server.requestCount)

        respond("""{"posts":[]}""")
        respond("""{"posts":[]}""")
        assertTrue(api.page(ReaderFeed.Following, token = "test").posts.isEmpty())
        assertTrue(api.page(ReaderFeed.Liked, token = "test", cursor = "20").posts.isEmpty())

        val following = server.takeRequest()
        assertEquals("/rest/v1.2/read/following", following.requestUrl!!.encodedPath)
        assertEquals("Bearer test", following.getHeader("Authorization"))
        val liked = server.takeRequest()
        assertEquals("/rest/v1.2/read/liked", liked.requestUrl!!.encodedPath)
        assertEquals("20", liked.requestUrl!!.queryParameter("offset"))
    }

    @Test
    fun detailAndActionsUseThePostsSiteRatherThanTheManagedSite() {
        val post = ReaderPost.fromJson(JSONObject(article))!!
        respond(article)
        repeat(4) { respond("{}") }

        assertEquals(post, api.detail(post, token = null))
        api.setLiked(post, true, "test")
        api.setLiked(post, false, "test")
        api.setFollowing(post, true, "test")
        api.setFollowing(post, false, "test")

        assertEquals("/rest/v1.2/read/sites/70135762/posts/125073/?meta=site", server.takeRequest().path)
        for (path in listOf(
            "/rest/v1.1/sites/70135762/posts/125073/likes/new",
            "/rest/v1.1/sites/70135762/posts/125073/likes/mine/delete",
            "/rest/v1.1/sites/70135762/follows/new",
            "/rest/v1.1/sites/70135762/follows/mine/delete",
        )) {
            val request = server.takeRequest()
            assertEquals(path, request.path)
            assertEquals("POST", request.method)
            assertEquals("Bearer test", request.getHeader("Authorization"))
        }
    }

    @Test
    fun externalArticleUsesFeedIdentityAndSubscriptionUrl() {
        val external = JSONObject(article).put("is_external", true).put("feed_ID", 28523)
            .put("feed_URL", "https://example.org/feed")
        val post = ReaderPost.fromJson(external)!!
        respond(external.toString())
        respond("""{"subscribed":true}""")
        respond("""{"subscribed":false}""")

        assertEquals("feed:125073", api.detail(post, null).key)
        api.setFollowing(post, true, "test")
        api.setFollowing(post, false, "test")
        assertFalse(post.canLike)
        assertEquals("/rest/v1.2/read/feed/28523/posts/125073/?meta=site", server.takeRequest().path)
        val follow = server.takeRequest()
        assertEquals("/rest/v1.1/read/following/mine/new", follow.path)
        assertEquals("url=https%3A%2F%2Fexample.org%2Ffeed", follow.body.readUtf8())
        assertEquals("/rest/v1.1/read/following/mine/delete", server.takeRequest().path)
    }

    @Test
    fun bookmarkJsonRoundTripPreservesArticleContentAndIdentity() {
        val post = ReaderPost.fromJson(JSONObject(article))!!
        assertEquals("2019-05-23T06:00-04:00", post.publishedAt.toString())
        assertEquals(post, ReaderPost.fromJson(JSONObject(post.toJson().toString())))
    }

    @Test
    fun articleWithUseExcerptNeverDisplaysFullContent() {
        val post = ReaderPost.fromJson(JSONObject(article))!!
        val excerptOnly = post.copy(useExcerpt = true)
        assertEquals(post.contentHtml, post.articleHtml)
        assertEquals(post.excerptHtml, excerptOnly.articleHtml)
        assertEquals("", excerptOnly.copy(excerptHtml = "").articleHtml)
        assertEquals(post.excerptHtml, excerptOnly.withDetail(post.copy(excerptHtml = "")).articleHtml)
        assertEquals(post.excerptHtml, post.withDetail(excerptOnly).articleHtml)
    }

    @Test
    fun savedArticlesUseServerKeysAndCursor() {
        val key = ReaderSaveKey.Site(70135762, 125073)
        val responseKey = """{"blog_id":70135762,"post_id":125073}"""
        respond("""{"posts":[$article],"next_page_handle":"saved=="}""")
        respond("""{"keys":[$responseKey,{"feed_item_id":42},{"url":"https://example.org/page"}]}""")
        respond("""{"saved":true,"key":$responseKey}""")
        respond("""{"saved":false,"key":$responseKey}""")

        val saved = api.page(ReaderFeed.Saved, "test", "first==")
        val savedKeys = api.savedKeys("test")
        assertEquals(key, saved.posts.single().saveKey)
        assertEquals("saved==", saved.next)
        assertEquals(setOf(key, ReaderSaveKey.Item(42), ReaderSaveKey.Url("https://example.org/page")), savedKeys)
        assertEquals(key, api.setSaved(key, true, "test"))
        assertEquals(key, api.setSaved(key, false, "test"))

        val list = server.takeRequest()
        assertEquals("/rest/v1.2/read/saved", list.requestUrl!!.encodedPath)
        assertEquals("first==", list.requestUrl!!.queryParameter("page_handle"))
        assertEquals("/wpcom/v2/read/saved/keys", server.takeRequest().path)
        for (action in listOf("new", "delete")) {
            val request = server.takeRequest()
            assertEquals("/wpcom/v2/read/saved/$action", request.path)
            assertEquals("POST", request.method)
            val body = JSONObject(request.body.readUtf8())
            assertEquals(key, ReaderSaveKey.fromJson(body))
            assertEquals("android", body.getString("source"))
        }
    }

    @Test
    fun anExpiredSessionIsReportedAsSignInRequired() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"authorization_required"}"""))
        assertThrows(ReaderSignInRequired::class.java) { api.page(ReaderFeed.Liked, token = "expired") }
    }

    @Test
    fun searchQueriesPostsAndSitesAndOpensAFeedResult() {
        respond("""{"posts":[$article]}""")
        respond("""{"feeds":[{"blog_ID":42,"title":"WordPress site"},
            {"meta":{"data":{"feed":{"feed_ID":"8","blog_ID":"0","name":"External feed"}}}}],"total":41}""")
        respond("""{"posts":[$article]}""")
        val query = "bread & butter"
        assertEquals(125073L, api.page(ReaderFeed.Search(query, sites = false), null).posts.single().id)
        val sites = api.page(ReaderFeed.Search(query, sites = true), null, "20")
        assertEquals("40", sites.next)
        assertEquals(listOf("WordPress site", "External feed"), sites.sites.map(ReaderSite::title))
        assertEquals(125073L, api.page(ReaderFeed.Site(sites.sites.last()), null).posts.single().id)

        val postSearch = server.takeRequest().requestUrl!!
        assertEquals("/rest/v1.2/read/search", postSearch.encodedPath)
        assertEquals(query, postSearch.queryParameter("q"))
        val siteSearch = server.takeRequest().requestUrl!!
        assertEquals("/rest/v1.1/read/feed", siteSearch.encodedPath)
        assertEquals(query, siteSearch.queryParameter("q"))
        assertEquals("20", siteSearch.queryParameter("offset"))
        assertEquals("/rest/v1.2/read/feed/8/posts", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun followedTagsOnlyIncludeSubscribedTagsAndUseSlugForMutations() {
        respond("""{"subscribed":{"1":{"type":"tag","slug":"café","title":"Café"},"2":{"type":"list","slug":"list"}},
            "recommended":{"3":{"type":"tag","slug":"another"}}}""")
        respond("""{"added_tag":1}""")
        respond("""{"removed_tag":1}""")
        assertEquals(listOf(ReaderTag("café", "Café")), api.followedTags("test"))
        api.setTagFollowed("café", true, "test")
        api.setTagFollowed("café", false, "test")
        assertEquals("/rest/v1.3/read/menu", server.takeRequest().path)
        for (action in listOf("new", "delete")) {
            val request = server.takeRequest()
            assertEquals("/rest/v1.1/read/tags/caf%C3%A9/mine/$action", request.path)
            assertEquals("POST", request.method)
            assertEquals("Bearer test", request.getHeader("Authorization"))
        }
    }

    @Test
    fun subscriptionsUseAccountAndOpenIndividualSiteStreams() {
        respond("""{"subscriptions":[{"blog_ID":"42","feed_ID":"8","name":"Subscribed site"}],"total_subscriptions":40}""")
        respond("""{"posts":[$article]}""")
        val subscriptions = api.page(ReaderFeed.Subscriptions, "test")
        assertEquals("2", subscriptions.next)
        assertEquals("Subscribed site", subscriptions.sites.single().title)
        assertEquals(125073L, api.page(ReaderFeed.Site(subscriptions.sites.single()), "test").posts.single().id)
        val request = server.takeRequest()
        assertEquals("/rest/v1.2/read/following/mine", request.requestUrl!!.encodedPath)
        assertEquals("1", request.requestUrl!!.queryParameter("page"))
        assertEquals("Bearer test", request.getHeader("Authorization"))
        assertEquals("/rest/v1.2/read/sites/42/posts", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun subscriptionWithUnavailableMetadataStillOpensTheFeed() {
        respond("""{"subscriptions":[{"feed_ID":"8","name":"Subscribed feed",
            "meta":{"data":{"feed":{"error":"not_found"}}}}]}""")
        respond("""{"posts":[]}""")
        val site = api.page(ReaderFeed.Subscriptions, "test").sites.single()
        assertEquals(ReaderSite(0, 8, "Subscribed feed"), site)
        api.page(ReaderFeed.Site(site), "test")
        server.takeRequest()
        assertEquals("/rest/v1.2/read/feed/8/posts", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun discoverChannelsUseMatchingStreamsAndSorting() {
        respond("""{"posts":[$article]}""")
        respond("""{"cards":[],"next_page_handle":"next"}""")
        respond("""{"cards":[]}""")
        respond("""{"posts":[$article]}""")
        for (channel in ReaderDiscoverChannel.entries) {
            api.page(ReaderFeed.DiscoverStream(channel), null, "prior")
        }
        assertEquals("/rest/v1.2/freshly-pressed", server.takeRequest().requestUrl!!.encodedPath)
        for (stream in listOf("discover", "first-posts")) {
            val request = server.takeRequest().requestUrl!!
            assertEquals("/wpcom/v2/read/streams/$stream", request.encodedPath)
            assertEquals("date", request.queryParameter("sort"))
            assertEquals("prior", request.queryParameter("page_handle"))
        }
        val prompts = server.takeRequest().requestUrl!!
        assertEquals("/rest/v1.2/read/tags/dailyprompt/posts", prompts.encodedPath)
        assertEquals("prior", prompts.queryParameter("before"))
    }

    @Test
    fun listsOpenTheSubscribedListStream() {
        respond("""{"subscribed":{"one":{"type":"list","owner":"alice","slug":"design","title":"Design"},"two":{"type":"tag","slug":"art"}}}""")
        respond("""{"posts":[$article]}""")
        val list = api.page(ReaderFeed.Lists, "test").lists.single()
        assertEquals("Design", list.title)
        assertEquals(125073L, api.page(ReaderFeed.ListStream(list), "test").posts.single().id)
        assertEquals("/rest/v1.3/read/menu", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/rest/v1.2/read/list/alice/design/posts", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun interestsLoadFromTheDiscoverInterestCatalog() {
        respond("""{"interests":[{"slug":"art","title":"Art"},{"slug":"","title":"Ignore"}]}""")
        assertEquals(listOf(ReaderTag("art", "Art")), api.page(ReaderFeed.Interests, "test").interests)
        assertEquals("/wpcom/v2/read/interests", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun commentsLoadAndSubmitForAWordPressPost() {
        val post = checkNotNull(ReaderPost.fromJson(JSONObject(article)
            .put("discussion", JSONObject().put("comments_open", true))))
        respond("""{"found":1,"comments":[{"author":{"name":"Reader"},"content":"Hello"}]}""")
        respond("{}")
        assertEquals(ReaderComments(listOf(ReaderComment("Reader", "Hello")), 1), api.comments(post, null, 2))
        api.addComment(post, "test", "My reply")
        val read = server.takeRequest().requestUrl!!
        assertEquals("/rest/v1.1/sites/70135762/posts/125073/replies", read.encodedPath)
        assertEquals("2", read.queryParameter("page"))
        val write = server.takeRequest()
        assertEquals("${read.encodedPath}/new", write.requestUrl!!.encodedPath)
        assertEquals("Bearer test", write.getHeader("Authorization"))
        assertEquals("content=My%20reply", write.body.readUtf8())
    }

    @Test
    fun nestedCommentsKeepTheirParentAndReplyToThatComment() {
        val post = checkNotNull(ReaderPost.fromJson(JSONObject(article)
            .put("discussion", JSONObject().put("comments_open", true))))
        respond("""{"found":3,"comments":[{"ID":10,"content":"Root"},{"ID":11,"parent":{"ID":10},"content":"Reply"},
            {"ID":12,"parent":{"ID":11},"content":"Nested reply"}]}""")
        respond("{}")
        val comments = api.comments(post, "test", 1).items
        assertEquals(listOf(0, 1, 2), comments.threadDepths())
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("hierarchical"))
        api.addComment(post, "test", "Thanks!", comments[1].id)
        val write = server.takeRequest()
        assertEquals("/rest/v1.1/sites/70135762/comments/11/replies/new", write.requestUrl!!.encodedPath)
        assertEquals("Bearer test", write.getHeader("Authorization"))
        assertEquals("content=Thanks%21&context=edit", write.body.readUtf8())
    }

    @Test
    fun hierarchicalCommentPaginationCountsRootThreadsNotReplies() {
        val post = checkNotNull(ReaderPost.fromJson(JSONObject(article)
            .put("discussion", JSONObject().put("comments_open", true))))
        val roots = (1..20).joinToString(",") { """{"ID":$it}""" }
        val replies = (21..40).joinToString(",") { """{"ID":$it,"parent":{"ID":1}}""" }
        respond("""{"found":41,"comments":[$roots,$replies]}""")
        respond("""{"found":41,"comments":[{"ID":41},$replies]}""")

        assertTrue(api.comments(post, null, 1).hasMore)
        assertFalse(api.comments(post, null, 2).hasMore)
    }

    @Test
    fun articleExtrasKeepTagsAndSeparateRelatedPostsBySource() {
        val post = checkNotNull(ReaderPost.fromJson(JSONObject(article).put("tags", JSONObject()
            .put("Food & drink", JSONObject().put("slug", "food-drink")))))
        assertEquals(listOf(ReaderTag("food-drink", "Food & drink")), post.tags)
        assertEquals(post.tags, ReaderPost.fromJson(post.toJson())?.tags)
        respond("""{"posts":[
            {"ID":13,"site_ID":3,"title":"A global story","excerpt":"<p>Global excerpt</p>","railcar":{"fetch_algo":"related-global"}},
            {"ID":14,"site_ID":70135762,"title":"A local story","featured_media":{"type":"image","uri":"https://example.org/photo.jpg"},
                "railcar":{"fetch_algo":"related-local"}},
            {"ID":15,"site_ID":3,"title":"Video only","featured_media":{"type":"video","uri":"https://example.org/embed"}}
        ]}""")
        val related = api.relatedPosts(post, null)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/rest/v1.2/read/site/70135762/post/125073/related", url.encodedPath)
        assertEquals("2", url.queryParameter("size_local"))
        assertEquals("2", url.queryParameter("size_global"))
        assertEquals(listOf(ReaderRelatedPost.Kind.Local, ReaderRelatedPost.Kind.Global), related.map { it.kind })

        val footer = ReaderArticleExtras(post, related)
        assertEquals("food-drink", footer.tags.values.single())
        assertEquals(listOf(14L, 13L), footer.posts.values.map { it.id })
        assertTrue(footer.html.contains("Food &amp; drink"))
        assertTrue(footer.html.indexOf("More from Longreads") in 0 until footer.html.indexOf("More on WordPress.com"))
        assertFalse(footer.html.contains("Video only"))
    }

    @Test
    fun postsKeepReaderSiteAndAvatarsWhenSavedLocally() {
        val json = JSONObject(article)
            .put("author", JSONObject().put("avatar_URL", "https://example.org/author.png"))
            .put("site_icon", JSONObject().put("img", "https://example.org/site.png"))
        val post = checkNotNull(ReaderPost.fromJson(json))
        assertEquals("https://example.org/author.png", post.authorAvatar)
        assertEquals("https://example.org/site.png", post.siteIcon)
        assertEquals("rest/v1.2/read/sites/70135762/posts", post.readerSite?.path)
        assertEquals(post, ReaderPost.fromJson(post.toJson()))
    }

    @Test
    fun articleTagsCollapseAfterThreeAndKeepLinksForHiddenTags() {
        val tags = (1..5).map { ReaderTag("tag-$it", "Tag $it") }
        val post = checkNotNull(ReaderPost.fromJson(JSONObject(article))).copy(tags = tags)
        val extras = ReaderArticleExtras(post, emptyList())
        val footer = org.jsoup.Jsoup.parseBodyFragment(extras.html)
        assertEquals(listOf("Tag 1", "Tag 2", "Tag 3"), footer.select("section > a").eachText())
        assertEquals(listOf("Tag 4", "Tag 5"), footer.select("details:not([open]) > a").eachText())
        assertEquals("+2", footer.select("summary .reader-tag-show").text())
        assertEquals("Hide", footer.select("summary .reader-tag-hide").text())
        assertEquals(tags.map(ReaderTag::slug), footer.select("a").map { extras.tags[it.attr("href")] })
    }

    @Test
    fun reblogWithoutAnExcerptStillCreditsTheSource() {
        val post = checkNotNull(ReaderPost.fromJson(JSONObject(article))).copy(excerptHtml = "")
        val draft = ReaderReblogDraft.from(post, "wordpress.com:7")
        val link = org.jsoup.Jsoup.parseBodyFragment(draft.body).select("a").single()
        assertEquals(post.url, link.attr("href"))
        assertEquals("Optimizing Meat 2.0", link.text())
        assertFalse(draft.body.contains("<blockquote"))
    }

    private fun respond(body: String) = server.enqueue(MockResponse().setBody(body))

    private val article = """{"ID":125073,"site_ID":70135762,"site_name":"Longreads",
        "title":"Optimizing Meat 2.0","author":{"name":"Aaron Gilbreath"},
        "excerpt":"An excerpt.","content":"<p>Full article.</p>","URL":"https://longreads.com/article/","date":"2019-05-23T06:00:00-04:00",
        "likes_enabled":true,"like_count":34,"i_like":false,"is_following":true}"""
}
