package org.wordpress.android.port

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.net.ssl.SSLException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup

class WordPressPosts private constructor(
    private val site: HttpUrl,
    private val root: HttpUrl,
    private val authorization: String,
    private val client: OkHttpClient,
    private val wordpressComId: Long? = null,
    private val listStatus: String = "any",
    internal val userId: Long? = null,
    internal val selfHostedUsername: String? = null,
    private val customType: CustomPostType? = null,
    private val customFilter: CustomPostFilter = CustomPostFilter.All,
    private val customAuthorId: Long? = null,
) : Posts, SitePreferences {
    private var scheduledCursor: ScheduledCursor? = null
    private val postsRoute get() = customType?.restBase ?: "posts"
    private val postsNamespace get() = customType?.restNamespace ?: "wp/v2"
    private val hasTitle get() = customType.supports("title")
    private val readClient = client.newBuilder().retryOnConnectionFailure(true).build()
    private val writeClient = if (wordpressComId != null) client else client.newBuilder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .retryOnConnectionFailure(false)
        .build()

    val siteLabel: String get() = site.host
    val siteAddress: String get() = site.toString()

    internal fun credentials(password: String): SelfHostedCredentials =
        SelfHostedCredentials(root.toString(), checkNotNull(selfHostedUsername), password, userId)

    internal fun siteMetadata(beforeRequest: () -> Unit = {}): SiteMetadata {
        var canManageSite = true
        val settings = try {
            beforeRequest()
            JSONObject(request("settings", "_fields" to "title,timezone").body)
        } catch (error: WordPressRequestException) {
            canManageSite = error.status !in setOf(401, 403, 404)
            null
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        val settingsTitle = settings?.optString("title").orEmpty()
        val settingsZone = siteTimeZone(settings?.optString("timezone").orEmpty())
        val index = if (settingsTitle.isBlank() || settingsZone == null) {
            try {
                beforeRequest()
                JSONObject(request(null, "_fields" to "name,timezone_string,gmt_offset").body)
            } catch (_: IOException) {
                null
            } catch (_: JSONException) {
                null
            }
        } else null
        val title = settingsTitle.ifBlank { index?.optString("name").orEmpty().ifBlank { siteLabel } }
        val timeZone = settingsZone
            ?: index?.let { siteTimeZone(it.optString("timezone_string"), it.optDouble("gmt_offset")) }
        return SiteMetadata(title, canManageSite, timeZone)
    }

    override fun settings(): SiteSettings = parseSettings(JSONObject(request("settings").body))

    override fun saveSettings(previous: SiteSettings, updated: SiteSettings): SiteSettings {
        val body = JSONObject().apply {
            if (previous.title != updated.title) put("title", updated.title)
            if (previous.tagline != updated.tagline) put("description", updated.tagline)
        }
        if (body.length() == 0) return previous
        return parseSettings(JSONObject(request("settings", body = body).body))
    }

    override fun account(): SiteAccount =
        parseAccount(JSONObject(request("users/me", "context" to "edit").body))

    override fun saveAccount(previous: SiteAccount, updated: SiteAccount): SiteAccount {
        val body = JSONObject().apply {
            if (previous.displayName != updated.displayName) put("name", updated.displayName)
            if (previous.email != updated.email) put("email", updated.email)
        }
        if (body.length() == 0) return previous
        return parseAccount(JSONObject(request("users/me", "context" to "edit", body = body).body))
    }

    internal val needsSelfHostedUserId: Boolean get() = wordpressComId == null && userId == null
    internal fun userIdForWordPressComToken(token: String): Long? =
        userId.takeIf { wordpressComId != null && authorization == "Bearer $token" }

    override val offlineEditsKey: String?
        get() = userId?.let { id ->
            val site = "${wordpressComId?.let { "wordpress.com:$it" } ?: root}:user:$id"
            customType?.let { "$site:post-type:${it.slug}" } ?: site
        }

    internal fun withVerifiedUser(password: String): WordPressPosts = withVerifiedUser(signingIn = false, password)

    private fun withVerifiedUser(signingIn: Boolean, password: String): WordPressPosts {
        if (userId != null) return this
        val account = JSONObject(request("users/me", "context" to "edit", signingIn = signingIn).body)
        val login = checkNotNull(selfHostedUsername)
        val canonicalLogin = account.optString("username")
        val authenticatedLogin = if ('@' in login && canonicalLogin.isNotBlank() && ':' !in canonicalLogin) {
            canonicalLogin
        } else login
        return WordPressPosts(
            site, root, authorization(authenticatedLogin, password), client,
            userId = account.getLong("id"), selfHostedUsername = authenticatedLogin,
        )
    }

    internal fun mediaRepository(): MediaRepository =
        WordPressMedia(client, authorization, wordpressComId != null) { siteEndpoint(it) }

    internal fun customPostTypes(): List<CustomPostType> =
        JSONObject(request("types", "context" to "edit").body).customPostTypes()

    internal suspend fun discoverSiteDetails(refreshSiteDetails: Boolean): Pair<List<CustomPostType>?, SiteMetadata?> {
        val types = try {
            customPostTypes()
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        val context = currentCoroutineContext()
        return types to if (refreshSiteDetails) siteMetadata(context::ensureActive) else null
    }

    internal fun forType(type: CustomPostType, filter: CustomPostFilter, authorId: Long? = null): WordPressPosts =
        WordPressPosts(site, root, authorization, client, wordpressComId, listStatus, userId, selfHostedUsername, type, filter, authorId)

    internal val organization: PostOrganization = object : PostOrganization {
        override fun canAssignAuthor(): Boolean =
            JSONObject(request("users/me", "context" to "edit", "_fields" to "capabilities").body)
                .optJSONObject("capabilities")?.optBoolean("edit_others_posts") == true

        override fun choices(kind: PostChoiceKind): List<PostChoice> = buildList {
            var page = 1
            do {
                val query = buildList {
                    add("per_page" to "100")
                    add("page" to page.toString())
                    add("_fields" to if (kind == PostChoiceKind.Categories) "id,name,parent" else "id,name")
                    if (kind == PostChoiceKind.Author) add("who" to "authors")
                }
                val reply = request(kind.route, *query.toTypedArray())
                val rows = JSONArray(reply.body)
                for (index in 0 until rows.length()) add(rows.getJSONObject(index).postChoice())
            } while (page++ < reply.totalPages)
        }

        override fun add(kind: PostChoiceKind, name: String): PostChoice {
            require(kind != PostChoiceKind.Author)
            val reply = request(kind.route, body = JSONObject().put("name", name))
            return JSONObject(reply.body).postChoice()
        }
    }

    private fun JSONObject.postChoice() = PostChoice(getLong("id"), getString("name"), optLong("parent"))

    override fun list(page: Int, search: String): PostPage {
        val term = search.trim()
        if (customType != null) {
            val filter = if (term.isEmpty()) customFilter else CustomPostFilter.All
            val listed = listPosts(
                filter.statuses, page, if (filter == CustomPostFilter.Scheduled) "asc" else "desc", term,
                orderBy = if (filter == CustomPostFilter.Drafts) "modified" else "date",
                authorId = customAuthorId.takeIf { term.isEmpty() },
            )
            return PostPage(listed.posts, page < listed.totalPages, canCreatePost = listed.allowsCreate)
        }
        var status = listStatus
        val mixed = try {
            listPosts(status, page, "desc", term)
        } catch (error: WordPressRequestException) {
            if (wordpressComId != null || error.credentialsRejected ||
                !(error.postStatusForbidden || error.legacyStatusError)
            ) throw error
            status = "publish"
            listPosts(status, page, "desc", term)
        }
        if (status != "any" || term.isNotEmpty()) {
            val canCreatePost = when {
                wordpressComId != null -> null
                status != "any" -> false
                else -> true
            }
            return PostPage(mixed.posts, page < mixed.totalPages, canCreatePost = canCreatePost)
        }

        val scheduled = listScheduledPosts(page).iterator()
        val posts = buildList {
            for (post in mixed.posts) {
                if (!post.isScheduled) add(post)
                else if (scheduled.hasNext()) add(scheduled.next())
            }
            addAll(scheduled.asSequence())
        }
        return PostPage(posts, page < mixed.totalPages, canCreatePost = if (wordpressComId == null) true else null)
    }

    private fun listScheduledPosts(page: Int): List<Post> {
        val cursor = scheduledCursor.takeUnless { page == 1 } ?: ScheduledCursor(page, Int.MAX_VALUE)
        var nextPage = cursor.nextPage
        var totalPages = cursor.totalPages
        var posts = emptyList<Post>()
        while (nextPage <= totalPages && posts.isEmpty()) {
            val result = listPosts("future", nextPage++, "asc")
            posts = result.posts.filter(Post::isScheduled)
            totalPages = result.totalPages
        }
        scheduledCursor = ScheduledCursor(nextPage, totalPages)
        return posts
    }

    private data class ScheduledCursor(val nextPage: Int, val totalPages: Int)

    private fun listPosts(
        status: String, page: Int, order: String, search: String = "",
        orderBy: String = "date", authorId: Long? = null,
    ): ListedPosts {
        val query = listOfNotNull(
            "context" to if (customType == null) "view" else "edit",
            "status" to status, "per_page" to "20", "page" to page.toString(),
            "orderby" to orderBy,
            "order" to order,
            search.takeIf { it.isNotEmpty() }?.let { "search" to it },
            authorId?.let { "author" to it.toString() },
        )
        val response = try {
            request(postsRoute, *query.toTypedArray(), namespace = postsNamespace, allowMissingPage = status == "future" && page > 1)
        } catch (error: WordPressRequestException) {
            if (status != "publish" && error.legacyStatusError && currentUserRejectsCredentials()) {
                throw WordPressRequestException(error.status, credentialsRejected = true)
            }
            throw error
        }
        val data = JSONArray(response.body)
        return ListedPosts(
            List(data.length()) { index -> parsePost(data.getJSONObject(index), hasTitle, isEditable = false) },
            response.totalPages,
            response.allowsCreate,
        )
    }

    private data class ListedPosts(val posts: List<Post>, val totalPages: Int, val allowsCreate: Boolean)

    private fun currentUserRejectsCredentials(): Boolean = try {
        request("users/me", "context" to "edit")
        false
    } catch (error: WordPressRequestException) {
        error.credentialsRejected
    } catch (_: IOException) {
        false
    }

    override fun open(id: Long): Post {
        val route = "$postsRoute/$id"
        return try {
            parsePost(JSONObject(request(route, "context" to "edit", namespace = postsNamespace).body), hasTitle)
        } catch (error: WordPressRequestException) {
            if (error.status != 401 && error.status != 403) throw error
            parsePost(JSONObject(request(route, "context" to "view", namespace = postsNamespace).body), hasTitle, isEditable = false)
        }
    }

    override fun save(previous: Post?, title: String, body: String, status: String?): Post =
        save(previous, title, body, PostSaveOptions(status = status))

    override fun save(previous: Post?, title: String, body: String, options: PostSaveOptions): Post {
        val params = JSONObject()
        val status = options.status
        if (hasTitle && title != previous?.title) params.put("title", title)
        if (body != previous?.body) params.put("content", body)
        if (status != null || previous == null) params.put("status", status ?: "draft")

        when {
            options.dateGmt != null -> {
                if (options.dateGmt != previous?.dateGmt) {
                    params.put("date_gmt", formatDateGmt(options.dateGmt))
                }
            }
            options.clearDateGmt -> params.put("date_gmt", JSONObject.NULL)
            status == "publish" -> {
                val dateGmt = previous?.dateGmt
                if (dateGmt == null || dateGmt.isAfter(Instant.now())) {
                    params.put("date_gmt", JSONObject.NULL)
                }
            }
        }

        if (customType.supports("excerpt") && options.excerpt != null && options.excerpt != (previous?.excerpt ?: "")) {
            params.put("excerpt", options.excerpt)
        }
        if (options.slug != null && options.slug != (previous?.slug ?: "")) {
            params.put("slug", options.slug)
        }
        if (customType == null && options.sticky != null && (options.sticky != (previous?.sticky ?: false) || options.explicitlySticksWithPassword)) {
            params.put("sticky", options.sticky)
        }
        if (customType.supports("post-formats") && options.format != null && options.format != (previous?.format ?: "standard")) {
            params.put("format", options.format)
        }
        if (customType.supports("comments") && options.commentStatus != null && options.commentStatus != previous?.commentStatus) {
            params.put("comment_status", options.commentStatus)
        }
        if (customType.supports("comments") && options.pingStatus != null && options.pingStatus != previous?.pingStatus) {
            params.put("ping_status", options.pingStatus)
        }
        if (options.password != null && options.password != (previous?.password ?: "")) {
            params.put("password", options.password)
        }
        if (options.categoryIds != null && options.categoryIds != previous?.categoryIds.orEmpty()) {
            params.put("categories", JSONArray(options.categoryIds))
        }
        if (options.tagIds != null && options.tagIds != previous?.tagIds.orEmpty()) {
            params.put("tags", JSONArray(options.tagIds))
        }
        if (options.authorId != null && options.authorId != previous?.authorId) {
            params.put("author", options.authorId)
        }
        if (customType.supports("thumbnail") && options.featuredMediaId != null &&
            options.featuredMediaId != (previous?.featuredMediaId ?: 0L)
        ) {
            params.put("featured_media", options.featuredMediaId)
        }

        if (previous != null && params.length() == 0) return open(previous.id)
        val route = if (previous == null) postsRoute else "$postsRoute/${previous.id}"
        // WordPress checks the stored sticky flag before applying the update.
        if (wordpressComId == null && previous?.sticky == true && params.opt("sticky") == false &&
            params.optString("password").isNotEmpty()
        ) {
            request(route, "context" to "edit", body = JSONObject().put("sticky", false),
                namespace = postsNamespace, postWrite = true)
            params.remove("sticky")
        }
        return parsePost(JSONObject(request(
            route,
            "context" to "edit",
            body = params,
            namespace = postsNamespace,
            postWrite = true,
        ).body), hasTitle)
    }

    private fun siteEndpoint(route: String, namespace: String = "wp/v2"): HttpUrl =
        wordpressComId?.let { root.resolve("$namespace/sites/$it/$route")!! } ?: endpoint(root, "$namespace/$route")

    private fun request(
        route: String?,
        vararg query: Pair<String, String>,
        body: JSONObject? = null,
        signingIn: Boolean = false,
        allowMissingPage: Boolean = false,
        namespace: String = "wp/v2",
        postWrite: Boolean = false,
    ): Reply {
        val url = (if (route == null) root else siteEndpoint(route, namespace)).newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", authorization)
            .apply { body?.let { post(it.toString().toRequestBody(JSON)) } }
            .build()
        val requestClient = if (body == null) readClient else writeClient
        requestClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val wordpressCom = wordpressComId != null
                val error = response.wordPressErrorBody(signingIn)
                if (!wordpressCom && route == "users/me" && body?.has("email") == true && response.code == 400) {
                    accountEmailError(error)?.let { throw AccountEmailException(it) }
                }
                if (allowMissingPage && response.code == 400 && error?.optString("code") == "rest_post_invalid_page_number") {
                    return Reply("[]", 0)
                }
                throw WordPressRequestException(
                    response.code,
                    credentialsRejected(response.code, error, wordpressCom),
                    !wordpressCom && legacyStatusError(response.code, error),
                    wordpressCom,
                    postStatusForbidden = response.code == 403 || forbiddenPostStatus(error) == 403,
                    restCode = error?.optString("code").orEmpty(),
                    validationMessage = if (postWrite && response.code == 400) {
                        error?.opt("message") as? String
                    } else {
                        null
                    },
                )
            }
            return Reply(
                response.body?.string().orEmpty(), response.header("X-WP-TotalPages")?.toIntOrNull() ?: 1,
                response.headers("Allow").any { methods -> methods.split(',').any { it.trim().equals("POST", ignoreCase = true) } },
            )
        }
    }

    private data class Reply(val body: String, val totalPages: Int, val allowsCreate: Boolean = false)

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        internal fun forWordPressCom(
            site: SiteSummary,
            token: String,
            client: OkHttpClient,
            userId: Long? = null,
        ): WordPressPosts =
            WordPressPosts(
                WordPressComOAuth.api, WordPressComOAuth.api, "Bearer $token", client, checkNotNull(site.wordpressComId),
                listStatus = postListStatus(site.canCreatePost),
                userId = userId,
            )

        internal fun discoverSite(site: String, client: OkHttpClient = OkHttpClient()): String {
            val url = requireSiteUrl(site)
            val transport = noRedirects(client).newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
            val home = siteAddress(url)
            try {
                val (linkedRoot, isWordPress) = transport.newCall(Request.Builder().url(home).build()).execute().use { response ->
                    val html = Jsoup.parse(response.peekBody(256 * 1024L).string())
                    val httpLink = response.headers("Link").firstNotNullOfOrNull { header ->
                        restLink.find(header)?.groupValues?.get(1)
                    }
                    val advertised = httpLink ?: html.selectFirst("link[rel=https://api.w.org/]")?.attr("href")
                    val linkedRoot = advertised?.let(home::resolve)?.takeIf {
                        it.isHttps && it.host == url.host && it.port == url.port &&
                            it.username.isEmpty() && it.password.isEmpty() && it.fragment == null &&
                            (it.query == null && it.encodedPath.trimEnd('/').endsWith("/wp-json") ||
                                it.queryParameterNames == setOf("rest_route") &&
                                it.queryParameterValues("rest_route") == listOf("/"))
                    }?.let { candidateRoots(it).first() }
                    val isWordPress = advertised != null ||
                        html.select("meta[name=generator]").any { it.attr("content").startsWith("WordPress", ignoreCase = true) } ||
                        html.select("[href], [src]").any {
                            (it.attr("href") + it.attr("src")).contains(wordPressAsset)
                        }
                    linkedRoot to isWordPress
                }
                val enteredRoot = candidateRoots(url).first()
                val explicitRoot = url.queryParameter("rest_route") == "/" || url.encodedPath.trimEnd('/').endsWith("/wp-json")
                val root = linkedRoot ?: enteredRoot
                return try {
                    probeRestIndex(transport, root, isWordPress)
                } catch (error: IOException) {
                    if (!explicitRoot || canonicalDiscoveredRoot(root) == canonicalDiscoveredRoot(enteredRoot)) throw error
                    probeRestIndex(transport, enteredRoot, isWordPress)
                }
            } catch (error: SiteSignInException) {
                throw error
            } catch (error: IOException) {
                throw connectionError(error)
            }
        }

        private fun probeRestIndex(transport: OkHttpClient, root: HttpUrl, isWordPress: Boolean): String =
            transport.newCall(Request.Builder().url(root).build()).execute().use { response ->
                val index = try {
                    val limit = if (response.isSuccessful) maxRestIndexBytes else 16_384L
                    val body = response.peekBody(limit + 1)
                    if (body.contentLength() > limit) {
                        if (response.isSuccessful) throw SiteSignInException("The site's WordPress REST response is too large.")
                        null
                    } else JSONObject(body.string())
                } catch (_: JSONException) {
                    null
                }
                if (response.isSuccessful &&
                    (index?.optJSONArray("namespaces") != null || index?.optJSONObject("routes") != null)
                ) return@use canonicalDiscoveredRoot(root)

                val code = index?.optString("code").orEmpty()
                if (!response.isSuccessful) {
                    val message = index?.optString("message").orEmpty()
                    if (message.isNotBlank()) throw SiteSignInException(message)
                    if (code == "rest_disabled") throw SiteSignInException(restUnavailable)
                    if (response.code == 401 || response.code == 403) {
                        throw SiteSignInException("The site blocked access to the WordPress REST API (HTTP ${response.code}).")
                    }
                    if (response.code in 300..399 || response.code == 429 || response.code >= 500) {
                        throw SiteSignInException(WordPressRequestException(response.code).message.orEmpty())
                    }
                }
                throw SiteSignInException(if (isWordPress || code.startsWith("rest_")) restUnavailable else notWordPress)
            }

        private val restLink = Regex("""<([^>]+)>\s*;\s*rel\s*=\s*"?https://api\.w\.org/"?""")
        private val wordPressAsset = Regex("/wp-(content|includes)/")
        private const val maxRestIndexBytes = 4L * 1024 * 1024
        private const val restUnavailable = "The site's REST API is disabled. Please update your site settings to enable REST API."
        private const val notWordPress =
            "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled."

        private fun canonicalDiscoveredRoot(root: HttpUrl): String =
            if (root.queryParameter("rest_route") == "/") {
                root.newBuilder().setQueryParameter("rest_route", "/").build().toString()
            } else root.toString()

        fun connect(site: String, username: String, password: String, client: OkHttpClient = OkHttpClient()): WordPressPosts {
            val url = requireSiteUrl(site)
            val authorization = authorization(username, password)
            val noRedirects = noRedirects(client)
            val login = username.trim()
            val roots = candidateRoots(url)
            var foundRestApi = false
            for (root in roots) {
                val posts = WordPressPosts(siteAddress(url), root, authorization, noRedirects, selfHostedUsername = login)
                try {
                    return posts.withVerifiedUser(signingIn = true, password = password)
                } catch (error: WordPressRequestException) {
                    when {
                        error.restCode == "rest_disabled" -> throw SiteSignInException(
                            "This site's WordPress REST API is disabled. Enable it to connect; XML-RPC-only sites aren't supported.",
                        )
                        error.restCode.isEmpty() && (error.status == 401 || error.status == 403) -> throw SiteSignInException(
                            "The site blocked access to the WordPress REST API (HTTP ${error.status}).",
                        )
                        error.status != 404 -> throw error
                        error.restCode == "rest_no_route" -> foundRestApi = true
                    }
                } catch (_: JSONException) {
                } catch (error: IOException) {
                    throw connectionError(error)
                }
            }
            throw SiteSignInException(if (foundRestApi) {
                "The site's WordPress REST API does not provide the sign-in endpoint."
            } else notWordPress)
        }

        private fun connectionError(error: IOException) = SiteSignInException(when (error) {
            is UnknownHostException -> "The site's hostname could not be found. Check the site address."
            is SocketTimeoutException -> "The connection to the site timed out. Try again."
            is ConnectException, is NoRouteToHostException ->
                "Couldn't reach the site. Check the address and your connection."
            is SSLException -> "Couldn't establish a secure connection to the site. Check its HTTPS certificate."
            else -> "Couldn't connect to the site. Check the address and connection."
        }, error)

        internal fun restore(credentials: SelfHostedCredentials, client: OkHttpClient = OkHttpClient()): WordPressPosts =
            requireSiteUrl(credentials.siteRoot).let { root ->
                WordPressPosts(
                    siteAddress(root), root, authorization(credentials.username, credentials.password),
                    noRedirects(client), userId = credentials.userId, selfHostedUsername = credentials.username,
                )
            }

        private fun postListStatus(canEditPosts: Boolean): String = if (canEditPosts) "any" else "publish"

        private fun authorization(username: String, password: String): String {
            require(username.isNotBlank() && ':' !in username) { "Enter a WordPress username without a colon." }
            val token = password.filterNot(Char::isWhitespace)
            require(token.isNotEmpty()) { "Enter a WordPress application password." }
            return Credentials.basic(username.trim(), token, Charsets.UTF_8)
        }

        private fun noRedirects(client: OkHttpClient): OkHttpClient =
            client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

        internal fun requireSiteUrl(site: String): HttpUrl {
            val input = site.trim()
            val url = (if ("://" in input) input else "https://$input").toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) {
                "Enter an HTTPS site address without a username, password, or fragment."
            }
            require(url.query == null || url.queryParameterNames == setOf("rest_route") &&
                url.queryParameterValues("rest_route").singleOrNull() == "/") {
                "Enter the site address or its WordPress REST API root."
            }
            return url
        }

        private fun candidateRoots(url: HttpUrl): List<HttpUrl> {
            if (url.queryParameter("rest_route") != null) return listOf(url)
            val path = url.encodedPath.trimEnd('/')
            if (path.substringAfterLast('/') == "wp-json") {
                return listOf(url.newBuilder().encodedPath("$path/").build())
            }
            val base = url.newBuilder().encodedPath("$path/").build()
            return listOf(base.resolve("wp-json/")!!, base.newBuilder().addQueryParameter("rest_route", "/").build())
        }

        private fun siteAddress(url: HttpUrl): HttpUrl {
            val path = url.encodedPath.trimEnd('/')
            val sitePath = if (url.query == null) path.removeSuffix("/wp-json") else path.removeSuffix("/index.php")
            return url.newBuilder().query(null).encodedPath("$sitePath/").build()
        }

        private fun endpoint(root: HttpUrl, route: String): HttpUrl =
            if (root.queryParameter("rest_route") != null) {
                root.newBuilder().setQueryParameter("rest_route", "/$route").build()
            } else {
                root.resolve(route)!!
            }

        private fun parsePost(data: JSONObject, hasTitle: Boolean, isEditable: Boolean = true): Post {
            val title = if (hasTitle) data.getJSONObject("title") else null
            val content = data.getJSONObject("content")
            val excerptObj = data.optJSONObject("excerpt")
            val excerpt = when {
                excerptObj == null -> ""
                isEditable && excerptObj.has("raw") && !excerptObj.isNull("raw") -> excerptObj.optString("raw", "")
                else -> excerptObj.optString("rendered", "")
            }
            return Post(
                id = data.getLong("id"),
                title = if (isEditable) title?.getString("raw").orEmpty() else "",
                body = if (isEditable) content.getString("raw") else "",
                status = data.getString("status"),
                preview = content.getString("rendered"),
                displayTitle = title?.getString("rendered").orEmpty(),
                isEditable = isEditable,
                dateGmt = if (data.isNull("date_gmt")) null else parseDateGmt(data.getString("date_gmt")),
                modifiedGmt = if (data.isNull("modified_gmt")) null else parseDateGmt(data.getString("modified_gmt")),
                excerpt = excerpt,
                slug = data.optString("slug", ""),
                sticky = data.optBoolean("sticky", false),
                format = data.optString("format", "standard").ifBlank { "standard" },
                commentStatus = data.optString("comment_status", "open").ifBlank { "open" },
                pingStatus = data.optString("ping_status", "open").ifBlank { "open" },
                password = if (isEditable) data.optString("password", "") else "",
                siteDate = if (data.isNull("date")) null else parseSiteDate(data.getString("date")),
                categoryIds = data.optJSONArray("categories").ids(),
                tagIds = data.optJSONArray("tags").ids(),
                authorId = data.optLong("author").takeIf { it > 0 },
                link = data.optString("link", ""),
                featuredMediaId = data.optLong("featured_media", 0L).coerceAtLeast(0L),
            )
        }

        private fun parseSettings(data: JSONObject): SiteSettings =
            SiteSettings(data.getString("title"), data.getString("description"))

        private fun parseAccount(data: JSONObject): SiteAccount =
            SiteAccount(data.getString("username"), data.getString("name"), data.getString("email"))

        private val GMT_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC)

        private fun formatDateGmt(instant: Instant): String = GMT_FORMATTER.format(instant)

        private fun parseDateGmt(value: String): Instant? = try {
            Instant.parse(value.removeSuffix("Z") + "Z")
        } catch (_: DateTimeParseException) {
            null
        }

        private fun parseSiteDate(value: String): LocalDateTime? = try {
            LocalDateTime.parse(value)
        } catch (_: DateTimeParseException) {
            null
        }
    }
}

internal class SiteSignInException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class AccountEmailException(message: String) : IOException(message)

private fun accountEmailError(error: JSONObject?): String? {
    val data = error?.optJSONObject("data")
    return when (error?.optString("code")) {
        "rest_invalid_param" -> {
            val detail = data?.optJSONObject("details")?.optJSONObject("email")
            val params = data?.optJSONObject("params")
            if (detail == null && params?.has("email") != true) return null
            detail?.optString("message").orEmpty().ifBlank { params?.optString("email", "").orEmpty() }
        }
        "rest_user_invalid_email", "rest_user_email_exists" -> error.optString("message")
        else -> return null
    }.ifBlank { "Enter a valid email address." }
}

class WordPressRequestException(
    val status: Int,
    val credentialsRejected: Boolean = status == 401,
    internal val legacyStatusError: Boolean = false,
    wordpressCom: Boolean = false,
    internal val postStatusForbidden: Boolean = false,
    internal val restCode: String = "",
    internal val validationMessage: String? = null,
) : IOException(
    when {
        credentialsRejected -> if (wordpressCom) "WordPress.com rejected this session. Sign out and sign in again."
            else "WordPress rejected the credentials. Check the username and application password."
        status in 300..399 -> if (wordpressCom) "WordPress.com unexpectedly redirected the request."
            else "The site redirected the request. Enter its final HTTPS address."
        status == 403 -> "Your WordPress account does not have permission for this action."
        status == 404 -> "WordPress couldn't find the REST endpoint or post."
        status == 429 -> "The site is receiving too many requests. Try again shortly."
        !validationMessage.isNullOrBlank() -> validationMessage
        else -> "WordPress couldn't complete the request (HTTP $status)."
    },
)

internal fun Response.wordPressErrorBody(signingIn: Boolean = false): JSONObject? {
    if (if (signingIn) code !in 400..499 else code != 400 && code != 403) return null
    return try {
        JSONObject(peekBody(16_384).string())
    } catch (_: JSONException) {
        null
    } catch (_: IOException) {
        null
    }
}

private fun credentialsRejected(status: Int, error: JSONObject?, wordpressCom: Boolean): Boolean {
    if (status == 401 || wordpressCom && rejectedWordPressComToken(error)) return true
    return when (error?.optString("code")) {
        "incorrect_password", "invalid_username", "invalid_email", "rest_not_logged_in" -> !wordpressCom
        "rest_invalid_param" -> forbiddenPostStatus(error) == 401
        else -> false
    }
}

private fun forbiddenPostStatus(error: JSONObject?): Int? {
    if (error?.optString("code") != "rest_invalid_param") return null
    val detail = error.optJSONObject("data")?.optJSONObject("details")?.optJSONObject("status")
    return if (detail?.optString("code") == "rest_forbidden_status") detail.optJSONObject("data")?.optInt("status") else null
}

private fun legacyStatusError(status: Int, error: JSONObject?): Boolean {
    if (status != 400 || error?.optString("code") != "rest_invalid_param") return false
    val data = error.optJSONObject("data") ?: return false
    return !data.has("details") && data.optJSONObject("params")?.has("status") == true
}
