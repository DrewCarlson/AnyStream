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

import anystream.metadata.testing.pdfColor
import anystream.metadata.testing.testPdf
import anystream.models.MediaLinkId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.common.PDStream
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.Collections
import java.util.zip.DeflaterInputStream
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val red = pdfColor(1, 0, 0)
private val green = pdfColor(0, 1, 0)

private fun ByteArray.toImage(): BufferedImage = ImageIO.read(inputStream())

/** The nearest one without the noise of a JPEG. */
private fun BufferedImage.color(): List<Boolean> =
    getRGB(width / 2, height / 2).let { rgb ->
        listOf(16, 8, 0).map {
            (rgb shr it) and 255 >
                127
        }
    }

private fun zeros(length: Long): InputStream =
    object : InputStream() {
        private var left = length

        override fun read(): Int = if (left-- > 0) 0 else -1

        override fun read(
            bytes: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (left <= 0) return -1
            val count = minOf(left, length.toLong()).toInt()
            bytes.fill(0, offset, offset + count)
            left -= count
            return count
        }
    }

class PdfPagesTest :
    FunSpec({
        val folder = tempdir().toPath()
        val id = MediaLinkId("file")
        var count = 0

        fun file(bytes: ByteArray): Path = folder.resolve("book-${count++}.pdf").apply { writeBytes(bytes) }

        fun file(build: PDDocument.() -> Unit): Path {
            val file = folder.resolve("book-${count++}.pdf")
            PDDocument().use { document ->
                document.build()
                document.save(file.toFile())
            }
            return file
        }

        fun newData(): Path = folder.resolve("data-${count++}")

        fun Path.pictures(): List<Path> =
            resolve("pdf-pages")
                .takeIf(Path::exists)
                ?.walk()
                ?.toList()
                .orEmpty()

        test("pages are drawn in a known width and the file stays as it is") {
            val data = newData()
            val file = file(testPdf(red, green))
            val before = file.readBytes() to file.getLastModifiedTime()
            val pages = PdfPages(data)
            pages.read(id, file, 0, 1_000).shouldNotBeNull().run {
                contentType shouldBe "image/jpeg"
                bytes.toImage().run { listOf(width, height) shouldBe listOf(1_280, 1_706) }
                bytes.toImage().color() shouldBe listOf(true, false, false)
            }
            pages.read(id, file, 1, Int.MAX_VALUE).shouldNotBeNull().bytes.toImage().run {
                width shouldBe 1_920
                color() shouldBe listOf(false, true, false)
            }
            listOf(-1, 2, Int.MAX_VALUE).forEach { pages.read(id, file, it, 1_280).shouldBeNull() }
            (file.readBytes() to file.getLastModifiedTime()).run {
                first shouldBe before.first
                second shouldBe before.second
            }
        }

        test("a changed file never shows its old pages") {
            val pages = PdfPages(newData())
            val file = file(testPdf(red))
            pages
                .read(id, file, 0, 1_280)
                .shouldNotBeNull()
                .bytes
                .toImage()
                .color() shouldBe listOf(true, false, false)
            file.writeBytes(testPdf(green, red))
            pages
                .read(id, file, 0, 1_280)
                .shouldNotBeNull()
                .bytes
                .toImage()
                .color() shouldBe listOf(false, true, false)
        }

        test("a page is drawn once, however often and by however many it is read") {
            val drawn = Collections.synchronizedList(mutableListOf<Int>())
            val data = newData()
            val pages = PdfPages(data, 1_000) { _, page, _ ->
                drawn += page
                Thread.sleep(100)
                byteArrayOf(1).takeIf { page < 2 }
            }
            val file = file(testPdf(red))
            coroutineScope {
                List(
                    10,
                ) { async { pages.read(id, file, 1, 1_280) } }.awaitAll()
            }.forEach { it?.bytes shouldBe byteArrayOf(1) }
            drawn.count { it == 1 } shouldBe 1
            // Also after a restart.
            PdfPages(data, 1_000) { _, page, _ -> error("Page $page") }.read(id, file, 1, 1_280)?.bytes shouldBe byteArrayOf(1)
        }

        test("the next page is drawn before anybody asks for it") {
            val data = newData()
            val pages = PdfPages(data)
            val file = file(testPdf(red, green, red))
            pages.read(id, file, 0, 1_280)
            repeat(100) { if (data.pictures().size < 2) delay(50.milliseconds) }
            delay(300.milliseconds)
            data.pictures().map { it.name.substringAfter('-') } shouldContainExactlyInAnyOrder listOf("0-1280.jpg", "1-1280.jpg")
        }

        test("the pages that were used first are deleted when there are too many, and nothing else") {
            val data = newData()
            val own = data.resolve("pdf-pages/file/notes.txt").apply { parent.createDirectories() }
            own.writeText("mine")
            val beside = data.resolve("other.jpg").apply { writeText("other") }
            // Nothing is drawn ahead, it would change what was used last.
            val pages = PdfPages(data, maxBytes = 100) { _, page, _ -> ByteArray(40).takeIf { page % 2 == 0 } }
            val file = file(testPdf(red))
            listOf(0, 2).forEach { page ->
                pages.read(id, file, page, 1_280)
                data.pictures().single { "-$page-" in it.name }.setLastModifiedTime(FileTime.fromMillis(1_000L + page))
            }
            // Reading it makes it the last one.
            pages.read(id, file, 0, 1_280)
            pages.read(id, file, 4, 1_280)
            data.pictures().map { it.name.substringAfter('-') } shouldContainExactlyInAnyOrder
                listOf("0-1280.jpg", "4-1280.jpg", "notes.txt")
            own.exists() shouldBe true
            beside.exists() shouldBe true
            file.exists() shouldBe true
        }

        test("pages of files that are gone or weren't read for long are deleted") {
            val data = newData()
            val pages = PdfPages(data, 1_000) { _, page, _ -> ByteArray(10).takeIf { page == 0 } }
            val file = file(testPdf(red))
            val ids = listOf("used", "old", "gone").map(::MediaLinkId)
            ids.forEach { pages.read(it, file, 0, 1_280) }
            data.pictures().single { it.parent.name == "old" }.setLastModifiedTime(FileTime.fromMillis(1_000))
            val removed = pages.removeUnused(Clock.System.now() - 30.days) { asked -> asked.filter { it.value != "gone" }.toSet() }
            removed.count shouldBe 2
            removed.bytes shouldBe 20
            data
                .pictures()
                .single()
                .parent.name shouldBe "used"
            file.exists() shouldBe true
        }

        test("an id can't lead out of the folder") {
            val pages = PdfPages(newData(), 1_000) { _, _, _ -> ByteArray(1) }
            val file = file(testPdf(red))
            listOf("..", "../other", "a/b", ".").forEach { shouldThrow<BookException> { pages.read(MediaLinkId(it), file, 0, 1_280) } }
        }

        test("damaged and protected files fail without stopping the others") {
            val pages = PdfPages(newData())

            suspend fun failure(file: Path) = shouldThrow<BookException> { pages.read(id, file, 0, 1_280) }.message.orEmpty()
            failure(file("%PDF-1.4 and nothing else".encodeToByteArray())) shouldContain "damaged"
            failure(folder.resolve("missing.pdf")) shouldContain "read"
            val protected = file {
                addPage(PDPage())
                protect(StandardProtectionPolicy("owner", "secret", AccessPermission()))
            }
            failure(protected) shouldContain "password"
            // Its second page isn't there anymore.
            val whole = testPdf(red, green)
            val half = file(whole.copyOf(whole.decodeToString().indexOf("5 0 obj")))
            pages
                .read(id, half, 0, 1_280)
                .shouldNotBeNull()
                .bytes
                .toImage()
                .color() shouldBe listOf(true, false, false)
            pages.read(id, file(testPdf(green)), 0, 1_280).shouldNotBeNull()
        }

        test("pages with strange sizes don't become huge pictures") {
            val pages = PdfPages(newData())
            val sizes =
                listOf(PDRectangle(1f, 14_400f), PDRectangle(14_400f, 1f), PDRectangle(14_400f, 14_400f), PDRectangle(300f, 20_000f))
            val file = file { sizes.forEach { addPage(PDPage(it)) } }
            sizes.indices.forEach { page ->
                val image = pages
                    .read(id, file, page, 1_920)
                    .shouldNotBeNull()
                    .bytes
                    .toImage()
                image.width.toLong() * image.height shouldBeLessThan 16_100_000
                maxOf(image.width, image.height).toLong() shouldBeLessThan 12_001
            }
            val turned = file { addPage(PDPage(PDRectangle(400f, 300f)).apply { rotation = 90 }) }
            pages
                .read(id, turned, 0, 1_280)
                .shouldNotBeNull()
                .bytes
                .toImage()
                .run { listOf(width, height) shouldBe listOf(1_280, 1_706) }
        }

        fun PDDocument.addContent(draw: (PDPageContentStream) -> Unit) {
            val page = PDPage().also(::addPage)
            PDPageContentStream(this, page).use(draw)
        }

        /** Like a picture of 10 GB in a file of 10 MB. */
        fun PDDocument.bomb(
            width: Int,
            height: Int,
            length: Long,
        ) = PDImageXObject(this, DeflaterInputStream(zeros(length)), COSName.FLATE_DECODE, width, height, 8, PDDeviceGray.INSTANCE)

        test("pages that need too much memory aren't drawn") {
            val pages = PdfPages(newData())

            suspend fun failure(file: Path) = shouldThrow<BookException> { pages.read(id, file, 0, 1_280) }.message.orEmpty()
            failure(file { bomb(8_000, 8_000, 1_000).let { image -> addContent { it.drawImage(image, 0f, 0f) } } }) shouldContain
                "too large"
            failure(file { bomb(10, 10, 300_000_000).let { image -> addContent { it.drawImage(image, 0f, 0f) } } }) shouldContain "memory"
            val form = file {
                val form = PDFormXObject(PDStream(this, zeros(100_000_000), COSName.FLATE_DECODE))
                form.bBox = PDRectangle(100f, 100f)
                form.resources = PDResources()
                addContent { it.drawForm(form) }
            }
            failure(form) shouldContain "memory"
            // An embedded JPEG that is larger than the file says.
            val jpeg = ByteArrayOutputStream()
                .also { ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_BYTE_GRAY), "jpeg", it) }
                .toByteArray()
            val sizeAt = (0 until jpeg.size - 1).first { jpeg[it] == 0xff.toByte() && jpeg[it + 1] == 0xc0.toByte() } + 5
            jpeg.fill(0x7f, sizeAt, sizeAt + 4)
            val header = file {
                val image = PDImageXObject(this, ByteArrayInputStream(jpeg), COSName.DCT_DECODE, 10, 10, 8, PDDeviceGray.INSTANCE)
                addContent { it.drawImage(image, 0f, 0f) }
            }
            failure(header) shouldContain "too large"
        }

        test("a page with a picture that nothing here can read isn't shown empty") {
            val file = file {
                val image = PDImageXObject(this, ByteArrayInputStream(ByteArray(100)), COSName.JPX_DECODE, 10, 10, 8, PDDeviceGray.INSTANCE)
                addContent { it.drawImage(image, 0f, 0f) }
            }
            shouldThrow<BookException> { PdfPages(newData()).read(id, file, 0, 1_280) }.message shouldContain "format"
        }

        test("scans that are compressed with JBIG2 are drawn") {
            ImageIO.getImageReadersByFormatName("JBIG2").asSequence().toList() shouldHaveSize 1
            // One black region of 16 x 16 pixels, uncompressed segments of a page.
            val file = file {
                val image = PDImageXObject(this, ByteArrayInputStream(blackJbig2), COSName.JBIG2_DECODE, 16, 16, 1, PDDeviceGray.INSTANCE)
                addContent { it.drawImage(image, 0f, 0f, 612f, 792f) }
            }
            PdfPages(newData())
                .read(id, file, 0, 1_280)
                .shouldNotBeNull()
                .bytes
                .toImage()
                .color() shouldBe listOf(false, false, false)
        }

        test("a page that takes too long is given up, and the others can still be read") {
            val slow = file(testPdf("0 0 300 400 re f ".repeat(200_000), red))
            shouldThrow<BookException> { PdfFile.drawPage(slow, 0, 1_920, seconds = 1) }.message shouldContain "too long"
            // It ends with the next command.
            delay(2.seconds)
            PdfFile
                .drawPage(slow, 1, 1_280)
                .shouldNotBeNull()
                .toImage()
                .color() shouldBe listOf(true, false, false)
        }

        test("nothing is left behind by pages that failed") {
            val data = newData()
            val pages = PdfPages(data, 1_000) { _, _, _ -> throw BookException("No") }
            val file = file(testPdf(red))
            shouldThrow<BookException> { pages.read(id, file, 0, 1_280) }
            data.pictures().shouldBeEmpty()
        }
    })

/** A page of black pixels: its information says that they are black before anything is drawn. */
private val blackJbig2 =
    ("00000000" + "30" + "00" + "01" + "00000013" + "00000010" + "00000010" + "00000000" + "00000000" + "04" + "0000")
        .chunked(2)
        .map { it.toInt(16).toByte() }
        .toByteArray()
