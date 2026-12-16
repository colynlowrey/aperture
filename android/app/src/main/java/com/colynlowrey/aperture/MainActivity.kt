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
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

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

    // Tap-to-focus feedback: a brief ring at the last tap point.
    var focusRing by remember { mutableStateOf<Offset?>(null) }

    // The bound camera; focus/metering goes through its CameraControl.
    var camera by remember { mutableStateOf<Camera?>(null) }

    // Slice 5: which lens is bound, the EV index (seeded from hardware
    // state on every bind), and the last capture's diagnostics line
    // (null until the first photo). Diagnostics render only on debug
    // builds -- release hides the numbers via the debuggable flag.
    var useFront by remember { mutableStateOf(false) }
    var evIndex by remember { mutableStateOf(0) }
    var diagnostics by remember { mutableStateOf<String?>(null) }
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
                evIndex = bound.cameraInfo.exposureState.exposureCompensationIndex
            } catch (e: Exception) {
                if (useFront) useFront = false
                Toast.makeText(context, "Camera failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    if (hasPermission) {
        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

            // Tap anywhere on the preview to focus + meter there. The
            // metering point factory maps view coords to sensor coords
            // (handles the preview's crop/rotation for us). A real camera
            // locks AF once and stays -- without this, photos go soft the
            // moment you move.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            focusRing = pos
                            val point = previewView.meteringPointFactory
                                .createPoint(pos.x, pos.y)
                            camera?.cameraControl?.startFocusAndMetering(
                                FocusMeteringAction.Builder(point).build()
                            )
                        }
                    }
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

            // Slice 5: lens flip. Inert while processing -- rebinding the
            // session under an active capture would kill the photo.
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .size(44.dp)
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    .clickable(enabled = !isProcessing) { useFront = !useFront },
                contentAlignment = Alignment.Center
            ) {
                Text("flip", color = Color.White, fontSize = 12.sp)
            }

            // Slice 5: diagnostics line -- last capture's real numbers.
            // Debug builds only; non-clickable so taps fall through to
            // the focus layer underneath.
            if (isDebugBuild) {
                diagnostics?.let { line ->
                    Text(
                        text = line,
                        color = Color.White,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(16.dp)
                            .background(
                                Color.Black.copy(alpha = 0.55f),
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    // Scrim: the controls sit over live video; a soft dark
                    // panel keeps text and chips legible without hiding
                    // the frame above.
                    .background(
                        Color.Black.copy(alpha = 0.45f),
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MoodRow(
                    input = moodInput,
                    onInput = { moodInput = it },
                    onApply = applyMood,
                )
                // Looks tray: collapsed by default (viewfinder = default
                // look, one row of controls). Tap to expand the presets;
                // the active look's name lives on the button so the
                // current state is never hidden.
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = looksExpanded,
                        onClick = { looksExpanded = !looksExpanded },
                        label = {
                            Text(
                                if (looksExpanded) "looks \u25be"
                                else "look: ${recipe.name} \u25b8"
                            )
                        },
                        shape = RoundedCornerShape(50),
                    )
                }
                if (looksExpanded) {
                    PresetRow(
                        selected = recipe,
                        mood = moodRecipe,
                        onSelect = {
                            recipe = it
                            looksExpanded = false
                        },
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                // Exposure compensation -- the sensor-side counterpart to
                // the look chips (first knob the agent will drive that
                // isn't a look). Labeled "exposure" in the UI (user
                // feedback: EV is jargon). Hidden when the device reports
                // no EV support (some emulators don't).
                camera?.cameraInfo?.exposureState?.let { exposure ->
                    if (exposure.isExposureCompensationSupported) {
                        val step = exposure.exposureCompensationStep.toFloat()
                        val range = exposure.exposureCompensationRange
                        val lo = range.lower.toInt()
                        val hi = range.upper.toInt()
                        fun setEv(next: Int) {
                            val clamped = next.coerceIn(lo, hi)
                            if (clamped != evIndex) {
                                evIndex = clamped
                                camera?.cameraControl
                                    ?.setExposureCompensationIndex(clamped)
                            }
                        }
                        Row(
                            modifier = Modifier.padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            EvButton(label = "-") { setEv(evIndex - 1) }
                            Text(
                                text = String.format(Locale.US, "exposure %+.1f", evIndex * step),
                                color = Color.White,
                                fontSize = 14.sp,
                            )
                            EvButton(label = "+") { setEv(evIndex + 1) }
                        }
                    }
                }
                // Shutter: dimmed + inert while processing (prevents
                // duplicate captures); label reserves the line so the
                // layout never jumps.
                Box(
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .size(72.dp)
                        .alpha(if (isProcessing) 0.35f else 1f)
                        .background(Color.White, shape = CircleShape)
                        .clickable(enabled = !isProcessing) {
                            isProcessing = true
                            capturePhoto(
                                context,
                                imageCapture,
                                recipe,
                                onFinished = { isProcessing = false },
                                onDiagnostics = { diagnostics = it },
                            )
                        }
                )
                Text(
                    text = if (isProcessing) "processing\u2026" else " ",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .height(16.dp),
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

// The mood box: describe the shot in your own words, hit Set (or the
// keyboard's Done), and the viewfinder re-tunes. Scene words ("golden
// hour") build a fresh look from default; correction words ("warmer",
// "less grain") tune the look you're already on. This input is the
// exact slot the on-device agent will occupy later -- same field,
// smarter occupant.
@Composable
fun MoodRow(input: String, onInput: (String) -> Unit, onApply: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.width(250.dp),
            singleLine = true,
            placeholder = { Text("scene words or tweaks\u2026") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onApply() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.White.copy(alpha = 0.92f),
                unfocusedContainerColor = Color.White.copy(alpha = 0.92f),
                focusedTextColor = Color.Black,
                unfocusedTextColor = Color.Black,
            ),
        )
        Button(onClick = onApply) { Text("Set") }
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

// Small circular stepper for EV. Kept deliberately physical (two buttons
// around a readout) rather than a slider: EV moves in discrete thirds,
// and one tap = one step is what the agent's API maps to too.
@Composable
fun EvButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .background(Color.White.copy(alpha = 0.18f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 18.sp)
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
    onFinished: () -> Unit,
    onDiagnostics: (String) -> Unit,
) {
    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val cacheFile = File(context.cacheDir, "aperture_$timestamp.jpg")
    val options = ImageCapture.OutputFileOptions.Builder(cacheFile).build()

    imageCapture.takePicture(
        options,
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                // Heavy work off the main thread; MediaStore write on a
                // background thread too so the UI never hitches.
                Thread {
                    try {
                        val pipeStart = System.nanoTime()
                        val raw = BitmapFactory.decodeFile(cacheFile.absolutePath)
                        // Sensor output dims -- this is the resolution the
                        // memory path has to survive (12MP on a real phone).
                        val captureW = raw.width
                        val captureH = raw.height
                        // CameraX records rotation as EXIF metadata, not in
                        // the pixels. We re-encode, so bake it in now or the
                        // saved photo comes out sideways.
                        val upright = applyExifOrientation(raw, cacheFile.absolutePath)
                        if (upright !== raw) raw.recycle()
                        // LookLab CONSUMES its source (memory ownership --
                        // see LookLab.kt); no upright.recycle() here.
                        val lookStart = System.nanoTime()
                        val processed = LookLab.apply(upright, recipe)
                        val lookMs = (System.nanoTime() - lookStart) / 1_000_000
                        saveToGallery(context, processed, "APERTURE_$timestamp.jpg")
                        processed.recycle()
                        cacheFile.delete()
                        val totalMs = (System.nanoTime() - pipeStart) / 1_000_000
                        val peakMb = LookLab.peakNativeBytes / (1024 * 1024)
                        val line =
                            "${captureW}x$captureH · look ${lookMs}ms · " +
                                "total ${totalMs}ms · peak ${peakMb}MB"
                        Handler(Looper.getMainLooper()).post {
                            onDiagnostics(line)
                            Toast.makeText(
                                context,
                                "Saved with '${recipe.name}' look to Pictures/Aperture",
                                Toast.LENGTH_SHORT
                            ).show()
                            onFinished()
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
