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
