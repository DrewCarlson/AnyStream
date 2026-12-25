/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.books

import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException
import javax.imageio.ImageIO

private const val COVER_SIDE = 900f
private const val MAX_IMAGE_PIXELS = 40_000_000L
private const val MAX_FORM_DEPTH = 5
private const val TIMEOUT_SECONDS = 60L
private const val MAX_READERS = 2

/** Titles that programs enter on their own, usually the name of the file that was printed. */
private val PROGRAM_TITLE = Regex(
    "(?:microsoft \\w+ - .*|untitled.*|.*\\.(?:docx?|pdf|indd|qxd|tex|dvi|ps|rtf|odt|pptx?))",
    RegexOption.IGNORE_CASE,
)

internal class PdfContents(
    val tags: BookTags,
    val pageCount: Int,
    val cover: ByteArray?,
)

internal object PdfFile {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** A damaged file can keep the reader busy forever, it isn't stopped by an interruption. */
    private val threads = Executors.newCachedThreadPool { task -> Thread(task, "pdf-reader").apply { isDaemon = true } }
    private val readers = Semaphore(MAX_READERS)

    fun read(file: Path): PdfContents {
        // Waiting for the others doesn't count for the timeout, and a thread that never ends doesn't block them.
        readers.acquire()
        return try {
            readInTime(file)
        } finally {
            readers.release()
        }
    }

    private fun readInTime(file: Path): PdfContents {
        val result = threads.submit(Callable { load(file) })
        return try {
            result.get(TIMEOUT_SECONDS, SECONDS)
        } catch (e: TimeoutException) {
            throw BookException("The PDF took too long to open", e)
        } catch (e: ExecutionException) {
            throw BookException(
                if (e.cause is InvalidPasswordException) "The PDF is password-protected" else "The PDF is damaged",
                e.cause,
            )
        } finally {
            result.cancel(true)
        }
    }

    private fun load(file: Path): PdfContents =
        Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache()).use { document ->
            val information = document.documentInformation
            val tags = BookTags(
                title = information.title.clean()?.takeUnless(PROGRAM_TITLE::matches),
                author = information.author.clean(),
            )
            PdfContents(tags, document.numberOfPages, renderCover(document))
        }

    private fun String?.clean(): String? = this?.replace(WHITESPACE, " ")?.trim()?.ifEmpty { null }

    private fun renderCover(document: PDDocument): ByteArray? =
        try {
            val page = document.getPage(0)
            val size = page.cropBox
            val side = maxOf(size.width, size.height)
            if (side <= 0 || hasHugeImage(page.resources, depth = 0)) {
                null
            } else {
                val renderer = PDFRenderer(document).apply { isSubsamplingAllowed = true }
                val image = renderer.renderImage(0, COVER_SIDE / side, ImageType.RGB)
                ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
            }
        } catch (e: Throwable) {
            // Java can also miss libraries for fonts or run out of memory, the book is still readable.
            logger.warn("Failed to draw the first page of a PDF", e)
            null
        }

    private fun hasHugeImage(
        resources: PDResources?,
        depth: Int,
    ): Boolean {
        if (depth > MAX_FORM_DEPTH) return true
        if (resources == null) return false
        return resources.xObjectNames.any { name ->
            when (val content = resources.getXObject(name)) {
                is PDImageXObject -> listOfNotNull(content, content.softMask, content.mask).any { it.isHuge() }
                is PDFormXObject -> hasHugeImage(content.resources, depth + 1)
                else -> false
            }
        }
    }

    private fun PDImageXObject.isHuge(): Boolean = width.toLong() * height > MAX_IMAGE_PIXELS
}
