package dev.haider.resona

import android.content.Intent
import android.os.Bundle
import android.widget.TextClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private val model by viewModels<PlayerModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Resona(model, locked = false) }
    }
}

class LockPlayerActivity : ComponentActivity() {
    private val model by viewModels<PlayerModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Resona(model, locked = true) }
    }
}

@Composable
private fun Resona(model: PlayerModel, locked: Boolean) {
    var artworkTint by remember { mutableStateOf<Color?>(null) }
    LifecycleResumeEffect(model) {
        model.refreshPreferences()
        onPauseOrDispose { }
    }
    ResonaTheme(model.appearance.toPrefs(), artwork = artworkTint) {
        if (!locked && model.recovery == null && !model.busy && model.editing == null) UpdateDialog(model.updates)
        val notices = remember { SnackbarHostState() }
        LaunchedEffect(model.error) {
            model.error?.let {
                notices.showSnackbar(it, withDismissAction = true, duration = SnackbarDuration.Short)
                model.error = null
            }
        }
        Scaffold(snackbarHost = { SnackbarHost(notices) }, containerColor = c.background) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
                val holder = rememberSaveableStateHolder()
                when {
                    locked -> LockPage(model) { artworkTint = it }
                    model.recovery != null -> Recovery(model, requireNotNull(model.recovery))
                    model.editing != null -> Editor(model)
                    else -> holder.SaveableStateProvider("library") { Library(model) { artworkTint = it } }
                }
                if (model.busy) {
                    BackHandler {}
                    Surface(Modifier.fillMaxSize().clickable(enabled = true) {}, color = c.background.copy(.82f)) {
                        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                }
            }
        }
    }
}

@Composable
fun GlyphButton(image: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color = LocalContentColor.current, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(image, label, tint = tint) }
}

@Composable
private fun Library(model: PlayerModel, onTint: (Color?) -> Unit) {
    val add = importActions(model)
    val pages = rememberSaveableStateHolder()
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }

    if (showAppearance) {
        AppearanceSheet(model.appearance, model.waves, onDismiss = { showAppearance = false }) { appearance, waves ->
            model.saveAppearance(appearance)
            model.saveWaves(waves)
            showAppearance = false
        }
    }

    val active = model.current ?: model.songs.firstOrNull()
    val back = { showNowPlaying = false }
    BackHandler(showNowPlaying, onBack = back)

    AnimatedContent(targetState = showNowPlaying && active != null, label = "player") { expanded ->
        if (expanded && active != null) {
            NowPlayingScreen(model, active, onBack = back, onTint = onTint)
        } else {
            Column(Modifier.fillMaxSize()) {
                ScanNotice(model)
                if (!model.snapshot.ready) {
                    if (!model.snapshot.loadError) LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (active == null) {
                    EmptyLibrary(add, { model.updates.visible = true }) { showAppearance = true }
                } else pages.SaveableStateProvider("tabs") {
                    MusicLibrary(model, active, add, { showAppearance = true }) { showNowPlaying = true }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(add: ImportActions, updates: () -> Unit, openAppearance: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Resona", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            Action(Icons.Rounded.SystemUpdate, "App updates", onClick = updates)
            Action(Icons.Rounded.Palette, "Appearance", onClick = openAppearance)
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Medallion(size = 140, selected = true, lobes = 12) {
                Icon(Icons.Rounded.MusicNote, null, Modifier.size(64.dp))
            }
            Spacer(Modifier.height(28.dp))
            Text("Your music, your way", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                "Open songs from your phone to play them, shape the look, and make Resona feel like yours.",
                textAlign = TextAlign.Center, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(28.dp))
            Button(onClick = add.files, shape = controlShape, contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(10.dp))
                Text("Choose audio files")
            }
            OutlinedButton(onClick = add.folder, shape = controlShape) { Text("Add folder") }
            TextButton(onClick = add.manage) { Text("Manage folders") }
        }
    }
}

@Composable
private fun LockPage(model: PlayerModel, onTint: (Color?) -> Unit) {
    val activity = LocalContext.current as LockPlayerActivity
    val track = model.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    BackHandler(expanded) { expanded = false }
    var tint by remember(track?.uri) { mutableStateOf<Color?>(null) }
    val base = tint ?: c.primary
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(lerp(Color.Black, base, .12f), Color(0xFF080708), lerp(Color.Black, base, .06f)))
        )
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Icon(Icons.Rounded.Lock, null, tint = Color.LightGray)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ClockText("h:mm", "HH:mm", 78)
                ClockText("EEE, MMM d", "EEE, MMM d", 19)
            }
            if (track != null) {
                if (expanded) {
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        Column(Modifier.widthIn(max = 400.dp).fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            RecordPlayer(model, track, tint) { tint = it; onTint(it) }
                            Text(track.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist.ifBlank { "Unknown artist" }, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            SeekBar(model, track, lock = true)
                            TransportRow(model, track, large = false)
                        }
                    }
                } else {
                    LockPlayerCard(model, track, { expanded = true }) { tint = it; onTint(it) }
                }
            } else {
                Panel(Modifier.padding(horizontal = 10.dp)) {
                    Text("Open a song in Resona", color = c.onSurfaceVariant)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = { if (expanded) expanded = false else activity.finish() }) {
                    Text(if (expanded) "Collapse player" else "Close player", color = Color.LightGray)
                }
            }
        }
    }
}

@Composable
private fun ClockText(short: String, long: String, size: Int) {
    AndroidView(factory = { context ->
        TextClock(context).apply {
            format12Hour = short
            format24Hour = long
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            textSize = size.toFloat()
            setTextColor(android.graphics.Color.WHITE)
        }
    })
}

@Composable
internal fun Artwork(model: PlayerModel, track: Track, size: Dp, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(18.dp), onTint: ((Color?) -> Unit)? = null) {
    val uri = track.uri
    val cover by produceState<android.graphics.Bitmap?>(null, uri, track.revision, model.revision, size) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { model.store.artwork(uri, if (size > 80.dp) 480 else 180, track.revision) }.getOrNull()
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
    Box(Modifier.size(size).clip(shape).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        cover?.let { Image(it.asImageBitmap(), "Album artwork", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Icon(Icons.Rounded.Album, null, Modifier.fillMaxSize(.56f), tint = c.primary)
    }
}

@Composable
fun StaticAura(tint: Color?) {
    val p = resonaPrefs
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val base = listOf(Color(0xFFFFA89D), Color(0xFFB295FF), Color(0xFF72B9FF), Color(0xFFAA75E8), Color(0xFFFFA89D))
        val palette = base.map { if (tint == null) it else lerp(it, tint, .32f) }
        val width = size.width
        val height = size.height
        val ink = Brush.sweepGradient(palette, center)
        val margin = 12.dp.toPx()
        repeat(3) { i ->
            val shift = i * 5.dp.toPx()
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(margin, height * .34f)
                cubicTo(-shift, height * .14f, width * .20f, -shift, width * .38f, margin + shift)
                cubicTo(width * .66f, height * .23f, width * .72f, -shift, width * .85f, margin + shift)
                cubicTo(width, height * .19f, width - shift, height * .34f, width - margin, height * .54f)
                cubicTo(width + shift, height * .85f, width * .76f, height + shift, width * .64f, height - margin - shift)
                cubicTo(width * .42f, height * .78f, width * .32f, height + shift, width * .17f, height - margin - shift)
                cubicTo(-shift, height * .83f, margin + shift, height * .63f, margin, height * .34f)
                close()
            }
            drawPath(path, ink, alpha = if (p.styleEnum == ResonaStyle.ZZZ) .18f + i * .12f else .23f + i * .17f)
        }
    }
}

@Composable
private fun NowPlayingScreen(model: PlayerModel, track: Track, onBack: () -> Unit, onTint: (Color?) -> Unit) {
    var tint by remember(track.uri) { mutableStateOf<Color?>(null) }
    val base = tint ?: c.primary
    val bg = Brush.verticalGradient(listOf(lerp(c.background, base, .16f), c.background, lerp(c.surfaceContainer, base, .10f)))

    Column(Modifier.fillMaxSize().background(bg).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BackAction(onBack)
            Text("Now playing", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            val context = LocalContext.current
            Action(Icons.Rounded.Lock, "Open lock player") {
                context.startActivity(Intent(context, LockPlayerActivity::class.java))
            }
        }
        Spacer(Modifier.height(8.dp))

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            RecordPlayer(model, track, tint) { tint = it; onTint(it) }
        }

        Spacer(Modifier.height(12.dp))
        Text(track.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(track.artist.ifBlank { "Unknown artist" }, style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(18.dp))

        SeekBar(model, track)
        Spacer(Modifier.height(14.dp))
        TransportRow(model, track, large = true)
        Spacer(Modifier.height(18.dp))

        if (track.canEditCover) TextButton(onClick = { model.startEdit(track) }) {
            Icon(Icons.Rounded.Edit, null)
            Text("Find cover online", Modifier.padding(start = 8.dp))
        }
        Panel {
            val route = listOfNotNull(track.album.takeIf { it.isNotBlank() }, track.genre.takeIf { it.isNotBlank() }, track.composer.takeIf { it.isNotBlank() })
            SettingRow("Album", track.album.ifBlank { "Unknown album" })
            if (track.genre.isNotBlank()) SettingRow("Genre", track.genre)
            if (track.composer.isNotBlank()) SettingRow("Composer", track.composer)
            if (route.isEmpty()) Text("This track has limited embedded metadata.", color = c.onSurfaceVariant)
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun TransportRow(model: PlayerModel, track: Track, large: Boolean) {
    val player = model.player
    val liked = track.id in model.favorites
    val p = resonaPrefs
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconToggle(active = model.shuffle, activeIcon = Icons.Rounded.Shuffle, inactiveIcon = Icons.Rounded.Shuffle, desc = "Shuffle") {
            player?.shuffleModeEnabled = !model.shuffle
        }
        Action(Icons.Rounded.SkipPrevious, "Previous", tint = LocalContentColor.current) { player?.seekToPrevious() }

        val playShape = when (p.styleEnum) {
            ResonaStyle.COOKIE -> CookieShape(if (model.playing) 6 else 12, 1f)
            else -> controlShape
        }
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed && motionEnabled(p)) .94f else 1f, if (motionEnabled(p)) spring(.55f, 500f) else spring(), label = "play")
        Surface(
            onClick = model::toggle,
            modifier = Modifier.size(if (large) 84.dp else 58.dp).scale(scale),
            shape = playShape,
            color = c.primaryContainer,
            contentColor = c.onPrimaryContainer,
            interactionSource = interaction,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (model.playing) "Pause" else "Play", Modifier.size(if (large) 38.dp else 28.dp))
            }
        }

        Action(Icons.Rounded.SkipNext, "Next", tint = LocalContentColor.current) { player?.seekToNext() }
        IconToggle(
            active = model.repeat != 0,
            activeIcon = if (model.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            inactiveIcon = Icons.Rounded.Repeat,
            desc = "Repeat",
        ) { player?.repeatMode = (model.repeat + 1) % 3 }
    }
    if (large) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            IconToggle(liked, Icons.Rounded.Favorite, Icons.Rounded.FavoriteBorder, if (liked) "Remove favorite" else "Add favorite") { model.favorite(track) }
        }
    }
}

@Composable
private fun IconToggle(active: Boolean, activeIcon: androidx.compose.ui.graphics.vector.ImageVector, inactiveIcon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(if (active) activeIcon else inactiveIcon, desc, tint = if (active) c.primary else c.onSurfaceVariant)
    }
}

private fun timestamp(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", total / 60, total % 60)
}

@Composable
internal fun SeekBar(model: PlayerModel, track: Track, lock: Boolean = false, compact: Boolean = false) {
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
    if (compact) {
        CompactTransport(model, value, total, { dragging = it }) {
            position = (dragging ?: value).toLong()
            player.seekTo(position)
            dragging = null
        }
        return
    }
    Slider(
        value = value.coerceIn(0f, total.coerceAtLeast(1).toFloat()),
        onValueChange = { dragging = it },
        valueRange = 0f..total.coerceAtLeast(1).toFloat(),
        enabled = total > 0,
        onValueChangeFinished = {
            position = (dragging ?: value).toLong()
            player.seekTo(position)
            dragging = null
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(timestamp(value.toLong()), style = MaterialTheme.typography.labelMedium, color = if (lock) Color.LightGray else c.onSurfaceVariant)
        Text(timestamp(total), style = MaterialTheme.typography.labelMedium, color = if (lock) Color.LightGray else c.onSurfaceVariant)
    }
}

@Composable
private fun RecordPlayer(model: PlayerModel, track: Track, tint: Color?, onTint: (Color?) -> Unit) {
    RecordPages(model, track) { active -> VinylRecord(model, track, tint, active, onTint) }
}

@Composable
private fun VinylRecord(model: PlayerModel, track: Track, tint: Color?, active: Boolean, onTint: (Color?) -> Unit) {
    val angle = rememberSaveable(track.id) { mutableFloatStateOf(0f) }
    val sheen = remember {
        Brush.sweepGradient(listOf(Color.Transparent, Color(0x44D2D0E5), Color.Transparent,
            Color(0x0EFFFFFF), Color.Transparent, Color(0x44EEDBDC), Color.Transparent, Color(0x0EFFFFFF), Color.Transparent))
    }
    BoxWithConstraints(Modifier.widthIn(max = 380.dp).fillMaxWidth().aspectRatio(1f),
        contentAlignment = Alignment.Center) {
        val diameter = maxWidth - 56.dp
        OrganicAura(tint, active && model.playing && !model.busy, model.waves, discAngle = angle)
        Box(Modifier.size(diameter).clip(CircleShape).background(Color(0xFF111014)),
            contentAlignment = Alignment.Center) {
            // The light stays fixed while the printed label turns beneath it.
            Canvas(Modifier.fillMaxSize()) {
                val radius = size.minDimension / 2f
                drawCircle(sheen)
                repeat(14) { groove ->
                    drawCircle(Color.White.copy(alpha = if (groove % 4 == 0) .16f else .07f),
                        radius * (.777f + groove * .015f), style = Stroke(.65.dp.toPx()))
                }
                drawCircle(Color(0x669F9CAB), radius - 1.dp.toPx(), style = Stroke(1.dp.toPx()))
            }
            Box(Modifier.graphicsLayer { rotationZ = angle.floatValue }) {
                Artwork(model, track, diameter * .76f, CircleShape, onTint)
            }
            Box(Modifier.size(15.dp).clip(CircleShape).background(Color(0x55000000))
                .border(1.dp, Color(0x88FFFFFF), CircleShape).padding(3.dp)
                .clip(CircleShape).background(Color(0xFF121014)))
        }
    }
}

@Composable
private fun LockPlayerCard(model: PlayerModel, track: Track, expand: () -> Unit, onArtworkTint: (Color?) -> Unit) {
    var tint by remember(track.uri) { mutableStateOf<Color?>(null) }
    Box(Modifier.widthIn(max = 476.dp).fillMaxWidth()) {
        Box(Modifier.matchParentSize()) {
            OrganicAura(tint, model.playing && !model.busy, model.waves, lockCard = true)
        }
        BoxWithConstraints(Modifier.padding(18.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF090809)).padding(4.dp).clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF242325))) {
            val cardWidth = maxWidth
            val coverSize = (cardWidth * .39f).coerceIn(84.dp, 152.dp)
            val backdrop = lerp(Color(0xFF45424A), tint ?: Color(0xFFDDADB0), .42f)
            Box(Modifier.matchParentSize().alpha(.14f), contentAlignment = Alignment.CenterStart) {
                Artwork(model, track, cardWidth, RoundedCornerShape(0.dp))
            }
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                listOf(backdrop.copy(alpha = .82f), Color(0x88242325), Color(0xFF242325)))))
            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(coverSize).clip(RoundedCornerShape(13.dp))
                    .clickable(onClickLabel = "Expand record player", onClick = expand)) {
                    Artwork(model, track, coverSize, RoundedCornerShape(13.dp)) { tint = it; onArtworkTint(it) }
                }
                Column(Modifier.weight(1f).padding(start = 11.dp)) {
                    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Expand record player", onClick = expand)) {
                        Text(track.title, color = Color.White, fontFamily = FontFamily.Monospace,
                            fontSize = 16.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist.ifBlank { "Unknown artist" }, color = Color(0xFFCCC8CB),
                            fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height((coverSize - 132.dp).coerceAtLeast(0.dp)))
                    SeekBar(model, track, lock = true, compact = true)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactTransport(model: PlayerModel, value: Float, total: Long, change: (Float) -> Unit, finish: () -> Unit) {
    val end = total.coerceAtLeast(1).toFloat()
    Slider(value.coerceIn(0f, end), change, enabled = total > 0, valueRange = 0f..end,
        onValueChangeFinished = finish, modifier = Modifier.fillMaxWidth(),
        thumb = { Box(Modifier.size(3.dp, 14.dp).clip(CircleShape).background(Color.White)) },
        track = {
            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                val x = size.width * (value / end).coerceIn(0f, 1f)
                val gap = 5.dp.toPx()
                val y = center.y
                if (x + gap < size.width) drawLine(Color(0x40FFFFFF), Offset(x + gap, y),
                    Offset(size.width, y), 1.5.dp.toPx(), StrokeCap.Round)
                val played = x - gap
                if (played > 0) {
                    val line = androidx.compose.ui.graphics.Path().apply {
                        moveTo(0f, y)
                        var at = 0f
                        while (at < played) {
                            at = minOf(played, at + 1.dp.toPx())
                            lineTo(at, y + 1.8.dp.toPx() * sin(at / 4.dp.toPx()))
                        }
                    }
                    drawPath(line, Color.White, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                }
            }
        })
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val small = maxWidth < 150.dp * LocalDensity.current.fontScale || total >= 3600000L
        val elapsed = timestamp(value.toLong())
        val duration = timestamp(total)
        Column {
            if (small) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(elapsed, fontSize = 10.sp, color = Color.LightGray)
                Text(duration, fontSize = 10.sp, color = Color.LightGray)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                if (!small) Text(elapsed, fontSize = 10.sp, color = Color.LightGray)
                IconButton({ model.player?.seekToPrevious() }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.SkipPrevious, "Previous", tint = Color.White)
                }
                IconButton(model::toggle, Modifier.weight(1f)) {
                    Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (model.playing) "Pause" else "Play", tint = Color.White)
                }
                IconButton({ model.player?.seekToNext() }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.SkipNext, "Next", tint = Color.White)
                }
                if (!small) Text(duration, fontSize = 10.sp, color = Color.LightGray)
            }
        }
    }
}
