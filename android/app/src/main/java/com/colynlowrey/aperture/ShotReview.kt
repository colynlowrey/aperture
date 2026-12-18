package com.colynlowrey.aperture

// Post-capture viewing -- the mockup-approved mix (A + B):
//   * CaptureFlash: instant full-screen glance after each save;
//     auto-dismisses in 2.5s, one tap skips straight back to the
//     viewfinder. A glance, not a destination -- no action row.
//   * LastShotThumb: persistent thumbnail by the shutter; badge while
//     the newest shot is unviewed. The durable door into review.
//   * ShotViewer: opt-in full-screen viewer + filmstrip of recent
//     Aperture shots, with share / delete / details.
// No image library: bitmaps decode from MediaStore on an IO thread
// with inSampleSize, so a 12 MP photo never needs 12 MP of RAM to
// display (the same memory discipline as the capture pipeline).

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Decode a shot for display. maxDim caps the longest edge (inSampleSize
// rounds down to powers of two); null while loading or if the uri is
// gone (deleted elsewhere).
@Composable
fun rememberShotBitmap(uri: Uri?, maxDim: Int): Bitmap? {
    val context = LocalContext.current
    var bmp by remember(uri, maxDim) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri, maxDim) {
        bmp = if (uri == null) null else withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                var sample = 1
                val longest = maxOf(bounds.outWidth, bounds.outHeight)
                while (longest / (sample * 2) >= maxDim) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (e: Exception) {
                null
            }
        }
    }
    return bmp
}

// ---- Capture flash: the automatic glance after each save ----
@Composable
fun CaptureFlash(uri: Uri, look: String, onDismiss: () -> Unit) {
    // Auto-dismiss: the flash never blocks a shooter for long (2.5s),
    // and one tap anywhere skips it immediately.
    LaunchedEffect(uri) {
        delay(2500)
        onDismiss()
    }
    val bmp = rememberShotBitmap(uri, maxDim = 1600)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable { onDismiss() },
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Last capture",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                text = "loading\u2026",
                color = HudAmberDim,
                fontFamily = HudText,
                fontSize = 13.sp,
            )
        }
        Text(
            text = "just now \u00b7 $look",
            color = HudAmber,
            fontFamily = HudText,
            fontSize = 11.sp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 16.dp, top = 16.dp)
                .background(HudGlass, RoundedCornerShape(4.dp))
                .padding(horizontal = 9.dp, vertical = 5.dp),
        )
        Text(
            text = "tap to return to viewfinder",
            color = Color.White.copy(alpha = 0.65f),
            fontFamily = HudText,
            fontSize = 11.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 64.dp),
        )
    }
}

// ---- Last-shot thumb: the persistent door into the viewer ----
@Composable
fun LastShotThumb(
    uri: Uri,
    isNew: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bmp = rememberShotBitmap(uri, maxDim = 256)
    Box(
        modifier = modifier
            .size(46.dp)
            .clip(RoundedCornerShape(6.dp))
            .border(1.5.dp, HudAmber, RoundedCornerShape(6.dp))
            .background(Color.Black)
            .clickable(onClick = onClick),
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Last shot",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        // Badge: the newest shot hasn't been opened in the viewer yet.
        if (isNew) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-6).dp)
                    .size(18.dp)
                    .background(HudAmber, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "1",
                    color = Color.Black,
                    fontFamily = HudText,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                )
            }
        }
    }
}

// ---- Viewer: filmstrip review with share / delete / details ----
@Composable
fun ShotViewer(
    initial: Uri,
    onClose: () -> Unit,
    onShotsChanged: (List<Uri>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shots by remember { mutableStateOf(listOf(initial)) }
    var selected by remember { mutableStateOf(initial) }
    var armDelete by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<String?>(null) }

    // Refresh from MediaStore on open: the filmstrip is Aperture's own
    // folder, newest first (DATE_ADDED -- we never set DATE_TAKEN).
    LaunchedEffect(Unit) {
        val fresh = withContext(Dispatchers.IO) { queryApertureShots(context) }
        if (fresh.isNotEmpty()) {
            shots = fresh
            if (selected !in fresh) selected = fresh.first()
        }
        onShotsChanged(shots)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0A))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "\u00d7 close",
                color = HudAmber,
                fontFamily = HudText,
                fontSize = 13.sp,
                modifier = Modifier
                    .clickable(onClick = onClose)
                    .border(1.dp, HudAmberDim, RoundedCornerShape(6.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "${shots.size} shot${if (shots.size == 1) "" else "s"}",
                color = HudAmberDim,
                fontFamily = HudText,
                fontSize = 11.sp,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = rememberShotBitmap(selected, maxDim = 1600)
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Capture",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            if (showDetails) {
                Text(
                    text = details ?: "reading\u2026",
                    color = HudAmber,
                    fontFamily = HudText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .background(HudGlass, RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        // Filmstrip: only worth showing once there's a second shot.
        if (shots.size > 1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
            ) {
                shots.take(15).forEach { s ->
                    val thumb = rememberShotBitmap(s, maxDim = 160)
                    val isSel = s == selected
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .border(
                                width = if (isSel) 2.dp else 1.dp,
                                color = if (isSel) HudAmber else HudAmberDim,
                                shape = RoundedCornerShape(4.dp),
                            )
                            .clickable {
                                selected = s
                                armDelete = false
                                showDetails = false
                            },
                    ) {
                        if (thumb != null) {
                            Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ViewerAction("share", Modifier.weight(1f)) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, selected)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    context.startActivity(Intent.createChooser(send, "Share photo"))
                } catch (e: Exception) {
                    Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
                }
            }
            // Two-tap delete: first tap arms ("confirm?"), second fires.
            ViewerAction(
                if (armDelete) "confirm?" else "delete",
                Modifier.weight(1f),
                danger = armDelete,
            ) {
                if (!armDelete) {
                    armDelete = true
                } else {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            try {
                                context.contentResolver.delete(selected, null, null)
                            } catch (e: Exception) {
                                // fall through to the refresh below
                            }
                        }
                        val rest = shots.filter { it != selected }
                        shots = rest
                        armDelete = false
                        showDetails = false
                        onShotsChanged(rest)
                        if (rest.isEmpty()) onClose() else selected = rest.first()
                    }
                }
            }
            ViewerAction(
                if (showDetails) "hide info" else "details",
                Modifier.weight(1f),
            ) {
                showDetails = !showDetails
                if (showDetails) {
                    scope.launch {
                        details = withContext(Dispatchers.IO) {
                            shotInfo(context, selected)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerAction(
    label: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        color = if (danger) Color(0xFFFF6B4A) else HudAmber,
        fontFamily = HudText,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .border(1.dp, if (danger) Color(0xFFFF6B4A) else HudAmberDim, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp),
    )
}

// Aperture's own MediaStore folder, newest first.
private fun queryApertureShots(context: Context, limit: Int = 15): List<Uri> {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val out = mutableListOf<Uri>()
    try {
        context.contentResolver.query(
            base,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATE_ADDED,
            ),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("Pictures/Aperture%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            while (c.moveToNext() && out.size < limit) {
                out.add(Uri.withAppendedPath(base, c.getString(idIdx)))
            }
        }
    } catch (e: Exception) {
        // folder unreadable (no shots yet) -- caller shows its default
    }
    return out
}

// One-line metadata for the details panel.
private fun shotInfo(context: Context, uri: Uri): String {
    var name = "?"
    var size = 0L
    var added = 0L
    try {
        context.contentResolver.query(
            uri,
            arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED,
            ),
            null, null, null,
        )?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: "?"
                size = c.getLong(1)
                added = c.getLong(2)
            }
        }
    } catch (e: Exception) {
        // show whatever we gathered
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
    } catch (e: Exception) {
        // dims stay 0x0
    }
    val date = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US).format(Date(added * 1000))
    return "$name\n${bounds.outWidth}\u00d7${bounds.outHeight} \u00b7 " +
        "${size / 1024} KB \u00b7 $date"
}
