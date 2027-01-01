package dev.haider.resona

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

@Composable
private fun motionAllowed(): Boolean {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        fun update() {
            allowed = power.isInteractive && !power.isPowerSaveMode && ValueAnimator.areAnimatorsEnabled()
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) allowed = false else update()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = update()
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        update()
        onPauseOrDispose {
            allowed = false
            context.unregisterReceiver(receiver)
            context.contentResolver.unregisterContentObserver(observer)
        }
    }
    return allowed
}

@Composable
fun OrganicAura(tint: Color?, playing: Boolean, settings: WaveSettings, compact: Boolean = false,
                discAngle: MutableFloatState? = null, lockCard: Boolean = false) {
    val p = resonaPrefs
    val effective = settings.copy(
        fps = if (motionEnabled(p)) settings.fps else 0,
        speed = settings.speed * (0.55f + 0.45f * motionScale(p)),
        reach = settings.reach * (0.7f + 0.3f * motionScale(p)),
        glow = settings.glow * (0.8f + 0.2f * motionScale(p)),
    )
    val animate = effective.fps > 0 && motionAllowed()
    if (!animate && compact) {
        StaticAura(tint)
        return
    }
    var visible by remember { mutableStateOf(false) }
    val motion = remember { WaveMotion() }
    val frame = remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(visible, playing, effective, lifecycle, animate, discAngle) {
        if (!animate || !visible || (!playing && motion.amount() == 0f)) return@LaunchedEffect
        // Detach on pause even when the display stops delivering frame callbacks.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val audio = OrganicAudio.INSTANCE
            if (playing) audio.attach()
            try {
                val period = 1_000_000_000L / effective.fps
                var last = 0L
                var next = 0L
                do {
                    val now = withFrameNanos { it }
                    if (now + 500_000L < next) continue
                    val seconds = if (last == 0L) 1f / effective.fps else (now - last) * 1e-9f
                    last = now
                    next = if (next == 0L || now - next >= period) now + period else next + period
                    motion.update(if (playing) audio.read() else 0, playing, seconds,
                        effective.sensitivity, effective.speed)
                    if (discAngle != null && playing) {
                        discAngle.floatValue = WaveMotion.advanceDisc(discAngle.floatValue, seconds, effective.speed)
                    }
                    frame.longValue = now
                    // Sleep through surplus display refreshes, especially on 120 Hz phones.
                    if (effective.fps < 60) delay(period / 1_000_000L - 12)
                } while (playing || motion.amount() > 0f)
            } finally {
                if (playing) audio.detach()
            }
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
        .graphicsLayer().drawWithCache {
            val painter = WavePainter(size.width, size.height, (if (compact) .5.dp else 1.dp).toPx(), tint, discAngle != null, lockCard)
            onDrawBehind {
                // Observe frame state only during drawing. Text and controls stay cached.
                val active = animate && frame.longValue != 0L && motion.amount() > 0f
                if (active || !compact)
                    painter.draw(drawContext.canvas.nativeCanvas, if (active) motion else null, effective)
            }
        })
}

/** Sample the card's normals once per size. Reuse the same paths, paint and GPU
 * gradient for every frame. No bitmaps, blur passes or per-frame path allocations.
 */
private class WavePainter(width: Float, height: Float, private val dp: Float, tint: Color?, private val disc: Boolean, private val lockCard: Boolean) {
    private val count = 96
    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val nx = FloatArray(count)
    private val ny = FloatArray(count)
    private val points = FloatArray(count * 2)
    private val card = when {
        disc -> RectF(28 * dp, 28 * dp, width - 28 * dp, height - 28 * dp)
        lockCard -> RectF(18 * dp, 18 * dp, width - 18 * dp, height - 18 * dp)
        else -> RectF(26 * dp, 38 * dp, width - 26 * dp, height - 38 * dp)
    }
    private val covered = Path().apply {
        if (disc) addOval(card, Path.Direction.CW)
        else {
            val radius = if (lockCard) 22 * dp else 28 * dp
            addRoundRect(card, radius, radius, Path.Direction.CW)
        }
    }
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = (if (lockCard)
        listOf(0xFFE6ABA9, 0xFFFFD3C3, 0xFFE9AEB5, 0xFFFAC1BE, 0xFFE6ABA9)
    else listOf(0xFFAC8AFE, 0xFF72BDFF, 0xFFFFB1A3, 0xFFC07BED,
        0xFFFF9FA9, 0xFF84B7FF, 0xFFAC8AFE)).map {
        val base = Color(it)
        (if (tint == null) base else lerp(base, tint, if (lockCard) .18f else .30f)).toArgb()
    }.toIntArray()

    init {
        paint.shader = SweepGradient(width / 2, height / 2, colors, null)
        val outline = PathMeasure(covered, true)
        val position = FloatArray(2)
        val tangent = FloatArray(2)
        for (i in 0 until count) {
            outline.getPosTan(outline.length * i / count, position, tangent)
            x[i] = position[0]
            y[i] = position[1]
            nx[i] = tangent[1]
            ny[i] = -tangent[0]
        }
    }

    fun draw(canvas: Canvas, motion: WaveMotion?, settings: WaveSettings) {
        val factor = (motion?.amount() ?: 0f) * settings.reach
        val opacity = if (motion == null) 0f else motion.amount() * (.83f + .17f * motion.pulse())
        val saved = canvas.save()
        // Clip only the area guaranteed to be hidden by the rounded cover.
        if (disc || lockCard) canvas.clipOutPath(covered)
        for (layer in 0..2) {
            for (i in 0 until count) {
                val angle = i * (6.2831853f / count)
                val wave = factor * (motion?.reach(angle, layer) ?: 0f)
                val out = dp * when {
                    lockCard -> 6f + layer + 7f * wave
                    disc -> 2f + layer + 19f * wave
                    else -> (21f + 12f * ny[i] * ny[i]) * wave
                }
                points[2 * i] = x[i] + nx[i] * out
                points[2 * i + 1] = y[i] + ny[i] * out
            }
            path.rewind()
            path.moveTo((points[points.size-2] + points[0]) / 2, (points.last() + points[1]) / 2)
            for (i in 0 until count) {
                val at = 2 * i
                val next = (at + 2) % points.size
                path.quadTo(points[at], points[at+1], (points[at]+points[next]) / 2,
                    (points[at+1]+points[next+1]) / 2)
            }
            path.close()
            paint.style = Paint.Style.FILL
            paint.alpha = when {
                lockCard -> 112 + layer * 16
                disc -> (26 + (46 + layer * 12) * opacity).toInt()
                else -> ((28 + layer * 6) * opacity).toInt()
            }
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            if (settings.glow > 0f) {
                paint.strokeWidth = (if (lockCard) 14 else 8) * dp
                paint.alpha = ((if (lockCard) 16 + 12 * opacity else 28 * opacity) * settings.glow).toInt()
                canvas.drawPath(path, paint)
            }
            paint.strokeWidth = 1.2f * dp
            paint.alpha = if (lockCard) 46 else ((60 + 135 * settings.glow) * opacity).toInt()
            canvas.drawPath(path, paint)
        }
        canvas.restoreToCount(saved)
    }
}
