package com.fieldsurvey.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * A small PDF 1.4 writer: standard Helvetica fonts, JPEG photos passed through as they are, lines, shapes and text.
 * Pages stream straight to [out], one at a time, so a long report never sits in memory.
 * Coordinates are points (1/72 inch) from the TOP-LEFT corner of the page, y going down.
 */
class PdfWriter(out: OutputStream) {
    private val sink = CountingStream(out)
    private val offsets = HashMap<Int, Long>()
    private val pageIds = ArrayList<Int>()
    private var nextId = 5          // 1 catalog, 2 pages, 3 Helvetica, 4 Helvetica-Bold
    private var open: PdfPage? = null
    private var finished = false
    var pageCount = 0; private set

    init {
        sink.write("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n".toByteArray(Charsets.ISO_8859_1))
        font(3, "Helvetica"); font(4, "Helvetica-Bold")
    }

    private fun font(id: Int, name: String) =
        obj(id, "<< /Type /Font /Subtype /Type1 /BaseFont /$name /Encoding /WinAnsiEncoding >>")

    private fun obj(id: Int, body: String) {
        offsets[id] = sink.count
        sink.write("$id 0 obj\n$body\nendobj\n".toByteArray(Charsets.ISO_8859_1))
    }

    private fun streamObj(id: Int, dict: String, data: ByteArray) {
        offsets[id] = sink.count
        sink.write("$id 0 obj\n<< $dict /Length ${data.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        sink.write(data)
        sink.write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
    }

    /** Adds a baseline JPEG; it is written to the file at once and can be drawn on any later page. */
    fun addJpeg(bytes: ByteArray): PdfImage {
        check(!finished)
        val info = Jpeg.info(bytes) ?: throw IllegalArgumentException("not a JPEG the PDF can carry")
        val space = when (info.components) { 1 -> "/DeviceGray"; 4 -> "/DeviceCMYK /Decode [1 0 1 0 1 0 1 0]"; else -> "/DeviceRGB" }
        val id = nextId++
        streamObj(id, "/Type /XObject /Subtype /Image /Width ${info.width} /Height ${info.height} /ColorSpace $space /BitsPerComponent 8 /Filter /DCTDecode", bytes)
        return PdfImage(id, info.width, info.height)
    }

    fun beginPage(widthPt: Double, heightPt: Double): PdfPage {
        check(!finished && open == null) { "end the open page first" }
        return PdfPage(this, widthPt, heightPt).also { open = it }
    }

    internal fun endPage(p: PdfPage) {
        check(open === p)
        open = null
        val contentId = nextId++; val pageId = nextId++
        val bos = ByteArrayOutputStream()
        DeflaterOutputStream(bos, Deflater(Deflater.BEST_COMPRESSION)).use { it.write(p.content.toString().toByteArray(Charsets.ISO_8859_1)) }
        streamObj(contentId, "/Filter /FlateDecode", bos.toByteArray())
        val xo = if (p.images.isEmpty()) "" else " /XObject << " + p.images.joinToString(" ") { "/Im$it $it 0 R" } + " >>"
        val gs = if (p.alphas.isEmpty()) "" else " /ExtGState << " + p.alphas.joinToString(" ") { a -> "/GA$a << /ca ${n(a / 100.0)} /CA ${n(a / 100.0)} >>" } + " >>"
        obj(pageId, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${n(p.width)} ${n(p.height)}] " +
            "/Resources << /Font << /F1 3 0 R /F2 4 0 R >>$xo$gs /ProcSet [/PDF /Text /ImageC /ImageB] >> /Contents $contentId 0 R >>")
        pageIds += pageId
        pageCount++
    }

    /** Writes the page tree, catalog, metadata and cross-reference table. Does not close the stream. */
    fun finish(title: String? = null, author: String? = null, creator: String? = null) {
        check(!finished && open == null)
        if (pageIds.isEmpty()) beginPage(612.0, 792.0).end()
        finished = true
        obj(2, "<< /Type /Pages /Kids [" + pageIds.joinToString(" ") { "$it 0 R" } + "] /Count ${pageIds.size} >>")
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        val infoId = nextId++
        val info = listOfNotNull(title?.let { "/Title ${PdfText.literal(it)}" }, author?.let { "/Author ${PdfText.literal(it)}" },
            creator?.let { "/Creator ${PdfText.literal(it)}" }, "/Producer (Field Survey Camera)")
        obj(infoId, "<< " + info.joinToString(" ") + " >>")
        val xref = sink.count
        val sb = StringBuilder("xref\n0 $nextId\n0000000000 65535 f \n")
        for (i in 1 until nextId) sb.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i] ?: 0L))
        sb.append("trailer\n<< /Size $nextId /Root 1 0 R /Info $infoId 0 R >>\nstartxref\n$xref\n%%EOF\n")
        sink.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        sink.flush()
    }

    companion object {
        /** Number with at most 2 decimals, no exponent, "-0" avoided. */
        fun n(v: Double): String {
            val r = Math.round(v * 100.0) / 100.0
            if (r == Math.rint(r)) return (r.toLong()).toString()
            return String.format(Locale.ROOT, "%.2f", r).trimEnd('0').trimEnd('.')
        }
    }

    private class CountingStream(private val o: OutputStream) : OutputStream() {
        var count = 0L; private set
        override fun write(b: Int) { o.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); count += len }
        override fun flush() = o.flush()
    }
}

class PdfImage internal constructor(val id: Int, val widthPx: Int, val heightPx: Int)

/** Drawing on one page. Top-left origin, y down, points. Call [end] when done. */
class PdfPage internal constructor(private val doc: PdfWriter, val width: Double, val height: Double) {
    internal val content = StringBuilder()
    internal val images = LinkedHashSet<Int>()
    internal val alphas = LinkedHashSet<Int>()
    private fun n(v: Double) = PdfWriter.n(v)
    private fun yy(y: Double) = height - y
    private fun op(s: String) { content.append(s).append('\n') }

    fun end() = doc.endPage(this)

    fun save() = op("q")
    fun restore() = op("Q")
    fun clip(x: Double, y: Double, w: Double, h: Double) = op("${n(x)} ${n(yy(y + h))} ${n(w)} ${n(h)} re W n")

    /** Colours as 0xRRGGBB. */
    fun fill(rgb: Int) = op(rgbOp(rgb) + " rg")
    fun stroke(rgb: Int) = op(rgbOp(rgb) + " RG")
    fun lineWidth(w: Double) = op("${n(w)} w")
    fun dash(on: Double, off: Double) = op("[${n(on)} ${n(off)}] 0 d")
    fun solid() = op("[] 0 d")
    private fun rgbOp(c: Int): String {
        fun ch(s: Int) = n(((c shr s) and 0xFF) / 255.0)
        return "${ch(16)} ${ch(8)} ${ch(0)}"
    }

    /** See-through painting from now on (0 = invisible, 1 = solid), for both fill and stroke; [save]/[restore] around it. */
    fun alpha(a: Double) {
        val pct = Math.round(a.coerceIn(0.0, 1.0) * 100).toInt()
        alphas += pct
        op("/GA$pct gs")
    }

    fun line(x1: Double, y1: Double, x2: Double, y2: Double) = op("${n(x1)} ${n(yy(y1))} m ${n(x2)} ${n(yy(y2))} l S")

    fun rect(x: Double, y: Double, w: Double, h: Double, fill: Boolean = false, stroke: Boolean = true) =
        op("${n(x)} ${n(yy(y + h))} ${n(w)} ${n(h)} re " + paint(fill, stroke))

    fun polyline(pts: List<Pair<Double, Double>>, close: Boolean = false, fill: Boolean = false, stroke: Boolean = true) {
        if (pts.size < 2) return
        val sb = StringBuilder()
        pts.forEachIndexed { i, (x, y) -> sb.append("${n(x)} ${n(yy(y))} ").append(if (i == 0) "m " else "l ") }
        if (close) sb.append("h ")
        op(sb.append(paint(fill, stroke)).toString())
    }

    fun circle(cx: Double, cy: Double, r: Double, fill: Boolean = false, stroke: Boolean = true) {
        val k = 0.5523 * r; val y = yy(cy)
        op("${n(cx + r)} ${n(y)} m " +
            "${n(cx + r)} ${n(y + k)} ${n(cx + k)} ${n(y + r)} ${n(cx)} ${n(y + r)} c " +
            "${n(cx - k)} ${n(y + r)} ${n(cx - r)} ${n(y + k)} ${n(cx - r)} ${n(y)} c " +
            "${n(cx - r)} ${n(y - k)} ${n(cx - k)} ${n(y - r)} ${n(cx)} ${n(y - r)} c " +
            "${n(cx + k)} ${n(y - r)} ${n(cx + r)} ${n(y - k)} ${n(cx + r)} ${n(y)} c " + paint(fill, stroke))
    }

    private fun paint(fill: Boolean, stroke: Boolean) = when {
        fill && stroke -> "B"; fill -> "f"; stroke -> "S"; else -> "n"
    }

    /** Draws [img] scaled to exactly w × h. */
    fun image(img: PdfImage, x: Double, y: Double, w: Double, h: Double) {
        images += img.id
        op("q ${n(w)} 0 0 ${n(h)} ${n(x)} ${n(yy(y + h))} cm /Im${img.id} Do Q")
    }

    /** Text with its baseline at [y]. Colour is set with [fill]. */
    fun text(x: Double, y: Double, s: String, size: Double, bold: Boolean = false) {
        if (s.isEmpty()) return
        op("BT /${if (bold) "F2" else "F1"} ${n(size)} Tf ${n(x)} ${n(yy(y))} Td ${PdfText.literal(s)} Tj ET")
    }

    fun textRight(xRight: Double, y: Double, s: String, size: Double, bold: Boolean = false) =
        text(xRight - PdfText.width(s, size, bold), y, s, size, bold)

    fun textCenter(xCenter: Double, y: Double, s: String, size: Double, bold: Boolean = false) =
        text(xCenter - PdfText.width(s, size, bold) / 2.0, y, s, size, bold)
}

/** Text measuring, wrapping and encoding for the standard Helvetica fonts (WinAnsi, Windows-1252). */
object PdfText {
    private val CP1252: Charset = Charset.forName("windows-1252")

    /** A few characters Windows-1252 lacks, written as their closest plain look-alike. */
    private val SUBSTITUTES = mapOf('−' to "-", '≈' to "~", '′' to "'", '″' to "\"", '≤' to "<=", '≥' to ">=",
        'Δ' to "d", '→' to "->", '←' to "<-", '\u00A0' to " ", '\t' to " ")

    fun clean(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            val sub = SUBSTITUTES[ch]
            if (sub != null) sb.append(sub) else if (ch < ' ') sb.append(' ') else sb.append(ch)
        }
        return sb.toString()
    }

    /** Windows-1252 bytes; anything it cannot hold becomes '?'. */
    fun encode(s: String): ByteArray {
        val enc = CP1252.newEncoder().onUnmappableCharacter(CodingErrorAction.REPLACE).onMalformedInput(CodingErrorAction.REPLACE)
            .replaceWith(byteArrayOf('?'.code.toByte()))
        val bb: ByteBuffer = enc.encode(CharBuffer.wrap(clean(s)))
        return ByteArray(bb.remaining()).also { bb.get(it) }
    }

    /** A PDF string literal: ( ) and \\ escaped, bytes above 126 as octal. */
    fun literal(s: String): String {
        val sb = StringBuilder("(")
        for (b in encode(s)) {
            val c = b.toInt() and 0xFF
            when {
                c == '('.code || c == ')'.code || c == '\\'.code -> sb.append('\\').append(c.toChar())
                c in 32..126 -> sb.append(c.toChar())
                else -> sb.append('\\').append(String.format(Locale.ROOT, "%03o", c))
            }
        }
        return sb.append(')').toString()
    }

    fun width(s: String, size: Double, bold: Boolean = false): Double {
        val t = if (bold) BOLD else REGULAR
        var units = 0
        for (b in encode(s)) { val c = b.toInt() and 0xFF; if (c >= 32) units += t[c - 32] }
        return units * size / 1000.0
    }

    /** Shortens [s] with "..." so it fits [maxWidth]. */
    fun fit(s: String, size: Double, maxWidth: Double, bold: Boolean = false): String {
        if (width(s, size, bold) <= maxWidth) return s
        var end = s.length
        while (end > 0 && width(s.substring(0, end).trimEnd() + "...", size, bold) > maxWidth) end--
        return if (end == 0) "" else s.substring(0, end).trimEnd() + "..."
    }

    /** Word wrap to [maxWidth]; keeps the text's own line breaks; breaks a single over-long word. At most [maxLines], the last ending "..." when cut. */
    fun wrap(s: String, size: Double, maxWidth: Double, bold: Boolean = false, maxLines: Int = Int.MAX_VALUE): List<String> {
        val out = ArrayList<String>()
        for (para in s.replace("\r\n", "\n").split('\n')) {
            var line = ""
            for (word0 in para.split(' ').filter { it.isNotEmpty() }) {
                var word = word0
                while (width(word, size, bold) > maxWidth) {        // break a long word
                    if (line.isNotEmpty()) { out += line; line = "" }
                    var k = word.length
                    while (k > 1 && width(word.substring(0, k), size, bold) > maxWidth) k--
                    out += word.substring(0, k); word = word.substring(k)
                }
                val trial = if (line.isEmpty()) word else "$line $word"
                if (width(trial, size, bold) <= maxWidth) line = trial else { out += line; line = word }
            }
            out += line
        }
        while (out.size > 1 && out.last().isEmpty()) out.removeAt(out.size - 1)
        if (out.size <= maxLines) return out
        val keep = out.subList(0, maxLines).toMutableList()
        keep[maxLines - 1] = fit(keep[maxLines - 1].trimEnd() + "...", size, maxWidth, bold)
        return keep
    }

    // Advance widths (1/1000 em) for Windows-1252 codes 32..255, from the Adobe core font metrics.
    private val REGULAR = intArrayOf(
        278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556,
        1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556,
        333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
        556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584, 761,
        556, 0, 222, 556, 333, 1000, 556, 556, 333, 1000, 667, 333, 1000, 0, 611, 0,
        0, 222, 222, 333, 333, 350, 556, 1000, 333, 1000, 500, 333, 944, 0, 500, 667,
        278, 333, 556, 556, 556, 556, 260, 556, 333, 737, 370, 556, 584, 333, 737, 333,
        400, 584, 333, 333, 333, 556, 537, 278, 333, 333, 365, 556, 834, 834, 834, 611,
        667, 667, 667, 667, 667, 667, 1000, 722, 667, 667, 667, 667, 278, 278, 278, 278,
        722, 722, 778, 778, 778, 778, 778, 584, 778, 722, 722, 722, 722, 667, 667, 611,
        556, 556, 556, 556, 556, 556, 889, 500, 556, 556, 556, 556, 278, 278, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 584, 611, 556, 556, 556, 556, 500, 556, 500,
    )
    private val BOLD = intArrayOf(
        278, 333, 474, 556, 556, 889, 722, 238, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 333, 333, 584, 584, 584, 611,
        975, 722, 722, 722, 722, 667, 611, 778, 722, 278, 556, 722, 611, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 333, 278, 333, 584, 556,
        333, 556, 611, 556, 611, 556, 333, 611, 611, 278, 278, 556, 278, 889, 611, 611,
        611, 611, 389, 556, 333, 611, 556, 778, 556, 556, 500, 389, 280, 389, 584, 761,
        556, 0, 278, 556, 500, 1000, 556, 556, 333, 1000, 667, 333, 1000, 0, 611, 0,
        0, 278, 278, 500, 500, 350, 556, 1000, 333, 1000, 556, 333, 944, 0, 500, 667,
        278, 333, 556, 556, 556, 556, 280, 556, 333, 737, 370, 556, 584, 333, 737, 333,
        400, 584, 333, 333, 333, 611, 556, 278, 333, 333, 365, 556, 834, 834, 834, 611,
        722, 722, 722, 722, 722, 722, 1000, 722, 667, 667, 667, 667, 278, 278, 278, 278,
        722, 722, 778, 778, 778, 778, 778, 584, 778, 722, 722, 722, 722, 667, 667, 611,
        556, 556, 556, 556, 556, 556, 889, 556, 556, 556, 556, 556, 278, 278, 278, 278,
        611, 611, 611, 611, 611, 611, 611, 584, 611, 611, 611, 611, 611, 556, 611, 556,
    )

}

/** Reads the size and colour channels from a JPEG's frame header. */
object Jpeg {
    data class Info(val width: Int, val height: Int, val components: Int, val progressive: Boolean)

    fun info(b: ByteArray): Info? {
        if (b.size < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
        var i = 2
        while (i + 3 < b.size) {
            if ((b[i].toInt() and 0xFF) != 0xFF) { i++; continue }
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xFF) { i++; continue }
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) { i += 2; continue }
            if (marker == 0xD9 || marker == 0xDA) return null
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (i + 9 >= b.size) return null
                val h = ((b[i + 5].toInt() and 0xFF) shl 8) or (b[i + 6].toInt() and 0xFF)
                val w = ((b[i + 7].toInt() and 0xFF) shl 8) or (b[i + 8].toInt() and 0xFF)
                val comps = b[i + 9].toInt() and 0xFF
                return if (w > 0 && h > 0 && comps in listOf(1, 3, 4)) Info(w, h, comps, marker == 0xC2) else null
            }
            i += 2 + len
        }
        return null
    }
}
