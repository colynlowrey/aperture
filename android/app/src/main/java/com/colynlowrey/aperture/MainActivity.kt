package com.colynlowrey.aperture

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.RenderEffect
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

// TEACHING NOTE -- UI v2, the rangefinder HUD (mockup-approved: Option B
// layout, Tier 2 density, amber accent):
//   * full-bleed viewfinder, no bottom scrim -- the mood box is a floating
//     command line up top, looks collapse into a handle that always shows
//     the active name, shutter + flip sit at the bottom
//   * EV ladder (left edge) replaces the -/+ stepper; status strip up top
//     shows look / EV / ready-proc -- real values only, no fake telemetry
//   * crop ticks straddle the cut line at each corner (Fix 1) -- the
//     line is the photo's edge; the reticle is its center
//   * Tier 3 furniture (info stack, frame counter, AF-L) deferred
//
// TEACHING NOTE -- walking skeleton, slice 5: VALIDATION INSTRUMENTATION.
// What's here beyond slice 4:
//   * diagnostics overlay (debug builds): capture dims, look/total time,
//     peak native heap -- turns the first real-phone session into MEASURED
//     validation of the 12MP memory fix instead of "it didn't crash"
//   * exposure compensation (EV): the first agent-facing CAPTURE knob
//     (mood drives the look; EV drives the sensor). Meaningless on the
//     emulator's fixed-lit scene -- real light is the test
//   * camera flip: front/back rebind -- a second sensor exercises a
//     different rotation/EXIF path
// Slices 1-4 (for the record):
//   * LookRecipe: Recipe v1 (default/dusk/noir) ported from the Look Lab
//   * viewfinder filter: GPU ColorMatrix effect (API 31+) so the recipe
//     is visible BEFORE you shoot -- tap chips to compare instantly
//   * capture: raw JPEG -> LookLab.apply(full recipe) -> MediaStore
//     so the saved photo matches what the viewfinder showed (plus the
//     two stages previews can't render: local contrast + grain)
//   * MoodMapper: free text + current recipe -> new recipe (scene
//     words build fresh from default, correction words nudge the
//     active look); applied moods get their own chip
//   * tap-to-focus + shutter busy-state (slice 4); LookLab banded memory
//     path + largeHeap so 12MP photos don't OOM (slice 4)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                CameraSkeleton()
            }
        }
    }
}

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED

@Composable
fun CameraSkeleton() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember { mutableStateOf(hasCameraPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    // Which recipe the viewfinder shows and the capture will use.
    var recipe by remember { mutableStateOf(LookRecipe.DEFAULT) }

    // Slice 3: mood text -> recipe. moodRecipe is kept so the user's own
    // chip can be tapped again later; the presets and the mood chip share
    // one selection model (selected = current recipe's name).
    var moodInput by remember { mutableStateOf("") }
    var moodRecipe by remember { mutableStateOf<LookRecipe?>(null) }

    // Looks tray (user feedback: chips always visible felt like a filter
    // picker, and dusk's chip didn't earn its tap). The viewfinder loads
    // and stays on DEFAULT; one "looks" tap expands the preset chips on
    // demand. Applying a mood auto-expands so the user's own chip is
    // visible where they expect it.
    var looksExpanded by remember { mutableStateOf(false) }

    // Phone-readiness: shutter locks while the recipe pipeline runs so a
    // second tap can't fire a duplicate capture mid-processing.
    var isProcessing by remember { mutableStateOf(false) }

    // Quick toggles (status strip): grid = thirds guides over the
    // viewfinder; timer = delayed shutter (cycles 0s -> 3s -> 5s -> 10s);
    // aspect = center-crop applied to the SAVED photo (cycles
    // 4:3 -> 16:9 -> 1:1). All three affect real output, not decoration.
    var showGrid by remember { mutableStateOf(false) }
    var timerSeconds by remember { mutableStateOf(0) }
    var aspectIndex by remember { mutableStateOf(0) }
    // Countdown: >0 while a timer is ticking down to capture.
    var countdown by remember { mutableStateOf(0) }

    // Tap-to-focus feedback: a brief ring at the last tap point.
    var focusRing by remember { mutableStateOf<Offset?>(null) }

    // Post-capture viewing (mockup-approved mix): flash = instant
    // glance at the just-saved shot (auto-dismisses, tap to skip);
    // thumb = persistent door by the shutter; viewer = opt-in review.
    // shotViewed drives the thumb's "1" badge until it's been opened.
    var lastShot by remember { mutableStateOf<Uri?>(null) }
    var flashShot by remember { mutableStateOf<Uri?>(null) }
    var viewerOpen by remember { mutableStateOf(false) }
    var shotViewed by remember { mutableStateOf(true) }

    // The bound camera; focus/metering goes through its CameraControl.
    var camera by remember { mutableStateOf<Camera?>(null) }

    // Slice 5: which lens is bound, the EV index (seeded from hardware
    // state on every bind), and the last capture's diagnostics line
    // (null until the first photo). Diagnostics render only on debug
    // builds -- release hides the numbers via the debuggable flag.
    var useFront by remember { mutableStateOf(false) }
    var evIndex by remember { mutableStateOf(0) }
    var diagnostics by remember { mutableStateOf<String?>(null) }
    // Zoom: our mirror of the camera's ZoomState, driving the right-
    // edge ladder + the transient readout. The camera owns the truth;
    // every zoom path (pinch / ladder / double-tap) updates this, and
    // a lens rebind resets it (zoom is per-lens session state).
    var zoomRatio by remember { mutableStateOf(1f) }
    val isDebugBuild =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    // Ring shows for a beat after each tap, then clears. Re-keying on a
    // new tap restarts the timer.
    LaunchedEffect(focusRing) {
        if (focusRing != null) {
            delay(700)
            focusRing = null
        }
    }

    val applyMood = {
        val text = moodInput.trim()
        // On-device iteration aid: toasts vanish in ~2s and are hard to
        // read from screenshots, so every apply also lands in logcat
        // (adb logcat -s Aperture). Debug-only noise, no user impact.
        Log.d("Aperture", "applyMood invoked: text='$text'")
        if (text.isNotEmpty()) {
            // Scene words build fresh from default; correction words
            // nudge whatever recipe is active (MoodMapper contract v2).
            val result = MoodMapper.map(text, recipe)
            Log.d(
                "Aperture",
                "  map -> matched=${result.matched} fromScene=${result.fromScene} " +
                    "name=${result.recipe.name} looksExpanded=$looksExpanded"
            )
            if (result.matched.isEmpty()) {
                Toast.makeText(
                    context,
                    "No mood words recognized -- kept the current look",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                moodRecipe = result.recipe
                recipe = result.recipe
                looksExpanded = true
                val verb = if (result.fromScene) "Mood applied" else "Adjusted"
                Toast.makeText(
                    context,
                    "$verb: ${result.matched.joinToString(" + ")}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    // COMPATIBLE mode forces TextureView -- required so RenderEffect can
    // filter the preview (SurfaceView lives on its own layer and can't).
    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    // Apply the recipe as a real-time GPU color filter on every preview
    // frame. Changing chips re-runs this -> instant viewfinder update.
    // API 31+ only; below that the preview stays raw (capture still
    // processes, so no photo is ever wrong -- just unpreviews).
    LaunchedEffect(recipe) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            previewView.setRenderEffect(
                RenderEffect.createColorFilterEffect(
                    ColorMatrixColorFilter(recipe.toColorMatrix())
                )
            )
        }
    }

    // Re-keyed on useFront: flipping rebinds the whole session to the
    // other lens and re-reads its EV range (front and back sensors can
    // expose different ranges). A failed front bind reverts to back so
    // the user is never stuck on a dead preview.
    LaunchedEffect(hasPermission, useFront) {
        if (!hasPermission) return@LaunchedEffect
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val selector = CameraSelector.Builder()
                    .requireLensFacing(
                        if (useFront) CameraSelector.LENS_FACING_FRONT
                        else CameraSelector.LENS_FACING_BACK
                    )
                    .build()
                provider.unbindAll()
                val bound = provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageCapture
                )
                camera = bound
                // Fresh session = fresh lens: zoom restarts at 1x and
                // the ladder steps re-filter against the new range.
                zoomRatio = 1f
                evIndex = bound.cameraInfo.exposureState.exposureCompensationIndex
            } catch (e: Exception) {
                if (useFront) useFront = false
                Toast.makeText(context, "Camera failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    // ---- Zoom engine (slice: zoom controls, mockup Z1) ---- Every
    // path funnels through applyZoom: pinch, ladder tap, double-tap.
    // CameraX clamps against the lens's real ZoomState -- on the Pixel
    // 8a back lens that's 0.5x (the PHYSICAL ultrawide) to 8x digital;
    // zoom is applied to the capture stream too, so the honest crop
    // math never changes: what you see at 2x is what saves at 2x.
    val applyZoom: (Float) -> Unit = { target ->
        val cam = camera
        val zs = cam?.cameraInfo?.zoomState?.value
        if (cam != null && zs != null) {
            val clamped = target.coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
            cam.cameraControl.setZoomRatio(clamped)
            zoomRatio = clamped
            Log.d("Aperture", "zoom -> $clamped (${zs.minZoomRatio}..${zs.maxZoomRatio})")
        }
    }
    // Double-tap: 1x <-> 2x, the common case (stock-camera muscle
    // memory). A lens that can't reach 2x makes the toggle a no-op
    // rather than a trap with no way back to 1x.
    val toggleZoom = {
        val zs = camera?.cameraInfo?.zoomState?.value
        if (zs != null) {
            when {
                zs.zoomRatio > 1.4f -> applyZoom(1f)
                zs.maxZoomRatio >= 1.8f -> applyZoom(2f)
                else -> Unit
            }
        }
    }
    // Ladder steps: fixed presets filtered to what the BOUND lens
    // supports (front camera has no 0.5x -- the list shrinks instead
    // of lying). Re-keyed on camera/useFront; zoomState is populated
    // eagerly at bind, null only before the first bind.
    val zoomSteps = remember(camera, useFront) {
        val zs = camera?.cameraInfo?.zoomState?.value
        if (zs == null) {
            emptyList()
        } else {
            listOf(0.5f, 1f, 2f)
                .filter { it >= zs.minZoomRatio - 1e-3f && it <= zs.maxZoomRatio + 1e-3f }
                .distinct()
        }
    }

    // Transient zoom readout: pinch lands BETWEEN ladder steps (1.7x
    // has no pill), so the exact ratio flashes for a beat after every
    // change, then gets out of the way. Re-keying on zoomRatio makes
    // each pinch frame restart the hide timer -- the chip stays up
    // while fingers move, fades 1.4s after they stop.
    var zoomReadout by remember { mutableStateOf(false) }
    LaunchedEffect(zoomRatio) {
        if (zoomRatio != 1f) {
            zoomReadout = true
            delay(1400)
            zoomReadout = false
        } else {
            zoomReadout = false
        }
    }

    // Aspect chips: the shape of the SAVED photo, as PORTRAIT
    // width/height (the phone is held upright -- "4:3" means 3 wide
    // x 4 tall). The old code passed the landscape fraction (4/3);
    // centerCrop() then saw the upright portrait bitmap as "wrong
    // shape" and sliced a landscape strip out of it -- the wide-strip
    // save bug found in code review (2026-12-18).
    val photoAspect = when (ASPECTS[aspectIndex]) {
        "16:9" -> 9f / 16f
        "1:1" -> 1f
        else -> 3f / 4f
    }

    // Capture launcher, shared by the immediate shutter and the timer.
    val fireCapture = {
        isProcessing = true
        // Screen fraction (w/h) of the real preview surface, read at
        // fire time. The preview is FILL_CENTER: it covers the box and
        // cuts the sensor's SIDES, so centerCrop() needs this to
        // reconstruct exactly the region visible inside the frame --
        // the whole basis of the honest viewfinder (Option B).
        val sw = previewView.width
        val sh = previewView.height
        val screenAspect = if (sw > 0 && sh > 0) sw.toFloat() / sh else 1f
        capturePhoto(
            context,
            imageCapture,
            recipe,
            photoAspect,
            screenAspect,
            onFinished = { isProcessing = false },
            onDiagnostics = { diagnostics = it },
            onSaved = { uri ->
                if (uri != null) {
                    lastShot = uri
                    shotViewed = false
                    flashShot = uri
                }
            },
        )
    }

    // Timer: counts down once per second, fires the capture at zero.
    // Re-keyed on countdown; the >0 branch is the only one that runs
    // the delay, so the idle state costs nothing.
    LaunchedEffect(countdown) {
        if (countdown > 0) {
            delay(1000)
            if (countdown == 1) {
                countdown = 0
                fireCapture()
            } else {
                countdown -= 1
            }
        }
    }

    if (hasPermission) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // ---- Aspect FRAME (Option B honesty): the exact screen
            // region the SAVED photo will occupy. The preview stays
            // full-bleed underneath; everything outside this rect is
            // extra scene that never reaches the file. Width-anchored
            // (centerCrop() starts from the sensor width the
            // FILL_CENTER preview shows), so the frame spans edge to
            // edge and the reticle (screen center) is the photo's
            // center. Height = width x the PORTRAIT ratio: 4:3 ->
            // w*4/3, 16:9 -> w*16/9, 1:1 -> w -- all bands, so the
            // amber cut lines always exist (no more blind 4:3).
            val screenH = maxHeight
            val frameRatio = when (ASPECTS[aspectIndex]) {
                "16:9" -> 16f / 9f
                "1:1" -> 1f
                else -> 4f / 3f
            }
            val frameH by animateDpAsState(
                targetValue = (maxWidth * frameRatio).coerceAtMost(screenH),
                animationSpec = tween(280),
                label = "aspectFrame",
            )
            val frameTop = (screenH - frameH) / 2

            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

            // ---- Viewfinder gestures: ONE handler for tap /
            // double-tap / pinch. They must arbitrate together -- a
            // second finger must cancel a pending tap, and a clean
            // single-finger release must still focus. (A stacked
            // detectTapGestures + scale detector pair fights over
            // consumption; one loop classifies the gesture itself.)
            //   single finger, still, quick  -> focus + meter there
            //   two fingers                 -> pinch zoom (clamped)
            //   two quick taps              -> 1x <-> 2x toggle
            //   moved past touch slop       -> neither (no panning:
            //     the frame is the frame)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // Tap-pairing state: lives in this long-lived
                        // gesture coroutine, across individual taps.
                        var lastTapTime = 0L
                        var lastTapPos = Offset.Zero
                        while (true) {
                            awaitPointerEventScope {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val downPos = down.position
                                var upPos = downPos
                                var lastDist = 0f
                                var pinchRatio: Float? = null
                                var hadMulti = false
                                var tooFar = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    if (pressed.size >= 2) {
                                        hadMulti = true
                                        val dist =
                                            (pressed[0].position - pressed[1].position).getDistance()
                                        if (lastDist > 0f && dist > 0f) {
                                            // Per-frame scale factor.
                                            // Seed from the mirror on
                                            // the first frame, then
                                            // track our own running
                                            // value (ZoomState's
                                            // LiveData lags a frame
                                            // behind setZoomRatio).
                                            val base = pinchRatio ?: zoomRatio
                                            applyZoom(base * (dist / lastDist))
                                            pinchRatio = zoomRatio
                                        }
                                        lastDist = dist
                                        upPos = pressed[0].position
                                    } else {
                                        lastDist = 0f
                                        upPos = pressed[0].position
                                        if ((upPos - downPos).getDistance() >
                                            viewConfiguration.touchSlop
                                        ) {
                                            tooFar = true
                                        }
                                    }
                                }
                                // All fingers up: classify a clean
                                // single-finger release. Platform
                                // constants: 300ms double-tap window,
                                // 72px (~26dp) pairing distance.
                                if (!hadMulti && !tooFar) {
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastTapTime < 300 &&
                                        (upPos - lastTapPos).getDistance() < 72f
                                    ) {
                                        lastTapTime = 0L
                                        toggleZoom()
                                    } else {
                                        lastTapTime = now
                                        lastTapPos = upPos
                                        focusRing = upPos
                                        val point = previewView.meteringPointFactory
                                            .createPoint(upPos.x, upPos.y)
                                        camera?.cameraControl?.startFocusAndMetering(
                                            FocusMeteringAction.Builder(point).build()
                                        )
                                    }
                                }
                            }
                        }
                    }
            )

            // ---- Aspect mask (Option B): dim everything the crop
            // cuts and draw the amber CUT LINES where the saved
            // photo's top/bottom edges land. The preview stays
            // full-bleed underneath (the look the mockup approved);
            // bands are sized from the ANIMATED frame, so ratio
            // changes slide and the lines travel with the ticks.
            // Placed BEFORE the focus ring so a tap outside the frame
            // still acks visibly.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val scrim = Color.Black.copy(alpha = 0.62f)
                        val ft = frameTop.toPx()
                        val fb = ft + frameH.toPx()
                        val w = size.width
                        val line = 1.5.dp.toPx()
                        if (ft > 0f) {
                            drawRect(scrim, size = Size(w, ft))
                            drawLine(HudAmber, Offset(0f, ft), Offset(w, ft), line)
                        }
                        if (fb < size.height) {
                            drawRect(
                                scrim,
                                topLeft = Offset(0f, fb),
                                size = Size(w, size.height - fb),
                            )
                            drawLine(HudAmber, Offset(0f, fb), Offset(w, fb), line)
                        }
                    },
            )

            // Brief white ring where you tapped -- the visual ack that
            // focus was requested (result lands a beat later).
            focusRing?.let { pos ->
                val density = LocalDensity.current
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset {
                            val half = with(density) { 36.dp.toPx() }
                            IntOffset(
                                (pos.x - half).roundToInt(),
                                (pos.y - half).roundToInt()
                            )
                        }
                        .size(72.dp)
                        .border(2.dp, Color.White, CircleShape)
                )
            }

            // ---- Quick toggle: composition grid (thirds guides).
            // Guides live INSIDE the aspect frame, so they describe
            // the crop you'll actually save (the band, at every
            // ratio now). ----
            if (showGrid) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val stroke = 1.dp.toPx()
                            val w = size.width
                            val ft = frameTop.toPx()
                            val fh = frameH.toPx()
                            for (i in 1..2) {
                                val x = w * i / 3f
                                val y = ft + fh * i / 3f
                                drawLine(HudAmberDim, Offset(x, ft), Offset(x, ft + fh), stroke)
                                drawLine(HudAmberDim, Offset(0f, y), Offset(w, y), stroke)
                            }
                        },
                )
            }

            // ---- HUD: status strip (quick toggles + readiness) ----
            StatusStrip(
                grid = showGrid,
                onGrid = { showGrid = !showGrid },
                timer = timerSeconds,
                onTimer = {
                    timerSeconds = when (timerSeconds) {
                        0 -> 3; 3 -> 5; 5 -> 10; else -> 0
                    }
                },
                aspect = ASPECTS[aspectIndex],
                onAspect = {
                    aspectIndex = (aspectIndex + 1) % ASPECTS.size
                },
                ready = !isProcessing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp),
            )

            // ---- HUD: mood command line (the agent's slot) ----
            MoodCommandLine(
                input = moodInput,
                onInput = { moodInput = it },
                onApply = applyMood,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 12.dp, end = 12.dp),
            )

            // Slice 5: diagnostics line -- last capture's real numbers.
            // Debug builds only; sits just above the top cut line, non-clickable
            // so taps fall through to the focus layer underneath.
            if (isDebugBuild) {
                diagnostics?.let { line ->
                    Text(
                        text = line,
                        color = Color.White,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 150.dp, start = 48.dp)
                            .background(
                                Color.Black.copy(alpha = 0.55f),
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            // ---- HUD: crop ticks (Fix 1, mockup-approved) -- short
            // strokes straddling the cut line at each corner: the line
            // stays ONE continuous stroke (the old L-brackets drew a
            // dimmer arm right on the line = seams at every corner),
            // and the corners still read instantly. They slide with
            // the animated frame; the reticle is the photo's center
            // by construction (frame is centered). ----
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val stroke = 2.dp.toPx()
                        val len = 26.dp.toPx()
                        val over = 8.dp.toPx()
                        val inset = 14.dp.toPx()
                        val tick = HudAmber.copy(alpha = 0.75f)
                        val ft = frameTop.toPx()
                        val fb = ft + frameH.toPx()
                        val w = size.width
                        drawLine(tick, Offset(inset, ft - over), Offset(inset, ft - over + len), stroke)
                        drawLine(tick, Offset(w - inset, ft - over), Offset(w - inset, ft - over + len), stroke)
                        drawLine(tick, Offset(inset, fb + over - len), Offset(inset, fb + over), stroke)
                        drawLine(tick, Offset(w - inset, fb + over - len), Offset(w - inset, fb + over), stroke)
                    },
            )
            HudReticle(Modifier.align(Alignment.Center))

            // ---- HUD: EV ladder (left edge) -- the sensor-side knob.
            // Hidden when the device reports no EV support. ----
            camera?.cameraInfo?.exposureState?.let { exposure ->
                if (exposure.isExposureCompensationSupported) {
                    EvLadder(
                        current = evIndex,
                        step = exposure.exposureCompensationStep.toFloat(),
                        lo = exposure.exposureCompensationRange.lower,
                        hi = exposure.exposureCompensationRange.upper,
                        onSelect = { next ->
                            val clamped = next.coerceIn(
                                exposure.exposureCompensationRange.lower,
                                exposure.exposureCompensationRange.upper,
                            )
                            if (clamped != evIndex) {
                                evIndex = clamped
                                camera?.cameraControl
                                    ?.setExposureCompensationIndex(clamped)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 14.dp),
                    )
                }
            }

            // ---- HUD: zoom ladder (right edge) -- the lens-side
            // mirror of the EV ladder: sensor knob left, lens knob
            // right, symmetric panel. Tap a step to jump (0.5 = the
            // physical ultrawide); hidden when the bound lens offers a
            // single step (typical front camera) where it could only
            // ever say "1". Pinch + double-tap work everywhere
            // regardless. ----
            if (zoomSteps.size >= 2) {
                ZoomLadder(
                    steps = zoomSteps,
                    current = zoomRatio,
                    onSelect = { applyZoom(it) },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 10.dp),
                )
            }

            // ---- HUD: transient zoom readout (mockup Z1): exact
            // ratio while pinching, fades when the fingers stop. ----
            if (zoomReadout) {
                Text(
                    text = String.format(Locale.US, "%.1f×", zoomRatio),
                    color = HudAmber,
                    fontFamily = HudText,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 150.dp)
                        .background(HudGlass, RoundedCornerShape(6.dp))
                        .border(1.dp, HudAmberDim, RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            // ---- HUD: bottom controls. No scrim -- the panel lives at
            // the very bottom edge so the viewfinder stays full-bleed.
            // Looks tray collapses into the handle; the active look's
            // name is always on it, so state is never hidden.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (looksExpanded) {
                    PresetRow(
                        selected = recipe,
                        mood = moodRecipe,
                        onSelect = {
                            recipe = it
                            looksExpanded = false
                        },
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }
                // Handle rides ABOVE the bottom cut line (Fix 1): the
                // old 14dp gap left the line crossing the handle's
                // glass. 34dp clears it at every aspect ratio.
                LooksHandle(
                    look = recipe.name,
                    expanded = looksExpanded,
                    onClick = { looksExpanded = !looksExpanded },
                    modifier = Modifier.padding(bottom = 34.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    HudFlip(
                        enabled = !isProcessing,
                        onClick = { useFront = !useFront },
                    )
                    // Shutter: dashed ring + amber core; dimmed + inert
                    // while processing (prevents duplicate captures).
                    // With a timer armed, starts the countdown instead of
                    // firing immediately.
                    HudShutter(
                        enabled = !isProcessing && countdown == 0,
                        onClick = {
                            if (timerSeconds > 0) {
                                countdown = timerSeconds
                            } else {
                                fireCapture()
                            }
                        },
                    )
                    // Spacer keeps the shutter visually centered between
                    // flip and its mirror slot; reserves the right side.
                    Box(modifier = Modifier.size(42.dp))
                }
                Text(
                    text = when {
                        countdown > 0 -> "$countdown"
                        isProcessing -> "processing\u2026"
                        else -> " "
                    },
                    color = HudAmber,
                    fontSize = if (countdown > 0) 20.sp else 11.sp,
                    fontFamily = HudText,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .height(24.dp),
                )
            }

            // ---- Last-shot thumb: durable door into the viewer (the
            // flash is the glance, this is review). Sits opposite the
            // flip at shutter height; hidden until the first save so
            // the clean first-run viewfinder stays clean. ----
            lastShot?.let { uri ->
                LastShotThumb(
                    uri = uri,
                    isNew = !shotViewed,
                    onClick = { viewerOpen = true },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = 69.dp),
                )
            }

            // ---- Post-capture overlays, drawn last so they cover the
            // HUD: viewer first, flash on top of everything. ----
            if (viewerOpen) {
                lastShot?.let { uri ->
                    ShotViewer(
                        initial = uri,
                        onClose = {
                            viewerOpen = false
                            shotViewed = true
                        },
                        onShotsChanged = { list ->
                            // Deletions can empty the folder or drop the
                            // current last shot -- keep thumb honest.
                            lastShot = list.firstOrNull()
                            if (lastShot == null) shotViewed = true
                        },
                    )
                }
            }
            flashShot?.let { uri ->
                CaptureFlash(
                    uri = uri,
                    look = recipe.name,
                    onDismiss = { flashShot = null },
                )
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("Aperture needs the camera to do its thing.")
            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                Text("Grant camera access")
            }
        }
    }
}

// HUD palette -- the rangefinder aesthetic (approved: amber accent,
// JetBrains Mono, glass panels). One place to retune the whole look.
val HudAmber = Color(0xFFFFB340)
val HudAmberDim = HudAmber.copy(alpha = 0.55f)
val HudGlass = Color(0xCC0E0902)
// The HUD's voice: JetBrains Mono (bundled -- the font every approved
// mockup rendered with; the platform monospace was anonymous). Regular
// for readouts, Bold for the active EV tick / SET.
val HudText = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
)

// Aspect toggle values, cycled by the strip chip. The SAVED photo is
// center-cropped to the selected ratio AND the viewfinder masks to the
// same frame (animated), so the screen shows the crop before you shoot.
val ASPECTS = listOf("4:3", "16:9", "1:1")

// The mood command line: the exact slot the on-device agent will occupy
// later -- same field, smarter occupant. Renders as a terminal prompt
// (">" + blinking caret) because that's what it is: the agent's REPL.
// Scene words ("golden hour") build a fresh look from default;
// correction words ("warmer", "less grain") tune the active look.
@Composable
fun MoodCommandLine(
    input: String,
    onInput: (String) -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(HudGlass, RoundedCornerShape(4.dp))
            .border(1.dp, HudAmberDim, RoundedCornerShape(4.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(">", color = HudAmber, fontFamily = HudText, fontSize = 14.sp)
        Box(modifier = Modifier.weight(1f)) {
            BasicTextField(
                value = input,
                onValueChange = onInput,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(
                    color = Color.White,
                    fontFamily = HudText,
                    fontSize = 14.sp,
                ),
                cursorBrush = SolidColor(HudAmber),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onApply() }),
            )
            if (input.isEmpty()) {
                Text(
                    text = "describe the shot\u2026",
                    color = HudAmberDim,
                    fontFamily = HudText,
                    fontSize = 14.sp,
                )
            }
        }
        // SET -- explicit apply for thumb reach; Enter on the keyboard
        // does the same.
        Box(
            modifier = Modifier
                .background(HudAmber, RoundedCornerShape(3.dp))
                .clickable(onClick = onApply)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                text = "SET",
                color = Color(0xFF17120A),
                fontFamily = HudText,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            )
        }
    }
}

// The mood vocabulary in physical form. The agent replaces this picker
// later -- but the presets are what it will be choosing FROM. When a mood
// is applied, its chip appears first so the user can see and re-select
// their own words.
@Composable
fun PresetRow(
    selected: LookRecipe,
    mood: LookRecipe?,
    onSelect: (LookRecipe) -> Unit,
    modifier: Modifier = Modifier,
) {
    val chips: List<LookRecipe> = if (mood != null) listOf(mood) + LookRecipe.ALL else LookRecipe.ALL
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEach { preset ->
            FilterChip(
                selected = preset.name == selected.name,
                onClick = { onSelect(preset) },
                label = { Text(preset.name) },
                shape = RoundedCornerShape(50),
            )
        }
    }
}

// ---- HUD components (rangefinder aesthetic) ----------------------------

// Status strip: quick toggles (grid · timer · aspect) + readiness dot.
// EV lives on the EvLadder -- it's the control, so it owns the readout.
// Every chip is real: grid draws composition guides, timer delays the
// shutter, aspect center-crops the SAVED photo AND masks the viewfinder
// to the same frame (what you see in the gallery is what the chip said).
@Composable
fun StatusStrip(
    grid: Boolean,
    onGrid: () -> Unit,
    timer: Int,
    onTimer: () -> Unit,
    aspect: String,
    onAspect: () -> Unit,
    ready: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(HudGlass, RoundedCornerShape(4.dp))
            .border(1.dp, HudAmberDim, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HudToggle(label = "grid", on = grid, onClick = onGrid)
        HudToggle(
            label = if (timer == 0) "timer" else "${timer}s",
            on = timer != 0,
            onClick = onTimer,
        )
        HudToggle(label = aspect, on = aspect != "4:3", onClick = onAspect)
        Row(
            modifier = Modifier.padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(
                        if (ready) HudAmber else HudAmberDim,
                        CircleShape,
                    ),
            )
            Text(
                text = if (ready) "ready" else "proc",
                color = if (ready) HudAmber else HudAmberDim,
                fontFamily = HudText,
                fontSize = 11.sp,
            )
        }
    }
}

// One strip chip: monospace label in a hairline box; lit when active.
@Composable
fun HudToggle(label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .border(
                1.dp,
                if (on) HudAmber else HudAmberDim,
                RoundedCornerShape(3.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            color = if (on) HudAmber else HudAmberDim,
            fontFamily = HudText,
            fontSize = 10.sp,
        )
    }
}

// Center reticle -- the photo's CENTER (the frame is width-anchored
// and centered, so screen center = photo center). Focus feedback is
// the tap ring.
@Composable
fun HudReticle(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(54.dp)
            .drawBehind {
                val stroke = 1.dp.toPx()
                val c = center
                val r = 10.dp.toPx()
                drawLine(
                    HudAmberDim,
                    Offset(c.x - r, c.y),
                    Offset(c.x + r, c.y),
                    stroke,
                )
                drawLine(
                    HudAmberDim,
                    Offset(c.x, c.y - r),
                    Offset(c.x, c.y + r),
                    stroke,
                )
                drawCircle(HudAmberDim, radius = r, style = Stroke(stroke))
            },
    )
}

// EV ladder -- the sensor-side knob, as a vertical scale instead of the
// old -/+ stepper. Drag to scrub (drag up = brighter, one threshold of
// travel = one discrete EV step; a fast swipe crosses several), or tap
// a tick directly -- one tap = one step, what the agent's API maps to.
// The active tick is brighter and longer; glow comes free from the
// amber-on-black contrast.
@Composable
fun EvLadder(
    current: Int,
    step: Float,
    lo: Int,
    hi: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // rememberUpdatedState: the drag gesture runs in a long-lived
    // pointerInput coroutine that must see the latest current/onSelect
    // without being restarted on every EV change (restart would drop
    // the drag's accumulated distance mid-swipe).
    val currentNow by rememberUpdatedState(current)
    val selectNow by rememberUpdatedState(onSelect)

    Column(
        modifier = modifier
            .pointerInput(Unit) {
                var acc = 0f
                val threshold = 24.dp.toPx()
                detectVerticalDragGestures { _, dragAmount ->
                    // Finger up (negative dragAmount) = brighter.
                    acc += dragAmount
                    Log.d("Aperture", "ev-drag: amount=$dragAmount acc=$acc")
                    while (kotlin.math.abs(acc) >= threshold) {
                        val dir = if (acc < 0f) 1 else -1
                        // Consume the threshold in the direction of the
                        // drag -- `+=` keeps acc shrinking toward zero.
                        // (`-=` ran away: |acc| grew every iteration and
                        // spun the main thread until the system killed
                        // the app.)
                        acc += threshold * dir
                        Log.d("Aperture", "ev-drag: step dir=$dir -> ${currentNow + dir}")
                        selectNow(currentNow + dir)
                    }
                }
            },
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "EV",
            color = HudAmberDim,
            fontFamily = HudText,
            fontSize = 9.sp,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        // Window the ladder around the current index (±4 ticks): sensor
        // ranges can be 25+ steps wide, and a full-height scale collides
        // with the command line. Ticks top (brightest) to bottom; labels
        // in real EV units.
        val halfWindow = 4
        val top = minOf(hi, current + halfWindow)
        val bottom = maxOf(lo, current - halfWindow)
        for (i in top downTo bottom) {
            val active = i == current
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clickable { onSelect(i) }
                    .padding(vertical = 3.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(if (active) 18.dp else 10.dp)
                        .height(if (active) 2.dp else 1.dp)
                        .background(if (active) HudAmber else HudAmberDim),
                )
                Text(
                    text = String.format(Locale.US, "%+.1f", i * step),
                    color = if (active) HudAmber else HudAmberDim,
                    fontFamily = HudText,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 9.sp,
                )
            }
        }
    }
}

// Zoom ladder -- the lens-side knob, mirroring EvLadder on the RIGHT
// edge (mockup Z1: sensor left, lens right). Rounded pills instead of
// ticks: these are selectable steps, not a continuous scale -- tap to
// jump; pinch anywhere else on the viewfinder for in-between ratios
// (the transient readout carries those, no pill claims them). Steps
// arrive pre-filtered to the bound lens, so the list never offers a
// ratio the hardware can't reach. The PINCH hint teaches the gesture
// the ladder can't express (pillar 3: teach, don't just do).
@Composable
fun ZoomLadder(
    steps: List<Float>,
    current: Float,
    onSelect: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (step in steps) {
            val active = kotlin.math.abs(current - step) < 0.05f
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) HudAmber else HudGlass)
                    .border(
                        1.dp,
                        if (active) HudAmber else Color(0xFF3A322A),
                        RoundedCornerShape(12.dp),
                    )
                    .clickable { onSelect(step) }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                Text(
                    // 0.5 prints "0.5"; 1.0/2.0 print "1"/"2" (the
                    // way every camera labels them).
                    text = if (step == step.toInt().toFloat()) {
                        step.toInt().toString()
                    } else {
                        step.toString()
                    },
                    color = if (active) Color(0xFF0E0902) else HudAmberDim,
                    fontFamily = HudText,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 10.sp,
                )
            }
        }
        Text(
            text = "PINCH",
            color = HudAmber.copy(alpha = 0.4f),
            fontFamily = HudText,
            fontSize = 7.sp,
        )
    }
}

// Looks handle: collapsed tray + always-visible active look name.
// Tap expands the preset chips above it (auto-expanded on mood apply,
// so the user's own chip lands where they expect it).
@Composable
fun LooksHandle(
    look: String,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(HudGlass, RoundedCornerShape(4.dp))
            .border(1.dp, HudAmberDim, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = if (expanded) "looks \u25be" else "looks \u25b8",
            color = HudAmberDim,
            fontFamily = HudText,
            fontSize = 11.sp,
        )
        Text(
            text = look,
            color = HudAmber,
            fontFamily = HudText,
            fontSize = 11.sp,
        )
    }
}

// Shutter: amber core in a glass ring with a dashed outer ring --
// metered-release flavor. Dimmed + inert while processing.
@Composable
fun HudShutter(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(72.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .drawBehind {
                val c = center
                val outer = 34.dp.toPx()
                val inner = 26.dp.toPx()
                drawCircle(
                    HudGlass,
                    radius = outer,
                    style = Stroke(2.dp.toPx()),
                )
                drawCircle(
                    HudAmberDim,
                    radius = outer + 4.dp.toPx(),
                    style = Stroke(
                        1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(10f, 8f),
                        ),
                    ),
                )
                drawCircle(HudAmber, radius = inner)
            }
            .clickable(enabled = enabled, onClick = onClick),
    )
}

// Flip: glass square, monospace label. Inert while processing --
// rebinding the session under an active capture would kill the photo.
@Composable
fun HudFlip(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(42.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .background(HudGlass, RoundedCornerShape(4.dp))
            .border(1.dp, HudAmberDim, RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "flip",
            color = HudAmber,
            fontFamily = HudText,
            fontSize = 11.sp,
        )
    }
}

// Capture flow: raw JPEG to cache -> full recipe in LookLab -> MediaStore.
// Raw first (never lose a photo to a processing crash), then processed.
// onFinished fires on every exit path (success, processing failure,
// capture error) so the shutter's busy state always clears.
// onDiagnostics delivers the slice-5 measurement line (dims, timings,
// peak native heap) for the debug overlay.
private fun capturePhoto(
    context: Context,
    imageCapture: ImageCapture,
    recipe: LookRecipe,
    photoAspect: Float,
    screenAspect: Float,
    onFinished: () -> Unit,
    onDiagnostics: (String) -> Unit,
    onSaved: (Uri?) -> Unit = {},
) {
    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val cacheFile = File(context.cacheDir, "aperture_$timestamp.jpg")
    val options = ImageCapture.OutputFileOptions.Builder(cacheFile).build()

    // Capture latency starts here: tap (or timer zero) -> sensor JPEG
    // on disk. The diagnostics line reports this as "shutter" -- the
    // part of the wait the user feels before any processing moves.
    val tapStart = System.nanoTime()
    imageCapture.takePicture(
        options,
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                // Heavy work off the main thread; MediaStore write on a
                // background thread too so the UI never hitches.
                Thread {
                    // TWO-PHASE CAPTURE (stock-camera feel, measured
                    // 2026-12-18): blocking the user on the full 12MP
                    // pipeline floors at ~1.3s no matter how fast the
                    // stages get (shutter 343 + decode 661 + look 671
                    // + encode 393). Stock camera apps never do that --
                    // they show you a photo NOW and finish the final
                    // quality behind your back. Same structure here.
                    try {
                        val pipeStart = System.nanoTime()
                        val shutterMs = (pipeStart - tapStart) / 1_000_000

                        // PHASE 1 -- INSTANT SAVE. The sensor JPEG is
                        // already on disk once shutterMs lands. Decode
                        // at HALF res (inSampleSize=2), run the SAME
                        // crop + look on the ~1.3MP result, save --
                        // flash, thumb and viewer all fire from this
                        // uri while the full-res version is still
                        // cooking. Crop math is resolution-independent
                        // (it derives from the bitmap's own dims), so
                        // framing is identical to the final. The look
                        // runs at half res too: the flash displays it
                        // within 1.1x of 1:1, so grain and warmth read
                        // the same as the final.
                        val quickOpts =
                            BitmapFactory.Options().apply { inSampleSize = 2 }
                        val quickRaw = BitmapFactory.decodeFile(
                            cacheFile.absolutePath, quickOpts
                        )
                        val quickUpright =
                            applyExifOrientation(quickRaw, cacheFile.absolutePath)
                        if (quickUpright !== quickRaw) quickRaw.recycle()
                        val quickCropped =
                            centerCrop(quickUpright, photoAspect, screenAspect)
                        if (quickCropped !== quickUpright) quickUpright.recycle()
                        val quickLookStart = System.nanoTime()
                        // LookLab CONSUMES its source (memory ownership
                        // -- see LookLab.kt).
                        val quick = LookLab.apply(quickCropped, recipe)
                        val quickLookMs =
                            (System.nanoTime() - quickLookStart) / 1_000_000
                        val quickW = quick.width
                        val quickH = quick.height
                        val savedUri =
                            saveToGallery(context, quick, "APERTURE_$timestamp.jpg")
                        quick.recycle()
                        val readyMs = (System.nanoTime() - pipeStart) / 1_000_000
                        Log.d(
                            "Aperture",
                            "quick: ${quickW}x$quickH · shutter $shutterMs · " +
                                "look $quickLookMs · ready $readyMs",
                        )
                        Handler(Looper.getMainLooper()).post {
                            onDiagnostics("${quickW}x$quickH · ready ${readyMs}ms")
                            onSaved(savedUri)
                            Toast.makeText(
                                context,
                                "Saved with '${recipe.name}' look to Pictures/Aperture",
                                Toast.LENGTH_SHORT
                            ).show()
                            onFinished()
                        }

                        // PHASE 2 -- FULL-RES FINISH, same background
                        // thread, nothing user-visible waits on it:
                        // decode the full sensor, same crop + look at
                        // full quality, then OVERWRITE the quick save
                        // IN PLACE (same MediaStore uri -> flash, thumb,
                        // viewer and the gallery app all upgrade on
                        // their next read, no state juggling). A
                        // failure here keeps the half-res photo -- a
                        // valid fallback -- and only logs.
                        if (savedUri != null) {
                            try {
                                val finalStart = System.nanoTime()
                                val raw =
                                    BitmapFactory.decodeFile(cacheFile.absolutePath)
                                // Sensor output dims -- the resolution
                                // the memory path has to survive.
                                val captureW = raw.width
                                val captureH = raw.height
                                // CameraX records rotation as EXIF, not
                                // in the pixels; we re-encode, so bake
                                // it in now or the photo saves sideways.
                                val upright = applyExifOrientation(
                                    raw, cacheFile.absolutePath
                                )
                                if (upright !== raw) raw.recycle()
                                // Crop BEFORE the look: only the pixels
                                // that survive the frame get grain +
                                // local contrast.
                                val cropped = centerCrop(
                                    upright, photoAspect, screenAspect
                                )
                                if (cropped !== upright) upright.recycle()
                                val lookStart = System.nanoTime()
                                val prepMs =
                                    (lookStart - finalStart) / 1_000_000
                                val processed = LookLab.apply(cropped, recipe)
                                val lookMs =
                                    (System.nanoTime() - lookStart) / 1_000_000
                                val savedW = processed.width
                                val savedH = processed.height
                                overwriteGallery(context, savedUri, processed)
                                processed.recycle()
                                val finalMs =
                                    (System.nanoTime() - finalStart) / 1_000_000
                                val peakMb =
                                    LookLab.peakNativeBytes / (1024 * 1024)
                                val line =
                                    "${captureW}x$captureH → ${savedW}x$savedH · " +
                                        "ready ${readyMs}ms · final ${finalMs}ms · " +
                                        "peak ${peakMb}MB"
                                Log.d("Aperture", "final: $line")
                                // Full stage split of the background leg:
                                // prep = decode + EXIF rotate + crop,
                                // save = JPEG encode + overwrite.
                                Log.d(
                                    "Aperture",
                                    "stages: shutter $shutterMs · prep $prepMs · " +
                                        "look $lookMs · " +
                                        "save ${finalMs - prepMs - lookMs} · " +
                                        "final $finalMs",
                                )
                                Handler(Looper.getMainLooper()).post {
                                    onDiagnostics(line)
                                }
                            } catch (e: Exception) {
                                Log.w("Aperture", "full-res finish failed: $e")
                                Handler(Looper.getMainLooper()).post {
                                    Toast.makeText(
                                        context,
                                        "Full-res finish failed (half-res saved)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            } finally {
                                cacheFile.delete()
                            }
                        } else {
                            cacheFile.delete()
                        }
                    } catch (e: Exception) {
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(context, "Processing failed: ${e.message}", Toast.LENGTH_LONG).show()
                            onFinished()
                        }
                    }
                }.start()
            }

            override fun onError(exception: ImageCaptureException) {
                Toast.makeText(context, "Capture failed: ${exception.message}", Toast.LENGTH_LONG).show()
                onFinished()
            }
        }
    )
}

// Center-crop the saved photo to EXACTLY the region the viewfinder
// frame marks (Option B honesty: frame lines = photo edges). The
// preview is FILL_CENTER: the sensor is scaled to COVER the screen,
// so its sides are cut before any band applies -- the crop must start
// from that same visible width (sensorHeight x screenAspect), then the
// band adds the top/bottom cut. photoAspect is PORTRAIT w/h (3/4 for
// "4:3"). Returns the source unchanged when nothing is cut (no alloc).
private fun centerCrop(
    source: Bitmap,
    photoAspect: Float,
    screenAspect: Float,
): Bitmap {
    val w = source.width
    val h = source.height
    // The slice of the sensor the screen can actually show...
    val cropW = minOf((h * screenAspect).roundToInt(), w)
    // ...then the frame band's top/bottom cut on top of that.
    val cropH = minOf((cropW / photoAspect).roundToInt(), h)
    if (cropW >= w && cropH >= h) return source
    val x = (w - cropW) / 2
    val y = (h - cropH) / 2
    return Bitmap.createBitmap(source, x, y, cropW, cropH)
}

// TEACHING NOTE -- EXIF rotation: the camera sensor is landscape; the JPEG
// pixels stay landscape and the photo viewer is expected to read the
// Orientation tag and rotate on display. We're decoding to a Bitmap and
// re-encoding (which drops EXIF), so we must physically rotate here.
private fun applyExifOrientation(source: Bitmap, path: String): Bitmap {
    val orientation = try {
        ExifInterface(path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        else -> return source
    }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

private fun saveToGallery(context: Context, bitmap: Bitmap, fileName: String): Uri? {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Aperture")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = context.contentResolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
    ) ?: return null
    context.contentResolver.openOutputStream(uri)?.use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
    }
    values.clear()
    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
    context.contentResolver.update(uri, values, null, null)
    return uri
}

// PHASE 2 of capture: replace the quick save's bytes with the full-res
// final, IN PLACE -- same MediaStore uri, so every surface already
// pointing at it (flash, thumb, viewer, gallery) upgrades on its next
// read with no state juggling. "wt" = write + TRUNCATE: the quick save
// is smaller than the final, so without truncation stale trailing bytes
// would corrupt the JPEG. SIZE is measured while compressing so the
// column stays honest for anything that reads it.
private fun overwriteGallery(context: Context, uri: Uri, bitmap: Bitmap) {
    val buffer = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, buffer)
    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
        buffer.writeTo(out)
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.SIZE, buffer.size())
    }
    context.contentResolver.update(uri, values, null, null)
}
