package org.wordpress.android.port

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

internal class SelfHostedCredentials(
    val siteRoot: String,
    val username: String,
    val password: String,
    val canCreatePost: Boolean = true,
)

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
            val json = JSONObject(value)
            SelfHostedCredentials(
                json.getString("siteRoot"), json.getString("username"), json.getString("password"),
                json.optBoolean("canCreatePost", true),
            )
        } catch (_: JSONException) {
            clear()
            null
        }
    }

    fun save(value: SelfHostedCredentials) = credentials.save(JSONObject()
        .put("siteRoot", value.siteRoot)
        .put("username", value.username)
        .put("password", value.password)
        .put("canCreatePost", value.canCreatePost)
        .toString())

    fun clear() = credentials.clear()
}
