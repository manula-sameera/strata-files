package dev.strata.files.ui.about

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.strata.files.R

/** The open-source code in the app; each entry opens its licence and notices. */
@Composable
fun LicencesScreen(onBack: () -> Unit) {
    var open by remember { mutableStateOf<OpenSource?>(null) }
    val list = rememberLazyListState()
    BackHandler { if (open != null) open = null else onBack() }
    val library = open
    if (library != null) {
        LicenceTextScreen(library.name, library.texts, library.url, onBack = { open = null })
        return
    }
    TitledPage(stringResource(R.string.about_licences), onBack) { modifier ->
        LazyColumn(modifier.fillMaxSize(), state = list) {
            items(openSourceLibraries, key = { it.name }) { lib ->
                ListItem(
                    modifier = Modifier.clickable { open = lib },
                    supportingContent = { Text("${lib.by}\n${lib.licence}") },
                ) { Text(lib.name) }
            }
        }
    }
}

/** One licence, preceded by the notices its authors ask to be shown. */
@Composable
fun LicenceTextScreen(title: String, @RawRes texts: List<Int>, url: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val body = remember(texts) {
        texts.joinToString("\n\n\n") { id -> context.resources.openRawResource(id).bufferedReader().use { it.readText() }.trim('\n') }
    }
    TitledPage(title, onBack, action = {
        if (url != null) IconButton(onClick = { context.openPage(url) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.about_website)) }
    }) { modifier ->
        SelectionContainer(modifier) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TitledPage(title: String, onBack: () -> Unit, action: @Composable () -> Unit = {}, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { action() },
            )
        },
    ) { padding -> content(Modifier.padding(padding)) }
}

/** Opens a web page in the browser. */
internal fun Context.openPage(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
        .onFailure { Toast.makeText(this, R.string.about_no_browser, Toast.LENGTH_SHORT).show() }
}
