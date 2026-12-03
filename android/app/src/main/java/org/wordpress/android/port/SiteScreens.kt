package org.wordpress.android.port

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun SitesScreen(state: PostingState, posting: PostingViewModel, openNotifications: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val searchTerm = query.trim()
    val results = state.sites.filter {
        it.label.contains(searchTerm, ignoreCase = true) || it.address?.contains(searchTerm, ignoreCase = true) == true
    }
    SettingsPage("My Sites") {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth(),
            label = { Text("Search sites") },
            singleLine = true,
        )
        if (results.isEmpty() && !state.busy) {
            Text(when {
                query.isNotBlank() -> "No matching sites."
                state.signedInToWordPressCom -> "No sites were found for this account."
                else -> "No sites available."
            })
        }
        results.forEach { site ->
            val detail = listOfNotNull(
                site.address,
                "WordPress.com".takeIf { site.wordpressComId != null },
                "Current site".takeIf { site.id == state.site?.id },
            ).joinToString(" · ")
            SettingsRow(site.label, detail, enabled = !state.busy) { posting.selectSite(site.id) }
        }
        if (state.signedInToWordPressCom) {
            TextButton(posting::refreshWordPressComSites, enabled = !state.busy) { Text("Refresh WordPress.com sites") }
            TextButton(openNotifications, enabled = !state.busy) { Text(stringResource(R.string.notifications_title)) }
        }
        Button(posting::showConnect, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Add a site") }
    }
}

@Composable
internal fun DashboardScreen(state: PostingState, posting: PostingViewModel) {
    val site = checkNotNull(state.site)
    SettingsPage("My Site") {
        Text(site.label, style = MaterialTheme.typography.titleLarge)
        site.address?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        TextButton(posting::showSites) { Text("Switch site") }
        HorizontalDivider()
        SettingsRow(
            "Posts",
            if (site.canCreatePost) "View, write, and manage posts" else "View published posts",
            onClick = posting::showPosts,
        )
        for (type in state.customPostTypes) {
            SettingsRow(type.name, enabled = !state.busy) { posting.openCustomPostType(type) }
        }
        if (state.canManageSite) {
            SettingsRow("Site settings", "Edit your site title and tagline", onClick = posting::showSiteSettings)
        }
        site.address?.let { BrowserRow("View site", it) }
    }
}

@Composable
internal fun SiteSettingsScreen(state: PostingState, posting: PostingViewModel) {
    SettingsPage("Site settings") {
        val settings = state.siteSettings
        if (settings == null) {
            if (!state.busy) TextButton(posting::loadSiteSettings) { Text("Try again") }
            return@SettingsPage
        }
        val draft = state.siteSettingsDraft
        val updated = SiteSettings(draft.title?.trim() ?: settings.title, draft.tagline?.trim() ?: settings.tagline)
        Text("General", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            draft.title ?: settings.title,
            { posting.editSiteSettings(draft.copy(title = it.takeUnless { it == settings.title })) },
            Modifier.fillMaxWidth(),
            label = { Text("Site title") },
            singleLine = true,
            enabled = !state.busy,
        )
        OutlinedTextField(
            draft.tagline ?: settings.tagline,
            { posting.editSiteSettings(draft.copy(tagline = it.takeUnless { it == settings.tagline })) },
            Modifier.fillMaxWidth(),
            label = { Text("Tagline") },
            singleLine = true,
            enabled = !state.busy,
        )
        Button(
            { posting.saveSiteSettings(updated) },
            Modifier.fillMaxWidth(),
            enabled = !state.busy && updated != settings,
        ) { Text("Save changes") }
    }
}

@Composable
internal fun MeScreen(state: PostingState, posting: PostingViewModel) {
    var confirm by rememberSaveable(state.site?.id) { mutableStateOf(false) }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    SettingsPage("Me") {
        val site = state.site
        val account = state.account
        if (state.hasAccountSettings) {
            Text(
                account?.displayName?.takeIf(String::isNotBlank) ?: "Signed in to ${checkNotNull(site).label}",
                style = MaterialTheme.typography.titleLarge,
            )
            SettingsRow("Account settings", account?.username, onClick = posting::showAccountSettings)
        } else if (state.isDemo || !state.signedInToWordPressCom) {
            Text(if (state.isDemo) "You’re using the demo site." else "You’re not signed in to a site.")
        }
        SettingsRow("App settings", onClick = posting::showAppSettings)
        BrowserRow("Help & support", "https://wordpress.org/support/")
        BrowserRow("About WordPress", "https://wordpress.org/about/")
        if (site != null && site.wordpressComId == null) {
            TextButton({ confirm = true }, enabled = !state.busy) {
                Text(if (state.isDemo) "Exit demo" else "Disconnect site", color = MaterialTheme.colorScheme.error)
            }
        }
        if (state.signedInToWordPressCom) {
            TextButton({ confirmSignOut = true }, enabled = !state.busy) {
                Text("Sign out of WordPress.com", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirm) {
        val demo = state.isDemo
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (demo) "Exit demo?" else "Disconnect this site?") },
            text = {
                Text(
                    if (demo) "Your local demo posts will be here when you return."
                    else "This removes the connection from this device. It doesn’t change your site or other connections.",
                )
            },
            confirmButton = {
                TextButton({
                    confirm = false
                    posting.disconnect()
                }) { Text(if (demo) "Exit demo" else "Disconnect") }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
        )
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of WordPress.com?") },
            text = { Text("This removes WordPress.com sites from the app without affecting self-hosted connections.") },
            confirmButton = {
                TextButton({
                    confirmSignOut = false
                    posting.signOutWordPressCom()
                }) { Text("Sign out") }
            },
            dismissButton = { TextButton({ confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun AccountSettingsScreen(state: PostingState, posting: PostingViewModel) {
    SettingsPage("Account settings") {
        val account = state.account
        if (account == null) {
            if (!state.busy) TextButton(posting::loadAccount) { Text("Try again") }
            return@SettingsPage
        }
        var name by rememberSaveable(account.displayName) { mutableStateOf(account.displayName) }
        var email by rememberSaveable(account.email) { mutableStateOf(account.email) }
        val updated = account.copy(displayName = name.trim(), email = email.trim())
        Text("Username: ${account.username}")
        OutlinedTextField(
            name, { name = it }, Modifier.fillMaxWidth(),
            label = { Text("Display name") },
            singleLine = true,
            enabled = !state.busy,
        )
        OutlinedTextField(
            email, {
                email = it
                posting.clearAccountEmailError()
            }, Modifier.fillMaxWidth(),
            label = { Text("Email address") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            singleLine = true,
            enabled = !state.busy,
            isError = state.accountEmailError != null,
            supportingText = state.accountEmailError?.let { error -> { Text(error) } },
        )
        Button(
            { posting.saveAccount(updated) },
            Modifier.fillMaxWidth(),
            enabled = !state.busy && updated != account && updated.email.isNotBlank() && updated.displayName.isNotBlank(),
        ) { Text("Save changes") }
    }
}

@Composable
internal fun AppSettingsScreen(appearance: AppAppearance, selectAppearance: (AppAppearance) -> Unit) {
    SettingsPage("App settings") {
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            AppAppearance.entries.forEach { option ->
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = option == appearance,
                        onClick = { selectAppearance(option) },
                        role = Role.RadioButton,
                    ).padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(option == appearance, onClick = null)
                    Text(option.label)
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun SettingsRow(title: String, detail: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Column {
        Column(
            Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (!detail.isNullOrEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun BrowserRow(title: String, url: String) {
    val context = LocalContext.current
    val address = url.toHttpUrlOrNull() ?: return
    SettingsRow(title) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, address.toString().toUri()))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser is available.", Toast.LENGTH_SHORT).show()
        }
    }
}
