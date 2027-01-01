package sso

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

internal object WorkspaceFiles {
    private val lowerHex: HexFormat = HexFormat.of()
    private val inProcessLocks = ConcurrentHashMap<String, ReentrantLock>()

    /**
     * 先获取进程内锁再获取跨进程文件锁，避免同一 Gradle Daemon 并行线程对同一锁文件触发 OverlappingFileLockException。
     */
    inline fun <T> withFileLock(lockFile: Path, action: () -> T): T {
        val parent = lockFile.parent
        if (parent != null) {
            Files.createDirectories(parent)
        }
        val normalizedKey = lockFile.toAbsolutePath().normalize().toString()
        val inProcessLock = lockFor(normalizedKey)
        inProcessLock.lock()
        try {
            FileChannel.open(
                lockFile,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE
            ).use { channel ->
                channel.lock().use {
                    return action()
                }
            }
        } finally {
            inProcessLock.unlock()
        }
    }

    @PublishedApi
    internal fun lockFor(key: String): ReentrantLock {
        return inProcessLocks.computeIfAbsent(key) { ReentrantLock() }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return lowerHex.formatHex(digest.digest())
    }

    fun sha256Hex(bytes: ByteArray): String {
        return lowerHex.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    fun moveAtomically(source: Path, target: Path) {
        Files.createDirectories(target.parent)
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun linkOrCopyAtomically(source: Path, target: Path) {
        Files.createDirectories(target.parent)
        if (Files.exists(target)) {
            try {
                if (Files.isSameFile(source, target)) {
                    return
                }
            } catch (_: IOException) {
                // 目标可能已被其他进程替换，继续覆盖同步。
            }
        }
        val temp = Files.createTempFile(target.parent, ".sync-", ".tmp")
        try {
            Files.deleteIfExists(temp)
            try {
                Files.createLink(temp, source)
            } catch (_: UnsupportedOperationException) {
                Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING)
            }
            moveAtomically(temp, target)
        } catch (e: Throwable) {
            Files.deleteIfExists(temp)
            throw e
        }
    }
}
