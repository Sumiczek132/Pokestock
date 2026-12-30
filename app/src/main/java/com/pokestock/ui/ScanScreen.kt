package com.pokestock.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.util.Rational
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.pokestock.data.AppState
import com.pokestock.data.Binder
import com.pokestock.data.Card
import com.pokestock.data.ReadLine
import com.pokestock.data.Reading
import com.pokestock.data.ScanMatch
import com.pokestock.data.ScanTracker
import com.pokestock.data.pounds
import java.util.concurrent.Executors

/** Cuts the card frame out of a camera picture. */
private object FrameCrop {
    /** Rotates a rectangle clockwise inside a picture of w × h. */
    private fun rotate(r: RectF, w: Float, h: Float, degrees: Int): RectF = when (degrees) {
        90 -> RectF(h - r.bottom, r.left, h - r.top, r.right)
        180 -> RectF(w - r.right, h - r.bottom, w - r.left, h - r.top)
        270 -> RectF(r.top, w - r.right, r.bottom, w - r.left)
        else -> RectF(r)
    }

    /** [guide] is the frame on screen, as fractions of the preview. The result still needs turning upright. */
    fun cut(proxy: ImageProxy, guide: RectF): Bitmap? {
        val rot = proxy.imageInfo.rotationDegrees
        val w = proxy.width.toFloat(); val h = proxy.height.toFloat()
        val seen = rotate(RectF(proxy.cropRect), w, h, rot)       // what the screen shows, upright
        val g = RectF(seen.left + guide.left * seen.width(), seen.top + guide.top * seen.height(),
            seen.left + guide.right * seen.width(), seen.top + guide.bottom * seen.height())
        val upW = if (rot % 180 == 0) w else h; val upH = if (rot % 180 == 0) h else w
        val b = rotate(g, upW, upH, (360 - rot) % 360)
        val full = proxy.toBitmap()
        val x = b.left.toInt().coerceIn(0, full.width - 2); val y = b.top.toInt().coerceIn(0, full.height - 2)
        val cw = b.width().toInt().coerceIn(1, full.width - x); val ch = b.height().toInt().coerceIn(1, full.height - y)
        if (cw < 64 || ch < 64) return null
        return Bitmap.createBitmap(full, x, y, cw, ch)
    }
}

/**
 * Reads the name, set code and number printed on a card held inside the on-screen frame. Works offline: the text
 * recognition runs on the phone. [ScanMatch] works out the card and [ScanTracker] decides when it's certain.
 */
@Composable
fun ScanScreen() {
    val p = P
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember { ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    var bulk by remember { mutableStateOf(false) }
    // Bulk: add by itself once certain, or wait for a tap on Add.
    var auto by remember { mutableStateOf(prefs.getBoolean("scanAuto", true)) }
    var reverse by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf(false) }
    var light by remember { mutableStateOf(false) }
    val session = remember { AddSession() }
    val tracker = remember { ScanTracker() }
    var state by remember { mutableStateOf(ScanTracker.State.EMPTY) }
    var progress by remember { mutableStateOf(0f) }
    var locked by remember { mutableStateOf<Card?>(null) }                    // last card recognised
    var choices by remember { mutableStateOf<List<Card>>(emptyList()) }       // can't tell these apart: pick one
    var camera by remember { mutableStateOf<Camera?>(null) }
    val beep = remember { runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 70) }.getOrNull() }
    DisposableEffect(Unit) {
        Nav.pageBack = { if (session.total > 0 && !summary) { summary = true; true } else false }
        onDispose { Nav.pageBack = null; beep?.release() }
    }

    fun add(c: Card) {
        val k = if (reverse && c.variants.any { it.key == "reverse" }) "reverse" else Binder.mainVariant(c)
        session.record(c, k, true)
        runCatching { beep?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120) }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        locked = null; choices = emptyList()
    }
    fun pick(c: Card) {
        tracker.settle(); state = tracker.state; choices = emptyList()
        if (bulk) add(c) else { locked = c; Nav.openCard(c.key) }
    }
    fun startOver() { tracker.reset(); state = tracker.state; progress = 0f; locked = null; choices = emptyList() }
    fun onReading(r: Reading?) {
        if (summary || Nav.card != null) return
        val c = tracker.feed(r, SystemClock.elapsedRealtime())
        state = tracker.state; progress = tracker.progress
        if (c != null) {
            choices = emptyList()
            if (bulk && auto) add(c) else { locked = c; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
        } else if (state == ScanTracker.State.UNSURE) { choices = tracker.reading?.cards.orEmpty(); locked = null }
    }
    val latest by rememberUpdatedState<(Reading?) -> Unit> { onReading(it) }

    if (summary) {
        SessionSummary(session, "Scan session", onMore = { summary = false; startOver() }, onDone = { Nav.closePage() })
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // The card frame, as fractions of the screen.
        val sw = maxWidth.value; val sh = maxHeight.value
        val gh = minOf(0.47f, 0.82f * sw * 88f / 63f / sh)
        val gw = gh * sh * 63f / 88f / sw
        val guide = remember(sw, sh) { RectF((1 - gw) / 2, 0.21f, (1 + gw) / 2, 0.21f + gh) }
        val guideNow by rememberUpdatedState(guide)

        if (granted) {
            val previewView = remember { PreviewView(ctx).apply { keepScreenOn = true } }
            AndroidView({ previewView }, Modifier.fillMaxSize())
            DisposableEffect(Unit) {
                val exec = Executors.newSingleThreadExecutor()
                // Results can arrive just after leaving the screen, when exec no longer takes work.
                val safe = java.util.concurrent.Executor { job -> runCatching { exec.execute(job) } }
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                val busy = java.util.concurrent.atomic.AtomicBoolean(false)
                var gone = false
                fun bind() {
                    if (gone) return
                    if (previewView.width == 0) { previewView.post { bind() }; return }
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    // The card number is tiny, so ask for a sharp picture (the default is only 640 × 480).
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(2560, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    analysis.setAnalyzer(exec) { proxy ->
                        if (!busy.compareAndSet(false, true)) { proxy.close(); return@setAnalyzer }
                        val rot = proxy.imageInfo.rotationDegrees
                        val cut = runCatching { FrameCrop.cut(proxy, guideNow) }.getOrNull()
                        proxy.close()
                        if (cut == null) { busy.set(false); return@setAnalyzer }
                        val w = (if (rot % 180 == 0) cut.width else cut.height).toFloat()
                        val h = (if (rot % 180 == 0) cut.height else cut.width).toFloat()
                        runCatching {
                            recognizer.process(InputImage.fromBitmap(cut, rot))
                                .addOnSuccessListener(safe) { r ->
                                    val lines = r.textBlocks.flatMap { it.lines }.mapNotNull { l ->
                                        l.boundingBox?.let { ReadLine(l.text, it.exactCenterX() / w, it.exactCenterY() / h) }
                                    }
                                    val reading = runCatching { ScanMatch.read(lines, AppState.catalog) }.getOrNull()
                                    previewView.post { if (!gone) latest(reading) }
                                }
                                .addOnCompleteListener(safe) { busy.set(false) }
                        }.onFailure { busy.set(false) }
                    }
                    val rotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
                    val port = ViewPort.Builder(Rational(previewView.width, previewView.height), rotation).build()
                    runCatching {
                        provider.unbindAll()
                        camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA,
                            UseCaseGroup.Builder().setViewPort(port).addUseCase(preview).addUseCase(analysis).build())
                    }
                }
                providerFuture.addListener({ bind() }, ContextCompat.getMainExecutor(ctx))
                onDispose {
                    gone = true; camera = null
                    runCatching { providerFuture.get().unbindAll() }
                    recognizer.close(); exec.shutdown()
                }
            }

            // Darken everything outside the frame. Tap anywhere to focus there.
            val frameColor = when {
                state == ScanTracker.State.DONE -> p.up
                state == ScanTracker.State.UNSURE -> p.want
                state == ScanTracker.State.READING -> p.accent
                else -> Color.White
            }
            Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { o ->
                    runCatching { camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(previewView.meteringPointFactory.createPoint(o.x, o.y)).build()) }
                }
            }) {
                val l = guide.left * size.width; val t = guide.top * size.height; val r = guide.right * size.width; val b = guide.bottom * size.height
                val shade = Color(0x99000000)
                drawRect(shade, Offset.Zero, androidx.compose.ui.geometry.Size(size.width, t))
                drawRect(shade, Offset(0f, b), androidx.compose.ui.geometry.Size(size.width, size.height - b))
                drawRect(shade, Offset(0f, t), androidx.compose.ui.geometry.Size(l, b - t))
                drawRect(shade, Offset(r, t), androidx.compose.ui.geometry.Size(size.width - r, b - t))
                drawRoundRect(frameColor, Offset(l, t), androidx.compose.ui.geometry.Size(r - l, b - t), CornerRadius(14.dp.toPx()), style = Stroke(3.dp.toPx()))
                if (state == ScanTracker.State.READING && progress > 0f)
                    drawRoundRect(p.accent, Offset(l, b + 8.dp.toPx()), androidx.compose.ui.geometry.Size((r - l) * progress, 5.dp.toPx()), CornerRadius(3.dp.toPx()))
            }
            Text(when (state) {
                ScanTracker.State.EMPTY -> if (bulk && session.total > 0) "Next card" else "Fit the whole card in the frame"
                ScanTracker.State.READING -> "Reading, hold still…"
                ScanTracker.State.UNSURE -> "Not sure which one. Pick it below"
                ScanTracker.State.DONE -> if (bulk && auto) "Added. Take the card away" else "Got it"
            }, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.TopCenter).offset(y = (guide.bottom * sh).dp + 18.dp)
                .clip(RoundedCornerShape(8.dp)).background(Color(0xAA000000)).padding(horizontal = 12.dp, vertical = 6.dp))
        } else Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Pokestock needs the camera to read cards.", color = Color.White)
            Gap()
            Btn("Allow camera", primary = true) { ask.launch(Manifest.permission.CAMERA) }
        }

        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PageHeaderOnDark(if (bulk) "Bulk scan" else "Scan a card") { if (session.total > 0) summary = true else Nav.closePage() }
                Spacer(Modifier.weight(1f))
                if (camera?.cameraInfo?.hasFlashUnit() == true) Box(Modifier.padding(end = 12.dp)) {
                    Chip(if (light) "Light on" else "Light", light) { light = !light; runCatching { camera?.cameraControl?.enableTorch(light) } }
                }
            }
            Box(Modifier.padding(horizontal = 12.dp).clip(RoundedCornerShape(12.dp)).background(p.bg.copy(alpha = 0.85f)).padding(4.dp)) {
                ChipRow {
                    Chip("Look up", !bulk) { bulk = false; startOver() }
                    Chip("Bulk add", bulk) { bulk = true; startOver() }
                    if (bulk) {
                        Chip(if (auto) "Adds by itself" else "Tap to add", auto) { auto = !auto; prefs.edit().putBoolean("scanAuto", auto).apply(); startOver() }
                        Chip("Reverse holo", reverse) { reverse = !reverse }
                    }
                }
            }
        }

        val card = locked
        if (bulk || card != null || choices.isNotEmpty()) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp)
            .clip(RoundedCornerShape(16.dp)).background(p.bg).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (choices.isNotEmpty()) {
                Sub(if (bulk) "Tap the one in your hand to add it" else "Tap the one in your hand", modifier = Modifier.padding(4.dp))
                choices.take(3).forEach { c -> CardRow(c) { pick(c) } }
                if (choices.size > 3) Sub("${choices.size - 3} more match. Hold the card flatter so the name is readable too.", modifier = Modifier.padding(4.dp))
            } else if (card != null) {
                CardRow(card)
                if (bulk) Btn("Add ${card.name}", Modifier.fillMaxWidth(), primary = true) { add(card) }
            }
            if (bulk) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (session.total == 0) "Nothing added yet" else "${session.total} added · ${pounds(session.value)}",
                        color = p.fg, style = Type.strong, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(4.dp))
                    if (session.total > 0) Btn("Finish", primary = card == null) { summary = true }
                }
                if (choices.isEmpty() && card == null) session.log.take(1).forEach { e -> SessionRow(e, session) }
            }
        }
    }
}

@Composable
private fun PageHeaderOnDark(title: String, onBack: () -> Unit) {
    Box(Modifier.padding(8.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x88000000)).clickable(onClick = onBack)
        .padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text("‹  $title", color = Color.White, style = Type.title)
    }
}
