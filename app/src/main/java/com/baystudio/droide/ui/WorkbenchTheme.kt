package com.baystudio.droide.ui

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.baystudio.droide.core.DroideThemeSnapshot
import com.baystudio.droide.core.DeclarativeThemeRegistry
import com.baystudio.droide.core.ThemeManager
import com.baystudio.droide.core.ThemeAssetSource
import com.baystudio.droide.core.ThemeFileIcons
import com.baystudio.droide.core.ThemeVisuals
import com.baystudio.droide.core.ThemeWallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The first visible target loads one shared still. A failed decode is not retried by every row or panel. */
internal class WorkbenchWallpaper {
    private val lock = Mutex()
    private var attempted = false
    var image by mutableStateOf<WallpaperImage?>(null)
        private set

    suspend fun load(loader: ThemeArtLoader, assets: ThemeAssetSource, spec: ThemeWallpaper) {
        lock.withLock {
            if (attempted) return
            image = loader.wallpaper(assets, spec.path, spec.animation == "play")
            attempted = true
        }
    }
}

internal class WorkbenchArt(
    val visuals: ThemeVisuals?,
    val icons: ThemeFileIcons?,
    val lowMemory: Boolean,
    val background: WorkbenchWallpaper?,
) {
    val loader = ThemeArtLoader(lowMemory)
}

internal val LocalWorkbenchArt = compositionLocalOf<WorkbenchArt?> { null }
internal val LocalThemeMotion = compositionLocalOf { false }

@Composable
private fun rememberThemeMotion(art: WorkbenchArt?): Boolean {
    val visual = art?.visuals ?: return false
    val animateBackdrop = art.background != null && visual.wallpaper?.animation != "none"
    if (art.lowMemory || (!animateBackdrop && (visual.buttons?.pressScale ?: 1f) >= 1f)) return false
    if (!rememberDroideMotionEnabled() || !rememberUiResumed()) return false
    val context = LocalContext.current.applicationContext
    val power = remember(context) { context.getSystemService(PowerManager::class.java) } ?: return false
    var saving by remember(power) { mutableStateOf(power.isPowerSaveMode) }
    DisposableEffect(context, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { saving = power.isPowerSaveMode }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        saving = !registered || power.isPowerSaveMode
        onDispose { if (registered) runCatching { context.unregisterReceiver(receiver) } }
    }
    return !saving
}

@Composable
internal fun rememberWorkbenchTheme(themes: ThemeManager, change: Int): DroideThemeSnapshot {
    val revision by DeclarativeThemeRegistry.changes.collectAsState()
    // Agents and imports change themes outside Settings; they share this workspace revision.
    val workspaceRevision by themes.importsChanged.collectAsState()
    val initial = remember(themes) { Triple(change, revision, workspaceRevision) }
    var state by remember(themes) { mutableStateOf(themes.initialSnapshot()) }
    LaunchedEffect(themes, change, revision, workspaceRevision) {
        if (state.second || change != initial.first || revision != initial.second || workspaceRevision != initial.third) {
            state = withContext(Dispatchers.IO) { themes.snapshot() to false }
        }
    }
    return state.first
}

@Composable
internal fun WorkbenchTheme(snapshot: DroideThemeSnapshot, content: @Composable () -> Unit) {
    val context = LocalContext.current
    // Switching file icons must not reload the wallpaper or restart its animation.
    val wallpaper = snapshot.visuals?.wallpaper
    val background = if (wallpaper == null || wallpaper.opacity <= 0f || wallpaper.panels.isEmpty()) null
        else remember(snapshot.visuals, context) { WorkbenchWallpaper() }
    val art = remember(snapshot.visuals, snapshot.fileIcons, context) {
        if (snapshot.visuals == null && snapshot.fileIcons == null) null
        else WorkbenchArt(snapshot.visuals, snapshot.fileIcons,
            context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true, background)
    }
    // Keep the same composition path even on a switch to/from a plain theme. Never key the workbench on the theme.
    CompositionLocalProvider(LocalWorkbenchArt provides art, LocalThemeMotion provides rememberThemeMotion(art)) {
        MaterialTheme(colorScheme = snapshot.colorScheme, content = content)
    }
}

@Composable
internal fun hasThemeBackdrop(panel: String): Boolean {
    val art = LocalWorkbenchArt.current ?: return false
    return art.visuals?.wallpaper?.panels?.contains(panel) == true && art.background?.image != null
}

/** Adds no input modifier, focus target, layout node or animation ticker to a plain panel. */
@Composable
internal fun Modifier.themeBackdrop(panel: String, base: Color = Color.Unspecified): Modifier {
    val art = LocalWorkbenchArt.current ?: return this
    val visuals = art.visuals ?: return this
    val spec = visuals.wallpaper ?: return this
    if (panel !in spec.panels) return this
    val backdrop = art.background ?: return this
    val presented = LocalWorkspacePresented.current
    val image = backdrop.image
    if (image == null) {
        if (presented && rememberUiResumed()) LaunchedEffect(backdrop) {
            backdrop.load(art.loader, visuals.assets, spec)
        }
        return this
    }
    val motion = presented && spec.animation != "none" && LocalThemeMotion.current
    // One playback owner even with several panels visible in landscape.
    val playback = if (motion && panel == spec.panels.first() && image.encodedAnimation != null) {
        val decoder by produceState<AnimatedImageDrawable?>(null, image) {
            value = art.loader.playback(image)
        }
        decoder
    } else null
    val frame = if (playback != null) {
        val counter = remember(playback) { mutableIntStateOf(0) }
        DisposableEffect(playback) {
            val handler = Handler(Looper.getMainLooper())
            val callback = object : Drawable.Callback {
                override fun invalidateDrawable(who: Drawable) { counter.intValue++ }
                override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) {
                    handler.postAtTime(what, who, time)
                }
                override fun unscheduleDrawable(who: Drawable, what: Runnable) { handler.removeCallbacks(what, who) }
            }
            playback.callback = callback
            playback.repeatCount = 0
            playback.start()
            val stop = Runnable { playback.stop() }
            handler.postDelayed(stop, 4000L)
            onDispose {
                handler.removeCallbacksAndMessages(null)
                if (playback.callback === callback) {
                    playback.callback = null
                    playback.stop()
                }
            }
        }
        counter
    } else null
    // Resuming or turning off power saving must not blank an already visible wallpaper.
    val reveal = remember(image) { if (motion) Animatable(0f) else null }
    if (reveal != null) LaunchedEffect(reveal, motion) {
        if (!motion) reveal.snapTo(1f)
        else if (reveal.value < 1f) reveal.animateTo(1f, tween(spec.durationMs))
    }
    val surface = if (base == Color.Unspecified) this else background(base)
    // Keep each panel's drawing cache when unrelated workbench state changes.
    val crop = remember(image, spec, reveal, playback) { PanelBackdrop(image, spec, reveal, playback, frame) }
    val wallpaper = remember(crop) {
        Modifier.drawBehind { drawIntoCanvas { crop.draw(it.nativeCanvas, size.width, size.height, clip = true) } }
    }
    // A system-bar or cutout band beside this panel continues the same crop and frame.
    val band = rememberSafeAreaBandEntry(SafeAreaBandEntry.BACKDROP)
    if (band != null) {
        val continuation = remember(crop) {
            val draw: DrawScope.(Size) -> Unit = { panel ->
                drawIntoCanvas { crop.draw(it.nativeCanvas, panel.width, panel.height, clip = false) }
            }
            draw
        }
        SideEffect { band.backdrop = continuation }
    }
    return surface.then(wallpaper).then(band?.positioned ?: Modifier)
}

/** One panel's wallpaper crop. The panel and a system-bar band beside it draw the same frame. */
private class PanelBackdrop(
    private val image: WallpaperImage,
    private val spec: ThemeWallpaper,
    private val reveal: Animatable<Float, AnimationVector1D>?,
    private val playback: AnimatedImageDrawable?,
    private val frame: MutableIntState?,
) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private var cropWidth = Float.NaN
    private var cropHeight = Float.NaN
    private var lastProgress = -1f

    /** Draws the crop of a [width] x [height] panel at the canvas origin; [clip] keeps it inside the panel. */
    fun draw(canvas: android.graphics.Canvas, width: Float, height: Float, clip: Boolean) {
        val progress = reveal?.value ?: 1f
        // Size/density changes and reveal progress move the crop. Scrolling does not.
        if (lastProgress != progress || cropWidth != width || cropHeight != height) {
            val bitmap = image.still
            val sx = width / bitmap.width
            val sy = height / bitmap.height
            val scale = if (spec.fit == "contain") minOf(sx, sy) else maxOf(sx, sy)
            val scaledWidth = bitmap.width * scale
            val scaledHeight = bitmap.height * scale
            val zoom = if (spec.animation == "zoom") 1f + .045f * (1f - progress) else 1f
            val left = (width - scaledWidth * zoom) / 2
            val top = (height - scaledHeight * zoom) / 2 + if (spec.animation == "slide") (1f - progress) * 14 else 0f
            dst.set(left, top, left + scaledWidth * zoom, top + scaledHeight * zoom)
            val alpha = (255 * spec.opacity * progress).toInt()
            if (playback == null) paint.alpha = alpha
            else {
                playback.setBounds(dst.left.toInt(), dst.top.toInt(), dst.right.toInt(), dst.bottom.toInt())
                if (playback.alpha != alpha) playback.alpha = alpha
            }
            cropWidth = width
            cropHeight = height
            lastProgress = progress
        }
        val saved = canvas.save()
        if (clip) canvas.clipRect(0f, 0f, width, height)
        if (playback == null) {
            canvas.drawBitmap(image.still, null, dst, paint)
        } else {
            frame?.intValue // Only invalidate drawing for animated frames.
            playback.draw(canvas)
        }
        canvas.restoreToCount(saved)
    }
}

@Composable
internal fun ThemeImageIcon(assets: ThemeAssetSource, path: String, description: String?, modifier: Modifier,
                            tint: Color, fallback: @Composable () -> Unit) {
    val loader = LocalWorkbenchArt.current?.loader ?: return fallback()
    val cached = remember(loader, assets, path) { loader.cachedIcon(assets, path) }
    val loaded = if (cached != null) cached.image else {
        var image by remember(loader, assets, path) { mutableStateOf<ThemeIconImage?>(null) }
        LaunchedEffect(loader, assets, path) { image = loader.icon(assets, path) }
        image
    }
    if (loaded == null) fallback()
    else Image(loaded.image, description, modifier, colorFilter = if (loaded.monochrome) ColorFilter.tint(tint) else null)
}
