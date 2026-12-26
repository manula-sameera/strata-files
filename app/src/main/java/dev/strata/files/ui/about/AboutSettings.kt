package dev.strata.files.ui.about

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.strata.files.BuildConfig
import dev.strata.files.R

private const val DEVELOPER_PAGE = "https://github.com/manula-sameera"
private const val SOURCE_PAGE = "https://github.com/${BuildConfig.UPDATE_REPO}"

/** The "About" rows of Settings: version, developer, source code and licences. */
@Composable
fun AboutSettings(onLicence: () -> Unit, onLicences: () -> Unit) {
    val context = LocalContext.current
    ListItem(supportingContent = { Text(stringResource(R.string.about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)) }) {
        Text(stringResource(R.string.about_version))
    }
    LinkRow(stringResource(R.string.about_developer), stringResource(R.string.about_developer_name)) { context.openPage(DEVELOPER_PAGE) }
    LinkRow(stringResource(R.string.about_source), SOURCE_PAGE.removePrefix("https://")) { context.openPage(SOURCE_PAGE) }
    LinkRow(stringResource(R.string.about_report), stringResource(R.string.about_report_body)) { context.openPage("$SOURCE_PAGE/issues") }
    ListItem(modifier = Modifier.clickable(onClick = onLicence), supportingContent = { Text(stringResource(R.string.about_licence_body)) }) {
        Text(stringResource(R.string.about_licence))
    }
    ListItem(modifier = Modifier.clickable(onClick = onLicences), supportingContent = { Text(stringResource(R.string.about_licences_body)) }) {
        Text(stringResource(R.string.about_licences))
    }
}

@Composable
private fun LinkRow(title: String, body: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        supportingContent = { Text(body) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) },
    ) { Text(title) }
}
