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
package anystream.metadata.testing

import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createParentDirectories
import kotlin.io.path.outputStream

/** Writes a ZIP archive with texts and [ByteArray]s, whose names are not checked. */
fun writeArchive(
    file: Path,
    entries: Map<String, Any>,
): Path {
    file.createParentDirectories()
    ZipOutputStream(file.outputStream()).use { zip ->
        entries.forEach { (name, content) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(content as? ByteArray ?: content.toString().encodeToByteArray())
            zip.closeEntry()
        }
    }
    return file
}

/** The files of a book with two chapters in the folder `OEBPS`. */
fun epubEntries(
    metadata: String = "<dc:title>The Title</dc:title><dc:creator>An Author</dc:creator>",
    manifest: String = "",
    spine: String = "",
    files: Map<String, Any> = emptyMap(),
): Map<String, Any> =
    mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to
            """
            <?xml version="1.0"?>
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
            """.trimIndent(),
        "OEBPS/content.opf" to
            """
            <package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0">
              <metadata>$metadata</metadata>
              <manifest>
                <item id="one" href="text/chapter%201.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="text/two.xhtml" media-type="application/xhtml+xml"/>
                $manifest
              </manifest>
              <spine $spine><itemref idref="one"/><itemref idref="two"/></spine>
            </package>
            """.trimIndent(),
        "OEBPS/text/chapter 1.xhtml" to
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>One</title></head><body><p id=\"start\">First</p></body></html>",
        // Not valid, but in many books.
        "OEBPS/text/two.xhtml" to "<?xml version=\"1.0\"?><html><head><title/></head><body><p>Second&nbsp;chapter<br></p></body></html>",
    ) + files

/** A PDF with a page for each of the [contents], which are drawing commands. */
fun testPdf(vararg contents: String): ByteArray {
    val pages = contents.indices.joinToString(" ") { "${3 + it * 2} 0 R" }
    val objects = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [$pages] /Count ${contents.size} >>") +
        contents.flatMapIndexed { index, content ->
            listOf(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents ${4 + index * 2} 0 R /Resources << >> >>",
                "<< /Length ${content.length} >>\nstream\n$content\nendstream",
            )
        }
    val file = StringBuilder("%PDF-1.4\n")
    val offsets = objects.mapIndexed { index, content ->
        file.length.also { file.append("${index + 1} 0 obj\n$content\nendobj\n") }
    }
    val table = file.length
    file.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
    offsets.forEach { file.append("${it.toString().padStart(10, '0')} 00000 n \n") }
    file.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
    return file.toString().encodeToByteArray()
}

/** Fills a page of a [testPdf]. */
fun pdfColor(
    red: Int,
    green: Int,
    blue: Int,
) = "$red $green $blue rg 0 0 300 400 re f"
