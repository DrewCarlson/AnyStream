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

import anystream.metadata.core.writeJpeg
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.rendering.ImageType
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException
import javax.imageio.ImageIO
import kotlin.math.min
import kotlin.math.sqrt

private const val COVER_SIDE = 900f
private const val TIMEOUT_SECONDS = 60L
private const val PAGE_TIMEOUT_SECONDS = 30L

/** Pages can have any shape. */
private const val MAX_PAGE_PIXELS = 16_000_000f
private const val MAX_PAGE_SIDE = 12_000f
private const val MAX_LATE = 4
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
    private class Task(
        val file: Path,
    ) {
        @Volatile
        var isRunning = true
    }

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** A damaged file can keep the reader busy forever, it isn't always stopped by an interruption. */
    private val threads = Executors.newCachedThreadPool { task -> Thread(task, "pdf-reader").apply { isDaemon = true } }
    private val readers = Semaphore(MAX_READERS)

    /** Those that went on after their time. */
    private val late: MutableSet<Task> = ConcurrentHashMap.newKeySet()

    fun read(file: Path): PdfContents {
        // Waiting for the others doesn't count for the timeout, and a thread that never ends doesn't block them.
        readers.acquire()
        return try {
            runInTime(file, TIMEOUT_SECONDS, ::load)
        } finally {
            readers.release()
        }
    }

    /**
     * A page as JPEG, null when it doesn't exist.
     *
     * @param width of the picture, which is smaller for very high pages.
     */
    fun drawPage(
        file: Path,
        page: Int,
        width: Int,
        seconds: Long = PAGE_TIMEOUT_SECONDS,
    ): ByteArray? {
        late.removeIf { !it.isRunning }
        // Trying it again would only add another thread that never ends.
        if (late.size >= MAX_LATE || late.any { it.file == file }) throw BookException("The PDF is taking too long to draw")
        return runInTime(file, seconds) {
            open(it).use { document ->
                if (page !in 0 until document.numberOfPages) return@use null
                val image = try {
                    draw(document, page) { pageWidth, pageHeight ->
                        minOf(
                            width / pageWidth,
                            sqrt(MAX_PAGE_PIXELS / pageWidth / pageHeight),
                            MAX_PAGE_SIDE / maxOf(pageWidth, pageHeight),
                        )
                    }
                } catch (e: PdfLimitException) {
                    throw BookException(e.message.orEmpty(), e)
                }
                ByteArrayOutputStream().also { output -> writeJpeg(image, output) }.toByteArray()
            }
        }
    }

    private fun <T> runInTime(
        file: Path,
        seconds: Long,
        block: (Path) -> T,
    ): T {
        val task = Task(file)
        val result = threads.submit(
            Callable {
                try {
                    block(file)
                } finally {
                    task.isRunning = false
                }
            },
        )
        return try {
            result.get(seconds, SECONDS)
        } catch (e: TimeoutException) {
            late += task
            throw BookException("The PDF took too long to open", e)
        } catch (e: ExecutionException) {
            throw e.cause as? BookException ?: BookException(
                if (e.cause is InvalidPasswordException) "The PDF is password-protected" else "The PDF is damaged",
                e.cause,
            )
        } finally {
            result.cancel(true)
        }
    }

    /** Never changes the file. */
    private fun open(file: Path): PDDocument = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())

    private fun load(file: Path): PdfContents =
        open(file).use { document ->
            val information = document.documentInformation
            val tags = BookTags(
                title = information.title.clean()?.takeUnless(PROGRAM_TITLE::matches),
                author = information.author.clean(),
            )
            PdfContents(tags, document.numberOfPages, drawCover(document))
        }

    private fun String?.clean(): String? = this?.replace(WHITESPACE, " ")?.trim()?.ifEmpty { null }

    private fun drawCover(document: PDDocument): ByteArray? =
        try {
            val image = draw(document, page = 0) { width, height -> COVER_SIDE / maxOf(width, height) }
            ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
        } catch (e: Throwable) {
            // Java can also miss libraries for fonts or run out of memory, the book is still readable.
            logger.warn("Failed to draw the first page of a PDF", e)
            null
        }

    /** @param scale for the width and height of the page as it is seen. */
    private fun draw(
        document: PDDocument,
        page: Int,
        scale: (width: Float, height: Float) -> Float,
    ): BufferedImage {
        val pdfPage = document.getPage(page)
        val size = pdfPage.cropBox
        val side = min(size.width, size.height)
        if (!(side > 0) || !size.width.isFinite() || !size.height.isFinite()) throw PdfLimitException("The page has no size")
        val isTurned = pdfPage.rotation % 180 != 0
        val pageScale = if (isTurned) scale(size.height, size.width) else scale(size.width, size.height)
        return LimitedRenderer(document).renderImage(page, pageScale, ImageType.RGB)
    }
}
