package com.bysqh.guru.feature.settings.data.repository

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32

/** Offline 2x2 images plus a deterministic indexed ISO-BMFF container (not a decoder oracle). */
internal object BackgroundMediaFixtures {
    val png: ByteArray get() = decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFklEQVR4nGMUjFjAwMDAxMDAwMDAAAAMBwENx40YzQAAAABJRU5ErkJggg==")
    val jpeg: ByteArray get() = decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDiqKKK+rPmz//Z")
    val gif: ByteArray get() = decode("R0lGODdhAgACAIEAABFYoAAAAAAAAAAAACwAAAAAAgACAAAIBgABCAQQEAA7")
    val animatedGif: ByteArray get() = decode("R0lGODlhAgACAIEAABFYoAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAgACAAAIBgABCAQQEAAh+QQBCgABACwAAAAAAgACAIHcPCgAAAAAAAAAAAAIBgABCAQQEAA7")
    val webp: ByteArray get() = decode("UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoCAAIAAUAmJaACdLoB+AADsAD+899n/nplEFm9fv/mCV+QbrkAAA==")
    val animatedWebp: ByteArray get() = decode("UklGRsIAAABXRUJQVlA4WAoAAAACAAAAAQAAAQAAQU5JTQYAAAAAAAAAAABBTk1GRgAAAAAAAAAAAAEAAAEAAGQAAAJWUDggLgAAADABAJ0BKgIAAgABQCYloAADcAD+899n//npn/sD/5I+Tn//zBP/f7/v95LgAABBTk1GSAAAAAAAAAAAAAEAAAEAAGQAAABWUDggMAAAADQBAJ0BKgIAAgAAACYloAADcAD+694v//lK/+N3+7Lgt//92T//7ZP//tk/+MAAAA==")

    fun pngWithAncillaryData(size: Int): ByteArray {
        val type = ascii("teSt")
        val payload = ByteArray(size) { it.toByte() }
        val crc = CRC32().apply { update(type); update(payload) }.value
        val chunk = ints(payload.size) + type + payload + ints(crc.toInt())
        val image = png
        return image.copyOfRange(0, 33) + chunk + image.copyOfRange(33, image.size)
    }

    fun withXmp(xml: String): ByteArray {
        val payload = "http://ns.adobe.com/xap/1.0/\u0000$xml".toByteArray(Charsets.ISO_8859_1)
        return jpeg.copyOfRange(0, 2) + bytes {
            writeByte(0xff)
            writeByte(0xe1)
            writeShort(payload.size + 2)
            write(payload)
        } + jpeg.copyOfRange(2, jpeg.size)
    }

    fun mp4(
        wideOffsets: Boolean = false,
        extendedMdat: Boolean = false,
        openMdat: Boolean = false,
        fastStart: Boolean = false,
        variableSamples: Boolean = false,
        offsetAdjustment: Int = 0,
        sampleSize: Int = 5,
        handler: String = "vide",
        timedSamples: Int = 1,
        brand: String = "isom"
    ): ByteArray {
        val ftyp = box("ftyp", ascii(brand) + ints(0, 0x69736f6d, 0x6d703432))
        val data = byteArrayOf(0, 0, 0, 1, 0x65)
        val mdat = when {
            extendedMdat -> ints(1) + ascii("mdat") + longs(16L + data.size) + data
            openMdat -> ints(0) + ascii("mdat") + data
            else -> box("mdat", data)
        }
        fun moov(offset: Long): ByteArray {
            val sampleEntry = ByteArray(78).apply {
                this[7] = 1 // data_reference_index
                this[25] = 2 // width
                this[27] = 2 // height
            }
            val avcc = byteArrayOf(1, 0x42, 0, 0x1e, 0xff.toByte(), 0xe1.toByte(), 0, 2, 0x67, 0x42, 1, 0, 1, 0x68)
            val stsd = box("stsd", ints(0, 1) + box("avc1", sampleEntry + box("avcC", avcc)))
            val stsz = box("stsz", if (variableSamples) ints(0, 0, 1, sampleSize) else ints(0, sampleSize, 1))
            val stts = box("stts", ints(0, 1, timedSamples, 1000))
            val stsc = box("stsc", ints(0, 1, 1, 1, 1))
            val stco = if (wideOffsets) box("co64", ints(0, 1) + longs(offset)) else box("stco", ints(0, 1, offset.toInt()))
            val stbl = box("stbl", stsd + stsz + stts + stsc + stco)
            val hdlr = box("hdlr", ints(0, 0) + ascii(handler) + ByteArray(12))
            val mdhd = box("mdhd", ints(0, 0, 0, 1000, 1000, 0))
            val mdia = box("mdia", mdhd + hdlr + box("minf", stbl))
            val mvhd = box("mvhd", ints(0, 0, 0, 1000, 1000) + ByteArray(80))
            return box("moov", mvhd + box("trak", mdia))
        }
        val headerSize = if (extendedMdat) 16 else 8
        val initialMovie = moov(0)
        val offset = ftyp.size + headerSize + (if (fastStart) initialMovie.size else 0) + offsetAdjustment
        val movie = moov(offset.toLong())
        return if (fastStart || openMdat) {
            // An open-ended mdat must be last; recompute its relative chunk offset.
            ftyp + moov((ftyp.size + movie.size + headerSize + offsetAdjustment).toLong()) + mdat
        } else ftyp + mdat + movie
    }

    fun box(type: String, payload: ByteArray): ByteArray = ints(8 + payload.size) + ascii(type) + payload
    fun ints(vararg values: Int): ByteArray = bytes { values.forEach { writeInt(it) } }
    fun longs(vararg values: Long): ByteArray = bytes { values.forEach { writeLong(it) } }
    fun ascii(value: String): ByteArray = value.toByteArray(Charsets.ISO_8859_1)
    private fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)
    private fun bytes(emit: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { output -> emit(output) }
    }.toByteArray()
}
