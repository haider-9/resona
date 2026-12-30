package dev.haider.resona

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.sin

private val accent = Color(0xFFCDB1FF)
private val quiet = Color(0xFFB4AFC1)
private val backdrop = Color(0xFF0B0B11)
private val card = Color(0xFF13131C)
private val colors = darkColorScheme(primary = accent, onPrimary = Color(0xFF241338),
    background = backdrop, surface = card, onSurface = Color.White, onBackground = Color.White)

class MainActivity : ComponentActivity() {
    private val model by viewModels<PlayerModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Resona(model, false) }
    }
}

class LockPlayerActivity : ComponentActivity() {
    private val model by viewModels<PlayerModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Resona(model, true) }
    }
}

@Composable
private fun Resona(model: PlayerModel, locked: Boolean) {
    LifecycleResumeEffect(model) {
        model.refreshPreferences()
        onPauseOrDispose { }
    }
    MaterialTheme(colorScheme = colors) {
        val notices = remember { SnackbarHostState() }
        LaunchedEffect(model.error) {
            model.error?.let {
                notices.showSnackbar(it, withDismissAction = true, duration = SnackbarDuration.Short)
                model.error = null
            }
        }
        Scaffold(snackbarHost = { SnackbarHost(notices) }, containerColor = backdrop) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
                when {
                    locked -> LockPage(model)
                    model.editing != null -> Editor(model)
                    else -> Library(model)
                }
                if (model.busy) {
                    BackHandler {}
                    Surface(Modifier.fillMaxSize().clickable(enabled = true) {}, color = backdrop.copy(.82f)) {
                        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                }
            }
        }
    }
}

@Composable
fun Glyph(image: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(image, label) }
}

@Composable
private fun Library(model: PlayerModel) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::add)
    val add = { picker.launch(arrayOf("audio/mpeg", "audio/mp3")) }
    var showWaves by rememberSaveable { mutableStateOf(false) }
    if (showWaves) {
        WaveDialog(model.waves, dismiss = { showWaves = false }) {
            model.saveWaves(it)
            showWaves = false
        }
    }
    var onlyLiked by rememberSaveable { mutableStateOf(false) }
    val visible = model.songs.filter { !onlyLiked || it.uri.toString() in model.favorites }
    val active = model.current ?: model.songs.firstOrNull()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Resona", fontWeight = FontWeight.Bold, fontSize = 30.sp, letterSpacing = (-1).sp,
                modifier = Modifier.weight(1f))
            if (active != null && model.recovery == null) {
                Glyph(Icons.Rounded.GraphicEq, "Organic waves") { showWaves = true }
                Glyph(Icons.Rounded.Lock, "Open lock player") {
                    if (model.current == null) model.select(active, false)
                    context.startActivity(Intent(context, LockPlayerActivity::class.java))
                }
                FilledTonalButton(onClick = add) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Text(" MP3s")
                }
            }
        }
        val backup = model.recovery
        if (backup != null) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Recover your original", style = MaterialTheme.typography.headlineSmall)
                Text("An edit was interrupted. Restore the saved original before continuing.")
                Text(model.songs.find { it.uri == backup }?.title ?: "MP3", color = quiet)
                Button(onClick = { model.write(true) }, enabled = model.player != null) { Text("Restore original") }
            }
        } else if (active == null) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(184.dp).background(Brush.radialGradient(listOf(
                    Color(0xFF5B497C), Color.Transparent))), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Album, null, Modifier.size(112.dp), tint = accent)
                }
                Text("Your music, your covers", fontSize = 25.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text("Open songs from your phone to play them or change their cover art.",
                    textAlign = TextAlign.Center, color = quiet)
                Spacer(Modifier.height(26.dp))
                Button(onClick = add) { Text("Choose MP3s", Modifier.padding(6.dp)) }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                item { PlayerCard(model, active) }
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        FilterChip(selected = onlyLiked, onClick = { onlyLiked = !onlyLiked },
                            label = { Text("Favorites") })
                    }
                }
                if (visible.isEmpty()) item { Text("Tap a heart to add a favorite.", Modifier.padding(20.dp), color = quiet) }
                items(visible, key = { it.uri.toString() }) { track ->
                    Row(Modifier.fillMaxWidth().clickable { model.select(track) }
                        .padding(start = 20.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Artwork(model, track.uri, 52.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(track.title, color = if (track == model.current) accent else Color.White,
                                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist.ifBlank { "Unknown artist" }, color = quiet, fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Glyph(Icons.Rounded.Edit, "Change cover for ${track.title}") { model.startEdit(track) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LockPage(model: PlayerModel) {
    val activity = LocalContext.current as LockPlayerActivity
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
        Color(0xFF04050B), Color(0xFF090C18), Color(0xFF232541), Color(0xFF0D1021))))) {
        Canvas(Modifier.fillMaxSize()) {
            repeat(3) { layer ->
                val path = Path()
                path.moveTo(0f, size.height)
                for (i in 0..100) {
                    val y = .80f + layer * .055f + .034f * sin(i * .054f + layer * 2f) +
                        .009f * sin(i * .19f + layer) + .002f * sin(i * 1.15f)
                    path.lineTo(size.width * i / 100, size.height * y)
                }
                path.lineTo(size.width, size.height)
                path.close()
                drawPath(path, Color(0xFF050818).copy(alpha = .4f + .23f * layer))
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
            Icon(Icons.Rounded.Lock, null, tint = quiet)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Clock("h:mm", "HH:mm", 78)
                Clock("EEE, MMM d", "EEE, MMM d", 19)
            }
            val track = model.current
            if (track != null) PlayerCard(model, track)
            else Text("Open a song in Resona", color = quiet)
            TextButton(onClick = { activity.finish() }) { Text("Close player") }
        }
    }
}

@Composable
private fun Clock(short: String, long: String, size: Int) {
    AndroidView(factory = { context ->
        TextClock(context).apply {
            format12Hour = short
            format24Hour = long
            typeface = android.graphics.Typeface.create("sans-serif-light", 0)
            textSize = size.toFloat()
            setTextColor(android.graphics.Color.WHITE)
        }
    })
}

@Composable
private fun Artwork(model: PlayerModel, uri: Uri, size: Dp, onTint: ((Color?) -> Unit)? = null) {
    val cover by produceState<android.graphics.Bitmap?>(null, uri, model.revision, size) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { model.store.artwork(uri, if (size > 60.dp) 360 else 160) }.getOrNull()
        }
    }
    if (onTint != null) {
        LaunchedEffect(cover) {
            onTint(cover?.let { image ->
                val swatch = android.graphics.Bitmap.createScaledBitmap(image, 1, 1, true)
                val tint = Color(swatch.getPixel(0, 0))
                if (swatch !== image) swatch.recycle()
                tint
            })
        }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(18)).background(Color(0xFF312A40)),
        contentAlignment = Alignment.Center) {
        cover?.let { Image(it.asImageBitmap(), "Current cover", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Icon(Icons.Rounded.Album, null, Modifier.fillMaxSize(.6f), tint = accent)
    }
}

// Fallback for disabled animations and Battery Saver.
@Composable
fun StaticAura(tint: Color?) {
    Canvas(Modifier.fillMaxSize()) {
        val palette = listOf(Color(0xFFFFA89D), Color(0xFFB295FF), Color(0xFF72B9FF),
            Color(0xFFAA75E8), Color(0xFFFFA89D)).map { if (tint == null) it else lerp(it, tint, .32f) }
        val width = size.width
        val height = size.height
        val ink = Brush.sweepGradient(palette, center)
        val margin = 12.dp.toPx()
        repeat(3) { i ->
            val shift = i * 5.dp.toPx()
            val path = Path().apply {
                moveTo(margin, height * .34f)
                cubicTo(-shift, height * .14f, width * .20f, -shift, width * .38f, margin + shift)
                cubicTo(width * .66f, height * .23f, width * .72f, -shift, width * .85f, margin + shift)
                cubicTo(width, height * .19f, width - shift, height * .34f, width - margin, height * .54f)
                cubicTo(width + shift, height * .85f, width * .76f, height + shift, width * .64f, height - margin - shift)
                cubicTo(width * .42f, height * .78f, width * .32f, height + shift, width * .17f, height - margin - shift)
                cubicTo(-shift, height * .83f, margin + shift, height * .63f, margin, height * .34f)
                close()
            }
            drawPath(path, ink, alpha = .23f + i * .17f)
        }
    }
}

@Composable
private fun PlayerCard(model: PlayerModel, track: Track) {
    val player = model.player
    val liked = track.uri.toString() in model.favorites
    var tint by remember(track) { mutableStateOf<Color?>(null) }
    Box(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 520.dp).fillMaxWidth()) {
        Box(Modifier.matchParentSize()) {
            OrganicAura(tint, model.playing && !model.busy, model.waves)
        }
        Column(Modifier.padding(horizontal = 26.dp, vertical = 38.dp).fillMaxWidth()
            .background(card, RoundedCornerShape(28.dp)).padding(horizontal = 16.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(model, track.uri, 82.dp) { tint = it }
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(track.title, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(track.artist.ifBlank { "Unknown artist" }, color = quiet, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Glyph(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (liked) "Remove favorite" else "Add favorite") { model.favorite(track) }
            }
            Seek(model, track)
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                CompositionLocalProvider(LocalContentColor provides if (model.shuffle) accent else quiet) {
                    Glyph(Icons.Rounded.Shuffle, "Shuffle") { player?.shuffleModeEnabled = !model.shuffle }
                }
                Glyph(Icons.Rounded.SkipPrevious, "Previous") { player?.seekToPrevious() }
                FilledIconButton(onClick = model::toggle, modifier = Modifier.size(52.dp), shape = CircleShape) {
                    Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (model.playing) "Pause" else "Play", Modifier.size(30.dp))
                }
                Glyph(Icons.Rounded.SkipNext, "Next") { player?.seekToNext() }
                CompositionLocalProvider(LocalContentColor provides if (model.repeat != 0) accent else quiet) {
                    Glyph(if (model.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        "Repeat") { player?.repeatMode = (model.repeat + 1) % 3 }
                }
            }
        }
    }
}

private fun timestamp(millis: Long) = String.format(Locale.ROOT, "%d:%02d", millis / 60000, millis / 1000 % 60)

@Composable
private fun Seek(model: PlayerModel, track: Track) {
    val player = model.player ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var position by remember(track) { mutableLongStateOf(0L) }
    var total by remember(track) { mutableLongStateOf(0L) }
    var dragging by remember(track) { mutableStateOf<Float?>(null) }
    val playing = model.playing
    LaunchedEffect(player, track, lifecycle, playing, model.playbackState) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                position = player.currentPosition.coerceAtLeast(0)
                total = player.duration.coerceAtLeast(0)
                delay(500)
            } while (playing || (player.playbackState == Player.STATE_BUFFERING))
        }
    }
    val value = dragging ?: position.toFloat()
    Slider(value.coerceIn(0f, total.coerceAtLeast(1).toFloat()), onValueChange = { dragging = it },
        valueRange = 0f..total.coerceAtLeast(1).toFloat(), enabled = total > 0,
        onValueChangeFinished = {
            position = (dragging ?: value).toLong()
            player.seekTo(position)
            dragging = null
        })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(timestamp(value.toLong()), fontSize = 12.sp, color = quiet)
        Text(timestamp(total), fontSize = 12.sp, color = quiet)
    }
}
