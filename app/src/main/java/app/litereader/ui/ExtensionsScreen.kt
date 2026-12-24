package app.litereader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.litereader.ext.ExtensionStatus

private fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionsScreen(vm: ExtensionsViewModel, onClose: () -> Unit) {
    var editSource by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Readers") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = { TextButton(onClick = { vm.loadIndex(); vm.refreshInstalled() }) { Text("Refresh") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "LiteReader opens each kind of file with a small add-on called a reader. " +
                        "Install only the ones you need. They come from the source below.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            if (!vm.canInstall) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Android needs your permission before LiteReader can install readers.")
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { vm.openInstallSettings() }) { Text("Allow installs") }
                        }
                    }
                }
            }

            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Source", style = MaterialTheme.typography.labelMedium)
                        Text(vm.indexUrl, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { editSource = true }) { Text("Change") }
                }
            }

            if (vm.loading) {
                item { CircularProgressIndicator() }
            }
            vm.indexError?.let { err ->
                item {
                    Column {
                        Text(err, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { vm.loadIndex() }) { Text("Try again") }
                    }
                }
            }
            if (!vm.loading && vm.indexError == null && vm.rows.isEmpty()) {
                item { Text("The source lists no readers yet.") }
            }

            items(vm.rows, key = { it.packageName }) { row -> ExtensionCard(vm, row) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (editSource) {
        var text by remember { mutableStateOf(vm.indexUrl) }
        AlertDialog(
            onDismissRequest = { editSource = false },
            title = { Text("Extension source") },
            text = {
                Column {
                    Text(
                        "Address (https) of the index.json of a GitHub repository that publishes LiteReader readers. " +
                            "Readers must be signed with the same key as this app.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("index.json address") })
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.changeSource(text); editSource = false }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.changeSource(null); editSource = false }) { Text("Use default") }
                    TextButton(onClick = { editSource = false }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun ExtensionCard(vm: ExtensionsViewModel, row: ExtensionRow) {
    val busy = vm.busy[row.packageName]
    val error = vm.errors[row.packageName]
    val inst = row.installed

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium)
            row.remote?.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            val meta = buildList {
                add("Opens: " + row.formats.joinToString(", ") { it.uppercase() })
                row.remote?.let { r -> if (r.sizeBytes > 0) add(formatSize(r.sizeBytes)) }
                inst?.let { add("installed v${it.versionName}") }
            }.joinToString("  ·  ")
            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (inst != null && inst.status == ExtensionStatus.WRONG_SIGNATURE) {
                Text(
                    "Not trusted: signed with a different key than LiteReader, so it is ignored.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (inst != null && inst.status == ExtensionStatus.API_MISMATCH) {
                Text(
                    "Built for a different LiteReader version. Update it.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (row.needsNewerApp) {
                Text("Needs a newer LiteReader.", style = MaterialTheme.typography.bodySmall)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            Spacer(Modifier.height(8.dp))
            when (busy) {
                is Busy.Downloading -> {
                    if (busy.total > 0) {
                        LinearProgressIndicator(progress = { (busy.done.toFloat() / busy.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text("Downloading…", style = MaterialTheme.typography.labelSmall)
                }
                Busy.Installing -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Installing… confirm in the Android dialog", style = MaterialTheme.typography.labelSmall)
                }
                null -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val remote = row.remote
                    if (remote != null && !row.needsNewerApp) {
                        if (inst == null) {
                            Button(onClick = { vm.install(remote) }) { Text("Install") }
                        } else if (row.updateAvailable || inst.status == ExtensionStatus.API_MISMATCH) {
                            Button(onClick = { vm.install(remote) }) { Text("Update to v${remote.versionName}") }
                        }
                    }
                    if (inst != null) {
                        OutlinedButton(onClick = { vm.uninstall(inst.packageName) }) { Text("Remove") }
                    }
                }
            }
        }
    }
}
