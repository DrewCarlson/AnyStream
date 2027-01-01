/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.ui.music.visualizer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.cValue
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSLog
import platform.Metal.*
import platform.QuartzCore.CAMetalLayer
import platform.QuartzCore.CATransaction
import platform.UIKit.UIView
import kotlin.time.TimeSource

@OptIn(kotlinx.cinterop.BetaInteropApi::class)
@Composable
internal actual fun MobileShader(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    onReady: () -> Unit,
    onFailure: () -> Unit,
    modifier: Modifier,
) {
    val device = remember { MTLCreateSystemDefaultDevice() }
    val shader = shaderScene(scene)
    val failed by rememberUpdatedState(onFailure)
    if (device == null || shader == null) {
        LaunchedEffect(Unit) { failed() }
        return
    }
    val ready by rememberUpdatedState(onReady)
    val timing by rememberUpdatedState(onRenderTime)
    val sizes = remember { MutableStateFlow(IntSize.Zero) }
    val view = remember(device) { MetalCover(device) }
    UIKitView(
        factory = { view },
        modifier = modifier.onSizeChanged { sizes.value = it },
        properties = UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false),
    )
    val renderer = remember(view, shader) { MetalScene(device, shader) }
    val limits = remember { MutableStateFlow(limit) }
    SideEffect { limits.value = limit }
    LaunchedEffect(renderer, frames) {
        try {
            // The layer belongs to UIKit. Compile, upload and encode away from its UI thread.
            withContext(Dispatchers.Default) { renderer.prepare() }
            var first = true
            var previous = IntSize.Zero
            combine(sizes, limits, frames) { size, cap, frame -> renderSize(size, cap) to frame }.collect { (buffer, frame) ->
                if (frame.scene != scene || buffer.width <= 0 || buffer.height <= 0) return@collect
                if (previous != buffer) {
                    view.metal.drawableSize = CGSizeMake(buffer.width.toDouble(), buffer.height.toDouble())
                    previous = buffer
                }
                val start = TimeSource.Monotonic.markNow()
                withContext(Dispatchers.Default) {
                    autoreleasepool { renderer.draw(view.metal, buffer, frame) }
                }
                if (first) {
                    first = false
                    ready()
                } else {
                    timing(start.elapsedNow().inWholeNanoseconds / 1e9f)
                }
            }
        } catch (error: IllegalStateException) {
            NSLog("Visualizer Metal fallback: %@", error.message ?: shader.code.name)
            failed()
        }
    }
}

private class MetalCover(
    device: MTLDeviceProtocol,
) : UIView(cValue { CGRectZero }) {
    val metal = CAMetalLayer().apply {
        this.device = device as objcnames.protocols.MTLDeviceProtocol
        pixelFormat = MTLPixelFormatBGRA8Unorm
    }

    init {
        layer.addSublayer(metal)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        metal.setFrame(bounds)
        CATransaction.commit()
    }
}

private class MetalScene(
    private val device: MTLDeviceProtocol,
    private val shader: ShaderScene,
) {
    private val inputs = ShaderInputs(shader.swatches)
    private val uniforms = SceneUniforms(inputs)
    private var pipeline: MTLRenderPipelineStateProtocol? = null
    private var queue: MTLCommandQueueProtocol? = null
    private var buffer: MTLBufferProtocol? = null
    private var size = Size.Zero
    private var reduced = false
    private var extent = 0f
    private var count = 0uL

    fun prepare() {
        if (pipeline != null) return
        val (vertex, fragment) = metalSources(shader.code.name)
        val descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = function(vertex)
        descriptor.fragmentFunction = function(fragment)
        val vertices = MTLVertexDescriptor()
        for (i in 0..1) {
            val attribute = vertices.attributes.objectAtIndexedSubscript(i.toULong())
            attribute.format = MTLVertexFormatFloat4
            attribute.offset = (i * 16).toULong()
            attribute.bufferIndex = 1uL
        }
        vertices.layouts.objectAtIndexedSubscript(1uL).stride = (SceneMesh.STRIDE * 4).toULong()
        descriptor.vertexDescriptor = vertices
        descriptor.colorAttachments.objectAtIndexedSubscript(0uL).apply {
            pixelFormat = MTLPixelFormatBGRA8Unorm
            setBlendingEnabled(!shader.opaque)
            sourceRGBBlendFactor = MTLBlendFactorSourceAlpha
            destinationRGBBlendFactor = MTLBlendFactorOneMinusSourceAlpha
            destinationAlphaBlendFactor = MTLBlendFactorOneMinusSourceAlpha
        }
        queue = checkNotNull(device.newCommandQueue())
        pipeline = checkNotNull(device.newRenderPipelineStateWithDescriptor(descriptor, error = null))
    }

    private fun function(source: String): MTLFunctionProtocol {
        val library = checkNotNull(device.newLibraryWithSource(source, options = null, error = null))
        return checkNotNull(library.newFunctionWithName("main0"))
    }

    private fun upload(
        next: Size,
        light: Boolean,
    ) {
        val mesh = shader.mesh(next, light)
        buffer = mesh.data.usePinned {
            checkNotNull(device.newBufferWithBytes(it.addressOf(0), (mesh.used * 4).toULong(), MTLResourceStorageModeShared))
        }
        count = (mesh.used / SceneMesh.STRIDE).toULong()
        extent = mesh.extent
        size = next
        reduced = light
    }

    fun draw(
        layer: CAMetalLayer,
        bounds: IntSize,
        frame: SceneFrame,
    ) {
        val next = Size(bounds.width.toFloat(), bounds.height.toFloat())
        if (size != next || reduced != frame.reduced) upload(next, frame.reduced)
        inputs.update(frame)
        uniforms.update(inputs, size, extent, frame.phase)
        val clear = inputs.clear
        val command = checkNotNull(queue?.commandBuffer())
        val drawable = checkNotNull(layer.nextDrawable())
        val pass = MTLRenderPassDescriptor()
        pass.colorAttachments.objectAtIndexedSubscript(0uL).apply {
            texture = drawable.texture as MTLTextureProtocol
            loadAction = MTLLoadActionClear
            storeAction = MTLStoreActionStore
            clearColor = MTLClearColorMake(clear.red.toDouble(), clear.green.toDouble(), clear.blue.toDouble(), 1.0)
        }
        val encoder = checkNotNull(command.renderCommandEncoderWithDescriptor(pass))
        encoder.setRenderPipelineState(checkNotNull(pipeline))
        encoder.setVertexBuffer(buffer, 0uL, 1uL)
        uniforms.data.usePinned {
            val bytes = (uniforms.data.size * 4).toULong()
            encoder.setVertexBytes(it.addressOf(0), bytes, 0uL)
            encoder.setFragmentBytes(it.addressOf(0), bytes, 0uL)
        }
        encoder.drawPrimitives(MTLPrimitiveTypeTriangleStrip, 0uL, count)
        encoder.endEncoding()
        command.presentDrawable(drawable)
        command.commit()
    }
}
