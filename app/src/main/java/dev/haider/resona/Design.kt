package dev.haider.resona

import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class ResonaStyle(val label: String) { COOKIE("Cookie"), MATERIAL("Material"), EDITORIAL("Editorial"), ZZZ("ZZZ") }

data class ResonaPrefs(
    val style: String = ResonaStyle.COOKIE.name,
    val light: Boolean = false,
    val oled: Boolean = false,
    val accent: Int = 0,
    val customAccent: Int = 0xFFCDB1FF.toInt(),
    val dynamicColor: Boolean = false,
    val artworkColor: Boolean = true,
    val motion: Float = 1f,
) {
    val styleEnum get() = ResonaStyle.entries.firstOrNull { it.name == style } ?: ResonaStyle.COOKIE
}

val accentPresets = listOf(Color(0xFFE1B8FA), Color(0xFF95DED2), Color(0xFFFFB99E), Color(0xFFBBC8FF))
val accentNames = listOf("Lilac", "Mint", "Peach", "Iris")

fun Int.toComposeColor() = Color(this)
fun Color.toPrefInt() = toArgb()

private val LocalResonaPrefs = staticCompositionLocalOf { ResonaPrefs() }
private val LocalArtworkTint = staticCompositionLocalOf<Color?> { null }
val resonaPrefs @Composable get() = LocalResonaPrefs.current
val artworkTint @Composable get() = LocalArtworkTint.current
val c @Composable get() = MaterialTheme.colorScheme

fun motionScale(p: ResonaPrefs) = p.motion.coerceIn(0f, 1f)
fun motionEnabled(p: ResonaPrefs) = p.motion > 0.05f

@Composable
fun ResonaTheme(prefs: ResonaPrefs, artwork: Color? = null, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val accent = when {
        prefs.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val dyn = if (prefs.light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
            dyn.primary
        }
        else -> accentPresets.getOrElse(prefs.accent) { accentPresets[0] }
    }.let { base -> if (prefs.customAccent != 0 && prefs.accent < 0) prefs.customAccent.toComposeColor() else base }
    val tint = when {
        prefs.artworkColor && artwork != null -> lerp(accent, artwork, 0.45f)
        else -> accent
    }
    val base = if (prefs.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (prefs.light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
    } else cookieScheme(prefs, tint)

    val scheme = styledScheme(prefs, base, tint).let { s ->
        if (!prefs.light && prefs.oled) s.copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black)
        else s
    }

    val shapes = when (prefs.styleEnum) {
        ResonaStyle.COOKIE -> Shapes(extraSmall = RoundedCornerShape(14.dp), small = RoundedCornerShape(18.dp), medium = RoundedCornerShape(24.dp), large = RoundedCornerShape(30.dp), extraLarge = RoundedCornerShape(36.dp))
        ResonaStyle.MATERIAL -> Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(16.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(32.dp))
        ResonaStyle.EDITORIAL -> Shapes(extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(10.dp), extraLarge = RoundedCornerShape(14.dp))
        ResonaStyle.ZZZ -> Shapes(extraSmall = CutCornerShape(8.dp), small = CutCornerShape(10.dp), medium = CutCornerShape(14.dp), large = CutCornerShape(18.dp), extraLarge = CutCornerShape(24.dp))
    }
    CompositionLocalProvider(LocalResonaPrefs provides prefs, LocalArtworkTint provides (artwork ?: tint)) {
        MaterialTheme(colorScheme = scheme, shapes = shapes, typography = resonaTypography(prefs), content = content)
    }
}

private fun cookieScheme(p: ResonaPrefs, tint: Color): ColorScheme {
    fun shade(base: Long, amt: Float) = lerp(Color(base), tint, amt)
    return if (p.light) lightColorScheme(
        background = shade(0xFFFFFCFF, .10f), surface = shade(0xFFFFFCFF, .10f),
        surfaceContainerLowest = shade(0xFFFFFCFF, .08f), surfaceContainerLow = shade(0xFFF8F3FA, .14f),
        surfaceContainer = shade(0xFFEEECEF, .22f), surfaceContainerHigh = shade(0xFFE3DFE5, .34f),
        surfaceContainerHighest = shade(0xFFDAD5DD, .38f),
        primary = lerp(tint, Color(0xFF2A1B2F), .62f), onPrimary = Color.White,
        primaryContainer = shade(0xFFF1EAF6, .6f), onPrimaryContainer = Color(0xFF26192C),
        secondaryContainer = shade(0xFFE8E1EC, .5f), onSecondaryContainer = Color(0xFF241C2C),
        onSurface = Color(0xFF241D27), onBackground = Color(0xFF241D27), onSurfaceVariant = Color(0xFF615B65),
        outline = Color(0xFF7A747E), outlineVariant = Color(0xFFCBC4CF),
    ) else darkColorScheme(
        background = shade(0xFF0F0912, .045f), surface = shade(0xFF0F0912, .045f),
        surfaceContainerLowest = shade(0xFF0A060D, .04f), surfaceContainerLow = shade(0xFF171019, .06f),
        surfaceContainer = shade(0xFF1E1422, .075f), surfaceContainerHigh = shade(0xFF291C30, .13f),
        surfaceContainerHighest = shade(0xFF34243B, .16f),
        primary = tint, onPrimary = Color(0xFF281432),
        primaryContainer = shade(0xFF27172C, .26f), onPrimaryContainer = Color.White,
        secondaryContainer = shade(0xFF291932, .23f), onSecondaryContainer = Color.White,
        onSurface = Color(0xFFF9F0FA), onBackground = Color(0xFFF9F0FA), onSurfaceVariant = Color(0xFFD1C1D4),
        outline = Color(0xFF8D8091), outlineVariant = Color(0xFF4A3F50),
    )
}

private fun styledScheme(p: ResonaPrefs, base: ColorScheme, accent: Color): ColorScheme {
    if (p.styleEnum == ResonaStyle.COOKIE) return base.copy(primary = if (p.light) lerp(accent, Color(0xFF2A1B2F), .55f) else accent)
    val paper = p.styleEnum == ResonaStyle.EDITORIAL
    val industrial = p.styleEnum == ResonaStyle.ZZZ
    val ink = if (p.light) Color(0xFF201F1D) else Color(0xFFF4F0E9)
    val surface = when {
        paper -> if (p.light) Color(0xFFFAF3E7) else Color(0xFF201D19)
        industrial -> if (p.light) Color(0xFFF2F1EC) else Color(0xFF101113)
        else -> base.surface
    }
    val a = when {
        paper -> if (p.light) Color(0xFF9B3F25) else Color(0xFFEDAA85)
        industrial -> if (p.light) Color(0xFFB23210) else Color(0xFFFF683D)
        else -> accent
    }
    val layer = lerp(surface, ink, if (paper) .04f else .08f)
    val selected = lerp(layer, a, .27f)
    return base.copy(
        background = surface, surface = surface, surfaceContainerLowest = lerp(surface, layer, .4f),
        surfaceContainerLow = layer, surfaceContainer = layer, surfaceContainerHigh = lerp(surface, ink, .13f),
        surfaceContainerHighest = lerp(surface, ink, .17f), surfaceVariant = layer,
        onBackground = ink, onSurface = ink, onSurfaceVariant = lerp(ink, surface, .28f),
        primary = a, onPrimary = if (p.light) Color.White else Color(0xFF1C1411),
        primaryContainer = selected, onPrimaryContainer = ink,
        secondaryContainer = selected, onSecondaryContainer = ink,
        outline = lerp(surface, ink, .45f), outlineVariant = lerp(surface, ink, .20f),
    )
}

@Composable
private fun resonaTypography(p: ResonaPrefs) = Typography().let { t ->
    val display = when (p.styleEnum) {
        ResonaStyle.EDITORIAL -> FontFamily.Serif
        ResonaStyle.ZZZ -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    t.copy(
        headlineLarge = t.headlineLarge.copy(fontFamily = display, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
        headlineMedium = t.headlineMedium.copy(fontFamily = display, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        titleLarge = t.titleLarge.copy(fontFamily = display, fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontFamily = display, fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

class CookieShape(private val lobes: Int = 12, private val amplitude: Float = 1f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        for (i in 0..240) {
            val a = i * PI / 120
            val r = (1.0 - amplitude * .038 * (1.0 - cos(lobes * a))).toFloat()
            val x = size.width * .5f * (1 + r * cos(a).toFloat())
            val y = size.height * .5f * (1 + r * sin(a).toFloat())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

val controlShape: Shape @Composable get() = when (resonaPrefs.styleEnum) {
    ResonaStyle.ZZZ -> CutCornerShape(10.dp)
    ResonaStyle.EDITORIAL -> RoundedCornerShape(6.dp)
    else -> CircleShape
}
val panelShape: Shape @Composable get() = when (resonaPrefs.styleEnum) {
    ResonaStyle.ZZZ -> CutCornerShape(18.dp)
    ResonaStyle.EDITORIAL -> RoundedCornerShape(8.dp)
    ResonaStyle.MATERIAL -> RoundedCornerShape(22.dp)
    ResonaStyle.COOKIE -> RoundedCornerShape(30.dp)
}

@Composable
fun Haptic(onClick: () -> Unit): () -> Unit {
    val haptic = LocalHapticFeedback.current
    return { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onClick() }
}

@Composable
fun PressScale(pressed: Boolean): Float {
    val p = resonaPrefs
    val target = if (pressed && motionEnabled(p)) 0.96f else 1f
    val scale by animateFloatAsState(target, if (motionEnabled(p)) spring(.55f, Spring.StiffnessMediumLow) else spring(), label = "press")
    return scale
}

@Composable
fun Medallion(
    size: Int = 48,
    selected: Boolean = true,
    lobes: Int = 9,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val p = resonaPrefs
    val amount by animateFloatAsState(if (selected) 1f else 0f, if (motionEnabled(p)) spring(.65f, 430f) else spring(), label = "cookie")
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = if (p.styleEnum == ResonaStyle.COOKIE) CookieShape(lobes, amount) else controlShape
    val bg = if (selected) c.primaryContainer else c.surfaceContainerHigh
    val fg = if (selected) c.onPrimaryContainer else c.onSurface
    Box(
        Modifier.size(size.dp).scale(PressScale(pressed)).clip(shape).background(bg)
            .then(if (onClick != null) Modifier.clickable(interaction, null, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) { CompositionLocalProvider(LocalContentColor provides fg) { content() } }
}

@Composable
fun Glyph(icon: ImageVector, desc: String? = null, size: Int = 24) = Icon(icon, desc, Modifier.size(size.dp))

@Composable
fun Action(icon: ImageVector, desc: String, enabled: Boolean = true, tint: Color = LocalContentColor.current, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, desc, tint = tint) }
}

@Composable
fun BackAction(onClick: () -> Unit) = Action(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = onClick)

@Composable
fun Panel(modifier: Modifier = Modifier, tonal: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(panelShape).background(if (tonal) c.surfaceContainer else Color.Transparent).padding(18.dp), content = content)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val p = resonaPrefs
    Text(if (p.styleEnum == ResonaStyle.ZZZ) text.uppercase() else text, modifier, style = MaterialTheme.typography.titleLarge, color = c.onSurface)
}

@Composable
fun SettingRow(title: String, subtitle: String = "", trailing: @Composable (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        }
        if (trailing != null) trailing() else if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = c.onSurfaceVariant)
    }
}
