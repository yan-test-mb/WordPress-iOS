package org.wordpress.android.port

import org.json.JSONArray

internal enum class PostChoiceKind(val route: String, val label: String, val singular: String) {
    Categories("categories", "Categories", "category"),
    Tags("tags", "Tags", "tag"),
    Author("users", "Author", "author"),
}

internal data class PostChoice(val id: Long, val name: String)

internal interface PostOrganization {
    fun canAssignAuthor(): Boolean
    fun choices(kind: PostChoiceKind): List<PostChoice>
    fun add(kind: PostChoiceKind, name: String): PostChoice
}

internal fun JSONArray?.ids(): List<Long> =
    if (this == null) emptyList() else List(length(), ::getLong)
