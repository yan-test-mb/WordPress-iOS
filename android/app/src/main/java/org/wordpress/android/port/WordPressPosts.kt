package org.wordpress.android.port

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.net.ssl.SSLException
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

class WordPressPosts private constructor(
    private val root: HttpUrl,
    private val authorization: String,
    private val client: OkHttpClient,
    private val wordpressComId: Long? = null,
    private val listStatus: String = "any",
    internal val userId: Long? = null,
    private val customType: CustomPostType? = null,
    private val customFilter: CustomPostFilter = CustomPostFilter.All,
) : Posts {
    val siteLabel: String get() = root.host
    internal val siteRoot: String get() = root.toString()
    private var scheduledCursor: ScheduledCursor? = null
    private val postsRoute get() = customType?.restBase ?: "posts"
    private val postsNamespace get() = customType?.restNamespace ?: "wp/v2"

    internal val needsSelfHostedUserId: Boolean get() = wordpressComId == null && userId == null
    override val offlineEditsKey: String?
        get() = userId?.let { id ->
            val site = "${wordpressComId?.let { "wordpress.com:$it" } ?: root}:user:$id"
            customType?.let { "$site:post-type:${it.slug}" } ?: site
        }

    internal fun withVerifiedUser(): WordPressPosts = withVerifiedUser(signingIn = false)

    private fun withVerifiedUser(signingIn: Boolean): WordPressPosts {
        if (userId != null) return this
        val verifiedId = JSONObject(request("users/me", "context" to "edit", signingIn = signingIn).body).getLong("id")
        return WordPressPosts(root, authorization, client, wordpressComId, listStatus, verifiedId, customType, customFilter)
    }

    internal fun mediaRepository(): MediaRepository =
        WordPressMedia(client, authorization, wordpressComId != null) { siteEndpoint(it) }

    internal fun customPostTypes(): List<CustomPostType> =
        JSONObject(request("types", "context" to "edit").body).customPostTypes()

    internal fun forType(type: CustomPostType, filter: CustomPostFilter): WordPressPosts =
        WordPressPosts(root, authorization, client, wordpressComId, listStatus, userId, type, filter)

    override fun list(page: Int): PostPage {
        if (customType != null) {
            val listed = listPosts(
                customFilter.statuses, page,
                if (customFilter == CustomPostFilter.Scheduled) "asc" else "desc",
            )
            return PostPage(listed.posts, page < listed.totalPages)
        }
        val mixed = listPosts(listStatus, page, "desc")
        if (listStatus != "any") return PostPage(mixed.posts, page < mixed.totalPages)

        val scheduled = listScheduledPosts(page).iterator()
        val posts = buildList {
            for (post in mixed.posts) {
                if (!post.isScheduled) add(post)
                else if (scheduled.hasNext()) add(scheduled.next())
            }
            addAll(scheduled.asSequence())
        }
        return PostPage(posts, page < mixed.totalPages)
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

    private fun listPosts(status: String, page: Int, order: String): ListedPosts {
        val response = try {
            request(
                postsRoute, "context" to if (customType == null) "view" else "edit",
                "status" to status, "per_page" to "20", "page" to page.toString(),
                "orderby" to if (customFilter == CustomPostFilter.Drafts) "modified" else "date",
                "order" to order, namespace = postsNamespace,
                allowMissingPage = status == "future" && page > 1,
            )
        } catch (error: WordPressRequestException) {
            if (error.legacyStatusError && currentUserRejectsCredentials()) {
                throw WordPressRequestException(error.status, credentialsRejected = true)
            }
            throw error
        }
        val data = JSONArray(response.body)
        return ListedPosts(
            List(data.length()) { index -> parsePost(data.getJSONObject(index), isEditable = false) },
            response.totalPages,
        )
    }

    private data class ListedPosts(val posts: List<Post>, val totalPages: Int)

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
            parsePost(JSONObject(request(route, "context" to "edit", namespace = postsNamespace).body))
        } catch (error: WordPressRequestException) {
            if (error.status != 401 && error.status != 403) throw error
            parsePost(JSONObject(request(route, "context" to "view", namespace = postsNamespace).body), isEditable = false)
        }
    }

    override fun save(previous: Post?, title: String, body: String, status: String?): Post =
        save(previous, title, body, PostSaveOptions(status = status))

    override fun save(previous: Post?, title: String, body: String, options: PostSaveOptions): Post {
        val params = JSONObject()
        val status = options.status
        if (title != previous?.title) params.put("title", title)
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

        if (options.excerpt != null && options.excerpt != (previous?.excerpt ?: "")) {
            params.put("excerpt", options.excerpt)
        }
        if (options.slug != null && options.slug != (previous?.slug ?: "")) {
            params.put("slug", options.slug)
        }
        if (options.sticky != null && options.sticky != (previous?.sticky ?: false)) {
            params.put("sticky", options.sticky)
        }
        if (options.format != null && options.format != (previous?.format ?: "standard")) {
            params.put("format", options.format)
        }
        if (options.commentStatus != null && (previous == null || options.commentStatus != previous.commentStatus)) {
            params.put("comment_status", options.commentStatus)
        }
        if (options.pingStatus != null && (previous == null || options.pingStatus != previous.pingStatus)) {
            params.put("ping_status", options.pingStatus)
        }
        if (options.password != null && options.password != (previous?.password ?: "")) {
            params.put("password", options.password)
        }

        if (previous != null && params.length() == 0) return open(previous.id)
        return parsePost(JSONObject(request(
            if (previous == null) postsRoute else "$postsRoute/${previous.id}",
            "context" to "edit",
            body = params,
            namespace = postsNamespace,
        ).body))
    }

    private fun siteEndpoint(route: String, namespace: String = "wp/v2"): HttpUrl =
        wordpressComId?.let { root.resolve("$namespace/sites/$it/$route")!! } ?: endpoint(root, "$namespace/$route")

    private fun request(
        route: String,
        vararg query: Pair<String, String>,
        body: JSONObject? = null,
        signingIn: Boolean = false,
        allowMissingPage: Boolean = false,
        namespace: String = "wp/v2",
    ): Reply {
        val url = siteEndpoint(route, namespace).newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", authorization)
            .apply { body?.let { post(it.toString().toRequestBody(JSON)) } }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val wordpressCom = wordpressComId != null
                val error = response.wordPressErrorBody(signingIn)
                if (allowMissingPage && response.code == 400 && error?.optString("code") == "rest_post_invalid_page_number") {
                    return Reply("[]", 0)
                }
                throw WordPressRequestException(
                    response.code,
                    credentialsRejected(response.code, error, wordpressCom),
                    !wordpressCom && legacyStatusError(response.code, error),
                    wordpressCom,
                    restCode = error?.optString("code").orEmpty(),
                )
            }
            return Reply(response.body?.string().orEmpty(), response.header("X-WP-TotalPages")?.toIntOrNull() ?: 1)
        }
    }

    private data class Reply(val body: String, val totalPages: Int)

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        internal fun forWordPressCom(
            site: WordPressComSite,
            token: String,
            client: OkHttpClient,
            userId: Long?,
        ): WordPressPosts =
            WordPressPosts(
                WordPressComOAuth.api, "Bearer $token", client, site.id,
                listStatus = if (site.canEditPosts) "any" else "publish",
                userId = userId,
            )

        fun connect(site: String, username: String, password: String, client: OkHttpClient = OkHttpClient()): WordPressPosts {
            val url = requireSiteUrl(site)
            val authorization = authorization(username, password)
            val noRedirects = noRedirects(client)
            val roots = candidateRoots(url)
            var foundRestApi = false
            for (root in roots) {
                val posts = WordPressPosts(root, authorization, noRedirects)
                try {
                    return posts.withVerifiedUser(signingIn = true)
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
                    throw SiteSignInException(when (error) {
                        is UnknownHostException -> "The site's hostname could not be found. Check the site address."
                        is SocketTimeoutException -> "The connection to the site timed out. Try again."
                        is ConnectException, is NoRouteToHostException ->
                            "Couldn't reach the site. Check the address and your connection."
                        is SSLException -> "Couldn't establish a secure connection to the site. Check its HTTPS certificate."
                        else -> "Couldn't connect to the site. Check the address and connection."
                    }, error)
                }
            }
            throw SiteSignInException(if (foundRestApi) {
                "The site's WordPress REST API does not provide the sign-in endpoint."
            } else {
                "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled."
            })
        }

        internal fun restore(credentials: SelfHostedCredentials, client: OkHttpClient = OkHttpClient()): WordPressPosts =
            WordPressPosts(
                requireSiteUrl(credentials.siteRoot),
                authorization(credentials.username, credentials.password),
                noRedirects(client),
                userId = credentials.userId,
            )

        private fun authorization(username: String, password: String): String {
            require(username.isNotBlank() && ':' !in username) { "Enter a WordPress username without a colon." }
            val token = password.filterNot(Char::isWhitespace)
            require(token.isNotEmpty()) { "Enter a WordPress application password." }
            return Credentials.basic(username.trim(), token, Charsets.UTF_8)
        }

        private fun noRedirects(client: OkHttpClient): OkHttpClient =
            client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

        private fun requireSiteUrl(site: String): HttpUrl {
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

        private fun endpoint(root: HttpUrl, route: String): HttpUrl =
            if (root.queryParameter("rest_route") != null) {
                root.newBuilder().setQueryParameter("rest_route", "/$route").build()
            } else {
                root.resolve(route)!!
            }

        private fun parsePost(data: JSONObject, isEditable: Boolean = true): Post {
            val title = data.getJSONObject("title")
            val content = data.getJSONObject("content")
            val excerptObj = data.optJSONObject("excerpt")
            val excerpt = when {
                excerptObj == null -> ""
                isEditable && excerptObj.has("raw") && !excerptObj.isNull("raw") -> excerptObj.optString("raw", "")
                else -> excerptObj.optString("rendered", "")
            }
            return Post(
                id = data.getLong("id"),
                title = if (isEditable) title.getString("raw") else "",
                body = if (isEditable) content.getString("raw") else "",
                status = data.getString("status"),
                preview = content.getString("rendered"),
                displayTitle = title.getString("rendered"),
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
            )
        }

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

class WordPressRequestException(
    val status: Int,
    val credentialsRejected: Boolean = status == 401,
    internal val legacyStatusError: Boolean = false,
    wordpressCom: Boolean = false,
    internal val restCode: String = "",
) : IOException(
    when {
        credentialsRejected -> if (wordpressCom) "WordPress.com rejected this session. Sign out and sign in again."
            else "WordPress rejected the credentials. Check the username and application password."
        status in 300..399 -> if (wordpressCom) "WordPress.com unexpectedly redirected the request."
            else "The site redirected the request. Enter its final HTTPS address."
        status == 403 -> "Your WordPress account does not have permission for this action."
        status == 404 -> "WordPress couldn't find the REST endpoint or post."
        status == 429 -> "The site is receiving too many requests. Try again shortly."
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
        "rest_invalid_param" -> {
            val detail = error.optJSONObject("data")?.optJSONObject("details")?.optJSONObject("status")
            detail?.optString("code") == "rest_forbidden_status" && detail.optJSONObject("data")?.optInt("status") == 401
        }
        else -> false
    }
}

private fun legacyStatusError(status: Int, error: JSONObject?): Boolean {
    if (status != 400 || error?.optString("code") != "rest_invalid_param") return false
    val data = error.optJSONObject("data") ?: return false
    return !data.has("details") && data.optJSONObject("params")?.has("status") == true
}
