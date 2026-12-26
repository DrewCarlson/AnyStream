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
package anystream.metadata.core

import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderImageBytes
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

/** Only these are created, so that nobody can fill the disk. */
private val WIDTHS = listOf(180, 300, 640, 1280, 1920)

private val SCALED_NAME = Regex("(.+)-(?:${WIDTHS.joinToString("|")})\\.(?:jpg|png)")

/** Others can be animated, or Java can't read them. */
private val SCALED_EXTENSIONS = setOf("jpg", "png", "webp")
private const val JPEG_QUALITY = 0.85f
private const val MAX_PIXELS = 40_000_000L

/** A decoded picture needs much memory. */
private const val MAX_CONCURRENT = 2

private fun candidates(
    picture: Path,
    width: Int,
): List<Path> = listOf("jpg", "png").map { picture.resolveSibling("${picture.nameWithoutExtension}-$width.$it") }

/** The name without extension of the picture that [fileName] is, or was made of by an [ImageScaler]. */
fun findPictureName(fileName: String): String = SCALED_NAME.matchEntire(fileName)?.groupValues?.get(1) ?: fileName.substringBeforeLast('.')

/** Deletes what an [ImageScaler] made of [picture]. */
internal fun deleteScaled(picture: Path) =
    WIDTHS.forEach { width ->
        candidates(picture, width).forEach { it.deleteIfExists() }
    }

/** Makes smaller versions of stored pictures, which are kept next to them. */
@SingleIn(ServerScope::class)
@Inject
class ImageScaler {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val decoding = Semaphore(MAX_CONCURRENT)

    /** Returns a version of [picture] that has at least this [width], or itself when it isn't larger. */
    suspend fun scale(
        picture: Path,
        width: Int,
    ): Path {
        val target = WIDTHS.firstOrNull { it >= width }
        if (width <= 0 || target == null || picture.extension !in SCALED_EXTENSIONS) return picture
        return withContext(Dispatchers.IO) {
            findScaled(picture, target)?.let { return@withContext it }
            try {
                // Most are small enough and don't have to wait for others.
                if (!isScalable(picture, target)) return@withContext picture
                // Several can ask for the same one.
                decoding.withPermit { findScaled(picture, target) ?: create(picture, target) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The readers fail in many ways, also with colors that browsers know.
                logger.debug("Can't scale {}", picture, e)
                picture
            }
        }
    }

    /** Like the other one, for a picture that isn't stored. */
    suspend fun scale(
        picture: ProviderImageBytes,
        width: Int,
    ): ProviderImageBytes =
        withContext(Dispatchers.IO) {
            val folder = Files.createTempDirectory("picture")
            try {
                val file = folder.resolve("picture.${MetadataImageStore.extensionFor(picture.mimeType)}")
                file.writeBytes(picture.bytes)
                val scaled = scale(file, width)
                when {
                    scaled == file -> picture
                    scaled.extension == "png" -> ProviderImageBytes(scaled.readBytes(), "image/png")
                    else -> ProviderImageBytes(scaled.readBytes(), "image/jpeg")
                }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }

    private fun findScaled(
        picture: Path,
        width: Int,
    ): Path? = candidates(picture, width).firstOrNull(Path::exists)

    private fun create(
        picture: Path,
        width: Int,
    ): Path {
        val image = picture.useReader { read(0) } ?: return picture
        val isTransparent = image.colorModel.hasAlpha()
        val scaled = image.scaleTo(width, isTransparent)
        val (jpeg, png) = candidates(picture, width)
        val file = if (isTransparent) png else jpeg
        val temporary = Files.createTempFile(picture.parent, picture.nameWithoutExtension, ".tmp")
        try {
            temporary.outputStream().use { output ->
                if (isTransparent) ImageIO.write(scaled, "png", output) else writeJpeg(scaled, output)
            }
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temporary.deleteIfExists()
        }
        return file
    }

    /** Only reads the start of the file. False when it isn't wider than [width], or too large. */
    private fun isScalable(
        picture: Path,
        width: Int,
    ): Boolean = picture.useReader { getWidth(0) > width && getWidth(0).toLong() * getHeight(0) <= MAX_PIXELS } == true

    /** Null when no reader knows the format. */
    private fun <T> Path.useReader(block: ImageReader.() -> T): T? =
        inputStream().use { file ->
            val input = MemoryCacheImageInputStream(file)
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.setInput(input, true, true)
                reader.block()
            } finally {
                reader.dispose()
            }
        }

    /** Halves it as often as possible, since the interpolation only looks at the nearest pixels. */
    private fun BufferedImage.scaleTo(
        width: Int,
        isTransparent: Boolean,
    ): BufferedImage {
        val target = width to (height.toLong() * width / this.width).toInt().coerceAtLeast(1)
        var image = this
        while (image.width != target.first) {
            val isLast = image.width < target.first * 2
            val nextWidth = if (isLast) target.first else image.width / 2
            val nextHeight = if (isLast) target.second else (image.height / 2).coerceAtLeast(1)
            val next = BufferedImage(
                nextWidth,
                nextHeight,
                if (isTransparent) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB,
            )
            next.createGraphics().run {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                drawImage(image, 0, 0, nextWidth, nextHeight, null)
                dispose()
            }
            image = next
        }
        return image
    }

    private fun writeJpeg(
        image: BufferedImage,
        output: OutputStream,
    ) {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(output).use {
                writer.output = it
                val parameters = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = JPEG_QUALITY
                }
                writer.write(null, IIOImage(image, null, null), parameters)
            }
        } finally {
            writer.dispose()
        }
    }
}
