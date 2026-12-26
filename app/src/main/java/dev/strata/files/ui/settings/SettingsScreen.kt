package dev.strata.files.ui.settings

import dev.strata.files.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import dev.strata.files.app
import dev.strata.files.root.RootAccess
import dev.strata.files.data.AppSettings
import dev.strata.files.data.ThemeMode
import dev.strata.files.ui.about.AboutSettings
import dev.strata.files.ui.about.LicenceTextScreen
import dev.strata.files.ui.about.LicencesScreen
import dev.strata.files.ui.theme.AccentColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onAppLock: () -> Unit = {}) {
    val context = LocalContext.current
    val repo = context.app.settings
    val s by repo.settings.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    fun set(f: (AppSettings) -> AppSettings) = scope.launch { repo.update(f) }
    // Kept here so Settings is where it was after a licence page closes.
    val scroll = rememberScrollState()
    var page by remember { mutableStateOf<AboutPage?>(null) }
    BackHandler(enabled = page != null) { page = null }
    when (page) {
        AboutPage.LICENCE -> { LicenceTextScreen(stringResource(R.string.app_name), listOf(R.raw.licence_strata), url = null, onBack = { page = null }); return }
        AboutPage.LIBRARIES -> { LicencesScreen(onBack = { page = null }); return }
        null -> Unit
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(scroll)) {
            Header("Appearance")
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Theme", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 8.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = s.themeMode == m,
                            onClick = { set { it.copy(themeMode = m) } },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
                        ) { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Toggle("Dynamic colour", "Match your wallpaper (Material You)", s.dynamicColor) { v -> set { it.copy(dynamicColor = v) } }
            }
            if (!s.dynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    AccentColors.all.forEachIndexed { i, a ->
                        val selected = s.accent == i
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.size(48.dp).background(a.light.primary, CircleShape)
                                    .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                    .clickable { set { it.copy(accent = i) } },
                                contentAlignment = Alignment.Center,
                            ) { if (selected) Icon(Icons.Default.Check, a.name, tint = a.light.onPrimary) }
                            Text(a.name, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }

            Header("Browsing")
            Toggle("Show hidden files", "Files and folders starting with a dot", s.showHidden) { v -> set { it.copy(showHidden = v) } }
            Toggle("Thumbnails", "Previews for images and videos", s.thumbnails) { v -> set { it.copy(thumbnails = v) } }
            Toggle("Folders first", null, s.sort.foldersFirst) { v -> set { it.copy(sort = it.sort.copy(foldersFirst = v)) } }
            ListItem(
                supportingContent = {
                    Text(
                        if (s.openDefaults.isEmpty()) stringResource(R.string.default_apps_none)
                        else pluralStringResource(R.plurals.default_apps_some, s.openDefaults.size, s.openDefaults.size),
                    )
                },
                modifier = Modifier.clickable(enabled = s.openDefaults.isNotEmpty()) {
                    set { it.copy(openDefaults = emptyMap()) }
                    Toast.makeText(context, R.string.default_apps_cleared, Toast.LENGTH_SHORT).show()
                },
            ) { Text(stringResource(R.string.default_apps)) }

            Header("Privacy")
            val lockOn by context.app.lock.config.collectAsStateWithLifecycle()
            ListItem(
                supportingContent = { Text(if (lockOn.enabled) "On · fingerprint, face or screen lock" else "Off") },
                modifier = Modifier.clickable(onClick = onAppLock),
            ) { Text("App lock") }

            Header("Deleting")
            Toggle("Use recycle bin", "Deleted items can be restored from Tools › Recycle bin", s.useTrash) { v -> set { it.copy(useTrash = v) } }

            Header(stringResource(R.string.update_header))
            dev.strata.files.ui.update.UpdateSettings(s.autoUpdateCheck) { v -> set { it.copy(autoUpdateCheck = v) } }

            Header("Advanced")
            Toggle(
                "Root access",
                if (s.rootEnabled) "Browse the whole device as root from the drawer. Changes to system files can break your phone."
                else "For rooted phones: browse system folders, remount, change permissions. Asks your root manager first.",
                s.rootEnabled,
            ) { v ->
                if (!v) {
                    set { it.copy(rootEnabled = false) }
                } else {
                    scope.launch {
                        if (RootAccess.request()) repo.update { it.copy(rootEnabled = true) }
                        else Toast.makeText(context, "Root access was not granted", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            Header(stringResource(R.string.about_header))
            AboutSettings(onLicence = { page = AboutPage.LICENCE }, onLicences = { page = AboutPage.LIBRARIES })
        }
    }
}

/** Pages opened from the About rows. */
private enum class AboutPage { LICENCE, LIBRARIES }

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp))
}

@Composable
private fun Toggle(title: String, body: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.clickable { onChange(!checked) },
        supportingContent = body?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
    ) { Text(title) }
}
