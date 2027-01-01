package dev.haider.resona

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun Editor(model: PlayerModel) {
    val track = model.editing ?: return
    val selection = model.preview
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> model.choose(uri = uri) }
    }
    val focus = LocalFocusManager.current
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val find = {
        focus.clearFocus()
        if (!model.searching && model.query.isNotBlank()) {
            model.search()
            scope.launch { grid.scrollToItem(0) }
        }
        Unit
    }
    val back = {
        if (selection != null) {
            model.preview = null
            model.source = null
        } else model.closeEdit()
    }
    BackHandler(enabled = !model.busy, onBack = back)
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = back)
            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                Text(if (selection == null) "Choose a cover" else "Preview cover", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = c.primary)
            }
        }
        if (selection != null) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Image(selection.asImageBitmap(), "Selected cover", Modifier.widthIn(max = 380.dp)
                    .fillMaxWidth().aspectRatio(1f).clip(panelShape)
                    .background(c.surfaceContainerHigh), contentScale = ContentScale.Fit)
                val source = model.source
                val uriHandler = LocalUriHandler.current
                if (source != null) {
                    Text(source.label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    if (source.credit.isNotBlank()) Text(source.credit, style = MaterialTheme.typography.bodySmall)
                    if (source.source.startsWith("https://")) {
                        TextButton(onClick = {
                            runCatching { uriHandler.openUri(source.source) }
                                .onFailure { model.error = "Unable to open the source page." }
                        }) { Text("View image source") }
                    }
                }
                Text("Saving replaces the front cover in this MP3. The audio stays unchanged.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                if (model.checking) Text("Checking write access…")
                else if (model.writable == null) Text("Read-only. Reselect this MP3 or its writable folder in Files, then reopen the editor.", color = c.error)
                Button(onClick = { model.write() }, enabled = model.player != null && model.writable != null && !model.busy,
                    modifier = Modifier.fillMaxWidth().height(54.dp), shape = controlShape) { Text("Save to MP3") }
                TextButton(onClick = back) { Text("Choose another image") }
            }
            return
        }
        val choose = { picker.launch(arrayOf("image/*")) }
        LazyVerticalGrid(columns = GridCells.Adaptive(132.dp), state = grid, modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 10.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    OutlinedButton(onClick = choose, modifier = Modifier.fillMaxWidth().height(52.dp),
                        enabled = !model.loading, shape = controlShape) {
                        Icon(Icons.Rounded.PhotoLibrary, null)
                        Text("Choose from device", Modifier.padding(start = 12.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 10.dp)) {
                        ArtworkSource.entries.forEach { provider ->
                            FilterChip(selected = model.artworkSource == provider, onClick = {
                                if (model.artworkSource != provider) {
                                    model.resetResults()
                                    model.artworkSource = provider
                                }
                            }, label = { Text(provider.label) }, shape = controlShape)
                        }
                    }
                    Text(model.artworkSource.description,
                        style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
                    OutlinedTextField(value = model.query, onValueChange = {
                        model.resetResults()
                        model.query = it.take(180)
                    }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), singleLine = true,
                        label = { Text(if (model.artworkSource == ArtworkSource.ALBUMS) "Song, album or artist" else "Search images") },
                        trailingIcon = {
                            IconButton(enabled = model.query.isNotBlank() && !model.searching && !model.loading, onClick = find) {
                                Icon(Icons.Rounded.Search, "Search")
                            }
                        }, shape = controlShape, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { find() }))
                    Button(onClick = find, enabled = model.query.isNotBlank() && !model.searching && !model.loading,
                        modifier = Modifier.fillMaxWidth(), shape = controlShape) { Text("Find cover online") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = {
                            focus.clearFocus()
                            runCatching { browser.openUri(browserSearch(model.query)) }
                                .onFailure { model.error = "Unable to open the browser." }
                        }, enabled = model.query.isNotBlank()) { Text("Google Images ↗") }
                        TextButton(enabled = !model.loading, onClick = {
                            // Read only on this explicit tap. Never follow a clipboard URL or file path.
                            val uri = runCatching {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard.primaryClip?.getItemAt(0)?.uri
                            }.getOrNull()
                            if (uri?.scheme == "content") model.choose(uri = uri)
                            else model.error = "Use Copy image in your browser, or download it and tap Choose from device."
                        }) { Text("Paste image") }
                    }
                    TextButton(onClick = choose, enabled = !model.loading) { Text("Choose downloaded image") }
                    if (model.searching) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(model.searchStatus, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = model::resetResults) { Text("Cancel") }
                    }
                    if (model.searching || model.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    model.message?.let {
                        Text(it, Modifier.padding(top = 8.dp), color = c.onSurfaceVariant)
                        TextButton(onClick = model::retrySearch, enabled = !model.searching && !model.loading) { Text("Retry") }
                    }
                }
            }
            items(model.results, key = { it.result.thumb }) { tile ->
                Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = !model.loading) {
                    model.choose(result = tile.result)
                }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp))
                        .background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                        if (tile.bitmap != null) Image(tile.bitmap.asImageBitmap(), tile.result.label,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Text("Preview failed · Tap to open", Modifier.padding(8.dp), style = MaterialTheme.typography.labelSmall)
                    }
                    Text(tile.result.label, Modifier.padding(top = 6.dp), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (model.more.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { model.search(append = true) }, enabled = !model.loading && !model.searching) {
                    Text("More images")
                }
            }
        }
    }
}
