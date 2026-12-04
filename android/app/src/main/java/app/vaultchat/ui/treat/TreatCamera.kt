package app.vaultchat.ui.treat

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vaultchat.R
import app.vaultchat.domain.permissions.AppPermission
import app.vaultchat.domain.permissions.PermissionStatus
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.permissions.PermissionPreferences
import app.vaultchat.ui.permissions.rememberPermissionRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * The celebration photo for a Party, Date or Gift (D-34): taken with the camera only (owner 2026-12-04), then looked
 * at and sent, or taken again. [sending] shows progress while the photo goes to the server.
 */
@Composable
fun TreatCamera(
    title: String,
    permissionPreferences: PermissionPreferences,
    sending: Boolean,
    onSend: (ByteArray) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val camera = rememberPermissionRequest(AppPermission.CAMERA, permissionPreferences)
    LaunchedEffect(Unit) { if (camera.status != PermissionStatus.Granted) camera.request() }
    var front by remember { mutableStateOf(false) }
    var taken by remember { mutableStateOf<Pair<ByteArray, Bitmap>?>(null) }
    var taking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler { if (taken != null && !sending) taken = null else onClose() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val shot = taken
        if (shot != null) {
            Image(shot.second.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else if (camera.status == PermissionStatus.Granted) {
            val owner = LocalLifecycleOwner.current
            val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
            val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
            AndroidView({ previewView }, Modifier.fillMaxSize())
            DisposableEffect(owner, front) {
                val future = ProcessCameraProvider.getInstance(context)
                var provider: ProcessCameraProvider? = null
                future.addListener({
                    val p = future.get()
                    provider = p
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    p.unbindAll()
                    runCatching {
                        p.bindToLifecycle(owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                    }
                }, ContextCompat.getMainExecutor(context))
                onDispose { provider?.unbindAll() }
            }
            // The shutter.
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = 28.dp), contentAlignment = Alignment.BottomCenter) {
                Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp))
                    Box(
                        Modifier.size(78.dp).clip(CircleShape).border(5.dp, Color.White, CircleShape).padding(8.dp).clip(CircleShape)
                            .background(if (taking) Color.White.copy(alpha = 0.5f) else Color.White)
                            .clickable(enabled = !taking) {
                                taking = true
                                val mirror = front
                                capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        scope.launch {
                                            taken = withContext(Dispatchers.Default) {
                                                try {
                                                    toJpeg(image.toBitmap(), image.imageInfo.rotationDegrees, mirror)
                                                } finally {
                                                    image.close()
                                                }
                                            }
                                            taking = false
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        taking = false
                                    }
                                })
                            },
                    )
                    IconButton(onClick = { front = !front }, modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f))) {
                        Icon(AppIcons.FlipCamera, contentDescription = stringResource(R.string.treat_flip_camera), tint = Color.White)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.treat_needs_camera), color = Color.White, textAlign = TextAlign.Center)
                TextButton(onClick = { camera.request() }) { Text(stringResource(R.string.treat_allow_camera), color = Color.White) }
            }
        }

        // Top: what the photo is for, and close.
        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.4f))) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close), tint = Color.White)
            }
            Text(title, color = Color.White, modifier = Modifier.padding(start = 12.dp).weight(1f))
        }

        if (shot != null) {
            Row(
                Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { taken = null }, enabled = !sending) { Text(stringResource(R.string.treat_retake), color = Color.White) }
                Button(
                    onClick = { onSend(shot.first) },
                    enabled = !sending,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) {
                    if (sending) CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp)
                    else Text(stringResource(R.string.treat_send_photo))
                }
            }
        }
    }
}

/** Longest side of a celebration photo; the server takes up to 2 MB. */
private const val LONG_SIDE = 1600
private const val MAX_BYTES = 1_900_000

private fun toJpeg(raw: Bitmap, rotation: Int, mirror: Boolean): Pair<ByteArray, Bitmap> {
    val longSide = maxOf(raw.width, raw.height)
    val scale = if (longSide > LONG_SIDE) LONG_SIDE.toFloat() / longSide else 1f
    val matrix = Matrix().apply {
        postScale(scale, scale)
        postRotate(rotation.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
    val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
    var bytes = ByteArray(0)
    for (quality in intArrayOf(90, 82, 72, 60)) {
        val out = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
        bytes = out.toByteArray()
        if (bytes.size <= MAX_BYTES) break
    }
    return bytes to upright
}
