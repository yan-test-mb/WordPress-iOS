package org.wordpress.android.port

import org.json.JSONArray

internal enum class PostChoiceKind(val route: String, val label: String, val singular: String) {
    Categories("categories", "Categories", "category"),
    Tags("tags", "Tags", "tag"),
    Author("users", "Author", "author"),
}

internal data class PostChoice(val id: Long, val name: String, val parentId: Long = 0)

internal fun List<PostChoice>.categoryHierarchy(): List<Pair<PostChoice, Int>> {
    val ids = mapTo(mutableSetOf(), PostChoice::id)
    val children = groupBy(PostChoice::parentId)
    val visited = mutableSetOf<Long>()
    return buildList {
        fun append(choice: PostChoice, depth: Int) {
            if (!visited.add(choice.id)) return
            add(choice to depth)
            children[choice.id].orEmpty().forEach { append(it, depth + 1) }
        }
        this@categoryHierarchy.filter { it.parentId == 0L || it.parentId !in ids }.forEach { append(it, 0) }
        this@categoryHierarchy.forEach { append(it, 0) }
    }
}

internal interface PostOrganization {
    fun canAssignAuthor(): Boolean
    fun choices(kind: PostChoiceKind): List<PostChoice>
    fun add(kind: PostChoiceKind, name: String): PostChoice
}

internal fun JSONArray?.ids(): List<Long> =
    if (this == null) emptyList() else List(length(), ::getLong)
