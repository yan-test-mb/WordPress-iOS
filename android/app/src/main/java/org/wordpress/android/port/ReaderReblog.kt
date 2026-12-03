package org.wordpress.android.port

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.wordpress.android.port.editor.EditorBlock
import org.wordpress.android.port.editor.GutenbergCodec

internal data class ReaderReblogDraft(val siteId: String, val title: String, val body: String, val id: String = UUID.randomUUID().toString()) {
    companion object {
        fun from(post: ReaderPost, siteId: String): ReaderReblogDraft {
            val title = Jsoup.parse(post.titleHtml).text()
            val excerpt = Jsoup.parse(post.excerptHtml).text()
            val blocks = buildList {
                post.image.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
                    ?.let { add(EditorBlock.Image(GutenbergCodec.nextId(), url = it.toString())) }
                val citation = post.url.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
                    ?.let { Element("a").attr("href", it.toString()).text(title.ifBlank { it.host }).outerHtml() }.orEmpty()
                when {
                    excerpt.isNotBlank() -> add(EditorBlock.Quote(GutenbergCodec.nextId(), GutenbergCodec.escapeHtml(excerpt), citation))
                    citation.isNotBlank() -> add(EditorBlock.Paragraph(GutenbergCodec.nextId(), citation))
                }
            }
            return ReaderReblogDraft(siteId, title, GutenbergCodec.serialize(blocks))
        }
    }
}

internal val readerReblogDraftSaver = listSaver<ReaderReblogDraft?, String>(
    save = { it?.let { draft -> listOf(draft.siteId, draft.title, draft.body, draft.id) }.orEmpty() },
    restore = { ReaderReblogDraft(it[0], it[1], it[2], it[3]) },
)

@Composable
internal fun ReaderReblogPicker(
    post: ReaderPost,
    posting: PostingViewModel,
    openDraft: (ReaderReblogDraft) -> Unit,
    dismiss: () -> Unit,
    manageSites: () -> Unit,
) {
    val state = posting.state
    val sites = posting.readerReblogSites
    var search by rememberSaveable(post.key) { mutableStateOf("") }
    val select: (SiteSummary) -> Unit = {
        posting.prepareReaderReblogDraft(post, it.id)?.let(openDraft)
    }
    LaunchedEffect(post.key) { posting.prepareReaderReblogSites() }
    LaunchedEffect(sites, state.busy) {
        if (!state.busy) sites.singleOrNull()?.let(select)
    }
    val loading = state.busy || !posting.readerReblogSitesLoaded && state.error == null
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Reblog") },
        text = {
            Column {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error != null -> {
                        Text(state.error, color = MaterialTheme.colorScheme.error)
                        TextButton(posting::refreshWordPressComSites) { Text("Try again") }
                    }
                    sites.isEmpty() -> Text("You need a WordPress.com site you can publish to before you can reblog.")
                    sites.size > 1 -> {
                        OutlinedTextField(
                            search, { search = it }, Modifier.fillMaxWidth(),
                            label = { Text("Search sites") }, singleLine = true,
                        )
                        LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            items(sites.filter { it.label.contains(search.trim(), ignoreCase = true) }, key = SiteSummary::id) { site ->
                                TextButton({ select(site) }, Modifier.fillMaxWidth()) { Text(site.label) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!loading && sites.isEmpty() && state.error == null) TextButton(manageSites) { Text("Manage sites") }
        },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
    )
}
