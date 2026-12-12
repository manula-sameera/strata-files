package dev.strata.files.ui.badges

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.Image
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.badges.InstalledApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppChoice(val pkg: String, val label: String)

private suspend fun launchableApps(context: Context): List<AppChoice> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        .map { AppChoice(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .distinctBy { it.pkg }
        .sortedBy { it.label.lowercase() }
}

/** Picks the app a folder is linked to. [onPick] gets the package, or null for "No app". */
@Composable
fun LinkAppDialog(folderName: String, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<AppChoice>?>(null) { value = launchableApps(context) }
    val shown = apps?.filter { query.isBlank() || it.label.contains(query, ignoreCase = true) }.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Link “$folderName” to app") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search apps") })
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.height(320.dp)) {
                    item {
                        Text(
                            "No app",
                            Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    items(shown, key = { it.pkg }) { app ->
                        val icon by produceState<ImageBitmap?>(null, app.pkg) { value = InstalledApps.icon(context, app.pkg) }
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(app.pkg) }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            val img = icon
                            if (img != null) Image(img, null, Modifier.size(32.dp).clip(RoundedCornerShape(30)))
                            else Spacer(Modifier.size(32.dp))
                            Text(app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

