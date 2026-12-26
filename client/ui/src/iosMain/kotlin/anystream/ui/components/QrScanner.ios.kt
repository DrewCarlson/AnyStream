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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.AVFoundation.*
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectZero
import platform.QuartzCore.CALayer
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIInterfaceOrientation
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationPortraitUpsideDown
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import kotlin.time.Duration.Companion.milliseconds

private val ORIENTATION_CHECK_INTERVAL = 500.milliseconds

private enum class PermissionState {
    UNSET,
    GRANTED,
    DENIED,
}

@Composable
internal actual fun isQrScannerSupported(): Boolean = true

@Composable
internal actual fun QrScannerNative(
    onScan: (String) -> Unit,
    onUnreadCode: (Rect) -> Unit,
    onCameraStart: (QrCamera) -> Unit,
    onError: (String?) -> Unit,
    modifier: Modifier,
) {
    val permissionState by produceState<PermissionState>(PermissionState.UNSET) {
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> {
                value = PermissionState.GRANTED
            }

            AVAuthorizationStatusDenied,
            AVAuthorizationStatusRestricted,
            -> {
                value = PermissionState.DENIED
            }

            AVAuthorizationStatusNotDetermined -> {
                AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
                    value = if (granted) PermissionState.GRANTED else PermissionState.DENIED
                }
            }
        }
    }
    when (permissionState) {
        PermissionState.GRANTED -> {
            val camera: AVCaptureDevice? = remember {
                AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)
            }

            if (camera == null) {
                val currentOnError by rememberUpdatedState(onError)
                LaunchedEffect(Unit) { currentOnError(CAMERA_UNAVAILABLE) }
            } else {
                UIKitScannerView(
                    camera = camera,
                    onScan = onScan,
                    onUnreadCode = onUnreadCode,
                    onCameraStart = onCameraStart,
                    onError = onError,
                )
            }
        }

        PermissionState.DENIED -> {
            val currentOnError by rememberUpdatedState(onError)
            LaunchedEffect(Unit) { currentOnError(CAMERA_DENIED) }
        }

        PermissionState.UNSET -> {
            // waiting for permission result
        }
    }
}

@Composable
private fun UIKitScannerView(
    camera: AVCaptureDevice,
    onScan: (String) -> Unit,
    onUnreadCode: (Rect) -> Unit,
    onCameraStart: (QrCamera) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cameraScannerController = remember {
        CameraScannerController(
            camera = camera,
            onScan = onScan,
            onUnreadCode = onUnreadCode,
        )
    }

    LaunchedEffect("configure-auto-focus") {
        if (camera.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) {
            camera.lockForConfiguration(null)
            camera.setFocusMode(AVCaptureFocusModeContinuousAutoFocus)
            camera.unlockForConfiguration()
        }
    }

    var view by remember { mutableStateOf<UIView?>(null) }
    LaunchedEffect(view) {
        // Turned by 180 degrees, the view keeps its size and nothing lays it out again.
        while (true) {
            delay(ORIENTATION_CHECK_INTERVAL)
            view?.setNeedsLayout()
        }
    }

    UIKitView(
        factory = {
            object : UIView(cValue { CGRectZero }) {
                init {
                    backgroundColor = UIColor.clearColor
                    val started = cameraScannerController.setup(layer)
                    if (started == null) onError(CAMERA_UNAVAILABLE) else onCameraStart(started)
                }

                override fun layoutSubviews() {
                    super.layoutSubviews()
                    cameraScannerController.setFrame(bounds, window?.windowScene?.interfaceOrientation)
                }
            }.also { view = it }
        },
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
        onRelease = { cameraScannerController.dispose() },
        properties = UIKitInteropProperties(
            isInteractive = false,
            isNativeAccessibilityEnabled = false,
        ),
    )
}

@Suppress("UnusedPrivateClass")
private class CameraScannerController(
    private val camera: AVCaptureDevice,
    private val onScan: (String) -> Unit,
    private val onUnreadCode: (Rect) -> Unit,
) : NSObject(),
    AVCaptureMetadataOutputObjectsDelegateProtocol {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private lateinit var cameraPreview: AVCaptureVideoPreviewLayer
    private lateinit var captureSession: AVCaptureSession

    /** @return null when the camera can't be used. */
    fun setup(viewLayer: CALayer): QrCamera? {
        check(!::captureSession.isInitialized) {
            "setup(..) cannot be called twice on the same CameraScannerController"
        }
        captureSession = AVCaptureSession()

        val cameraInput = AVCaptureDeviceInput.deviceInputWithDevice(camera, error = null)
        if (cameraInput == null || !captureSession.canAddInput(cameraInput)) return null
        captureSession.addInput(cameraInput)

        val metadataOutput = AVCaptureMetadataOutput()
        if (!captureSession.canAddOutput(metadataOutput)) return null
        captureSession.addOutput(metadataOutput)
        if (AVMetadataObjectTypeQRCode !in metadataOutput.availableMetadataObjectTypes) return null
        metadataOutput.setMetadataObjectsDelegate(this, dispatch_get_main_queue())
        metadataOutput.setMetadataObjectTypes(listOf(AVMetadataObjectTypeQRCode))

        cameraPreview = AVCaptureVideoPreviewLayer(session = captureSession).apply {
            videoGravity = AVLayerVideoGravityResizeAspectFill
            frame = viewLayer.bounds
            viewLayer.addSublayer(this)
        }

        scope.launch { captureSession.startRunning() }
        return PreviewedCamera(camera, cameraPreview)
    }

    fun setFrame(
        frame: CValue<CGRect>,
        orientation: UIInterfaceOrientation?,
    ) {
        if (!::cameraPreview.isInitialized) return
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        cameraPreview.setFrame(frame)
        cameraPreview.orientation = orientation.toVideoOrientation()
        cameraPreview.connection?.let { connection ->
            if (connection.isVideoOrientationSupported()) {
                connection.videoOrientation = cameraPreview.orientation
            }
        }
        CATransaction.commit()
    }

    fun dispose() {
        if (::captureSession.isInitialized) {
            scope.launch {
                captureSession.dispose()
                scope.cancel()
            }
        } else {
            scope.cancel()
        }
    }

    override fun captureOutput(
        output: AVCaptureOutput,
        didOutputMetadataObjects: List<*>,
        fromConnection: AVCaptureConnection,
    ) {
        val codes = didOutputMetadataObjects.filterIsInstance<AVMetadataMachineReadableCodeObject>()
        val text = codes.firstNotNullOfOrNull { code -> code.stringValue?.takeIf { it.isNotBlank() } }
        if (text != null) {
            onScan(text)
        } else {
            codes.firstOrNull()?.let { onUnreadCode(it.bounds.toRect()) }
        }
    }

    private fun CValue<CGRect>.toRect(): Rect =
        useContents {
            Rect(
                offset = Offset(origin.x.toFloat(), origin.y.toFloat()),
                size = Size(size.width.toFloat(), size.height.toFloat()),
            )
        }

    /** Remove all session configuration and stop it. */
    private fun AVCaptureSession.dispose() {
        beginConfiguration()
        inputs.filterIsInstance<AVCaptureInput>().forEach(::removeInput)
        outputs.filterIsInstance<AVCaptureOutput>().forEach(::removeOutput)
        commitConfiguration()
        stopRunning()
    }

    /** The one of the window, a tablet that lies on a table has no other. */
    private fun UIInterfaceOrientation?.toVideoOrientation(): AVCaptureVideoOrientation =
        when (this) {
            UIInterfaceOrientationLandscapeLeft -> AVCaptureVideoOrientationLandscapeLeft
            UIInterfaceOrientationLandscapeRight -> AVCaptureVideoOrientationLandscapeRight
            UIInterfaceOrientationPortraitUpsideDown -> AVCaptureVideoOrientationPortraitUpsideDown
            else -> AVCaptureVideoOrientationPortrait
        }
}

private class PreviewedCamera(
    private val camera: AVCaptureDevice,
    private val preview: AVCaptureVideoPreviewLayer,
) : QrCamera {
    override val zoomRange: ClosedFloatingPointRange<Float>
        get() = camera.minAvailableVideoZoomFactor().toFloat()..camera.maxAvailableVideoZoomFactor().toFloat()

    override fun setZoom(ratio: Float) =
        camera.configure {
            // Anything else ends the app.
            setVideoZoomFactor(ratio.toDouble().coerceIn(minAvailableVideoZoomFactor(), maxAvailableVideoZoomFactor()))
        }

    /** Also adjusts the brightness, a screen in a dark room is too bright otherwise. */
    override fun focus(point: Offset) {
        val devicePoint = preview.bounds.useContents {
            preview.captureDevicePointOfInterestForPoint(CGPointMake(point.x * size.width, point.y * size.height))
        }
        camera.configure {
            if (isFocusPointOfInterestSupported() && isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) {
                setFocusPointOfInterest(devicePoint)
                setFocusMode(AVCaptureFocusModeContinuousAutoFocus)
            }
            if (isExposurePointOfInterestSupported() && isExposureModeSupported(AVCaptureExposureModeContinuousAutoExposure)) {
                setExposurePointOfInterest(devicePoint)
                setExposureMode(AVCaptureExposureModeContinuousAutoExposure)
            }
        }
    }

    private fun AVCaptureDevice.configure(change: AVCaptureDevice.() -> Unit) {
        if (!lockForConfiguration(null)) return
        change()
        unlockForConfiguration()
    }
}
