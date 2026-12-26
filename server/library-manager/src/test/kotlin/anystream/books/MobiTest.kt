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
package anystream.books

import anystream.books.mobi.unescape
import anystream.metadata.testing.Kf8Chapter
import anystream.metadata.testing.MobiCompression
import anystream.metadata.testing.MobiInfo
import anystream.metadata.testing.MobiLine
import anystream.metadata.testing.NEW_START
import anystream.metadata.testing.combinedMobiRecords
import anystream.metadata.testing.kf8Records
import anystream.metadata.testing.mobi6Records
import anystream.metadata.testing.mobiFont
import anystream.metadata.testing.testPicture
import anystream.metadata.testing.writeMobi
import anystream.models.api.BookContentsEntry
import anystream.models.api.BookFormat
import anystream.util.RemovedFiles
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.fileSize
import kotlin.io.path.readBytes
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val BREAK = "<mbp:pagebreak/>"

class MobiTest :
    FunSpec({
        val folder = tempdir().toPath()
        val converted = ConvertedBooks(folder.resolve("data"))
        val reader = BookReader(converted)

        fun mobi(
            name: String,
            records: List<ByteArray>,
        ): Path = writeMobi(folder.resolve(name), records)

        suspend fun text(
            file: Path,
            path: String,
        ): String =
            reader
                .readResource(file, path)
                .shouldNotBeNull()
                .bytes
                .decodeToString()

        fun convertedFiles() = folder.resolve("data").walk().toList()

        test("a MOBI file tells what it is") {
            val metadata = listOf(
                100 to "John Zelle",
                100 to "Ann Other",
                101 to "A Publisher",
                103 to "<p>Good &amp; long</p>",
                104 to "978-0-441-01359-3",
                105 to "Programming",
                106 to "2010-05-15",
                201 to 1,
                503 to "Python &amp; More",
                524 to "en",
            )
            val file = mobi(
                "python_anintroductiontoprogrammingsecondedition.mobi",
                mobi6Records(
                    "<html><body><p>Text</p></body></html>",
                    MobiInfo(title = "Not this one", metadata = metadata),
                    resources = listOf(testPicture(1), testPicture(2)),
                ),
            )
            val book = reader.read(file, listOf("Folder"))
            book.cover shouldBe testPicture(2)
            book.info.run {
                format shouldBe BookFormat.EPUB
                isConverted shouldBe true
                title shouldBe "Python & More"
                author shouldBe "John Zelle, Ann Other"
                year shouldBe 2010
                genres shouldBe listOf("Programming")
                description shouldBe "Good & long"
                isbn shouldBe "9780441013593"
                length shouldBe 1
            }
            // Only books that somebody opens are kept.
            convertedFiles().shouldBeEmpty()
        }

        test("all compressions and encodings give the same text") {
            val words = "</p><p>First chapter of the Bücher, naïve “chapter” chapter"
            val markup = "<html><body><p>${words.repeat(200)}</p></body></html>"
            for (compression in MobiCompression.entries) {
                for (charset in listOf(Charsets.UTF_8, charset("windows-1252"))) {
                    for (hasTrailers in listOf(false, true)) {
                        withClue("$compression $charset $hasTrailers") {
                            val info = MobiInfo(compression = compression, charset = charset, hasTrailers = hasTrailers)
                            val file = mobi("$compression-$charset-$hasTrailers.prc", mobi6Records(markup, info))
                            text(file, "part0001.xhtml") shouldContain "<body><p>${words.repeat(200)}</p></body>"
                        }
                    }
                }
            }
        }

        test("the old format is divided into chapters and its links lead there") {
            val picture = "<img recindex=\"00001\" alt=\"x\"/>"
            val start = "<html><head><guide></guide></head><body><p height=\"1em\" width=\"0pt\">Cover $picture</p>"
            val second = "$BREAK<h1>Two</h1><p>ä</p>"
            val place = "<p>Place</p>"
            val links = "<a filepos=%010d>two</a><a filepos=\"%010d\">place</a><a href=\"https://example.org\">web</a><img recindex=\"9\">"

            fun size(text: String) = text.toByteArray(charset("windows-1252")).size
            val twoAt = size(start) + size(links.format(0, 0)) + size(BREAK) * 2
            val placeAt = twoAt + size(second) - size(BREAK)
            val markup = start + links.format(twoAt, placeAt) + BREAK + second + place + "$BREAK</body></html>"
            val file = mobi(
                "links.mobi",
                mobi6Records(
                    markup,
                    MobiInfo(charset = charset("windows-1252")),
                    resources = listOf(testPicture(1)),
                    contents = listOf(MobiLine("Zwei für dich", twoAt), MobiLine("Top", 0), MobiLine("Place", placeAt, level = 1)),
                ),
            )
            val contents = reader.readContents(file)
            contents.chapters shouldBe listOf("part0001.xhtml", "part0002.xhtml")
            val one = text(file, "part0001.xhtml")
            one shouldContain "<p style=\"margin-top:1em;text-indent:0pt\" height"
            one shouldContain "<img src=\"00001.jpg\" recindex"
            one shouldContain "<a href=\"part0002.xhtml#at$twoAt\">two</a><a href=\"part0002.xhtml#at$placeAt\">place</a>"
            one shouldContain "<a href=\"https://example.org\">web</a></body>"
            text(file, "part0002.xhtml") shouldContain "<a id=\"at$twoAt\"></a><h1>Two</h1><p>ä</p><a id=\"at$placeAt\"></a><p>Place</p>"
            contents.entries shouldBe listOf(
                BookContentsEntry("Top", 0),
                BookContentsEntry("Zwei für dich", 1, "at$twoAt"),
                BookContentsEntry("Place", 1, "at$placeAt", level = 1),
            )
            reader.readResource(file, "00001.jpg")?.bytes shouldBe testPicture(1)
        }

        test("a page with links is the table of contents of a file without an index") {
            fun markup(
                contents: Int,
                two: Int,
            ) = "<html><head><guide><reference type=\"toc\" filepos=%010d /></guide></head><body><p>One</p>".format(contents) +
                "$BREAK<p><a filepos=%010d><b>Chapter</b> Two</a></p>$BREAK<p>Two</p></body></html>".format(two)
            val text = markup(0, 0)
            val file = mobi("page.mobi", mobi6Records(markup(text.indexOf("<p><a"), text.indexOf("<p>Two"))))
            reader.readContents(file).entries shouldBe listOf(BookContentsEntry("Chapter Two", 2, "at${text.indexOf("<p>Two")}"))
        }

        test("the pieces of the new format are put together") {
            val head = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>x</title>" +
                "<link href=\"kindle:flow:0001?mime=text/css\" rel=\"stylesheet\"/></head><body>"
            val end = "</body></html>"
            // The third fragment is the heading of the second chapter.
            val link = "<a href=\"kindle:pos:fid:0002:off:0000000000\">two</a><a href=\"kindle:pos:fid:0002:off:000000000C\">ü</a>"
            val picture = "<img src=\"kindle:embed:0001?mime=image/jpg\"/>"
            val drawing = "<img src=\"kindle:flow:0002?mime=image/svg+xml\"/>"
            val chapters = listOf(
                Kf8Chapter(
                    head + end,
                    listOf(head.length to "<p>First</p>", head.length + 12 to "<p>$link</p>"),
                ),
                Kf8Chapter(
                    head + end,
                    listOf(head.length to "<h1>Two</h1><p>Mid</p><p id=\"own\">End</p>$drawing$picture"),
                ),
            )
            val font = Random(1).nextBytes(2_000)
            val file = mobi(
                "new.azw3",
                kf8Records(
                    chapters,
                    MobiInfo(compression = MobiCompression.PALM_DOC, hasTrailers = true, metadata = listOf(100 to "A; B", 201 to 0)),
                    flows = listOf(
                        "p { src: url(kindle:embed:0002?mime=application/octet-stream) }",
                        "<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"kindle:embed:0001\"/></svg>",
                    ),
                    resources = listOf(testPicture(1), mobiFont(font)),
                    contents = listOf(MobiLine("One", 0), MobiLine("Two", 2), MobiLine("End", 2, level = 1, offset = 22)),
                ),
            )
            reader.read(file, emptyList()).run {
                cover shouldBe testPicture(1)
                info.author shouldBe "A, B"
                info.length shouldBe 2
            }
            val contents = reader.readContents(file)
            contents.entries shouldBe listOf(
                BookContentsEntry("One", 0),
                BookContentsEntry("Two", 1),
                BookContentsEntry("End", 1, "own", level = 1),
            )
            val one = reader.readResource(file, "part0001.xhtml").shouldNotBeNull()
            one.contentType shouldBe "application/xhtml+xml"
            val start = head.replace("kindle:flow:0001?mime=text/css", "flow1.css")
            val expected = "<a href=\"part0002.xhtml\">two</a><a href=\"part0002.xhtml#at${head.length + 12}\">ü</a>"
            one.bytes.decodeToString() shouldBe start + "<p>First</p><p>$expected</p>$end"
            val two = text(file, "part0002.xhtml")
            two shouldContain "<h1>Two</h1><p id=\"at${head.length + 12}\">Mid</p><p id=\"own\">End</p>"
            two shouldContain "<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"00001.jpg\"/></svg><img src=\"00001.jpg\"/>"
            text(file, "flow1.css") shouldBe "p { src: url(00002.ttf) }"
            reader.readResource(file, "00002.ttf")?.bytes shouldBe font
        }

        test("the new format is read when a file has both") {
            val old = mobi6Records(
                "<html><body><p>Old</p></body></html>",
                MobiInfo(metadata = listOf(121 to NEW_START)),
                resources = listOf(testPicture(1)),
            )
            val page = "<html><body><p>New</p><img src=\"kindle:embed:0001?mime=image/jpg\"/></body></html>"
            val new = kf8Records(listOf(Kf8Chapter(page)), MobiInfo(title = "New Title", metadata = listOf(201 to 0)))
            val file = mobi("both.mobi", combinedMobiRecords(old, new))
            reader.read(file, emptyList()).run {
                info.title shouldBe "New Title"
                cover shouldBe testPicture(1)
            }
            text(file, "part0001.xhtml") shouldContain "<p>New</p><img src=\"00001.jpg\"/>"
        }

        test("an old text without markup is readable") {
            val records = mobi6Records("One < two\nThree", MobiInfo(charset = charset("windows-1252")))
            // Only the first header is there.
            val file = writeMobi(folder.resolve("A Name.prc"), listOf(records.first().copyOf(16)) + records.drop(1), type = "TEXtREAd")
            reader.read(file, emptyList()).info.title shouldBe "A Name"
            text(file, "part0001.xhtml") shouldContain "<p>One &lt; two</p><p>Three</p>"
        }

        test("protected books say so") {
            for (encryption in 1..2) {
                val file = mobi("protected$encryption.azw", mobi6Records("<p>x</p>", MobiInfo(encryption = encryption)))
                shouldThrow<BookException> { reader.read(file, emptyList()) }.message shouldContain "copy-protected"
            }
        }

        test("a book is converted once and again after it has changed") {
            val old = convertedFiles().toSet()
            val file = mobi("changed.mobi", mobi6Records("<p>One</p>"))
            text(file, "part0001.xhtml") shouldContain "One"
            val copy = (convertedFiles() - old).single()
            text(file, "part0001.xhtml") shouldContain "One"
            convertedFiles().size shouldBe old.size + 1

            writeMobi(file, mobi6Records("<p>Another</p>"))
            text(file, "part0001.xhtml") shouldContain "Another"
            text(file, "part0001.xhtml") shouldNotContain "One"
            convertedFiles().size shouldBe old.size + 2

            convertedFiles().forEach { it.setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - 20.days).toEpochMilliseconds())) }
            copy.setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - 40.days).toEpochMilliseconds()))
            val size = copy.fileSize()
            converted.removeUnused(Clock.System.now() - 30.days) shouldBe RemovedFiles(1, size)
            // Opening one is using it.
            text(file, "part0001.xhtml") shouldContain "Another"
            converted.removeUnused(Clock.System.now() - 10.days).count shouldBe old.size
            convertedFiles().size shouldBe 1
        }

        test("damaged files only fail") {
            val chapters = List(3) { Kf8Chapter("<html><body></body></html>", listOf(12 to "<p>Chapter $it</p>")) }
            val lines = listOf(MobiLine("One", 0), MobiLine("Two", 1))
            val samples = MobiCompression.entries.flatMap { compression ->
                val info = MobiInfo(compression = compression, hasTrailers = true)
                listOf(
                    mobi6Records("<p>One <a filepos=20>x</a></p>$BREAK<p>Two</p>", info, listOf(testPicture(1)), lines),
                    kf8Records(chapters, info, listOf("p {}"), listOf(testPicture(1), mobiFont(ByteArray(100))), lines),
                )
            }
            val random = Random(5)
            val file = folder.resolve("random.mobi")

            suspend fun tryToRead() {
                try {
                    reader.read(file, emptyList())
                    reader.readContents(file).chapters.forEach { reader.readResource(file, it) }
                } catch (_: BookException) {
                    // Any other failure would stop the test.
                }
            }
            for (records in samples) {
                val bytes = writeMobi(file, records).readBytes()
                reader.read(file, emptyList()).info.title shouldBe "The Title"
                repeat(150) {
                    val changed = bytes.copyOf()
                    // Most of the header are numbers that refer to something.
                    repeat(random.nextInt(1, 6)) { changed[random.nextInt(78, changed.size)] = random.nextInt().toByte() }
                    file.writeBytes(if (it % 5 == 0) changed.copyOf(random.nextInt(changed.size)) else changed)
                    tryToRead()
                }
            }
        }

        test("letters that are written like in HTML are read") {
            unescape("A &amp; B &#8217; &#x41; &unknown; &#99999999;") shouldBe "A & B \u2019 A &unknown; &#99999999;"
            reader.readResource(mobi("small.mobi", mobi6Records("<p>x</p>")), "../small.mobi").shouldBeNull()
        }
    })
