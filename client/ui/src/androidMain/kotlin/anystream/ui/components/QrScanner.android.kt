/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.ui.components

import android.Manifest.permission.CAMERA
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.ImageFormat.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.checkSelfPermission
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Without a camera on the back, like on TVs, no code can be scanned. */
@SuppressLint("UnsupportedChromeOsCameraSystemFeature")
@Composable
internal actual fun isQrScannerSupported(): Boolean = LocalContext.current.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)

@Composable
internal actual fun QrScannerNative(
    onScan: (String) -> Unit,
    onError: (String?) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasRequestedPermission by remember { mutableStateOf(false) }
    var hasCameraPermission by remember {
        mutableStateOf(checkSelfPermission(context, CAMERA) == PERMISSION_GRANTED)
    }

    val previewView = remember { PreviewView(context) }
    val cameraProvider = remember { ProcessCameraProvider.getInstance(context).get() }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPermission = granted
        // Android doesn't ask again after the second time.
        if (!granted) onError(CAMERA_DENIED)
    }

    val currentOnError by rememberUpdatedState(onError)
    LaunchedEffect(hasCameraPermission) {
        if (!hasRequestedPermission && !hasCameraPermission) {
            permissionLauncher.launch(CAMERA)
            hasRequestedPermission = true
        }
    }

    // The user can have allowed it in the system settings.
    LifecycleResumeEffect(Unit) {
        if (!hasCameraPermission && checkSelfPermission(context, CAMERA) == PERMISSION_GRANTED) {
            hasCameraPermission = true
            currentOnError(null)
        }
        onPauseOrDispose {}
    }

    DisposableEffect(cameraProvider) {
        onDispose {
            cameraProvider.unbindAll()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (hasCameraPermission) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    context.createQrCodeImageAnalysisUseCase(
                        lifecycleOwner = lifecycleOwner,
                        cameraProvider = cameraProvider,
                        previewView = previewView,
                        onScanned = onScan,
                        onError = { onError(CAMERA_UNAVAILABLE) },
                    )

                    previewView
                },
            )
        }
    }
}

private fun Context.createQrCodeImageAnalysisUseCase(
    lifecycleOwner: LifecycleOwner,
    cameraProvider: ProcessCameraProvider,
    previewView: PreviewView,
    onScanned: (String) -> Unit,
    onError: () -> Unit,
) {
    val preview =
        Preview
            .Builder()
            .build()
            .apply {
                surfaceProvider = previewView.surfaceProvider
            }
    val selector =
        CameraSelector
            .Builder()
            .requireLensFacing(CameraSelector.LENS_FACING_BACK)
            .build()

    val imageAnalysis =
        ImageAnalysis
            .Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()

    imageAnalysis.setAnalyzer(
        ContextCompat.getMainExecutor(this),
        QrCodeAnalyzer(
            onScanned = onScanned,
        ),
    )

    val useCaseGroup =
        UseCaseGroup
            .Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalysis)
            .build()

    try {
        cameraProvider.bindToLifecycle(
            lifecycleOwner,
            selector,
            useCaseGroup,
        )
    } catch (e: Throwable) {
        onError()
    }
}

private class QrCodeAnalyzer(
    private val onScanned: (String) -> Unit,
) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val supportedFormats =
        listOf(YUV_420_888, YUV_422_888, YUV_444_888)

    override fun analyze(image: ImageProxy) {
        // Without closing it no other image would arrive.
        image.use {
            if (!supportedFormats.contains(image.format)) return
            val plane = image.planes[0]
            val luminance = ByteArray(plane.buffer.remaining())
            plane.buffer.get(luminance)
            reader.decode(luminance, plane.rowStride, image.width, image.height)?.let(onScanned)
        }
    }
}

/**
 * Null without a code.
 *
 * @param rowStride how far the rows are apart, some cameras leave room between them.
 */
internal fun QRCodeReader.decode(
    luminance: ByteArray,
    rowStride: Int,
    width: Int,
    height: Int,
): String? {
    val source = PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false)
    return try {
        decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: ReaderException) {
        null
    }
}
