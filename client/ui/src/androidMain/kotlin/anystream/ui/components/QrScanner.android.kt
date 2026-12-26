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
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.ImageFormat.*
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
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat.checkSelfPermission
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.ResultPointCallback
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.detector.FinderPattern
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.hypot

/** Other things can look like the corner of a code too. */
private const val MAX_FINDER_PATTERNS = 20

/** From the middle of a corner to the edge of the code. */
private const val MODULES_TO_EDGE = 3.5f

/** Between the middles of two corners of the smallest code there are 14. */
private const val MIN_MODULES = 10

/** Without a camera on the back, like on TVs, no code can be scanned. */
@SuppressLint("UnsupportedChromeOsCameraSystemFeature")
@Composable
internal actual fun isQrScannerSupported(): Boolean = LocalContext.current.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)

@Composable
internal actual fun QrScannerNative(
    onScan: (String) -> Unit,
    onUnreadCode: (Rect) -> Unit,
    onCameraStart: (QrCamera) -> Unit,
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

    // Reading an image takes too long for the main thread.
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val scope = rememberCoroutineScope()
    DisposableEffect(cameraProvider) {
        onDispose {
            cameraProvider.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (hasCameraPermission) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = {
                    createQrCodeImageAnalysisUseCase(
                        lifecycleOwner = lifecycleOwner,
                        cameraProvider = cameraProvider,
                        previewView = previewView,
                        executor = analysisExecutor,
                        analyzer = QrCodeAnalyzer(
                            onScanned = { scope.launch { onScan(it) } },
                            onUnreadCode = { scope.launch { onUnreadCode(it) } },
                        ),
                        onStart = onCameraStart,
                        onError = { onError(CAMERA_UNAVAILABLE) },
                    )

                    previewView
                },
            )
        }
    }
}

private fun createQrCodeImageAnalysisUseCase(
    lifecycleOwner: LifecycleOwner,
    cameraProvider: ProcessCameraProvider,
    previewView: PreviewView,
    executor: Executor,
    analyzer: ImageAnalysis.Analyzer,
    onStart: (QrCamera) -> Unit,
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

    // The default of 640x480 is too little for codes that are small or far away.
    val imageSize = Size(1280, 960)
    val imageAnalysis =
        ImageAnalysis
            .Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector
                    .Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(imageSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build(),
            ).build()

    imageAnalysis.setAnalyzer(executor, analyzer)

    val useCaseGroup =
        UseCaseGroup
            .Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalysis)
            .build()

    try {
        val camera = cameraProvider.bindToLifecycle(
            lifecycleOwner,
            selector,
            useCaseGroup,
        )
        onStart(PreviewedCamera(camera, previewView))
    } catch (e: Throwable) {
        onError()
    }
}

private class PreviewedCamera(
    private val camera: Camera,
    private val previewView: PreviewView,
) : QrCamera {
    override val zoomRange: ClosedFloatingPointRange<Float>
        get() = camera.cameraInfo.zoomState.value
            ?.let { it.minZoomRatio..it.maxZoomRatio } ?: 1f..1f

    override fun setZoom(ratio: Float) {
        camera.cameraControl.setZoomRatio(ratio)
    }

    override fun focus(point: Offset) {
        val meteringPoint = previewView.meteringPointFactory.createPoint(point.x * previewView.width, point.y * previewView.height)
        camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(meteringPoint).build())
    }
}

private class QrCodeAnalyzer(
    private val onScanned: (String) -> Unit,
    private val onUnreadCode: (Rect) -> Unit,
) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val supportedFormats =
        listOf(YUV_420_888, YUV_422_888, YUV_444_888)
    private var luminance = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        // Without closing it no other image would arrive.
        image.use {
            if (!supportedFormats.contains(image.format)) return
            val plane = image.planes[0]
            if (luminance.size != plane.buffer.remaining()) luminance = ByteArray(plane.buffer.remaining())
            plane.buffer.get(luminance)
            reader.decode(luminance, plane.rowStride, image.width, image.height, onUnreadCode)?.let(onScanned)
        }
    }
}

/**
 * Null without a code.
 *
 * @param rowStride how far the rows are apart, some cameras leave room between them.
 * @param onUnreadCode gets the part of the image with a code that can't be read, from 0 to 1.
 */
internal fun QRCodeReader.decode(
    luminance: ByteArray,
    rowStride: Int,
    width: Int,
    height: Int,
    onUnreadCode: (Rect) -> Unit = {},
): String? {
    val source = PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false)
    val patterns = mutableListOf<FinderPattern>()
    val hints = mapOf(
        // Looks at more rows, so that small codes aren't missed.
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.NEED_RESULT_POINT_CALLBACK to ResultPointCallback { if (it is FinderPattern) patterns += it },
    )
    return try {
        decode(BinaryBitmap(HybridBinarizer(source)), hints).text
    } catch (_: ReaderException) {
        patterns.take(MAX_FINDER_PATTERNS).findCode()?.let { code ->
            onUnreadCode(Rect(code.left / width, code.top / height, code.right / width, code.bottom / height))
        }
        null
    }
}

/** The bounds of a code with three of these patterns in its corners. */
private fun List<FinderPattern>.findCode(): Rect? {
    forEach { corner ->
        forEachIndexed { index, first ->
            drop(index + 1).forEach { second ->
                if (first !== corner && second !== corner && areCorners(corner, first, second)) {
                    val margin = maxOf(corner.estimatedModuleSize, first.estimatedModuleSize, second.estimatedModuleSize) * MODULES_TO_EDGE
                    val xs = listOf(corner.x, first.x, second.x, first.x + second.x - corner.x)
                    val ys = listOf(corner.y, first.y, second.y, first.y + second.y - corner.y)
                    return Rect(xs.min() - margin, ys.min() - margin, xs.max() + margin, ys.max() + margin)
                }
            }
        }
    }
    return null
}

/** Whether they are about equally large, and equally far from [corner] at a right angle. */
private fun areCorners(
    corner: FinderPattern,
    first: FinderPattern,
    second: FinderPattern,
): Boolean {
    val sizes = listOf(corner.estimatedModuleSize, first.estimatedModuleSize, second.estimatedModuleSize)
    val toFirst = hypot(first.x - corner.x, first.y - corner.y)
    val toSecond = hypot(second.x - corner.x, second.y - corner.y)
    val diagonal = hypot(second.x - first.x, second.y - first.y)
    return sizes.max() <= sizes.min() * 1.5f &&
        minOf(toFirst, toSecond) >= sizes.max() * MIN_MODULES &&
        maxOf(toFirst, toSecond) <= minOf(toFirst, toSecond) * 1.3f &&
        diagonal / hypot(toFirst, toSecond) in 0.85f..1.15f
}
