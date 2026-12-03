package org.wordpress.android.port

import android.os.Bundle

internal fun ReaderFeed.savedLocation() = Bundle().apply {
    val type = when (val feed = this@savedLocation) {
        ReaderFeed.Discover -> "discover"
        is ReaderFeed.DiscoverStream -> {
            putString("channel", feed.channel.name)
            "discover_stream"
        }
        ReaderFeed.Following -> "following"
        ReaderFeed.Liked -> "liked"
        ReaderFeed.Saved -> "saved"
        ReaderFeed.TagPicker -> "tag_picker"
        is ReaderFeed.Tag -> {
            putString("slug", feed.slug.take(2048))
            "tag"
        }
        ReaderFeed.SearchPicker -> "search_picker"
        is ReaderFeed.Search -> {
            putString("query", feed.query.take(2048))
            putBoolean("sites", feed.sites)
            "search"
        }
        is ReaderFeed.Site -> {
            putLong("blogId", feed.site.blogId)
            putLong("feedId", feed.site.feedId)
            putString("title", feed.site.title.take(2048))
            "site"
        }
        ReaderFeed.Subscriptions -> "subscriptions"
        ReaderFeed.Lists -> "lists"
        ReaderFeed.Interests -> "interests"
        is ReaderFeed.ListStream -> {
            putString("owner", feed.list.owner.take(2048))
            putString("slug", feed.list.slug.take(2048))
            putString("title", feed.list.title.take(2048))
            "list"
        }
    }
    putString("type", type)
}

internal fun Bundle.readerFeed(): ReaderFeed? = when (getString("type")) {
    "discover" -> ReaderFeed.Discover
    "discover_stream" -> ReaderDiscoverChannel.entries.firstOrNull { it.name == getString("channel") }
        ?.let(ReaderFeed::DiscoverStream)
    "following" -> ReaderFeed.Following
    "liked" -> ReaderFeed.Liked
    "saved" -> ReaderFeed.Saved
    "tag_picker" -> ReaderFeed.TagPicker
    "tag" -> getString("slug")?.let(ReaderFeed::Tag)
    "search_picker" -> ReaderFeed.SearchPicker
    "search" -> getString("query")?.let { ReaderFeed.Search(it, getBoolean("sites")) }
    "site" -> ReaderFeed.Site(ReaderSite(getLong("blogId"), getLong("feedId"), getString("title").orEmpty()))
    "subscriptions" -> ReaderFeed.Subscriptions
    "lists" -> ReaderFeed.Lists
    "interests" -> ReaderFeed.Interests
    "list" -> ReaderFeed.ListStream(ReaderList(
        getString("owner").orEmpty(), getString("slug").orEmpty(), getString("title").orEmpty(),
    ))
    else -> null
}
