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

import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.contentstream.operator.OperatorName
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.filter.FilterFactory
import org.apache.pdfbox.filter.MissingImageReaderException
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.font.PDType3Font
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.rendering.PageDrawer
import org.apache.pdfbox.rendering.PageDrawerParameters
import org.apache.pdfbox.util.Matrix
import org.apache.pdfbox.util.Vector
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.util.Collections
import java.util.IdentityHashMap
import javax.imageio.ImageIO

private const val MAX_IMAGE_PIXELS = 40_000_000L
private const val MAX_IMAGE_BYTES = 250_000_000L
private const val MAX_CONTENT_BYTES = 60_000_000L

/** Every level needs a picture as large as the page. */
private const val MAX_GROUP_DEPTH = 8

/** No filter makes more than [MAX_CONTENT_BYTES] out of it, looking at everything twice would take time. */
private const val SMALL_BYTES = 16_384L

private val JPEG_FILTERS = setOf(COSName.DCT_DECODE, COSName.DCT_DECODE_ABBREVIATION)
private val IMAGE_FILTERS = JPEG_FILTERS + COSName.JBIG2_DECODE + COSName.JPX_DECODE

/** Not an [IOException], those only leave out a part of the page. */
internal class PdfLimitException(
    message: String,
) : RuntimeException(message)

/** Draws the pages of files from anywhere. What needs too much memory fails, and an interruption ends the drawing. */
internal class LimitedRenderer(
    document: PDDocument,
) : PDFRenderer(document) {
    init {
        isSubsamplingAllowed = true
    }

    override fun createPageDrawer(parameters: PageDrawerParameters): PageDrawer = LimitedDrawer(parameters)
}

private class LimitedDrawer(
    parameters: PageDrawerParameters,
) : PageDrawer(parameters) {
    private val checked: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
    private var groupDepth = 0

    override fun processOperator(
        operator: Operator,
        operands: List<COSBase>,
    ) {
        if (Thread.currentThread().isInterrupted) throw PdfLimitException("The page took too long to draw")
        when (operator.name) {
            OperatorName.BEGIN_INLINE_IMAGE -> checkInlineImage(operator)
            OperatorName.NON_STROKING_COLOR_N, OperatorName.STROKING_COLOR_N -> checkPattern(operands.lastOrNull())
        }
        super.processOperator(operator, operands)
    }

    override fun operatorException(
        operator: Operator,
        operands: List<COSBase>,
        exception: IOException,
    ) {
        // The page would be empty, and nobody would know why.
        if (exception is MissingImageReaderException) throw PdfLimitException("The pictures of this PDF have an unsupported format")
        super.operatorException(operator, operands, exception)
    }

    override fun drawImage(image: PDImage) {
        checkImage(image)
        super.drawImage(image)
    }

    override fun showForm(form: PDFormXObject) {
        checkContent(form.cosObject)
        super.showForm(form)
    }

    override fun processTransparencyGroup(group: PDTransparencyGroup) = nest(group) { super.processTransparencyGroup(group) }

    override fun processSoftMask(group: PDTransparencyGroup) = nest(group) { super.processSoftMask(group) }

    override fun showType3Glyph(
        textRenderingMatrix: Matrix,
        font: PDType3Font,
        code: Int,
        displacement: Vector,
    ) {
        font.getCharProc(code)?.let { checkContent(it.cosObject) }
        super.showType3Glyph(textRenderingMatrix, font, code, displacement)
    }

    private fun nest(
        group: PDTransparencyGroup,
        draw: () -> Unit,
    ) {
        if (groupDepth >= MAX_GROUP_DEPTH) throw PdfLimitException("The page has too many layers")
        checkContent(group.cosObject)
        groupDepth++
        try {
            draw()
        } finally {
            groupDepth--
        }
    }

    private fun checkPattern(name: COSBase?) {
        val patterns = (name as? COSName)?.let { resources?.cosObject?.getCOSDictionary(COSName.PATTERN) } ?: return
        (patterns.getDictionaryObject(name) as? COSStream)?.let(::checkContent)
    }

    private fun checkInlineImage(operator: Operator) {
        val parameters = operator.imageParameters ?: return
        val data = operator.imageData ?: return
        val width = parameters.getInt(COSName.W, COSName.WIDTH).toLong()
        val height = parameters.getInt(COSName.H, COSName.HEIGHT).toLong()
        checkPixels(width, height)
        val filters = parameters.getDictionaryObject(COSName.F, COSName.FILTER).toNames()
        checkData({ data.inputStream() }, data.size.toLong(), parameters, filters, MAX_IMAGE_BYTES)
        if (filters.lastOrNull() in JPEG_FILTERS && filters.size == 1) checkHeader("jpeg", data.inputStream())
    }

    private fun checkContent(stream: COSStream) {
        if (checked.add(stream)) stream.checkData(MAX_CONTENT_BYTES)
    }

    private fun checkImage(image: PDImage) {
        checkPixels(image.width.toLong(), image.height.toLong())
        if (image !is PDImageXObject || !checked.add(image.cosObject)) return
        val stream = image.cosObject
        stream.checkData(MAX_IMAGE_BYTES)
        // The file can say another size than the picture in it.
        when (val filter = stream.filterNames.lastOrNull()) {
            in JPEG_FILTERS -> {
                checkHeader("jpeg", image.createInputStream(listOf(filter!!.name)))
            }

            COSName.JBIG2_DECODE -> {
                val parameters = stream.getDictionaryObject(COSName.DECODE_PARMS, COSName.DP)
                val last = if (parameters is COSArray) parameters.getObject(parameters.size() - 1) else parameters
                val shared = (last as? COSDictionary)?.getCOSStream(COSName.JBIG2_GLOBALS)
                shared?.checkData(MAX_CONTENT_BYTES)
                val data = image.createInputStream(listOf(COSName.JBIG2_DECODE.name))
                checkHeader("JBIG2", if (shared == null) data else SequenceInputStream(shared.createInputStream(), data))
            }
        }
        listOfNotNull(image.softMask, image.mask).forEach(::checkImage)
    }

    private fun checkHeader(
        format: String,
        data: InputStream,
    ) {
        val reader = ImageIO.getImageReadersByFormatName(format).asSequence().firstOrNull() ?: return
        try {
            ImageIO.createImageInputStream(data).use { input ->
                reader.input = input
                checkPixels(reader.getWidth(0).toLong(), reader.getHeight(0).toLong())
            }
        } catch (_: IOException) {
            // It is damaged and won't be drawn.
        } finally {
            reader.dispose()
        }
    }

    private fun checkPixels(
        width: Long,
        height: Long,
    ) {
        if (width > MAX_IMAGE_PIXELS || height > MAX_IMAGE_PIXELS || width * height > MAX_IMAGE_PIXELS) {
            throw PdfLimitException("The pictures of this PDF are too large")
        }
    }
}

private val COSStream.filterNames: List<COSName> get() = getDictionaryObject(COSName.FILTER, COSName.F).toNames()

private fun COSBase?.toNames(): List<COSName> =
    when (this) {
        is COSName -> listOf(this)
        is COSArray -> (0 until size()).mapNotNull { getObject(it) as? COSName }
        else -> emptyList()
    }

private fun COSStream.checkData(limit: Long) = checkData(::createRawInputStream, length, this, filterNames, limit)

/** A few bytes can become many gigabytes, which would all be in memory. */
private fun checkData(
    open: () -> InputStream,
    length: Long,
    parameters: COSDictionary,
    filters: List<COSName>,
    limit: Long,
) {
    val steps = filters.takeWhile { it !in IMAGE_FILTERS }
    if (steps.isEmpty() || (steps.size == 1 && length <= SMALL_BYTES)) return
    var input = open()
    try {
        steps.forEachIndexed { index, name ->
            val isLast = index == steps.lastIndex
            val output = LimitedOutput(if (isLast) limit else MAX_CONTENT_BYTES, isKept = !isLast)
            input.use { FilterFactory.INSTANCE.getFilter(name).decode(it, output, parameters, index) }
            input = output.toInput()
        }
    } catch (_: IOException) {
        // What is damaged is left out when it is drawn.
    }
}

private class LimitedOutput(
    private val limit: Long,
    isKept: Boolean,
) : OutputStream() {
    private val kept = if (isKept) ByteArrayOutputStream() else null
    private var size = 0L

    override fun write(byte: Int) = write(byteArrayOf(byte.toByte()))

    override fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        size += length
        if (size > limit) throw PdfLimitException("The page needs too much memory")
        if (Thread.currentThread().isInterrupted) throw PdfLimitException("The page took too long to draw")
        kept?.write(bytes, offset, length)
    }

    fun toInput(): InputStream = ByteArrayInputStream(kept?.toByteArray() ?: ByteArray(0))
}
