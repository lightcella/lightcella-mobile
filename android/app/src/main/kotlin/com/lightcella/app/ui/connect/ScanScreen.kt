package com.lightcella.app.ui.connect

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.camera.core.CameraInfoUnavailableException
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.lightcella.app.R
import com.lightcella.app.ui.common.ErrorLine
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.SecondaryButton
import com.lightcella.app.ui.common.openAppSettings
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The camera, asked for only here, reading QR codes with zxing: no Google Play services needed. */
@Composable
fun ScanScreen(
    /** False when the code is refused: the camera then reads on. */
    onCode: (String) -> Boolean,
    onBack: () -> Unit,
    onEnterCode: () -> Unit,
    @StringRes error: Int?,
) {
    val context = LocalContext.current
    // No camera at all (some tablets), or one CameraX could not start.
    var cameraFailed by remember {
        mutableStateOf(!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
    }
    var allowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            asked = true
        }
    LaunchedEffect(Unit) { if (!allowed && !cameraFailed) launcher.launch(Manifest.permission.CAMERA) }
    // Allowed in the phone's settings meanwhile.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    Page(stringResource(R.string.connect_scan), onBack = onBack) {
        Muted(stringResource(R.string.scan_where))
        ErrorLine(error?.let { stringResource(it) })
        if (cameraFailed) {
            ErrorLine(stringResource(R.string.scan_camera_failed))
            SecondaryButton(stringResource(R.string.connect_enter_code), onEnterCode)
        } else if (allowed) {
            CameraPreview(onCode, onFailed = { cameraFailed = true })
        } else if (asked) {
            ErrorLine(stringResource(R.string.scan_needs_camera))
            SecondaryButton(stringResource(R.string.scan_open_settings), { openAppSettings(context) })
            SecondaryButton(stringResource(R.string.connect_enter_code), onEnterCode)
        }
    }
}

@Composable
private fun CameraPreview(
    onCode: (String) -> Boolean,
    onFailed: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val reader =
        remember {
            MultiFormatReader().apply {
                setHints(
                    mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        // The web app is dark by default; its code may be light on dark.
                        DecodeHintType.ALSO_INVERTED to true,
                        DecodeHintType.TRY_HARDER to true,
                    ),
                )
            }
        }
    val released = remember { AtomicBoolean(false) }
    val found = remember { AtomicBoolean(false) }
    // The code last refused, so the same code in the next frames is not refused again and again.
    val refused = remember { AtomicReference<String?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            released.set(true)
            executor.shutdown()
        }
    }
    AndroidView(
        factory = { viewContext ->
            val view = PreviewView(viewContext)
            val future = ProcessCameraProvider.getInstance(viewContext)
            future.addListener({
                // The screen may be gone by the time the camera is ready.
                if (released.get()) return@addListener
                val provider =
                    try {
                        future.get()
                    } catch (_: ExecutionException) {
                        return@addListener onFailed()
                    }
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis =
                    ImageAnalysis
                        .Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                analysis.setAnalyzer(executor) { image ->
                    val text = if (found.get()) null else decode(reader, image)
                    image.close()
                    // One answer: the first readable code, not one per frame.
                    if (text != null && text != refused.get() && found.compareAndSet(false, true)) {
                        ContextCompat.getMainExecutor(context).execute {
                            if (!onCode(text)) {
                                refused.set(text)
                                found.set(false)
                            }
                        }
                    }
                }
                // A tablet may have a front camera only.
                val camera =
                    try {
                        listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                            .firstOrNull(provider::hasCamera)
                    } catch (_: CameraInfoUnavailableException) {
                        null
                    } ?: return@addListener onFailed()
                provider.unbindAll()
                try {
                    provider.bindToLifecycle(owner, camera, preview, analysis)
                } catch (_: IllegalArgumentException) {
                    onFailed()
                } catch (_: IllegalStateException) {
                    onFailed()
                }
            }, ContextCompat.getMainExecutor(viewContext))
            view
        },
        onRelease = {
            released.set(true)
            // Not waited for on the main thread: a provider not ready yet has bound nothing.
            val future = ProcessCameraProvider.getInstance(context)
            if (future.isDone) future.get().unbindAll()
        },
        modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f),
    )
}

/** The text of a QR code in the frame's luminance plane, or null. */
private fun decode(
    reader: MultiFormatReader,
    image: ImageProxy,
): String? {
    val plane = image.planes[0]
    val buffer = plane.buffer
    val bytes = ByteArray(buffer.remaining()).also(buffer::get)
    val source =
        PlanarYUVLuminanceSource(bytes, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
    return try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: NotFoundException) {
        null
    } finally {
        reader.reset()
    }
}
