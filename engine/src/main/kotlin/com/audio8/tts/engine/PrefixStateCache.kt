package com.audio8.tts.engine

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.Executors
import java.util.zip.CRC32

/**
 * Disk-backed store for precomputed model prefix states (attention KV / Mamba conv+SSM caches).
 *
 * A prefix state is the model state after consuming the target-independent part of a prompt (the
 * reference voice text, its reference codec frames and the fixed chat-template tokens). Recomputing
 * it costs dozens to hundreds of slow-model steps; loading the already-computed state from disk
 * turns the first synthesis after an app restart into a cache hit.
 *
 * File layout (native little-endian ordering):
 *   int  magic ('A8PF')
 *   int  version (1)
 *   int  position (number of prompt columns the state covers)
 *   int  bufferCount
 *   int[count]  byte size of each buffer
 *   byte[...]   raw buffer payloads, concatenated in the same order
 *   long crc32  CRC-32 of the payload bytes
 *
 * Writes go to a temporary file that is atomically renamed into place, and reads verify magic,
 * sizes, position and CRC before the state is accepted (a damaged file is deleted so the engine
 * recomputes it). Only the newest [maxFiles] entries within [maxTotalBytes] are retained.
 */
internal class PrefixStateCache(
    private val dir: Path?,
    private val tag: String,
    private val maxFiles: Int = 2,
    private val maxTotalBytes: Long = 160L * 1024 * 1024,
) : AutoCloseable {
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "audio8-prefix-io").apply { isDaemon = true }
    }
    @Volatile
    private var closed = false

    private fun fileFor(key: String): Path? {
        val root = dir ?: return null
        return root.resolve("prefix_${tag}_${key.take(40)}.bin")
    }

    /** Loads the state for [key] into [buffers] (which must match the saved layout). */
    fun load(key: String, buffers: List<RealBuf>, expectedPosition: Int): Boolean {
        val file = fileFor(key) ?: return false
        if (!Files.isRegularFile(file)) return false
        var ok = false
        try {
            FileChannel.open(file, StandardOpenOption.READ).use { ch ->
                val header = ByteBuffer.allocate(16).order(java.nio.ByteOrder.nativeOrder())
                readFully(ch, header)
                header.flip()
                val magic = header.int
                val version = header.int
                val position = header.int
                val count = header.int
                if (magic != MAGIC || version != VERSION || position != expectedPosition || count != buffers.size) {
                    throw IllegalStateException("prefix cache header mismatch")
                }
                val sizes = IntArray(count)
                val sizeBuf = ByteBuffer.allocate(count * 4).order(java.nio.ByteOrder.nativeOrder())
                readFully(ch, sizeBuf)
                sizeBuf.flip()
                var payloadBytes = 0L
                for (i in 0 until count) {
                    sizes[i] = sizeBuf.int
                    if (sizes[i] != buffers[i].byteSize) throw IllegalStateException("prefix cache buffer size mismatch")
                    payloadBytes += sizes[i]
                }
                if (ch.size() != HEADER_BYTES + count * 4L + payloadBytes + 8L) {
                    throw IllegalStateException("prefix cache length mismatch")
                }
                val crc = CRC32()
                val chunk = ByteBuffer.allocate(CHUNK)
                for (i in 0 until count) {
                    val dst = buffers[i].rawView()
                    var remaining = sizes[i]
                    while (remaining > 0) {
                        val want = minOf(remaining, CHUNK)
                        chunk.clear()
                        chunk.limit(want)
                        val n = ch.read(chunk)
                        if (n <= 0) throw IllegalStateException("prefix cache truncated")
                        crc.update(chunk.array(), 0, n)
                        chunk.flip()
                        dst.put(chunk)
                        remaining -= n
                    }
                }
                val tail = ByteBuffer.allocate(8).order(java.nio.ByteOrder.nativeOrder())
                readFully(ch, tail)
                tail.flip()
                if (tail.long != crc.value) throw IllegalStateException("prefix cache checksum mismatch")
                ok = true
            }
        } catch (_: Exception) {
            ok = false
        }
        if (!ok) runCatching { Files.deleteIfExists(file) }
        return ok
    }

    /** Persists the state [buffers] for [key] in the background; failures are ignored. */
    fun saveAsync(key: String, buffers: Array<RealBuf>, position: Int) {
        val root = dir ?: return
        if (closed) return
        val snapshot = buffers.copyOf()
        val task = Runnable {
            if (closed) return@Runnable
            var tmp: Path? = null
            try {
                Files.createDirectories(root)
                val target = root.resolve("prefix_${tag}_${key.take(40)}.bin")
                tmp = Files.createTempFile(root, ".prefix-", ".tmp")
                FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { ch ->
                    val header = ByteBuffer.allocate(16 + snapshot.size * 4).order(java.nio.ByteOrder.nativeOrder())
                    header.putInt(MAGIC).putInt(VERSION).putInt(position).putInt(snapshot.size)
                    for (b in snapshot) header.putInt(b.byteSize)
                    header.flip()
                    while (header.hasRemaining()) ch.write(header)
                    val crc = CRC32()
                    val chunk = ByteBuffer.allocate(CHUNK)
                    for (b in snapshot) {
                        val src = b.rawView()
                        var remaining = b.byteSize
                        while (remaining > 0) {
                            val want = minOf(remaining, CHUNK)
                            chunk.clear()
                            src.limit(src.position() + want)
                            chunk.put(src)
                            crc.update(chunk.array(), 0, want)
                            chunk.flip()
                            while (chunk.hasRemaining()) ch.write(chunk)
                            remaining -= want
                        }
                    }
                    val tail = ByteBuffer.allocate(8).order(java.nio.ByteOrder.nativeOrder()).putLong(crc.value)
                    tail.flip()
                    while (tail.hasRemaining()) ch.write(tail)
                }
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                }
                prune(root)
            } catch (_: Exception) {
                // Best effort: the engine still holds the in-memory state.
            } finally {
                if (tmp != null) runCatching { Files.deleteIfExists(tmp!!) }
            }
        }
        try {
            io.execute(task)
        } catch (_: Exception) {
            // executor shut down
        }
    }

    private fun prune(root: Path) {
        val prefix = "prefix_${tag}_"
        val entries = runCatching {
            Files.newDirectoryStream(root).use { stream ->
                stream.filter { it.fileName.toString().startsWith(prefix) && it.fileName.toString().endsWith(".bin") }
                    .map { it to runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(0L) }
                    .sortedByDescending { it.second }
                    .toList()
            }
        }.getOrNull() ?: return
        var kept = 0
        var bytes = 0L
        for ((path, _) in entries) {
            val len = runCatching { Files.size(path) }.getOrDefault(0L)
            if (kept < maxFiles && bytes + len <= maxTotalBytes) {
                kept++
                bytes += len
            } else {
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }

    private fun readFully(ch: FileChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) {
            val n = ch.read(buf)
            if (n <= 0) throw IllegalStateException("prefix cache truncated")
        }
    }

    override fun close() {
        closed = true
        io.shutdownNow()
    }

    companion object {
        private const val MAGIC = 0x41385046 // 'A8PF'
        private const val VERSION = 1
        private const val HEADER_BYTES = 16L
        private const val CHUNK = 64 * 1024
    }
}
