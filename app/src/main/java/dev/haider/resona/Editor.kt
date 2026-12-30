package dev.haider.resona

import android.graphics.Bitmap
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
fun Editor(model: PlayerModel) {
    val track = model.editing ?: return
    val selection = model.preview
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> model.choose(uri = uri) }
    }
    val focus = LocalFocusManager.current
    val find = { focus.clearFocus(); model.search() }
    val back = {
        if (selection != null) {
            model.preview = null
            model.source = null
        } else model.closeEdit()
    }
    BackHandler(enabled = !model.busy, onBack = back)
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.AutoMirrored.Rounded.ArrowBack, "Back", back)
            Column(Modifier.weight(1f)) {
                Text(if (selection == null) "Choose a cover" else "Preview cover",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (selection != null) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Image(selection.asImageBitmap(), "Selected cover", Modifier.widthIn(max = 380.dp)
                    .fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surface), contentScale = ContentScale.Fit)
                val source = model.source
                val uriHandler = LocalUriHandler.current
                if (source != null) {
                    Text(source.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (source.source.startsWith("https://")) {
                        TextButton(onClick = {
                            runCatching { uriHandler.openUri(source.source) }
                                .onFailure { model.error = "Unable to open the source page." }
                        }) { Text("View image source") }
                    }
                }
                Text("Saving replaces the front cover in this MP3. The audio stays unchanged.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { model.write() }, enabled = model.player != null && !model.busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Save to MP3") }
                TextButton(onClick = back) { Text("Choose another image") }
            }
            return
        }
        OutlinedButton(onClick = { picker.launch(arrayOf("image/*")) },
            modifier = Modifier.fillMaxWidth().height(50.dp), enabled = !model.loading) {
            Icon(Icons.Rounded.PhotoLibrary, null)
            Text("Choose from device", modifier = Modifier.padding(start = 12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 12.dp)) {
            listOf(true to "Albums", false to "Images").forEach { (album, label) ->
                FilterChip(selected = model.albums == album, onClick = {
                    model.albums = album
                    model.resetResults()
                }, label = { Text(label) }, enabled = !model.loading)
            }
        }
        OutlinedTextField(value = model.query, onValueChange = {
            model.query = it.take(180)
            model.resetResults()
        }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !model.loading,
            label = { Text(if (model.albums) "Album or artist" else "Search images") },
            trailingIcon = { Glyph(Icons.Rounded.Search, "Search", find) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { find() }))
        Text(if (model.albums) "MusicBrainz and Cover Art Archive" else "Wikimedia Commons",
            modifier = Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.labelMedium)
        if (model.searching || model.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        model.message?.let { Text(it, Modifier.padding(vertical = 14.dp)) }
        key(model.results) {
            LazyVerticalGrid(columns = GridCells.Adaptive(132.dp), modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 10.dp)) {
                items(model.results) { candidate ->
                    ResultTile(candidate, !model.loading) { model.choose(result = candidate) }
                }
            }
        }
    }
}

@Composable
private fun ResultTile(result: ResultImage, enabled: Boolean, choose: () -> Unit) {
    var failed by remember(result) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(null, result) {
        try { value = CoverSearch.bitmap(result.thumb, 360) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = choose)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
            val image = bitmap
            when {
                image != null -> Image(image.asImageBitmap(), result.label, Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop)
                failed -> Text("No preview", style = MaterialTheme.typography.labelSmall)
                else -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        Text(result.label, Modifier.padding(top = 5.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall)
    }
}
