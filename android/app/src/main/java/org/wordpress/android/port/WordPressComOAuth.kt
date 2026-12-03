package org.wordpress.android.port

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal class WordPressComOAuth(
    private val clientId: String,
    private val clientSecret: String,
    private val redirectUri: String,
    client: OkHttpClient = OkHttpClient(),
) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    val isConfigured: Boolean get() = redirectUri.isNotEmpty()

    fun authorizationUrl(state: String): HttpUrl = api.resolve("/oauth2/authorize")!!.newBuilder()
        .addQueryParameter("client_id", clientId)
        .addQueryParameter("redirect_uri", redirectUri)
        .addQueryParameter("response_type", "code")
        .addQueryParameter("scope", "global")
        .addQueryParameter("state", state)
        .build()

    fun callback(url: String, expectedState: String): Callback? {
        val incoming = url.toHttpUrlOrNull() ?: return null
        if (incoming.fragment != null || incoming.newBuilder().query(null).build().toString() != redirectUri) return null
        val state = incoming.queryParameterValues("state").singleOrNull() ?: return null
        if (!MessageDigest.isEqual(expectedState.toByteArray(), state.toByteArray())) return null

        val codes = incoming.queryParameterValues("code")
        val errors = incoming.queryParameterValues("error")
        val code = codes.singleOrNull()
        return when {
            errors.isEmpty() && !code.isNullOrBlank() -> Callback.Code(code)
            codes.isEmpty() && errors.singleOrNull() == "access_denied" -> Callback.Denied
            else -> Callback.Invalid
        }
    }

    fun exchange(code: String): String {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("client_secret", clientSecret)
            .add("redirect_uri", redirectUri)
            .add("code", code)
            .build()
        val request = Request.Builder().url(api.resolve("/oauth2/token")!!).post(form).build()
        return execute(request).getString("access_token").also {
            if (it.isBlank() || it.any { char -> char !in '!'..'~' }) throw IOException("Invalid bearer token")
        }
    }

    fun sites(token: String): List<SiteSummary> {
        val request = Request.Builder()
            .url(api.resolve("/rest/v1.1/me/sites?site_visibility=all&site_activity=active")!!)
            .header("Authorization", "Bearer $token")
            .build()
        val sites = execute(request).getJSONArray("sites")
        return buildList {
            for (index in 0 until sites.length()) {
                val item = sites.getJSONObject(index)
                if (item.optBoolean("is_deleted") || item.optInt("is_deleted") != 0) continue
                val address = item.getString("URL")
                val options = item.optJSONObject("options")
                add(SiteSummary.wordpressCom(
                    item.getLong("ID"),
                    item.optString("name").ifBlank { address },
                    address,
                    item.optJSONObject("capabilities")?.optBoolean("edit_posts") == true,
                    options?.let { siteTimeZone(it.optString("timezone"), it.optDouble("gmt_offset")) },
                ))
            }
        }
    }

    fun userId(token: String): Long {
        val request = Request.Builder()
            .url(api.resolve("/rest/v1.1/me?fields=ID")!!)
            .header("Authorization", "Bearer $token")
            .build()
        return execute(request).getLong("ID")
    }

    fun posts(site: SiteSummary, token: String, userId: Long? = null): WordPressPosts =
        WordPressPosts.forWordPressCom(site, token, http, userId)

    fun stats(siteId: Long, token: String): StatsSource =
        WordPressComStats(siteId, token, client = http)

    private fun execute(request: Request): JSONObject = http.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw WordPressComAuthException(
                response.code,
                response.code == 401 || rejectedWordPressComToken(response.wordPressErrorBody()),
            )
        }
        JSONObject(response.body?.string().orEmpty())
    }

    sealed interface Callback {
        class Code(val value: String) : Callback
        data object Denied : Callback
        data object Invalid : Callback
    }

    companion object {
        internal val api = "https://public-api.wordpress.com/".toHttpUrl()
        private val random = SecureRandom()

        fun newState(): String = ByteArray(32).also(random::nextBytes).let {
            Base64.getUrlEncoder().withoutPadding().encodeToString(it)
        }
    }
}

internal fun rejectedWordPressComToken(error: JSONObject?): Boolean =
    error?.optString("error") == "invalid_token" || error?.optString("code") == "oauth2_invalid_token"

internal class WordPressComAuthException(
    val status: Int,
    val credentialsRejected: Boolean = status == 401,
) : IOException(
    when {
        credentialsRejected -> "WordPress.com rejected the sign-in. Sign in again."
        status == 429 -> "WordPress.com is receiving too many requests. Try again shortly."
        else -> "WordPress.com couldn't complete the request (HTTP $status)."
    },
)
