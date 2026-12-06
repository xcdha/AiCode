package com.bysqh.guru.feature.settings.data.repository

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackgroundMediaTest {
    @get:Rule val temporary = TemporaryFolder()
    private val f = BackgroundMediaFixtures

    @Test
    fun pathClassificationIsNullSafeCaseInsensitiveAndKeepsStaticWebpDrawableCompatible() {
        val cases = mapOf(
            null to BackgroundMediaKind.IMAGE,
            "" to BackgroundMediaKind.IMAGE,
            "/private/bg.png" to BackgroundMediaKind.IMAGE,
            "/private/bg.JpEg" to BackgroundMediaKind.IMAGE,
            "/private/bg.GIF" to BackgroundMediaKind.GIF,
            "/private/bg.MP4?ignored=1#fragment" to BackgroundMediaKind.MP4,
            "/private/bg.WeBp" to BackgroundMediaKind.ANIMATED_WEBP,
            "/private/not.gif/background" to BackgroundMediaKind.IMAGE,
            "/private/bg.mp4.bak" to BackgroundMediaKind.IMAGE,
            "/private/bg_1.motion.mp4" to BackgroundMediaKind.MOTION_PHOTO,
            "/private/BG_2.MOTION.MP4?x=1" to BackgroundMediaKind.MOTION_PHOTO
        )
        cases.forEach { (path, expected) -> assertEquals(path, expected, BackgroundMediaKind.fromPath(path)) }
    }

    @Test
    fun recognizesRealImageBytesEvenWithAnIncorrectExtension() {
        for ((bytes, extension, kind) in listOf(
            Triple(f.png, "png", BackgroundMediaKind.IMAGE),
            Triple(f.jpeg, "jpg", BackgroundMediaKind.IMAGE),
            Triple(f.gif, "gif", BackgroundMediaKind.GIF),
            Triple(f.animatedGif, "gif", BackgroundMediaKind.GIF),
            Triple(f.webp, "webp", BackgroundMediaKind.ANIMATED_WEBP),
            Triple(f.animatedWebp, "webp", BackgroundMediaKind.ANIMATED_WEBP)
        )) {
            val slice = inspect(bytes)
            assertEquals(extension, slice.extension)
            assertEquals(kind, slice.kind)
            assertEquals(0L, slice.offset)
            assertEquals(bytes.size.toLong(), slice.length)
        }
    }

    @Test
    fun rejectsEmptyTextAndSignatureOnlyFilesRegardlessOfExtension() {
        val fake = listOf(
            byteArrayOf(),
            f.ascii("actually text renamed to wallpaper.mp4"),
            f.png.copyOf(8), f.jpeg.copyOf(2), f.gif.copyOf(6), f.webp.copyOf(12),
            f.box("ftyp", f.ascii("isom") + f.ints(0))
        )
        fake.forEach { assertThrows(IOException::class.java) { inspect(it) } }
    }

    @Test
    fun rejectsTruncatedImagesAndPngCrcCorruption() {
        listOf(f.png, f.jpeg, f.gif, f.animatedGif, f.webp, f.animatedWebp).forEach { bytes ->
            assertThrows(IOException::class.java) { inspect(bytes.copyOf(bytes.size - 1)) }
        }
        val corruptPng = f.png.apply { this[45] = (this[45].toInt() xor 1).toByte() }
        assertThrows(IOException::class.java) { inspect(corruptPng) }
    }

    @Test
    fun rejectsRiffThatClaimsAnimationWithoutFramesAndRiffLengthOverflow() {
        val noFrames = f.ascii("WEBP") + f.ascii("VP8X") + littleEndian(10) + byteArrayOf(2) + ByteArray(9)
        val webp = f.ascii("RIFF") + littleEndian(noFrames.size) + noFrames
        assertThrows(IOException::class.java) { inspect(webp) }
        val overflow = f.webp.apply { (4..7).forEach { this[it] = 0xff.toByte() } }
        assertThrows(IOException::class.java) { inspect(overflow) }
    }

    @Test
    fun acceptsIndexedMovieWithMoovAtEitherEndAndBothChunkOffsetWidths() {
        for (wide in listOf(false, true)) for (fast in listOf(false, true)) for (variable in listOf(false, true)) {
            val bytes = f.mp4(wideOffsets = wide, fastStart = fast, variableSamples = variable)
            val slice = inspect(bytes)
            assertEquals(BackgroundMediaKind.MP4, slice.kind)
            assertEquals("mp4", slice.extension)
            assertEquals(bytes.size.toLong(), slice.length)
        }
    }

    @Test
    fun acceptsExtendedSizeAndOpenEndedMdatWhenSamplesArePresent() {
        assertEquals(BackgroundMediaKind.MP4, inspect(f.mp4(extendedMdat = true)).kind)
        assertEquals(BackgroundMediaKind.MP4, inspect(f.mp4(openMdat = true)).kind)
    }

    @Test
    fun rejectsTruncatedMovieAndTruncatedSamplePayloadEvenIfBoxLengthsAgree() {
        val movie = f.mp4()
        assertThrows(IOException::class.java) { inspect(movie.copyOf(movie.size - 1)) }
        assertThrows(IOException::class.java) { inspect(f.mp4(sampleSize = 6)) }
        assertThrows(IOException::class.java) { inspect(f.mp4(variableSamples = true, sampleSize = 6)) }
        assertThrows(IOException::class.java) { inspect(f.mp4(sampleSize = 0)) }
    }

    @Test
    fun rejectsSampleOffsetsOutsideMdatAndBrokenTimeCounts() {
        for (adjustment in listOf(-1, 1, Int.MAX_VALUE)) {
            assertThrows(IOException::class.java) { inspect(f.mp4(offsetAdjustment = adjustment)) }
        }
        assertThrows(IOException::class.java) { inspect(f.mp4(timedSamples = 2)) }
        assertThrows(IOException::class.java) { inspect(f.mp4(handler = "soun")) }
    }

    @Test
    fun rejectsFtypPlusEmptyBoxesAndNonVideoBrands() {
        val ftyp = f.box("ftyp", f.ascii("isom") + f.ints(0))
        assertThrows(IOException::class.java) { inspect(ftyp + f.box("mdat", byteArrayOf(1)) + f.box("moov", byteArrayOf())) }
        val imageBrand = f.mp4().apply {
            "avif".toByteArray().copyInto(this, 8)
            "avifavif".toByteArray().copyInto(this, 16)
        }
        assertThrows(IOException::class.java) { inspect(imageBrand) }
        assertThrows(IOException::class.java) { inspect(ftyp + f.ints(-1) + f.ascii("mdat")) }
    }

    @Test
    fun rejectsFragmentedMoviesRatherThanTreatingTheirEmptyIndexAsCompleteVideo() {
        assertThrows(IOException::class.java) { inspect(f.mp4() + f.box("moof", byteArrayOf())) }
    }

    @Test
    fun mp4BoxAndSampleCountBudgetsRejectAllocationBombs() {
        val manyBoxes = f.box("free", byteArrayOf()).let { box ->
            ByteArray(box.size * 16_385) { index -> box[index % box.size] }
        }
        assertThrows(IOException::class.java) { inspect(f.mp4() + manyBoxes) }
        val hugeCount = f.mp4().apply {
            val type = indexOf(this, f.ascii("stsz"))
            f.ints(Int.MAX_VALUE).copyInto(this, type + 12)
        }
        assertThrows(IOException::class.java) { inspect(hugeCount) }
    }

    @Test
    fun rejectsOverflowing64BitBoxesWithoutAllocatingTheirClaimedLength() {
        val oversized = f.ints(1) + f.ascii("ftyp") + f.longs(Long.MAX_VALUE)
        val signedOverflow = f.ints(1) + f.ascii("ftyp") + f.longs(Long.MIN_VALUE)
        assertThrows(IOException::class.java) { inspect(oversized) }
        assertThrows(IOException::class.java) { inspect(signedOverflow) }
    }

    @Test
    fun extractsGoogleXmpOffsetIncludingPaddingBeyondTheFallbackSearchWindow() {
        val video = f.mp4(wideOffsets = true)
        val still = f.withXmp("""<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size}"/>""")
        val padding = ByteArray(BackgroundMedia.MOTION_SCAN_BYTES + 32)
        val bytes = still + padding + video
        val slice = inspect(bytes)
        assertEquals((still.size + padding.size).toLong(), slice.offset)
        assertVideoSlice(bytes, slice, video)
    }

    @Test
    fun acceptsXmpElementAndContainerItemLengthForms() {
        val video = f.mp4()
        val xmlCases = listOf(
            """<GCamera:MicroVideoOffset>${video.size}</GCamera:MicroVideoOffset>""",
            """<rdf:Description Camera:MotionPhotoOffset='${video.size}'/>""",
            """<Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${video.size}"/>"""
        )
        for (xml in xmlCases) {
            val still = f.withXmp(xml)
            val bytes = still + video
            assertVideoSlice(bytes, inspect(bytes), video)
        }
    }

    @Test
    fun extractsMetadataFreeTailWithPaddingAsAnIndependentMp4() {
        val video = f.mp4(variableSamples = true, fastStart = true)
        val bytes = f.jpeg + ByteArray(23) + video
        val slice = inspect(bytes)
        assertEquals((f.jpeg.size + 23).toLong(), slice.offset)
        assertVideoSlice(bytes, slice, video)
    }

    @Test
    fun ignoresStaleOrOverflowingOffsetsAndStillFindsTheRealTail() {
        val video = f.mp4()
        for (offset in listOf("0", "1", "99999999999999999999", (video.size + f.jpeg.size + 500).toString())) {
            val still = f.withXmp("""<rdf:Description GCamera:MicroVideoOffset="$offset"/>""")
            val bytes = still + video
            assertVideoSlice(bytes, inspect(bytes), video)
        }
    }

    @Test
    fun keepsOnlyTheJpegWhenTailIsMissingFakeOrTruncated() {
        val video = f.mp4()
        val still = f.withXmp("""<rdf:Description GCamera:MicroVideoOffset="${video.size}"/>""")
        val tails = listOf(
            byteArrayOf(),
            f.ascii("not a movie ftypisom"),
            f.box("ftyp", f.ascii("isom") + f.ints(0)),
            video.copyOf(video.size - 1),
            f.mp4(sampleSize = 6),
            f.mp4(handler = "soun")
        )
        for (tail in tails) {
            val bytes = still + tail
            val slice = inspect(bytes)
            assertEquals(BackgroundMediaKind.IMAGE, slice.kind)
            assertEquals(still.size.toLong(), slice.length)
            assertArrayEquals(still, bytes.copyOfRange(slice.offset.toInt(), (slice.offset + slice.length).toInt()))
        }
    }

    @Test
    fun neverPromotesFtypOrAWholeMovieEmbeddedInsideAJpegMetadataSegment() {
        val video = f.mp4()
        val segment = byteArrayOf(0xff.toByte(), 0xe2.toByte()) + byteArrayOf(((video.size + 2) ushr 8).toByte(), (video.size + 2).toByte()) + video
        val still = f.jpeg.copyOfRange(0, 2) + segment + f.jpeg.copyOfRange(2, f.jpeg.size)
        assertEquals(BackgroundMediaKind.IMAGE, inspect(still).kind)
    }

    @Test
    fun boundsMetadataFreeSearchAndFakeFtypCandidates() {
        val beyondWindow = f.jpeg + ByteArray(BackgroundMedia.MOTION_SCAN_BYTES + 8) + f.mp4()
        assertEquals(BackgroundMediaKind.IMAGE, inspect(beyondWindow).kind)
        val fake = f.box("ftyp", f.ascii("isom") + f.ints(0))
        val manyCandidates = f.jpeg + (1..64).fold(byteArrayOf()) { bytes, _ -> bytes + fake } + f.mp4()
        assertEquals(BackgroundMediaKind.IMAGE, inspect(manyCandidates).kind)
    }

    @Test
    fun propagatesCancellationFromParsingIncludingMotionTailValidation() {
        val file = source(f.jpeg + f.mp4())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            BackgroundMedia.inspect(file) {
                if (++checks == 2) throw CancellationException("cancel during movie scan")
            }
        }
        assertTrue(checks >= 2)
    }

    @Test
    fun rejectsOversizedSparseFileBeforeScanningIt() {
        val file = temporary.newFile()
        RandomAccessFile(file, "rw").use { it.setLength(BackgroundMedia.MAX_BYTES + 1) }
        val error = assertThrows(IOException::class.java) { BackgroundMedia.inspect(file) }
        assertTrue(error.message.orEmpty().contains("512 MiB"))
    }

    private fun assertVideoSlice(
        bytes: ByteArray,
        slice: BackgroundMediaSlice,
        video: ByteArray,
        kind: BackgroundMediaKind = BackgroundMediaKind.MOTION_PHOTO
    ) {
        assertEquals(kind, slice.kind)
        // 动态照片与普通 MP4 的数据完全相同，只有保存后缀区分来源。
        assertEquals(if (kind == BackgroundMediaKind.MOTION_PHOTO) ".motion.mp4" else ".mp4",
            BackgroundMediaKind.fileSuffixFor(slice))
        assertEquals(video.size.toLong(), slice.length)
        val extracted = bytes.copyOfRange(slice.offset.toInt(), (slice.offset + slice.length).toInt())
        assertArrayEquals(video, extracted)
        assertEquals(0L, inspect(extracted).offset)
    }

    private fun inspect(bytes: ByteArray): BackgroundMediaSlice = BackgroundMedia.inspect(source(bytes))
    private fun source(bytes: ByteArray): File = temporary.newFile("input-${temporary.root.list().orEmpty().size}.not-media").apply { writeBytes(bytes) }
    private fun littleEndian(value: Int): ByteArray = byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())
    private fun indexOf(bytes: ByteArray, value: ByteArray): Int = bytes.indices.first { start ->
        start + value.size <= bytes.size && value.indices.all { bytes[start + it] == value[it] }
    }
}
