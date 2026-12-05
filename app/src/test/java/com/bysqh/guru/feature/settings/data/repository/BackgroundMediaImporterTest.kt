package com.bysqh.guru.feature.settings.data.repository

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundMediaImporterTest {
    @get:Rule val temporary = TemporaryFolder()
    private val f = BackgroundMediaFixtures

    @Test
    fun commitsVerifiedPrivateFileBeforeDeletingThePreviousBackground() = runTest {
        val directory = temporary.newFolder("backgrounds")
        val old = File(directory, "legacy.jpg").apply { writeBytes(f.jpeg) }
        var storedPath: String? = old.absolutePath
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        importer.importMedia({ ByteArrayInputStream(f.animatedGif) }) { path ->
            assertTrue(old.isFile)
            assertTrue(File(path).isFile)
            assertTrue(File(path).name.endsWith(".gif"))
            assertArrayEquals(f.animatedGif, File(path).readBytes())
            storedPath.also { storedPath = path }
        }
        assertFalse(old.exists())
        assertEquals(setOf(storedPath), paths(directory))
    }

    @Test
    fun createsMissingPrivateDirectoryAndUsesDistinctNamesForImmediateSelections() = runTest {
        val directory = File(temporary.root, "not-created/backgrounds")
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        var stored: String? = null
        val seen = mutableListOf<String>()
        repeat(3) {
            importer.importMedia({ ByteArrayInputStream(f.png) }) { path ->
                seen += path
                stored.also { stored = path }
            }
        }
        assertEquals(3, seen.toSet().size)
        assertEquals(setOf(stored), paths(directory))
        assertArrayEquals(f.png, File(stored!!).readBytes())
    }

    @Test
    fun extractsMotionVideoAndDropsDamagedTrailerForStaticPhoto() = runTest {
        val directory = temporary.newFolder()
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        var stored: String? = null
        val video = f.mp4(wideOffsets = true)
        val still = f.withXmp("""<rdf:Description GCamera:MicroVideoOffset="${video.size}"/>""")
        importer.importMedia({ ByteArrayInputStream(still + video) }) { path -> stored.also { stored = path } }
        val first = File(stored!!)
        assertTrue(first.name.endsWith(".mp4"))
        assertArrayEquals(video, first.readBytes())
        importer.importMedia({ ByteArrayInputStream(still + video.copyOf(video.size - 1)) }) { path -> stored.also { stored = path } }
        assertFalse(first.exists())
        assertTrue(File(stored!!).name.endsWith(".jpg"))
        assertArrayEquals(still, File(stored!!).readBytes())
        assertEquals(setOf(stored), paths(directory))
    }

    @Test
    fun rejectsEmptyUnreadableAndFakeMediaWithoutCallingCommitOrLeakingFiles() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.png").apply { writeBytes(f.png) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val sources: List<() -> InputStream?> = listOf(
            { null },
            { ByteArrayInputStream(byteArrayOf()) },
            { ByteArrayInputStream("fake renamed.gif".toByteArray()) },
            { ByteArrayInputStream(f.mp4(sampleSize = 99)) },
            { throw IOException("provider read failure") },
            { throw SecurityException("provider permission expired") }
        )
        for (source in sources) {
            expectIOException { importer.importMedia(source) { error("invalid import reached commit") } }
            assertEquals(setOf(old.absolutePath), paths(directory))
            assertArrayEquals(f.png, old.readBytes())
        }
    }

    @Test
    fun readAndCloseFailuresCleanStagingFilesAndPreserveTheOriginalException() = runTest {
        val directory = temporary.newFolder()
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val readFailure = IOException("source disconnected")
        val error = expectIOException {
            importer.importMedia({ object : InputStream() {
                override fun read(): Int = throw readFailure
            } }) { error("unexpected commit") }
        }
        assertSameFailure(readFailure, error, "read failure")
        val closeFailure = IOException("source close failed")
        val closed = expectIOException {
            importer.importMedia({ object : ByteArrayInputStream(f.png) {
                override fun close() { throw closeFailure }
            } }) { error("unexpected commit") }
        }
        assertSameFailure(closeFailure, closed, "close failure")
        assertTrue(paths(directory).isEmpty())
    }

    @Test
    fun enforcesStreamingSizeLimitWithoutTrustingAvailableOrAllocatingTheFileSize() = runTest {
        val directory = temporary.newFolder()
        var read = 0
        var largestRequest = 0
        var closed = false
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler), maxBytes = 1024)
        val error = expectIOException {
            importer.importMedia({ object : InputStream() {
                override fun available(): Int = Int.MAX_VALUE
                override fun read(): Int { read++; return 0 }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    largestRequest = maxOf(largestRequest, length)
                    buffer.fill(0, offset, offset + length)
                    read += length
                    return length
                }
                override fun close() { closed = true }
            } }) { error("unexpected commit") }
        }
        assertEquals(1025, read)
        assertTrue(largestRequest <= 64 * 1024)
        assertTrue(error.message.orEmpty().contains("1024"))
        assertTrue(closed)
        assertTrue(paths(directory).isEmpty())
    }

    @Test
    fun copiesMultiMegabyteMediaInBoundedReadsIncludingShortProviderReads() = runTest {
        val directory = temporary.newFolder()
        val bytes = f.pngWithAncillaryData(3 * 1024 * 1024)
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        var requests = 0
        var largestRequest = 0
        val input = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                requests++
                largestRequest = maxOf(largestRequest, length)
                return super.read(buffer, offset, minOf(length, 8191))
            }
        }
        importer.importMedia({ input }) { path ->
            assertArrayEquals(bytes, File(path).readBytes())
            null
        }
        assertTrue(requests > 300)
        assertTrue(largestRequest <= 64 * 1024)
        assertEquals(1, paths(directory).size)
    }

    @Test
    fun allowsExactlyTheLimitAndMakesProgressOnZeroLengthBulkReads() = runTest {
        val directory = temporary.newFolder()
        val bytes = f.png
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler), maxBytes = bytes.size.toLong())
        val input = object : ByteArrayInputStream(bytes) {
            var returnZero = true
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (returnZero) { returnZero = false; return 0 }
                return super.read(buffer, offset, length)
            }
        }
        importer.importMedia({ input }) { path ->
            assertArrayEquals(bytes, File(path).readBytes())
            null
        }
        assertEquals(1, paths(directory).size)
    }

    @Test
    fun dataStoreFailureCleansNewFileButKeepsTheOldOne() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.png").apply { writeBytes(f.png) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val failure = IOException("disk full writing preferences")
        val thrown = expectIOException {
            importer.importMedia({ ByteArrayInputStream(f.gif) }) {
                assertTrue(File(it).isFile)
                assertTrue(old.exists())
                throw failure
            }
        }
        assertSameFailure(failure, thrown, "data store failure")
        assertEquals(setOf(old.absolutePath), paths(directory))
    }

    @Test
    fun cancellationDuringStreamingClosesInputCleansPartialFileAndKeepsOldBackground() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.png").apply { writeBytes(f.png) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        var closed = false
        lateinit var child: Job
        child = launch(start = CoroutineStart.LAZY) {
            importer.importMedia({ object : ByteArrayInputStream(f.png) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    child.cancel(CancellationException("cancel while copying"))
                    return super.read(buffer, offset, length)
                }
                override fun close() { closed = true; super.close() }
            } }) { error("cancelled copy committed") }
        }
        child.start()
        child.join()
        assertTrue(child.isCancelled)
        assertTrue(closed)
        assertEquals(setOf(old.absolutePath), paths(directory))
    }

    @Test
    fun explicitCommitCancellationIsNotWrappedOrSwallowedAndCleansNewFile() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.png").apply { writeBytes(f.png) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val cancellation = CancellationException("store cancelled before saving")
        // NonCancellable 提交段里的 withContext(Dispatchers.IO) 会切换线程，取消可能以包装形式返回。
        val caught = try {
            importer.importMedia({ ByteArrayInputStream(f.gif) }) { throw cancellation }
            null
        } catch (thrown: Throwable) {
            generateSequence(thrown) { it.cause }.filterIsInstance<CancellationException>().firstOrNull()
        }
        val chain = generateSequence(caught as Throwable?) { it?.cause }.toList()
        assertTrue(
            "cancellation was swallowed or replaced: $chain",
            chain.any { it is CancellationException && it.message == cancellation.message }
        )
        assertEquals(setOf(old.absolutePath), paths(directory))
    }

    @Test
    fun cancellationAfterDurableWriteNeverDeletesTheCommittedFile() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.png").apply { writeBytes(f.png) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val written = CompletableDeferred<Unit>()
        val finishCommit = CompletableDeferred<Unit>()
        var stored = old.absolutePath
        val child = launch {
            importer.importMedia({ ByteArrayInputStream(f.gif) }) { path ->
                val previous = stored
                stored = path // DataStore has durably saved the path, but edit hasn't returned yet.
                written.complete(Unit)
                finishCommit.await()
                previous
            }
        }
        written.await()
        child.cancel()
        runCurrent()
        assertFalse(child.isCompleted)
        assertTrue(File(stored).isFile)
        assertTrue(old.exists())
        finishCommit.complete(Unit)
        child.join()
        assertTrue(child.isCancelled)
        assertTrue(File(stored).isFile)
        assertFalse(old.exists())
        assertEquals(setOf(stored), paths(directory))
    }

    @Test
    fun queuedImportCancellationDoesNotOpenSourceOrDeleteCurrentBackground() = runTest {
        val directory = temporary.newFolder()
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val inCommit = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var stored: String? = null
        val first = launch {
            importer.importMedia({ ByteArrayInputStream(f.gif) }) { path ->
                inCommit.complete(Unit)
                finish.await()
                stored.also { stored = path }
            }
        }
        inCommit.await()
        var opened = false
        val queued = launch {
            importer.importMedia({ opened = true; ByteArrayInputStream(f.png) }) { error("queued import committed") }
        }
        runCurrent()
        queued.cancelAndJoin()
        assertFalse(opened)
        finish.complete(Unit)
        first.join()
        assertEquals(setOf(stored), paths(directory))
    }

    @Test
    fun concurrentSelectionsSerializeCommitAndDeleteOnlyTheReplacedFile() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.png").apply { writeBytes(f.png) }
        var stored = old.absolutePath
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val committed = mutableListOf<String>()
        val first = launch {
            importer.importMedia({ ByteArrayInputStream(f.gif) }) { path ->
                committed += path
                entered.complete(Unit)
                release.await()
                stored.also { stored = path }
            }
        }
        entered.await()
        val second = launch {
            importer.importMedia({ ByteArrayInputStream(f.webp) }) { path ->
                assertTrue(File(stored).isFile)
                committed += path
                stored.also { stored = path }
            }
        }
        runCurrent()
        assertEquals(1, committed.size)
        release.complete(Unit)
        first.join()
        second.join()
        assertEquals(2, committed.size)
        assertNotEquals(committed[0], committed[1])
        assertEquals(committed.last(), stored)
        assertEquals(setOf(stored), paths(directory))
        assertArrayEquals(f.webp, File(stored).readBytes())
    }

    @Test
    fun clearQueuedDuringImportWaitsForCommitThenRemovesThatExactFile() = runTest {
        val directory = temporary.newFolder()
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        val written = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var stored: String? = null
        val first = launch {
            importer.importMedia({ ByteArrayInputStream(f.gif) }) { path ->
                stored = path
                written.complete(Unit)
                finish.await()
                null
            }
        }
        written.await()
        val clear = launch { importer.clear { stored.also { stored = null } } }
        runCurrent()
        assertTrue(File(stored!!).isFile)
        finish.complete(Unit)
        first.join()
        clear.join()
        assertEquals(null, stored)
        assertTrue(paths(directory).isEmpty())
    }

    @Test
    fun clearFailurePreservesOldFileAndCancellationAfterClearCommitFinishesDeletion() = runTest {
        val directory = temporary.newFolder()
        val old = File(directory, "old.gif").apply { writeBytes(f.gif) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        expectIOException { importer.clear { throw IOException("store unavailable") } }
        assertTrue(old.isFile)
        val cleared = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val child = launch {
            importer.clear {
                cleared.complete(Unit)
                finish.await()
                old.absolutePath
            }
        }
        cleared.await()
        child.cancel()
        finish.complete(Unit)
        child.join()
        assertTrue(child.isCancelled)
        assertFalse(old.exists())
    }

    @Test
    fun oldPathOutsideOwnedDirectoryIsNeverDeleted() = runTest {
        val directory = temporary.newFolder("backgrounds")
        val external = temporary.newFile("theme-asset.png").apply { writeBytes(f.png) }
        val importer = BackgroundMediaImporter(directory, StandardTestDispatcher(testScheduler))
        importer.importMedia({ ByteArrayInputStream(f.gif) }) { external.absolutePath }
        assertTrue(external.isFile)
        importer.clear { external.absolutePath }
        assertTrue(external.isFile)
        assertArrayEquals(f.png, external.readBytes())
    }

    @Test
    fun invalidDestinationIsReportedAsIoException() = runTest {
        val notDirectory = temporary.newFile()
        val importer = BackgroundMediaImporter(notDirectory, StandardTestDispatcher(testScheduler))
        expectIOException { importer.importMedia({ ByteArrayInputStream(f.png) }) { null } }
    }

    private fun paths(directory: File): Set<String> = directory.listFiles().orEmpty().map { it.absolutePath }.toSet()

    /**
     * `runTest` 把这些用例包在 `UnconfinedTestDispatcher` 里；`NonCancellable` 段内的
     * `withContext(Dispatchers.IO)` 会真的跨线程执行，此时直接抛出的异常会先被协程调度器
     * 当作未处理异常记录，再以 `CompletionHandlerException` 形式冒出来。
     * 统一在这里比较异常本身（含取消），而不是断言包装类型。
     */
    /**
     * `runTest` 在断言开启（`-ea`，Gradle 测试默认）时会为恢复的 stack trace 复制异常对象，
     * 因此 `caught === original` 不再成立。断言改为「异常类型 + 消息 + 位于 cause 链中」，
     * 这仍然证明原异常未被包装成别的类型、也没有被吞掉。
     */
    private fun assertSameFailure(expected: Throwable, actual: IOException, label: String) {
        val chain = generateSequence(actual as Throwable) { it.cause }.toList()
        assertTrue(
            "$label: expected ${expected.javaClass.name}(${expected.message}) in $chain",
            chain.any { it.javaClass == expected.javaClass && it.message == expected.message }
        )
    }

    private suspend fun expectIOException(block: suspend () -> Unit): IOException {
        try {
            block()
        } catch (error: Throwable) {
            val io = generateSequence(error) { it.cause }.filterIsInstance<IOException>().firstOrNull()
                ?: throw AssertionError("Expected IOException, got ${error.javaClass.name}: ${error.message}", error)
            return io
        }
        throw AssertionError("Expected IOException")
    }
}
