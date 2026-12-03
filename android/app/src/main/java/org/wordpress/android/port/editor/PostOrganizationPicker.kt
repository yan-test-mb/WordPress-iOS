package org.wordpress.android.port.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.wordpress.android.port.PostChoice
import org.wordpress.android.port.PostChoiceKind
import org.wordpress.android.port.PostOrganization
import org.wordpress.android.port.categoryHierarchy
import org.wordpress.android.port.displayCount

internal class PostChoiceCatalog(private val source: PostOrganization?) {
    val available = source != null
    var canAssignAuthor by mutableStateOf(false)
        private set
    val entries = mutableStateMapOf<PostChoiceKind, List<PostChoice>>()
    val errors = mutableStateMapOf<PostChoiceKind, String>()

    suspend fun loadAuthorPermission() {
        canAssignAuthor = try {
            withContext(Dispatchers.IO) { source?.canAssignAuthor() == true }
        } catch (_: IOException) {
            false
        } catch (_: JSONException) {
            false
        }
    }

    suspend fun load(kind: PostChoiceKind) {
        if (source == null || kind in entries) return
        errors.remove(kind)
        try {
            entries[kind] = withContext(Dispatchers.IO) { source.choices(kind) }
        } catch (_: IOException) {
            errors[kind] = "Couldn't load ${kind.label.lowercase()}."
        } catch (_: JSONException) {
            errors[kind] = "Couldn't read ${kind.label.lowercase()} from WordPress."
        }
    }

    suspend fun add(kind: PostChoiceKind, name: String): PostChoice? {
        val organization = source ?: return null
        return withContext(Dispatchers.IO) { organization.add(kind, name) }.also { choice ->
            entries[kind] = (entries[kind].orEmpty() + choice).distinctBy(PostChoice::id)
        }
    }

    @Composable
    fun summary(kind: PostChoiceKind, selected: List<Long>, empty: String = "None"): String {
        if (selected.isEmpty()) return empty
        val names = entries[kind].orEmpty().associate { it.id to it.displayName() }
        if (selected.any { it !in names }) return "${displayCount(selected.size)} selected"
        return selected.mapNotNull(names::get).joinToString(", ")
    }
}

private fun PostChoice.displayName() = HtmlCompat.fromHtml(name, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

@Composable
internal fun PostOrganizationPicker(
    kind: PostChoiceKind,
    selected: List<Long>,
    catalog: PostChoiceCatalog,
    onSelect: (List<Long>) -> Unit,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable(kind) { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var addError by remember { mutableStateOf<String?>(null) }
    val choices = catalog.entries[kind]
    val single = kind == PostChoiceKind.Author
    LaunchedEffect(kind) { catalog.load(kind) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(kind.label) },
        text = {
            Column {
                val loadError = catalog.errors[kind]
                if (choices == null) {
                    Text(
                        loadError ?: "Loading…",
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (loadError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (loadError != null) {
                        TextButton(onClick = { scope.launch { catalog.load(kind) } }) { Text("Retry") }
                    }
                } else {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it; addError = null },
                        label = { Text("Search ${kind.label.lowercase()}") }, singleLine = true,
                    )
                    val matching = choices.filter { it.displayName().contains(query.trim(), ignoreCase = true) }
                    val rows = if (kind == PostChoiceKind.Categories) {
                        val byId = choices.associateBy(PostChoice::id)
                        val visible = mutableSetOf<Long>()
                        for (match in matching) {
                            var choice: PostChoice? = match
                            while (choice != null && visible.add(choice.id)) {
                                choice = byId[choice.parentId]
                            }
                        }
                        choices.categoryHierarchy().filter { (choice, _) -> choice.id in visible }
                    } else {
                        matching.map { it to 0 }
                    }
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(rows, key = { it.first.id }) { (choice, depth) ->
                            val checked = choice.id in selected
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                    value = checked, role = if (single) Role.RadioButton else Role.Checkbox,
                                ) {
                                    onSelect(
                                        when {
                                            single -> listOf(choice.id)
                                            checked -> selected - choice.id
                                            else -> selected + choice.id
                                        },
                                    )
                                    if (single) dismiss()
                                }.padding(start = (16 * depth.coerceAtMost(6)).dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (single) RadioButton(checked, null) else Checkbox(checked, null)
                                Text(choice.displayName())
                            }
                        }
                    }
                    val newName = query.trim()
                    if (!single && newName.isNotEmpty() && matching.none { it.displayName().equals(newName, true) }) {
                        TextButton(
                            enabled = !adding,
                            onClick = {
                                addError = null
                                adding = true
                                scope.launch {
                                    try {
                                        catalog.add(kind, newName)?.let { onSelect((selected + it.id).distinct()) }
                                        query = ""
                                    } catch (_: IOException) {
                                        addError = "Couldn't add ${kind.singular}."
                                    } catch (_: JSONException) {
                                        addError = "WordPress returned an unexpected response."
                                    } finally {
                                        adding = false
                                    }
                                }
                            },
                        ) { Text("Add ${kind.singular}") }
                    }
                    addError?.let {
                        Text(
                            it,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
    )
}
