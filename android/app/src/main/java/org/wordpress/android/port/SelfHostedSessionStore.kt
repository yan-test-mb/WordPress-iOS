package org.wordpress.android.port

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

internal class SelfHostedCredentials(
    val siteRoot: String,
    val username: String,
    val password: String,
    val userId: Long? = null,
) {
    fun verifyAccount(posts: WordPressPosts, persist: (SelfHostedCredentials) -> Unit): WordPressPosts {
        if (!posts.needsSelfHostedUserId) return posts
        return posts.withVerifiedUser().also { verified ->
            persist(SelfHostedCredentials(siteRoot, username, password, verified.userId))
        }
    }

    fun encode() = JSONObject()
        .put("siteRoot", siteRoot)
        .put("username", username)
        .put("password", password)
        .put("userId", userId)
        .toString()

    companion object {
        fun decode(value: String): SelfHostedCredentials {
            val json = JSONObject(value)
            return SelfHostedCredentials(
                json.getString("siteRoot"),
                json.getString("username"),
                json.getString("password"),
                if (json.isNull("userId")) null else json.getLong("userId"),
            )
        }
    }
}

internal class SelfHostedSessionStore(context: Context) {
    private val credentials = EncryptedSessionPreference(
        context.getSharedPreferences("self_hosted_session", Context.MODE_PRIVATE),
        "credentials",
        "wordpress_self_hosted",
    )

    fun hasCredentials(): Boolean = credentials.exists()

    fun read(): SelfHostedCredentials? {
        val value = credentials.read() ?: return null
        return try {
            SelfHostedCredentials.decode(value)
        } catch (_: JSONException) {
            clear()
            null
        }
    }

    fun save(value: SelfHostedCredentials) = credentials.save(value.encode())

    fun clear() = credentials.clear()
}
