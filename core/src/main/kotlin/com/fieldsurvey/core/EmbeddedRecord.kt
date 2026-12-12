package com.fieldsurvey.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

sealed class EmbeddedRead {
    object None : EmbeddedRead()
    data class Found(val json: String) : EmbeddedRead()
    data class Damaged(val reason: String) : EmbeddedRead()
}

/**
 * The capture record carried inside the JPEG itself, so one file is enough to bring a photo back into the app.
 *
 * Stored in our own APP9 segments placed after the leading APP0/APP1 (EXIF, XMP), so the picture data is never touched
 * and removing the segments restores the original bytes exactly. Each segment holds
 * `"FieldSurveyRecord\0" | version | part index | part count | CRC32 of the whole record | part bytes`.
 */
object EmbeddedRecord {
    private val ID = "FieldSurveyRecord\u0000".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val MARKER = 0xE9
    private const val HEADER = 1 + 2 + 2 + 4
    private val PART_MAX = 0xFFFF - 2 - ID.size - HEADER
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** Copies [input] to [out] with [record] embedded (replacing any older one), or with none if [record] is null. */
    fun write(input: InputStream, out: OutputStream, record: ByteArray?) {
        val src = DataInputStream(input)
        if (src.read() != 0xFF || src.read() != 0xD8) throw IOException("Not a JPEG file")
        require(record == null || record.size <= MAX_BYTES) { "Record too large to embed" }
        out.write(0xFF); out.write(0xD8)
        var pending = record
        fun insert() { pending?.let { writeParts(out, it) }; pending = null }
        while (true) {
            var b = src.read()
            if (b != 0xFF) { insert(); if (b >= 0) out.write(b); break }
            var fill = 0
            b = src.read()
            while (b == 0xFF) { fill++; b = src.read() }
            val hasLength = b >= 0 && b != 0xD9 && b != 0xDA && b != 0x01 && b !in 0xD0..0xD7
            if (!hasLength) {
                insert(); repeat(fill + 1) { out.write(0xFF) }; if (b >= 0) out.write(b); break
            }
            val len = src.readUnsignedShort()
            if (len < 2) throw IOException("Damaged JPEG header")
            val data = ByteArray(len - 2).also { src.readFully(it) }
            if (b == MARKER && isOurs(data)) continue
            if (b != 0xE0 && b != 0xE1) insert()
            repeat(fill + 1) { out.write(0xFF) }
            out.write(b); out.write(len shr 8); out.write(len and 0xFF); out.write(data)
        }
        src.copyTo(out)
    }

    /** Reads only the header segments, so it is quick even for a very large photo. */
    fun read(input: InputStream): EmbeddedRead {
        val src = DataInputStream(input)
        val parts = HashMap<Int, ByteArray>()
        var count = 0
        var crc = 0L
        var seen = false
        var total = 0L
        try {
            if (src.read() != 0xFF || src.read() != 0xD8) return EmbeddedRead.None
            while (true) {
                if (src.read() != 0xFF) break
                var b = src.read()
                while (b == 0xFF) b = src.read()
                if (b < 0 || b == 0xD9 || b == 0xDA) break
                if (b == 0x01 || b in 0xD0..0xD7) continue
                val len = src.readUnsignedShort()
                if (len < 2) break
                val data = ByteArray(len - 2).also { src.readFully(it) }
                if (b != MARKER || !isOurs(data)) continue
                seen = true
                total += data.size
                if (total > MAX_BYTES + 64 * 1024) return EmbeddedRead.Damaged("the survey data is too large")
                val h = ByteBuffer.wrap(data, ID.size, HEADER)
                if (h.get().toInt() != VERSION) return EmbeddedRead.Damaged("written by a newer version of the app")
                val index = h.short.toInt() and 0xFFFF
                count = h.short.toInt() and 0xFFFF
                crc = h.int.toLong() and 0xFFFFFFFFL
                parts[index] = data.copyOfRange(ID.size + HEADER, data.size)
            }
        } catch (e: IOException) {
            return if (seen) EmbeddedRead.Damaged("the file is cut short") else EmbeddedRead.None
        }
        if (!seen) return EmbeddedRead.None
        if (parts.size != count || (0 until count).any { it !in parts }) return EmbeddedRead.Damaged("part of the survey data is missing")
        val all = ByteArrayOutputStream().apply { for (i in 0 until count) write(parts.getValue(i)) }.toByteArray()
        if (crc32(all) != crc) return EmbeddedRead.Damaged("the survey data was altered")
        return EmbeddedRead.Found(all.toString(Charsets.UTF_8))
    }

    private fun isOurs(data: ByteArray) = data.size >= ID.size + HEADER && ID.indices.all { data[it] == ID[it] }

    private fun crc32(b: ByteArray) = CRC32().apply { update(b) }.value

    private fun writeParts(out: OutputStream, record: ByteArray) {
        val count = maxOf(1, (record.size + PART_MAX - 1) / PART_MAX)
        val crc = crc32(record)
        for (i in 0 until count) {
            val part = record.copyOfRange(i * PART_MAX, minOf(record.size, (i + 1) * PART_MAX))
            val len = 2 + ID.size + HEADER + part.size
            out.write(0xFF); out.write(MARKER); out.write(len shr 8); out.write(len and 0xFF)
            out.write(ID)
            out.write(ByteBuffer.allocate(HEADER).put(VERSION.toByte()).putShort(i.toShort()).putShort(count.toShort()).putInt(crc.toInt()).array())
            out.write(part)
        }
    }
}
