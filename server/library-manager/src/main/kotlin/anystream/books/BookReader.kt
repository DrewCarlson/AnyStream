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

import anystream.books.mobi.isMobi
import anystream.db.BookInfo
import anystream.di.ServerScope
import anystream.metadata.core.readPicture
import anystream.models.api.BookFormat
import anystream.models.api.ReaderStyle
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.io.path.nameWithoutExtension

/** The first pages can be damaged or not be a picture at all. */
private const val COVER_ATTEMPTS = 5

private const val START_BYTES = 1_024

class ReadBook(
    val info: BookInfo,
    /** A picture that can be decoded. */
    val cover: ByteArray?,
)

/** Reads books and comics. Every function throws a [BookException] for a file that can't be read. */
@SingleIn(ServerScope::class)
@Inject
class BookReader(
    private val converted: ConvertedBooks,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** @param folders The names from the root of the library to the file. */
    suspend fun read(
        file: Path,
        folders: List<String>,
    ): ReadBook =
        reading(file) {
            if (file.isMobi()) return@reading converted.preview(file) { readMobi(it, folders, file) }
            when (findFormat(file)) {
                BookFormat.PDF -> readPdf(file, folders)
                BookFormat.EPUB -> readEpub(file, folders)
                BookFormat.COMIC -> readComic(file, folders)
            }
        }

    /** Of an EPUB or a MOBI file. */
    suspend fun readContents(file: Path): EpubContents = reading(file) { openEpub(file).use { EpubFile(it).readContents() } }

    /** The file at [path] in an EPUB or a MOBI file, null when readers have no use for it. */
    suspend fun readResource(
        file: Path,
        path: String,
        style: ReaderStyle? = null,
    ): BookResource? = reading(file) { openEpub(file).use { EpubFile(it).readResource(path, style) } }

    private fun openEpub(file: Path): BookArchive = BookArchive.open(if (file.isMobi()) converted.find(file) else file)

    /** Null when the page doesn't exist or isn't a picture. */
    suspend fun readPage(
        file: Path,
        page: Int,
    ): BookResource? =
        reading(file) {
            BookArchive.open(file).use { archive ->
                val picture = archive
                    .pages()
                    .getOrNull(page)
                    ?.let { archive.read(it) }
                    ?.let(::readPicture)
                picture?.let { BookResource(it.bytes, it.mimeType) }
            }
        }

    private suspend fun <T> reading(
        file: Path,
        read: () -> T,
    ): T =
        try {
            runInterruptible(IO) { read() }
        } catch (e: BookException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw BookException("Couldn't read the file", e)
        } catch (e: RuntimeException) {
            // The parsers fail in many ways with broken files.
            logger.warn("Failed to read {}", file, e)
            throw BookException("The file is damaged", e)
        }

    /** Only the content counts, because comics often have the wrong extension. */
    private fun findFormat(file: Path): BookFormat {
        val start = file.inputStream().use { it.readNBytes(START_BYTES) }.toString(Charsets.ISO_8859_1)
        return when {
            "%PDF-" in start -> {
                BookFormat.PDF
            }

            start.startsWith("PK") -> {
                BookArchive.open(file).use { archive ->
                    if ("META-INF/container.xml" in archive.names) BookFormat.EPUB else BookFormat.COMIC
                }
            }

            start.startsWith("\u00EADRMION\u00EE") -> {
                throw BookException("This book is copy-protected and can't be opened")
            }

            start.startsWith("Rar!") -> {
                throw BookException("RAR archives aren't supported. Convert the comic to CBZ.")
            }

            else -> {
                throw BookException("The file isn't an EPUB, MOBI, PDF, or CBZ")
            }
        }
    }

    /** @param epub made of [file]. */
    private fun readMobi(
        epub: Path,
        folders: List<String>,
        file: Path,
    ): ReadBook = readEpub(epub, folders, file).run { ReadBook(info.copy(isConverted = true), cover) }

    /** @param original what [file] was made of, its name can say what the metadata doesn't. */
    private fun readEpub(
        file: Path,
        folders: List<String>,
        original: Path = file,
    ): ReadBook =
        BookArchive.open(file).use { archive ->
            val epub = EpubFile(archive)
            if (epub.isProtected) throw BookException("This book is copy-protected and can't be opened")
            if (epub.chapterCount == 0) throw BookException("The EPUB has no chapters")
            if (!epub.isReadable) throw BookException("The EPUB has too many chapters")
            val tags = epub.readTags().complete(parseBookNames(folders, original.nameWithoutExtension))
            val cover = epub.readCover()?.takeIf { readPicture(it) != null }
            ReadBook(tags.toInfo(BookFormat.EPUB, original, epub.chapterCount), cover)
        }

    private fun readComic(
        file: Path,
        folders: List<String>,
    ): ReadBook =
        BookArchive.open(file).use { archive ->
            val pages = archive.pages().ifEmpty { throw BookException("The comic has no pages") }
            val tags = (archive.readComicInfo() ?: BookTags()).complete(parseComicNames(folders, file.nameWithoutExtension))
            val cover = pages.take(COVER_ATTEMPTS).firstNotNullOfOrNull { page -> archive.read(page)?.takeIf { readPicture(it) != null } }
            if (cover == null) throw BookException("Couldn't read the pages of the comic")
            ReadBook(tags.toInfo(BookFormat.COMIC, file, pages.size), cover)
        }

    private fun readPdf(
        file: Path,
        folders: List<String>,
    ): ReadBook {
        val pdf = PdfFile.read(file)
        val tags = pdf.tags.complete(parseBookNames(folders, file.nameWithoutExtension))
        return ReadBook(tags.toInfo(BookFormat.PDF, file, pdf.pageCount), pdf.cover)
    }

    private fun BookTags.toInfo(
        format: BookFormat,
        file: Path,
        length: Int,
    ) = BookInfo(
        format = format,
        title = titleOf(format) ?: file.nameWithoutExtension,
        author = author,
        series = series,
        number = number,
        year = year,
        genres = genres,
        description = description.orEmpty(),
        length = length,
        isRightToLeft = isRightToLeft,
        isbn = isbn,
        publisher = publisher,
        language = language,
    )
}
