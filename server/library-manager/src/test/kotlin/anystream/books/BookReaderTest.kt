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

import anystream.metadata.testing.epubEntries
import anystream.metadata.testing.testPicture
import anystream.metadata.testing.writeArchive
import anystream.models.api.BookContentsEntry
import anystream.models.api.BookFormat
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.util.zip.DeflaterInputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class BookReaderTest :
    FunSpec({
        val folder = tempdir().toPath()
        val reader = BookReader(ConvertedBooks(folder.resolve("data")))

        fun epub(
            name: String,
            entries: Map<String, Any>,
        ): Path = writeArchive(folder.resolve("$name.epub"), entries)

        test("an EPUB tells what it is") {
            val file = epub(
                "metadata",
                epubEntries(
                    metadata =
                        """
                        <dc:title>The
                          Title</dc:title>
                        <dc:creator id="a">An Author</dc:creator>
                        <dc:creator id="b">A Translator</dc:creator>
                        <meta refines="#b" property="role">trl</meta>
                        <dc:date>1999-05-01</dc:date>
                        <dc:subject>Fantasy</dc:subject>
                        <dc:description>&lt;p&gt;Good &amp;amp; long&lt;/p&gt;</dc:description>
                        <meta property="belongs-to-collection" id="c">A Series</meta>
                        <meta refines="#c" property="group-position">2.0</meta>
                        """.trimIndent(),
                    manifest = """<item id="c" href="cover.jpg" media-type="image/jpeg" properties="cover-image"/>""",
                    spine = """page-progression-direction="rtl"""",
                    files = mapOf("OEBPS/cover.jpg" to testPicture(color = 7)),
                ),
            )
            val book = reader.read(file, listOf("Folder"))
            book.cover shouldBe testPicture(color = 7)
            book.info.run {
                format shouldBe BookFormat.EPUB
                title shouldBe "The Title"
                author shouldBe "An Author"
                series shouldBe "A Series"
                number shouldBe "2"
                year shouldBe 1999
                genres shouldBe listOf("Fantasy")
                description shouldBe "Good & long"
                length shouldBe 2
                isRightToLeft shouldBe true
            }
        }

        test("an EPUB without chapters or with too many isn't read, and the reason is told") {
            suspend fun read(chapters: Int) =
                shouldThrow<BookException> {
                    val numbers = 1..chapters
                    val manifest = numbers.joinToString("") { """<item id="c$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""" }
                    val spine = numbers.joinToString("") { """<itemref idref="c$it"/>""" }
                    val content = """<package xmlns="http://www.idpf.org/2007/opf"><metadata/><manifest>$manifest</manifest>""" +
                        "<spine>$spine</spine></package>"
                    val files = numbers.associate { "OEBPS/$it.xhtml" to "<html/>" } + ("OEBPS/content.opf" to content)
                    reader.read(epub("$chapters chapters", epubEntries(files = files)), emptyList())
                }.message
            read(chapters = 0) shouldBe "The EPUB has no chapters"
            read(chapters = 5_001) shouldBe "The EPUB has too many chapters"
        }

        test("the series of calibre is read") {
            val metadata = """<meta name="calibre:series" content="A Series"/><meta name="calibre:series_index" content="1.5"/>"""
            val info = reader.read(epub("Author - Name", epubEntries(metadata = metadata)), emptyList()).info
            listOf(info.title, info.author, info.series, info.number) shouldBe listOf("Name", "Author", "A Series", "1.5")
        }

        test("the chapters and both kinds of contents are read") {
            val chapters = listOf("OEBPS/text/chapter 1.xhtml", "OEBPS/text/two.xhtml")
            val expected = listOf(BookContentsEntry("One", 0, "start"), BookContentsEntry("Two", 1, level = 1))
            val new = epub(
                "nav",
                epubEntries(
                    manifest = """<item id="n" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
                    files = mapOf(
                        "OEBPS/nav.xhtml" to
                            """
                            <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                            <nav epub:type="landmarks"><ol><li><a href="text/two.xhtml">Landmark</a></li></ol></nav>
                            <nav epub:type="toc"><ol><li><a href="text/chapter%201.xhtml#start">One</a>
                            <ol><li><a href="text/two.xhtml"><span>Two</span></a></li><li><a href="https://example.org">Web</a></li></ol>
                            </li></ol></nav></body></html>
                            """.trimIndent(),
                    ),
                ),
            )
            val old = epub(
                "ncx",
                epubEntries(
                    manifest = """<item id="n" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""",
                    spine = """toc="n"""",
                    files = mapOf(
                        "OEBPS/toc.ncx" to
                            """
                            <ncx><navMap><navPoint><navLabel><text>One</text></navLabel>
                            <content src="text/chapter%201.xhtml#start"/>
                            <navPoint><navLabel><text>Two</text></navLabel><content src="text/two.xhtml"/></navPoint>
                            </navPoint></navMap></ncx>
                            """.trimIndent(),
                    ),
                ),
            )
            listOf(new, old).forEach { file ->
                val contents = reader.readContents(file)
                contents.chapters shouldBe chapters
                contents.entries shouldBe expected
            }
        }

        test("only what a reader needs is served") {
            val files = mapOf("OEBPS/style.css" to "p {}", "OEBPS/code.js" to "alert()", "OEBPS/hidden.xhtml" to "<html/>")
            val file = epub("resources", epubEntries(files = files))
            val valid = reader.readResource(file, "OEBPS/text/chapter 1.xhtml").shouldNotBeNull()
            valid.contentType shouldBe "application/xhtml+xml"
            val broken = reader.readResource(file, "OEBPS/text/two.xhtml").shouldNotBeNull()
            broken.contentType shouldBe "text/html; charset=utf-8"
            broken.bytes.decodeToString() shouldBe "<html><head><title></title></head><body><p>Second&nbsp;chapter<br></p></body></html>"
            toChapter("<html><body>No namespace</body></html>".encodeToByteArray()).contentType shouldBe "text/html; charset=utf-8"
            reader.readResource(file, "OEBPS/style.css")?.contentType shouldBe "text/css"
            listOf("OEBPS/code.js", "OEBPS/hidden.xhtml", "OEBPS/content.opf", "../resources.epub", "OEBPS/../mimetype").forEach {
                withClue(it) { reader.readResource(file, it).shouldBeNull() }
            }
        }

        test("the style is added to chapters that apps show") {
            val file = epub("style", epubEntries(files = mapOf("OEBPS/style.css" to "p {}")))
            val style = ReaderStyle(ReaderTheme.SEPIA, 120)
            listOf("OEBPS/text/chapter 1.xhtml", "OEBPS/text/two.xhtml").forEach { path ->
                val plain = reader.readResource(file, path).shouldNotBeNull()
                val styled = reader.readResource(file, path, style).shouldNotBeNull()
                styled.contentType shouldBe plain.contentType
                val text = styled.bytes.decodeToString()
                text shouldContain "content=\"width=device-width, initial-scale=1\"/><style>${style.css}</style></head>"
                text.replace(Regex("<meta.*</style>", RegexOption.DOT_MATCHES_ALL), "") shouldBe plain.bytes.decodeToString()
            }
            reader.readResource(file, "OEBPS/style.css", style)?.bytes?.decodeToString() shouldBe "p {}"

            val html = """<head><meta name="viewport" content="width=900"></head><a href="x" target="_blank" id="y">Bücher</a>"""
            BookResource(html.encodeToByteArray(), "text/html").withStyle(style).bytes.decodeToString() shouldBe
                html.replace("</head>", "<style>${style.css}</style></head>").replace(" target=\"_blank\"", "")

            // Two pages are never made smaller to show the others as well, also when the book wants another size.
            val inColumns = style.copy(hasTwoPages = true)
            BookResource(html.encodeToByteArray(), "text/html").withStyle(inColumns).bytes.decodeToString() shouldContain
                "content=\"width=device-width, initial-scale=1, minimum-scale=1\"/><style>${inColumns.css}</style></head>"
        }

        test("files can't refer to something outside of the book") {
            val secret = folder.resolve("secret.txt").apply { writeText("secret") }
            val entity = """<!DOCTYPE package [<!ENTITY x SYSTEM "${secret.toUri()}">]><package><title>&x;</title></package>"""
            readXml(entity.encodeToByteArray())?.text.orEmpty() shouldBe ""
            val bomb = """<!DOCTYPE a [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;">]><a>&b;</a>"""
            readXml(bomb.encodeToByteArray())?.text.orEmpty() shouldBe ""

            resolve("OEBPS", "../../secret.txt").shouldBeNull()
            resolve("OEBPS/text", "../style.css") shouldBe "OEBPS/style.css"
            resolveLink("OEBPS/content.opf", "file:///etc/passwd").shouldBeNull()
            resolveLink("OEBPS/content.opf", "%2e%2e/%2e%2e/secret.txt").shouldBeNull()

            val comic = writeArchive(
                folder.resolve("outside.cbz"),
                mapOf("../1.jpg" to testPicture(1), "a/../../2.jpg" to testPicture(2), "3.jpg" to testPicture(3)),
            )
            reader.read(comic, emptyList()).info.length shouldBe 1
            reader.readPage(comic, 0)?.bytes shouldBe testPicture(3)
        }

        test("entries are not read beyond their limit") {
            val file = writeArchive(folder.resolve("large.zip"), mapOf("a" to ByteArray(2_000), "b" to ByteArray(10)))
            BookArchive.open(file).use { archive ->
                shouldThrow<BookException> { archive.read("a", maxBytes = 1_999) }
                archive.read("a", maxBytes = 2_000)?.size shouldBe 2_000
                archive.read("c").shouldBeNull()
            }
        }

        test("the pages of a comic have their order and other files are left out") {
            val file = writeArchive(
                folder.resolve("Saga 003 (2012).cbz"),
                mapOf(
                    "page10.png" to testPicture(10, "png"),
                    "page9.jpg" to testPicture(9),
                    "page2.jpg" to "not a picture",
                    "__MACOSX/page1.jpg" to testPicture(1),
                    ".hidden/page1.jpg" to testPicture(1),
                    "ComicInfo.xml" to "<ComicInfo><Writer>A, B</Writer><Genre>Drama</Genre><Manga>YesAndRightToLeft</Manga></ComicInfo>",
                ),
            )
            val book = reader.read(file, emptyList())
            book.cover shouldBe testPicture(9)
            book.info.run {
                format shouldBe BookFormat.COMIC
                title shouldBe "Saga #3"
                author shouldBe "A, B"
                listOf(series, number, year) shouldBe listOf("Saga", "3", 2012)
                genres shouldBe listOf("Drama")
                length shouldBe 3
                isRightToLeft shouldBe true
            }
            reader.readPage(file, 0).shouldBeNull()
            reader.readPage(file, 2)?.contentType shouldBe "image/png"
            reader.readPage(file, 3).shouldBeNull()
        }

        test("the title of a PDF is only used when it is one") {
            fun pdf(
                name: String,
                title: String,
            ): Path {
                val file = folder.resolve("$name.pdf")
                PDDocument().use { document ->
                    repeat(3) { document.addPage(PDPage()) }
                    document.documentInformation.title = title
                    document.documentInformation.author = "An Author"
                    document.save(file.toFile())
                }
                return file
            }
            reader.read(pdf("file", "The Title"), emptyList()).info.run {
                format shouldBe BookFormat.PDF
                title shouldBe "The Title"
                author shouldBe "An Author"
                length shouldBe 3
            }
            reader.read(pdf("The Name", "Microsoft Word - draft.doc"), emptyList()).info.title shouldBe "The Name"
        }

        test("users are told why a file can't be read") {
            folder.resolve("broken").createDirectories()

            suspend fun failure(
                name: String,
                bytes: ByteArray,
            ): String {
                val file = folder.resolve("broken/$name").apply { writeBytes(bytes) }
                return shouldThrow<BookException> { reader.read(file, emptyList()) }.message.orEmpty()
            }
            failure("a.cbr", "Rar!\u001a\u0007\u0001".encodeToByteArray()) shouldContain "RAR"
            failure("b.epub", "nothing".encodeToByteArray()) shouldContain "isn't an EPUB"
            failure("c.cbz", "PK\u0003\u0004 and nothing else".encodeToByteArray()) shouldContain "damaged"
            failure("d.pdf", "%PDF-1.4 and nothing else".encodeToByteArray()) shouldContain "damaged"

            val encryption = """<encryption><EncryptedData><EncryptionMethod Algorithm="aes"/></EncryptedData></encryption>"""
            val protected = epub("protected", epubEntries(files = mapOf("META-INF/encryption.xml" to encryption)))
            shouldThrow<BookException> { reader.read(protected, emptyList()) }.message shouldContain "protected"
            val empty = writeArchive(folder.resolve("empty.cbz"), mapOf("readme.txt" to "text"))
            shouldThrow<BookException> { reader.read(empty, emptyList()) }.message shouldContain "no pages"
        }

        test("contents without entries are empty") {
            reader.readContents(epub("no-contents", epubEntries())).entries.shouldBeEmpty()
        }

        test("the first page of a PDF isn't drawn when one of its pictures is huge") {
            fun pdf(maskWidth: Int): Path {
                val file = folder.resolve("mask-$maskWidth.pdf")
                PDDocument().use { document ->
                    val page = PDPage().also(document::addPage)
                    val image = LosslessFactory.createFromImage(document, BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB))
                    val pixels = DeflaterInputStream(ByteArrayInputStream(ByteArray(maskWidth / 8 * 6_000)))
                    val mask = PDImageXObject(document, pixels, COSName.FLATE_DECODE, maskWidth, 6_000, 1, PDDeviceGray.INSTANCE)
                    image.cosObject.setItem(COSName.SMASK, mask)
                    PDPageContentStream(document, page).use { it.drawImage(image, 0f, 0f) }
                    document.save(file.toFile())
                }
                return file
            }
            reader.read(pdf(maskWidth = 80), emptyList()).cover.shouldNotBeNull()
            reader.read(pdf(maskWidth = 8_000), emptyList()).cover.shouldBeNull()
        }
    })
