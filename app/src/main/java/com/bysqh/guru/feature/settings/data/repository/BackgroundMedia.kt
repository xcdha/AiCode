package com.bysqh.guru.feature.settings.data.repository

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.CRC32

/** Path classification is for rendering; imports are classified from bytes, never from a URI/MIME. */
internal enum class BackgroundMediaKind {
    IMAGE, GIF, MP4, ANIMATED_WEBP,

    /**
     * 动态照片（JPEG 里内嵌视频）抽出的视频。播放方式与 [MP4] 完全相同，
     * 单独成一个枚举值只为了在设置页显示正确的来源类型，而不是把用户选的
     * 一张照片说成「MP4 视频」。
     */
    MOTION_PHOTO;

    companion object {
        /** 动态照片视频的独立后缀（数据仍是标准 MP4，MediaPlayer 可直接播）。 */
        const val MOTION_PHOTO_SUFFIX = ".motion.mp4"

        /**
         * 导入时用于落盘的完整后缀，统一带前导点。
         * [BackgroundMediaSlice.extension] 存不带点的扩展名，两者只在这里换算，
         * 避免调用方各自拼 "." 造成 `.motion.mp4` 变成 `..motion.mp4`。
         */
        fun fileSuffixFor(slice: BackgroundMediaSlice): String =
            if (slice.kind == MOTION_PHOTO) MOTION_PHOTO_SUFFIX else "." + slice.extension

        /** 按导入时保存的文件名判断类型；不看 MIME，也不依赖原文件的扩展名。 */
        fun fromPath(path: String?): BackgroundMediaKind {
            val name = path?.substringBefore('?')?.substringBefore('#')?.lowercase(Locale.ROOT) ?: return IMAGE
            // 动态照片要先于普通 mp4 判断，否则会被 .mp4 规则吞掉。
            if (name.endsWith(MOTION_PHOTO_SUFFIX)) return MOTION_PHOTO
            return when (name.substringAfterLast('.', "")) {
                "gif" -> GIF
                "mp4" -> MP4
                // The drawable also handles a static WebP; no second persisted type field is needed.
                "webp" -> ANIMATED_WEBP
                else -> IMAGE
            }
        }
    }
}

internal data class BackgroundMediaSlice(
    val kind: BackgroundMediaKind,
    val extension: String,
    val offset: Long,
    val length: Long
)

/** Bounded container validation, not a codec decoder. No Android classes or whole-file allocations. */
internal object BackgroundMedia {
    const val MAX_BYTES = 512L * 1024 * 1024
    internal const val MOTION_SCAN_BYTES = 1024 * 1024
    private const val MAX_XMP_BYTES = 256 * 1024
    private const val MAX_STRUCTURES = 100_000
    private const val MAX_MP4_BOXES = 16_384
    private const val MAX_MOTION_CANDIDATES = 32
    /** 两个 JPEG 段之间允许跳过的填充字节上限。 */
    private const val MAX_MARKER_FILL = 4096
    private const val MAX_SAMPLES = 1_000_000
    private const val MAX_CHUNKS = 262_144
    private const val MAX_SAMPLE_RUNS = 16_384
    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private val offsetAttribute = Regex("""(?:[\w.-]+:)?(?:MicroVideoOffset|MotionPhotoOffset)\s*=\s*["']\s*([0-9]{1,20})\s*["']""")
    private val offsetElement = Regex("""<(?:[\w.-]+:)?(?:MicroVideoOffset|MotionPhotoOffset)>\s*([0-9]{1,20})\s*</""")
    private val itemTag = Regex("""<[^<>]{1,2048}>""")
    private val motionSemantic = Regex("""(?:[\w.-]+:)?Semantic\s*=\s*["'](?:MotionPhoto|MicroVideo)["']""")
    private val itemLength = Regex("""(?:[\w.-]+:)?Length\s*=\s*["']([0-9]{1,20})["']""")
    private val videoBrands = setOf("isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso7", "iso8", "iso9", "mp41", "mp42", "avc1", "M4V ", "MSNV", "dash")
    private val videoCodecs = setOf("avc1", "avc3", "hvc1", "hev1", "mp4v", "av01", "vp08", "vp09", "s263")

    @Throws(IOException::class)
    fun inspect(file: File, checkCancelled: () -> Unit = {}): BackgroundMediaSlice {
        val length = file.length()
        requireMedia(length > 0, "背景文件为空")
        requireMedia(length <= MAX_BYTES, "背景文件超过 512 MiB 上限")
        RandomAccessFile(file, "r").use { source ->
            val r = Reader(source, checkCancelled)
            val prefix = r.bytes(minOf(12L, length).toInt())
            return when {
                prefix.startsWith(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> {
                    validatePng(r)
                    BackgroundMediaSlice(BackgroundMediaKind.IMAGE, "png", 0, length)
                }
                prefix.startsWith(0xff, 0xd8) -> inspectJpeg(r)
                prefix.ascii(0, minOf(6, prefix.size)) in setOf("GIF87a", "GIF89a") -> {
                    validateGif(r)
                    BackgroundMediaSlice(BackgroundMediaKind.GIF, "gif", 0, length)
                }
                prefix.size == 12 && prefix.ascii(0, 4) == "RIFF" && prefix.ascii(8, 4) == "WEBP" -> {
                    validateWebp(r)
                    BackgroundMediaSlice(BackgroundMediaKind.ANIMATED_WEBP, "webp", 0, length)
                }
                prefix.size >= 8 && prefix.ascii(4, 4) == "ftyp" -> {
                    validateMp4(r, 0, length)
                    BackgroundMediaSlice(BackgroundMediaKind.MP4, "mp4", 0, length)
                }
                else -> throw IOException("不支持或损坏的背景文件；支持 PNG、JPEG、GIF、WebP、MP4")
            }
        }
    }

    private fun validatePng(r: Reader) {
        r.position = 8
        var header = false
        var data = false
        var chunks = 0
        val buffer = ByteArray(64 * 1024)
        while (r.position < r.length) {
            requireMedia(++chunks <= MAX_STRUCTURES, "PNG 区块数量过多")
            val size = r.u32()
            val typeBytes = r.bytes(4)
            val type = typeBytes.ascii(0, 4)
            requireMedia(size <= r.length - r.position - 4, "PNG 区块被截断")
            requireMedia(header || type == "IHDR", "PNG 缺少 IHDR")
            val crc = CRC32().apply { update(typeBytes) }
            if (type == "IHDR") {
                requireMedia(!header && size == 13L, "PNG IHDR 无效")
                val bytes = r.bytes(13)
                crc.update(bytes)
                requireMedia(bytes.be32(0) in 1..0x7fffffffL && bytes.be32(4) in 1..0x7fffffffL, "PNG 尺寸无效")
                val depth = bytes[8].toInt() and 0xff
                val color = bytes[9].toInt() and 0xff
                val depths = when (color) {
                    0 -> setOf(1, 2, 4, 8, 16)
                    2, 4, 6 -> setOf(8, 16)
                    3 -> setOf(1, 2, 4, 8)
                    else -> emptySet()
                }
                requireMedia(depth in depths && bytes[10] == 0.toByte() && bytes[11] == 0.toByte() && bytes[12].toInt() in 0..1, "PNG 头无效")
                header = true
            } else {
                var remaining = size
                while (remaining > 0) {
                    val count = minOf(remaining, buffer.size.toLong()).toInt()
                    r.readInto(buffer, count)
                    crc.update(buffer, 0, count)
                    remaining -= count
                }
                if (type == "IDAT" && size > 0) data = true
            }
            requireMedia(r.u32() == crc.value, "PNG CRC 校验失败")
            if (type == "IEND") {
                requireMedia(size == 0L && data && r.position == r.length, "PNG 结束标记无效")
                return
            }
        }
        throw IOException("PNG 缺少结束标记")
    }

    private fun validateGif(r: Reader) {
        r.position = 6
        requireMedia(r.le16() > 0 && r.le16() > 0, "GIF 尺寸无效")
        val flags = r.u8()
        r.skip(2)
        if (flags and 0x80 != 0) r.skip((3 shl ((flags and 7) + 1)).toLong())
        var frames = 0
        var blocks = 0
        while (r.position < r.length) {
            requireMedia(++blocks <= MAX_STRUCTURES, "GIF 区块数量过多")
            when (r.u8()) {
                0x3b -> {
                    requireMedia(frames > 0 && r.position == r.length, "GIF 结束标记无效")
                    return
                }
                0x21 -> {
                    r.u8()
                    gifSubBlocks(r)
                }
                0x2c -> {
                    r.skip(4)
                    requireMedia(r.le16() > 0 && r.le16() > 0, "GIF 帧尺寸无效")
                    val imageFlags = r.u8()
                    if (imageFlags and 0x80 != 0) r.skip((3 shl ((imageFlags and 7) + 1)).toLong())
                    requireMedia(r.u8() in 2..8, "GIF LZW 头无效")
                    requireMedia(gifSubBlocks(r) > 0, "GIF 帧数据为空")
                    frames++
                }
                else -> throw IOException("GIF 区块无效")
            }
        }
        throw IOException("GIF 被截断")
    }

    private fun gifSubBlocks(r: Reader): Long {
        var total = 0L
        repeat(MAX_STRUCTURES) {
            val size = r.u8()
            if (size == 0) return total
            r.skip(size.toLong())
            total += size
        }
        throw IOException("GIF 子区块数量过多")
    }

    private fun validateWebp(r: Reader) {
        r.position = 4
        requireMedia(r.le32() + 8 == r.length, "WebP RIFF 长度无效或被截断")
        r.position = 12
        var animated = false
        var animationHeader = false
        var extended = false
        var images = 0
        var frames = 0
        var chunks = 0
        while (r.position < r.length) {
            requireMedia(++chunks <= MAX_STRUCTURES, "WebP 区块数量过多")
            val type = r.type()
            val size = r.le32()
            val payload = r.position
            val end = payload + size
            requireMedia(end + (size and 1) <= r.length, "WebP 区块被截断")
            when (type) {
                "VP8X" -> {
                    requireMedia(!extended && chunks == 1 && size == 10L, "WebP VP8X 无效")
                    val flags = r.u8()
                    requireMedia(flags and 0xc1 == 0 && r.u8() == 0 && r.u8() == 0 && r.u8() == 0, "WebP VP8X 保留位无效")
                    animated = flags and 2 != 0
                    extended = true
                }
                "VP8 ", "VP8L" -> {
                    validateWebpImage(r, type, payload, size)
                    images++
                }
                "ANIM" -> {
                    requireMedia(animated && !animationHeader && frames == 0 && size == 6L, "WebP ANIM 无效")
                    animationHeader = true
                }
                "ANMF" -> {
                    requireMedia(animated && animationHeader && size >= 16, "WebP ANMF 无效")
                    r.position = payload + 15
                    requireMedia(r.u8() and 0xfc == 0, "WebP 帧保留位无效")
                    var frameImages = 0
                    while (r.position < end) {
                        requireMedia(++chunks <= MAX_STRUCTURES, "WebP 帧区块数量过多")
                        val childType = r.type()
                        val childSize = r.le32()
                        val childPayload = r.position
                        requireMedia(childPayload + childSize + (childSize and 1) <= end, "WebP 帧被截断")
                        if (childType == "VP8 " || childType == "VP8L") {
                            validateWebpImage(r, childType, childPayload, childSize)
                            frameImages++
                        }
                        r.position = childPayload + childSize + (childSize and 1)
                    }
                    requireMedia(frameImages == 1, "WebP 帧缺少图像数据")
                    frames++
                }
            }
            r.position = end + (size and 1)
        }
        requireMedia(if (animated) frames > 0 && images == 0 else images == 1 && frames == 0, "WebP 缺少图像数据")
    }

    private fun validateWebpImage(r: Reader, type: String, payload: Long, size: Long) {
        r.position = payload
        if (type == "VP8L") {
            requireMedia(size >= 5 && r.u8() == 0x2f, "WebP VP8L 头无效")
            r.skip(3)
            requireMedia(r.u8() and 0xe0 == 0, "WebP VP8L 版本无效")
        } else {
            requireMedia(size >= 10 && r.u8() and 1 == 0, "WebP VP8 关键帧无效")
            r.skip(2)
            requireMedia(r.u8() == 0x9d && r.u8() == 1 && r.u8() == 0x2a, "WebP VP8 签名无效")
            requireMedia((r.le16() and 0x3fff) > 0 && (r.le16() and 0x3fff) > 0, "WebP VP8 尺寸无效")
        }
    }

    private fun inspectJpeg(r: Reader): BackgroundMediaSlice {
        r.position = 2
        var frame = false
        var scan = false
        var markers = 0
        var pending: Int? = null
        var xmpBytes = 0
        val offsets = mutableListOf<Long>()
        while (pending != null || r.position < r.length) {
            requireMedia(++markers <= MAX_STRUCTURES, "JPEG 标记数量过多")
            val marker = pending ?: jpegMarker(r)
            pending = null
            if (marker == 0xd9) {
                requireMedia(frame && scan, "JPEG 缺少帧或扫描数据")
                val imageEnd = r.position
                val video = motionVideo(r, imageEnd, offsets)
                return video ?: BackgroundMediaSlice(BackgroundMediaKind.IMAGE, "jpg", 0, imageEnd)
            }
            requireMedia(marker !in 0xd0..0xd8 && marker != 0x01 && marker != 0x00, "JPEG 标记顺序无效")
            val size = r.u16()
            requireMedia(size >= 2, "JPEG 段长度无效")
            val payload = r.position
            val end = payload + size - 2
            requireMedia(end <= r.length, "JPEG 段被截断")
            when {
                marker in setOf(0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf) -> {
                    requireMedia(size >= 11, "JPEG 帧头无效")
                    r.u8()
                    requireMedia(r.u16() > 0 && r.u16() > 0, "JPEG 尺寸无效")
                    val components = r.u8()
                    requireMedia(components > 0 && size == 8 + 3 * components, "JPEG 分量头无效")
                    frame = true
                }
                marker == 0xe1 && xmpBytes + size - 2 <= MAX_XMP_BYTES -> {
                    val bytes = r.bytes(size - 2)
                    xmpBytes += bytes.size
                    if (bytes.size >= XMP_HEADER.length && bytes.ascii(0, XMP_HEADER.length) == XMP_HEADER) {
                        val xmp = String(bytes, Charsets.ISO_8859_1)
                        sequenceOf(offsetAttribute, offsetElement).forEach { pattern ->
                            pattern.findAll(xmp).take(MAX_MOTION_CANDIDATES).forEach {
                                it.groupValues[1].toLongOrNull()?.let(offsets::add)
                            }
                        }
                        itemTag.findAll(xmp).filter { motionSemantic.containsMatchIn(it.value) }
                            .take(MAX_MOTION_CANDIDATES).forEach { tag ->
                                itemLength.find(tag.value)?.groupValues?.get(1)?.toLongOrNull()?.let(offsets::add)
                            }
                    }
                }
                marker == 0xda -> {
                    requireMedia(frame && size >= 8, "JPEG 扫描头无效")
                    r.position = end
                    var entropyBytes = 0L
                    while (true) {
                        val value = r.u8()
                        if (value != 0xff) {
                            entropyBytes++
                            continue
                        }
                        var next = r.u8()
                        while (next == 0xff) next = r.u8()
                        if (next == 0 || next in 0xd0..0xd7) {
                            entropyBytes++
                        } else {
                            requireMedia(entropyBytes > 0, "JPEG 扫描数据为空")
                            pending = next
                            break
                        }
                    }
                    scan = true
                }
            }
            if (pending == null) r.position = end
        }
        throw IOException("JPEG 被截断或缺少 EOI")
    }

    /**
     * 段间标记；容忍段之间的填充字节。
     *
     * 严格 JPEG 在每段之后紧跟 0xFF，但真实相机、编辑器与部分编码器会写入少量填充字节
     * （常见 0x00/0xFF/空格）。libjpeg 会跳过它们，这里同样跳过有限长度，
     * 否则一张能正常显示的照片会被判为损坏。扫描数据内部的 0xFF 依旧按既有规则处理，
     * 不受此放宽影响。
     */
    private fun jpegMarker(r: Reader): Int {
        var skipped = 0
        while (r.u8() != 0xff) {
            requireMedia(++skipped <= MAX_MARKER_FILL, "JPEG 标记无效")
        }
        var marker = r.u8()
        while (marker == 0xff) {
            requireMedia(++skipped <= MAX_MARKER_FILL, "JPEG 标记无效")
            marker = r.u8()
        }
        return marker
    }

    private fun motionVideo(r: Reader, imageEnd: Long, offsets: List<Long>): BackgroundMediaSlice? {
        if (r.length - imageEnd < 24) return null
        val tried = mutableSetOf<Long>()
        fun candidate(start: Long): BackgroundMediaSlice? {
            if (start < imageEnd || start > r.length - 24 || !tried.add(start)) return null
            if (tried.size > MAX_MOTION_CANDIDATES) return null
            return try {
                validateMp4(r, start, r.length)
                BackgroundMediaSlice(
                    BackgroundMediaKind.MOTION_PHOTO,
                    BackgroundMediaKind.MOTION_PHOTO_SUFFIX,
                    start,
                    r.length - start
                )
            } catch (_: IOException) {
                // Invalid metadata or a damaged movie must not discard the valid still photo.
                null
            }
        }
        offsets.distinct().take(MAX_MOTION_CANDIDATES / 2).forEach { offset ->
            if (offset in 24..(r.length - imageEnd)) candidate(r.length - offset)?.let { return it }
        }
        r.position = imageEnd
        val bytes = r.bytes(minOf(r.length - imageEnd, MOTION_SCAN_BYTES.toLong()).toInt())
        for (index in 4 until bytes.size - 3) {
            if (index and 0xfff == 0) r.checkCancelled()
            if (bytes[index] == 'f'.code.toByte() && bytes[index + 1] == 't'.code.toByte() &&
                bytes[index + 2] == 'y'.code.toByte() && bytes[index + 3] == 'p'.code.toByte()
            ) {
                candidate(imageEnd + index - 4)?.let { return it }
                if (tried.size >= MAX_MOTION_CANDIDATES) break
            }
        }
        return null
    }

    private data class Box(val type: String, val payload: Long, val end: Long) {
        val size: Long get() = end - payload
    }
    private class BoxBudget(var remaining: Int = MAX_MP4_BOXES)
    private data class SampleRun(val firstChunk: Int, val samples: Int)

    private fun boxes(r: Reader, start: Long, end: Long, budget: BoxBudget): List<Box> {
        val result = mutableListOf<Box>()
        var position = start
        while (position < end) {
            r.checkCancelled()
            requireMedia(--budget.remaining >= 0 && end - position >= 8, "MP4 区块数量过多或头被截断")
            r.position = position
            val shortSize = r.u32()
            val type = r.type()
            val size = when (shortSize) {
                1L -> r.u64()
                0L -> {
                    requireMedia(type == "mdat", "MP4 开放长度区块无效")
                    end - position
                }
                else -> shortSize
            }
            val payload = r.position
            requireMedia(size >= payload - position && size <= end - position, "MP4 区块长度无效或视频被截断")
            position += size
            result += Box(type, payload, position)
        }
        return result
    }

    private fun List<Box>.singleBox(type: String): Box {
        val matches = filter { it.type == type }
        requireMedia(matches.size == 1, "MP4 缺少或重复 $type")
        return matches.single()
    }

    private fun validateMp4(r: Reader, start: Long, end: Long) {
        val budget = BoxBudget()
        val top = boxes(r, start, end, budget)
        val ftyp = top.singleBox("ftyp")
        requireMedia(top.first() == ftyp && ftyp.size in 8..1016 && ftyp.size % 4 == 0L, "MP4 ftyp 无效")
        r.position = ftyp.payload
        var supported = r.type() in videoBrands
        r.skip(4)
        while (r.position < ftyp.end) supported = (r.type() in videoBrands) || supported
        requireMedia(supported, "不是受支持的 MP4 视频品牌")
        requireMedia(top.none { it.type == "moof" }, "背景视频需使用带完整样本索引的 MP4，不支持分片 MP4")
        val media = top.filter { it.type == "mdat" && it.size > 0 }
        requireMedia(media.isNotEmpty(), "MP4 缺少视频数据")
        val moov = top.singleBox("moov")
        val movie = boxes(r, moov.payload, moov.end, budget)
        val mvhd = movie.singleBox("mvhd")
        validateMediaHeader(r, mvhd, movie = true)
        val tracks = movie.filter { it.type == "trak" }
        requireMedia(tracks.size in 1..64, "MP4 轨道数量无效")
        var video = false
        for (track in tracks) {
            val children = boxes(r, track.payload, track.end, budget)
            val mdia = children.singleBox("mdia")
            val content = boxes(r, mdia.payload, mdia.end, budget)
            val handler = content.singleBox("hdlr")
            requireMedia(handler.size >= 24, "MP4 hdlr 被截断")
            r.position = handler.payload + 8
            if (r.type() != "vide") continue
            validateMediaHeader(r, content.singleBox("mdhd"), movie = false)
            val minf = content.singleBox("minf")
            val stbl = boxes(r, minf.payload, minf.end, budget).singleBox("stbl")
            validateSamples(r, boxes(r, stbl.payload, stbl.end, budget), media, start, budget)
            video = true
        }
        requireMedia(video, "MP4 缺少非空视频轨道")
    }

    private fun validateMediaHeader(r: Reader, box: Box, movie: Boolean) {
        r.position = box.payload
        val version = r.u8()
        requireMedia(version in 0..1, "MP4 时间头版本无效")
        val minimum = if (movie) { if (version == 1) 112 else 100 } else { if (version == 1) 36 else 24 }
        requireMedia(box.size >= minimum, "MP4 时间头被截断")
        r.position = box.payload + (if (version == 1) 20 else 12)
        requireMedia(r.u32() > 0, "MP4 时间基准无效")
        val duration = if (version == 1) r.u64() else r.u32()
        requireMedia(duration > 0, "MP4 视频时长为空")
    }

    private fun validateSamples(r: Reader, table: List<Box>, media: List<Box>, base: Long, budget: BoxBudget) {
        val stsd = table.singleBox("stsd")
        requireMedia(stsd.size >= 8, "MP4 stsd 被截断")
        r.position = stsd.payload + 4
        val descriptions = r.u32()
        requireMedia(descriptions in 1..64, "MP4 视频描述数量无效")
        val entries = boxes(r, r.position, stsd.end, budget)
        requireMedia(entries.size.toLong() == descriptions, "MP4 视频描述数量不匹配")
        for (entry in entries) {
            requireMedia(entry.type in videoCodecs && entry.size >= 78, "MP4 视频编码或样本描述无效")
            r.position = entry.payload + 24
            requireMedia(r.u16() > 0 && r.u16() > 0, "MP4 视频尺寸无效")
            val config = boxes(r, entry.payload + 78, entry.end, budget)
            val configType = when (entry.type) {
                "avc1", "avc3" -> "avcC"
                "hvc1", "hev1" -> "hvcC"
                "mp4v" -> "esds"
                "av01" -> "av1C"
                "vp08", "vp09" -> "vpcC"
                else -> "d263"
            }
            val codec = config.singleBox(configType)
            val minimum = when (configType) { "hvcC" -> 23; "vpcC" -> 12; "avcC", "d263" -> 7; else -> 4 }
            requireMedia(codec.size >= minimum, "MP4 编码配置被截断")
        }
        val stsz = table.singleBox("stsz")
        requireMedia(stsz.size >= 12, "MP4 stsz 被截断")
        r.position = stsz.payload + 4
        val fixedSize = r.u32()
        val count = r.u32()
        val sizesStart = r.position
        requireMedia(count in 1..MAX_SAMPLES.toLong(), "MP4 样本数量无效或过多")
        requireMedia(stsz.size == 12L + (if (fixedSize == 0L) count * 4 else 0), "MP4 样本长度表被截断")

        val stts = table.singleBox("stts")
        val times = tableCount(r, stts, 8, MAX_SAMPLE_RUNS)
        var timedSamples = 0L
        repeat(times) {
            val samples = r.u32()
            val delta = r.u32()
            requireMedia(samples > 0 && delta > 0, "MP4 时间样本无效")
            timedSamples += samples
        }
        requireMedia(timedSamples == count, "MP4 时间样本数量不匹配")

        val offsetBoxes = table.filter { it.type == "stco" || it.type == "co64" }
        requireMedia(offsetBoxes.size == 1, "MP4 缺少或重复块偏移表")
        val offsets = offsetBoxes.single()
        val wide = offsets.type == "co64"
        val chunkCount = tableCount(r, offsets, if (wide) 8 else 4, MAX_CHUNKS)
        val chunks = LongArray(chunkCount) { if (wide) r.u64() else r.u32() }
        val stsc = table.singleBox("stsc")
        val runCount = tableCount(r, stsc, 12, MAX_SAMPLE_RUNS)
        val runs = ArrayList<SampleRun>(runCount)
        repeat(runCount) {
            val first = r.u32()
            val samples = r.u32()
            val description = r.u32()
            requireMedia(first in 1..chunkCount.toLong() && samples in 1..count && description in 1..descriptions, "MP4 样本块映射无效")
            requireMedia(if (runs.isEmpty()) first == 1L else first > runs.last().firstChunk, "MP4 样本块顺序无效")
            runs += SampleRun(first.toInt(), samples.toInt())
        }
        var sample = 0L
        var runIndex = 0
        r.position = sizesStart
        chunks.forEachIndexed { index, offset ->
            r.checkCancelled()
            if (runIndex + 1 < runs.size && index + 1 >= runs[runIndex + 1].firstChunk) runIndex++
            val samples = runs[runIndex].samples
            requireMedia(sample + samples <= count, "MP4 样本块超出样本数量")
            var bytes = fixedSize * samples
            if (fixedSize == 0L) {
                bytes = 0
                repeat(samples) {
                    val size = r.u32()
                    requireMedia(size > 0, "MP4 视频样本为空")
                    bytes += size
                }
            }
            val absolute = base + offset
            // mdat ranges are in file order. Avoid chunks × mdat quadratic work on hostile input.
            var low = 0
            var high = media.lastIndex
            while (low <= high) {
                val middle = (low + high) ushr 1
                if (media[middle].payload <= absolute) low = middle + 1 else high = middle - 1
            }
            val data = media.getOrNull(high)
            requireMedia(bytes > 0 && data != null && absolute >= data.payload && absolute <= data.end && bytes <= data.end - absolute, "MP4 样本指向缺失或截断的视频数据")
            sample += samples
        }
        requireMedia(sample == count, "MP4 视频样本不完整")
    }

    private fun tableCount(r: Reader, box: Box, stride: Int, limit: Int): Int {
        requireMedia(box.size >= 8, "MP4 ${box.type} 表被截断")
        r.position = box.payload + 4
        val count = r.u32()
        requireMedia(count in 1..limit.toLong() && box.size == 8 + count * stride, "MP4 ${box.type} 数量过多或表被截断")
        return count.toInt()
    }

    private class Reader(private val file: RandomAccessFile, val checkCancelled: () -> Unit) {
        val length = file.length()
        var position = 0L
        private val buffer = ByteArray(64 * 1024)
        private var bufferStart = -1L
        private var buffered = 0

        fun u8(): Int {
            if (position < bufferStart || position >= bufferStart + buffered) {
                checkCancelled()
                requireMedia(position in 0 until length, "背景文件被截断")
                file.seek(position)
                bufferStart = position
                buffered = file.read(buffer)
                requireMedia(buffered > 0, "背景文件被截断")
            }
            return buffer[(position++ - bufferStart).toInt()].toInt() and 0xff
        }
        fun u16(): Int = (u8() shl 8) or u8()
        fun le16(): Int = u8() or (u8() shl 8)
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun le32(): Long = le16().toLong() or (le16().toLong() shl 16)
        fun u64(): Long {
            val high = u32()
            val low = u32()
            requireMedia(high <= 0x7fffffff, "MP4 64 位长度溢出")
            return (high shl 32) or low
        }
        fun type(): String = bytes(4).ascii(0, 4)
        fun skip(count: Long) {
            requireMedia(count >= 0 && count <= length - position, "背景文件被截断")
            position += count
        }
        fun bytes(count: Int): ByteArray = ByteArray(count).also { readInto(it, count) }
        fun readInto(target: ByteArray, count: Int) {
            requireMedia(count.toLong() <= length - position, "背景文件被截断")
            var copied = 0
            while (copied < count) {
                u8()
                position--
                val offset = (position - bufferStart).toInt()
                val size = minOf(count - copied, buffered - offset)
                buffer.copyInto(target, copied, offset, offset + size)
                copied += size
                position += size
            }
        }
    }

    private fun ByteArray.startsWith(vararg values: Int): Boolean =
        size >= values.size && values.indices.all { (this[it].toInt() and 0xff) == values[it] }
    private fun ByteArray.ascii(start: Int, count: Int): String = String(this, start, count, Charsets.ISO_8859_1)
    private fun ByteArray.be32(start: Int): Long = (0..3).fold(0L) { value, index -> (value shl 8) or (this[start + index].toLong() and 0xff) }
    private fun requireMedia(condition: Boolean, message: String) {
        if (!condition) throw IOException(message)
    }
}
