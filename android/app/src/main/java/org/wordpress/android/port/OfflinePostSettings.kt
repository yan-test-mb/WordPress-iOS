package org.wordpress.android.port

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal fun Post.offlineSettings() = PostSaveOptions(
    status = status,
    dateGmt = dateGmt,
    excerpt = excerpt,
    slug = slug,
    sticky = sticky,
    format = format,
    commentStatus = commentStatus,
    pingStatus = pingStatus,
    password = password,
    categoryIds = categoryIds,
    tagIds = tagIds,
    authorId = authorId,
    featuredMediaId = featuredMediaId,
)

internal fun PostSaveOptions.changesFrom(previous: PostSaveOptions): PostSaveOptions {
    val changedStatus = status.takeUnless { it == previous.status }
    val scheduledPublish = changedStatus == "publish" && dateGmt?.isAfter(Instant.now()) == true
    return copy(
        status = changedStatus,
        dateGmt = dateGmt.takeUnless { it == previous.dateGmt && !scheduledPublish },
        clearDateGmt = clearDateGmt && previous.dateGmt != null,
        excerpt = excerpt.takeUnless { it == previous.excerpt },
        slug = slug.takeUnless { it == previous.slug },
        sticky = sticky.takeUnless { it == previous.sticky && !explicitlySticksWithPassword },
        format = format.takeUnless { it == previous.format },
        commentStatus = commentStatus.takeUnless { it == previous.commentStatus },
        pingStatus = pingStatus.takeUnless { it == previous.pingStatus },
        password = password.takeUnless { it == previous.password },
        categoryIds = categoryIds.takeUnless { it == previous.categoryIds },
        tagIds = tagIds.takeUnless { it == previous.tagIds },
        authorId = authorId.takeUnless { it == previous.authorId },
        featuredMediaId = featuredMediaId.takeUnless { it == (previous.featuredMediaId ?: 0L) },
    )
}

internal fun PostSaveOptions.overlay(newer: PostSaveOptions) = PostSaveOptions(
    status = newer.status ?: status,
    dateGmt = newer.dateGmt ?: dateGmt.takeUnless { newer.clearDateGmt },
    clearDateGmt = newer.dateGmt == null && (clearDateGmt || newer.clearDateGmt),
    excerpt = newer.excerpt ?: excerpt,
    slug = newer.slug ?: slug,
    sticky = newer.sticky ?: sticky,
    format = newer.format ?: format,
    commentStatus = newer.commentStatus ?: commentStatus,
    pingStatus = newer.pingStatus ?: pingStatus,
    password = newer.password ?: password,
    categoryIds = newer.categoryIds ?: categoryIds,
    tagIds = newer.tagIds ?: tagIds,
    authorId = newer.authorId ?: authorId,
    explicitlySticksWithPassword = (newer.sticky ?: sticky) == true &&
        !(newer.password ?: password).isNullOrBlank() &&
        (newer.explicitlySticksWithPassword || explicitlySticksWithPassword),
    featuredMediaId = newer.featuredMediaId ?: featuredMediaId,
)

internal fun PostSaveOptions.encode(): JSONObject = JSONObject()
    .put("status", status)
    .put("dateGmt", dateGmt?.toString())
    .put("clearDateGmt", clearDateGmt)
    .put("excerpt", excerpt)
    .put("slug", slug)
    .put("sticky", sticky)
    .put("format", format)
    .put("commentStatus", commentStatus)
    .put("pingStatus", pingStatus)
    .put("password", password)
    .put("categories", categoryIds?.let(::JSONArray))
    .put("tags", tagIds?.let(::JSONArray))
    .put("author", authorId)
    .put("explicitlySticksWithPassword", explicitlySticksWithPassword)
    .put("featuredMediaId", featuredMediaId)

internal fun JSONObject.decodePostOptions() = PostSaveOptions(
    status = optionalString("status"),
    dateGmt = optionalString("dateGmt")?.let(Instant::parse),
    clearDateGmt = optBoolean("clearDateGmt"),
    excerpt = optionalString("excerpt"),
    slug = optionalString("slug"),
    sticky = if (isNull("sticky")) null else getBoolean("sticky"),
    format = optionalString("format"),
    commentStatus = optionalString("commentStatus"),
    pingStatus = optionalString("pingStatus"),
    password = optionalString("password"),
    categoryIds = optJSONArray("categories")?.ids(),
    tagIds = optJSONArray("tags")?.ids(),
    authorId = optLong("author").takeIf { it > 0 },
    explicitlySticksWithPassword = optBoolean("explicitlySticksWithPassword"),
    featuredMediaId = if (isNull("featuredMediaId") || !has("featuredMediaId")) null else getLong("featuredMediaId"),
)

internal fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)
