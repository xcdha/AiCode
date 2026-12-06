package com.bysqh.guru.feature.settings.data.repository

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** File ownership and commit ordering, separate from Android so cancellation races are JVM-testable. */
internal class BackgroundMediaImporter(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxBytes: Long = BackgroundMedia.MAX_BYTES
) {
    private val mutex = Mutex()

    init {
        require(maxBytes in 1..BackgroundMedia.MAX_BYTES)
    }

    /** [updatePath] must return the previous path only after its atomic preferences edit succeeds. */
    suspend fun importMedia(openSource: () -> InputStream?, updatePath: suspend (String) -> String?) {
        mutex.withLock {
            withContext(ioDispatcher) {
                var staged: File? = null
                var target: File? = null
                var committed = false
                var failure: Throwable? = null
                val importingContext = currentCoroutineContext()
                val checkCancelled = { importingContext.ensureActive() }
                try {
                    checkCancelled()
                    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("创建 backgrounds 私有目录失败")
                    val source = File.createTempFile("bg_", ".pending", directory)
                    staged = source
                    val input = openSource() ?: throw IOException("无法打开所选背景文件")
                    input.use { copyBounded(it, source, checkCancelled) }
                    val media = BackgroundMedia.inspect(source, checkCancelled)
                    val destination = File.createTempFile(
                        "bg_",
                        BackgroundMediaKind.fileSuffixFor(media),
                        directory
                    )
                    target = destination
                    copySlice(source, destination, media, checkCancelled)
                    deleteTemporary(source)
                    staged = null
                    checkCancelled()
                    // No cancellation may land between a durable DataStore edit and committed=true.
                    // Keep this block on the same dispatcher, including deletion of the previous file.
                    withContext(NonCancellable) {
                        val previous = updatePath(destination.absolutePath)
                        committed = true
                        deletePrevious(previous, destination)
                    }
                } catch (cause: Exception) {
                    val error = when (cause) {
                        is CancellationException, is IOException -> cause
                        else -> IOException("背景导入失败：${cause.message ?: cause.javaClass.simpleName}", cause)
                    }
                    failure = error
                    throw error
                } finally {
                    // This finally runs INSIDE the IO context: its prompt-cancellation return cannot
                    // lose a created file before the caller has received its path.
                    withContext(NonCancellable) {
                        for (file in listOfNotNull(staged, target.takeUnless { committed })) {
                            try {
                                deleteTemporary(file)
                            } catch (cleanup: IOException) {
                                val original = failure
                                if (original == null) throw cleanup else original.addSuppressed(cleanup)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Clearing shares the import lock, including its non-cancellable preferences/file handoff. */
    suspend fun clear(updatePath: suspend () -> String?) {
        mutex.withLock {
            withContext(ioDispatcher) {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val previous = updatePath()
                    deletePrevious(previous, null)
                }
            }
        }
    }

    private fun copyBounded(input: InputStream, target: File, checkCancelled: () -> Unit) {
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var copied = 0L
            while (true) {
                checkCancelled()
                // Read at most one byte beyond the limit; neither available() nor provider size is trusted.
                val wanted = minOf(buffer.size.toLong(), maxBytes - copied + 1).toInt()
                var count = input.read(buffer, 0, wanted)
                if (count == -1) break
                if (count == 0) {
                    val next = input.read()
                    if (next == -1) break
                    buffer[0] = next.toByte()
                    count = 1
                }
                copied += count
                if (copied > maxBytes) throw IOException("背景文件超过 ${maxBytes / (1024 * 1024)} MiB 上限（$maxBytes 字节）")
                output.write(buffer, 0, count)
            }
            if (copied == 0L) throw IOException("背景文件为空")
        }
    }

    private fun copySlice(source: File, target: File, media: BackgroundMediaSlice, checkCancelled: () -> Unit) {
        RandomAccessFile(source, "r").use { input ->
            input.seek(media.offset)
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(64 * 1024)
                var remaining = media.length
                while (remaining > 0) {
                    checkCancelled()
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count <= 0) throw IOException("背景文件在复制过程中被截断")
                    output.write(buffer, 0, count)
                    remaining -= count
                }
                output.fd.sync()
            }
        }
    }

    private fun deleteTemporary(file: File) {
        try {
            if (!file.delete() && file.exists()) throw IOException("清理未完成的背景文件失败：${file.name}")
        } catch (cause: SecurityException) {
            throw IOException("清理未完成的背景文件失败：${file.name}", cause)
        }
    }

    private fun deletePrevious(path: String?, current: File?) {
        if (path == null) return
        // Never delete theme-pack assets, external files, or symlink targets outside backgrounds/.
        try {
            val previous = File(path).canonicalFile
            if (previous.parentFile == directory.canonicalFile && previous != current?.canonicalFile && previous.isFile) {
                previous.delete()
            }
        } catch (_: IOException) {
            // A failure to reclaim an old file must not roll back an already committed background.
        } catch (_: SecurityException) {
            // Same ownership rule if the filesystem revokes access after commit.
        }
    }
}
