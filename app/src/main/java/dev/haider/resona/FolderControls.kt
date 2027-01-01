package dev.haider.resona

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class ImportActions(val files: () -> Unit, val folder: () -> Unit, val manage: () -> Unit)

@Composable
internal fun importActions(model: PlayerModel): ImportActions {
    var manage by rememberSaveable { mutableStateOf(false) }
    var options by rememberSaveable { mutableStateOf(false) }
    var recursive by rememberSaveable { mutableStateOf(true) }
    var reconnect by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(MusicPicker()) { picked ->
        if (picked.uris.isNotEmpty()) model.library.start(files = picked)
    }
    val tree = rememberLauncherForActivityResult(FolderPicker()) { picked ->
        picked.uris.singleOrNull()?.let { uri ->
            if (reconnect != null && reconnect != uri.toString()) {
                model.error = "Choose the same folder to reconnect, or use Add folder."
            } else {
                val root = model.snapshot.sources.find { it.uri == uri.toString() }
                    ?: Source(uri.toString(), "Music", recursive, "", false, false)
                model.library.start(source = root.copy(recursive = recursive), flags = picked.flags)
            }
        }
        reconnect = null
    }
    if (options) AlertDialog(onDismissRequest = { options = false }, title = { Text("Add folder") }, text = {
        Column {
            Text("Choose a music folder in Files. If Android blocks a storage root, choose a Music subfolder.")
            Row(Modifier.fillMaxWidth().clickable { recursive = !recursive }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(recursive, onCheckedChange = { recursive = it })
                Text("Include subfolders")
            }
        }
    }, confirmButton = { Button(onClick = { options = false; tree.launch(null) }) { Text("Choose folder") } },
        dismissButton = { TextButton(onClick = { options = false }) { Text("Cancel") } })
    if (manage) AlertDialog(onDismissRequest = { manage = false }, title = { Text("Manage folders") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (model.snapshot.sources.isEmpty()) Text("No folders added yet.")
            model.snapshot.sources.forEach { root ->
                Text(root.name, style = MaterialTheme.typography.titleMedium)
                Text("${root.count} tracks · ${root.status}", color = c.onSurfaceVariant)
                Text(if (root.recursive) "Includes subfolders" else "Top level only")
                Row {
                    TextButton(onClick = { manage = false; model.library.start(source = root) }) { Text("Rescan") }
                    TextButton(onClick = {
                        reconnect = root.uri
                        recursive = root.recursive
                        manage = false
                        tree.launch(Uri.parse(root.uri))
                    }) { Text("Reconnect") }
                }
                TextButton(onClick = { manage = false; model.library.remove(root) }) { Text("Remove from library") }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
            }
            Text("Removing a folder keeps the original files and playlist references.")
        }
    }, confirmButton = { TextButton(onClick = { manage = false }) { Text("Done") } })
    return ImportActions({ picker.launch(Unit) }, { reconnect = null; recursive = true; options = true }, { manage = true })
}

@Composable
internal fun AddMenu(actions: ImportActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Action(Icons.Rounded.Add, "Add music") { expanded = true }
        DropdownMenu(expanded, { expanded = false }, shape = panelShape) {
            DropdownMenuItem({ Text("Add folder") }, { expanded = false; actions.folder() })
            DropdownMenuItem({ Text("Choose audio files") }, { expanded = false; actions.files() })
            DropdownMenuItem({ Text("Manage folders") }, { expanded = false; actions.manage() })
        }
    }
}

@Composable
internal fun ScanNotice(model: PlayerModel) {
    val state = model.snapshot
    if (state.status != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(state.status, Modifier.weight(1f).padding(horizontal = 10.dp))
            TextButton(onClick = model.library::cancel) { Text("Cancel") }
        }
    } else if (state.summary != null) {
        Surface(Modifier.fillMaxWidth(), color = c.surfaceContainerLow) {
            Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(state.summary, style = MaterialTheme.typography.bodyMedium)
                Row {
                    if (state.loadError) {
                        TextButton(onClick = model.library::reload) { Text("Retry loading") }
                    } else {
                        if (state.songs.isNotEmpty()) TextButton(onClick = {
                            model.viewAll = true
                            model.library.dismiss()
                        }) { Text("View all ${state.songs.size} tracks") }
                        TextButton(onClick = model.library::dismiss) { Text("Dismiss") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Recovery(model: PlayerModel, target: Uri) {
    val tree = DocumentsContract.isTreeUri(target)
    val files = rememberLauncherForActivityResult(MusicPicker()) { model.library.reconnectRecovery(it, target) }
    val folders = rememberLauncherForActivityResult(FolderPicker()) { model.library.reconnectRecovery(it, target) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.Center) {
        Text("Restore original", style = MaterialTheme.typography.headlineSmall)
        Text("A cover edit was interrupted. Your original MP3 is backed up. Restore it before continuing. If access expired, reselect the original " +
            if (tree) "folder." else "file.", Modifier.padding(vertical = 18.dp))
        Button(onClick = { model.write(restore = true) }) { Text("Restore original") }
        TextButton(onClick = { if (tree) folders.launch(null) else files.launch(Unit) }) { Text("Reconnect") }
        model.snapshot.summary?.let { Text(it) }
    }
}
