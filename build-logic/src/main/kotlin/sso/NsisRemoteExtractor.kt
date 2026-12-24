package sso

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * 通过 HTTP Range 从官方非固实 NSIS Windows 安装包中按需提取 starsector-core 目录下的 JAR，
 * 避免下载整包资源资产，并在写入缓存前强制校验核心 JAR 的 SHA-256。
 */
internal object NsisRemoteExtractor {
    private const val NSIS_MAGIC = 0xDEADBEEF.toInt()
    private val NSIS_SIGNATURE = "NullsoftInst".toByteArray(StandardCharsets.US_ASCII)
    private const val EW_CREATEDIR = 11
    private const val EW_EXTRACTFILE = 20
    private const val MAX_ATTEMPTS = 4
    private const val INITIAL_HEADER_PROBE_BYTES = 131072L
    private const val MAX_RANGE_BYTES = 64L * 1024L * 1024L
    private const val MAX_INFLATE_OUTPUT_BYTES = 128 * 1024 * 1024

    private val REQUIRED_AUX_JARS = listOf(
        "lwjgl.jar",
        "lwjgl_util.jar",
        "json.jar",
        "log4j-1.2.9.jar",
        "janino.jar",
        "commons-compiler.jar",
        "commons-compiler-jdk.jar",
        "jinput.jar"
    )

    private val LENGTH_BASE = intArrayOf(
        3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31,
        35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258
    )
    private val LENGTH_EXTRA = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2,
        3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0
    )
    private val DIST_BASE = intArrayOf(
        1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193,
        257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577
    )
    private val DIST_EXTRA = intArrayOf(
        0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6,
        7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13
    )
    private val CODE_LENGTH_ORDER = intArrayOf(
        16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15
    )

    fun isCacheComplete(cacheDir: File, expectedCoreSha256: Map<String, String>): Boolean {
        if (!cacheDir.isDirectory) {
            return false
        }
        for (auxName in REQUIRED_AUX_JARS) {
            if (!File(cacheDir, auxName).isFile) {
                return false
            }
        }
        for ((jarName, expectedHash) in expectedCoreSha256) {
            val jarFile = File(cacheDir, jarName)
            if (!jarFile.isFile) {
                return false
            }
            if (!sha256Hex(jarFile).equals(expectedHash, ignoreCase = true)) {
                return false
            }
        }
        return true
    }

    fun fetchAndExtractCoreJars(
        client: HttpClient,
        installerUrl: String,
        expectedCoreSha256: Map<String, String>,
        cacheDir: File,
        offline: Boolean,
        logger: Logger
    ) {
        if (isCacheComplete(cacheDir, expectedCoreSha256)) {
            return
        }
        if (offline) {
            throw GradleException(
                "当前处于 Gradle --offline 模式，且本地缓存目录缺少完整的 Starsector 核心 JAR：${cacheDir.absolutePath}。\n" +
                    "请联网构建一次以填充缓存，或通过 -Pssoptimizer.obfGameDir=<目录> 指定本地目录。"
            )
        }

        cacheDir.mkdirs()
        withDirectoryLock(cacheDir) {
            if (isCacheComplete(cacheDir, expectedCoreSha256)) {
                return@withDirectoryLock
            }

            logger.lifecycle("正在从安装包按需提取 starsector-core 下的 JAR：$installerUrl")
            val (peHeader, resolvedUrl) = fetchRangeWithUri(client, installerUrl, 0L, 4095L)
            val overlayOffset = parsePeOverlayOffset(peHeader)

            var headerBuf = fetchRange(client, resolvedUrl, overlayOffset, overlayOffset + INITIAL_HEADER_PROBE_BYTES - 1L)
            val firstHeader = parseNsisFirstHeader(headerBuf)
            val neededBytes = 32 + firstHeader.headerBlockSize
            if (headerBuf.size < neededBytes) {
                val extra = fetchRange(
                    client,
                    resolvedUrl,
                    overlayOffset + headerBuf.size.toLong(),
                    overlayOffset + neededBytes.toLong() - 1L
                )
                headerBuf += extra
            }

            val headerBlock = headerBuf.copyOfRange(32, neededBytes)
            val headerBytes = if (firstHeader.headerBlockCompressed) {
                inflateNsisDeflate(headerBlock)
            } else {
                headerBlock
            }
            if (headerBytes.size != firstHeader.uncompressedHeaderLength) {
                throw GradleException(
                    "NSIS 头部解压长度不匹配：期望 ${firstHeader.uncompressedHeaderLength}，实际 ${headerBytes.size}（$installerUrl）"
                )
            }

            val jarOffsets = parseCoreDirJarOffsets(headerBytes)
            for (requiredName in expectedCoreSha256.keys + REQUIRED_AUX_JARS) {
                if (requiredName !in jarOffsets) {
                    throw GradleException("安装包 starsector-core 目录中缺少预期文件 $requiredName：$installerUrl")
                }
            }

            val dataBaseOffset = overlayOffset + 32L + firstHeader.headerBlockSize.toLong()
            val stagingDir = Files.createTempDirectory(cacheDir.toPath(), ".fetch-")
            try {
                var downloadedBytes = 0L
                for ((jarName, blockOffset) in jarOffsets.toSortedMap()) {
                    val blockPos = dataBaseOffset + blockOffset
                    val sizeWordBytes = fetchRange(client, resolvedUrl, blockPos, blockPos + 3L)
                    val sizeWord = readIntLE(sizeWordBytes, 0)
                    val compressed = (sizeWord and Int.MIN_VALUE) != 0
                    val payloadSize = (sizeWord and 0x7FFFFFFF).toLong()
                    if (payloadSize <= 0L || payloadSize > MAX_RANGE_BYTES) {
                        throw GradleException("NSIS 数据块长度异常：$jarName payloadSize=$payloadSize")
                    }

                    val payload = fetchRange(client, resolvedUrl, blockPos + 4L, blockPos + 4L + payloadSize - 1L)
                    downloadedBytes += 4L + payloadSize
                    val rawJar = if (compressed) inflateNsisDeflate(payload) else payload
                    if (rawJar.size < 4 || rawJar[0] != 'P'.code.toByte() || rawJar[1] != 'K'.code.toByte() ||
                        rawJar[2] != 3.toByte() || rawJar[3] != 4.toByte()
                    ) {
                        throw GradleException("提取的文件不是有效的 JAR 归档：$jarName（$installerUrl）")
                    }

                    val expectedHash = expectedCoreSha256[jarName]
                    if (expectedHash != null) {
                        val actualHash = sha256Hex(rawJar)
                        if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                            throw GradleException(
                                "核心 JAR 校验失败：$jarName\n  期望 SHA-256: $expectedHash\n  实际 SHA-256: $actualHash\n  来源: $installerUrl"
                            )
                        }
                    }
                    Files.write(stagingDir.resolve(jarName), rawJar)
                }

                // 先移动非核心库 JAR，最后移动 4 个核心 JAR，确保任一外部检查不会在核心 JAR 就绪前漏掉库文件。
                val orderedNames = jarOffsets.keys.sortedBy { if (it in expectedCoreSha256) 1 else 0 }
                for (jarName in orderedNames) {
                    Files.move(
                        stagingDir.resolve(jarName),
                        cacheDir.toPath().resolve(jarName),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
                val transferredMb = String.format(Locale.ROOT, "%.1f", downloadedBytes / (1024.0 * 1024.0))
                logger.lifecycle(
                    "✓ 已提取 ${jarOffsets.size} 个 starsector-core JAR（仅传输 $transferredMb MB）-> ${cacheDir.absolutePath}"
                )
            } finally {
                stagingDir.toFile().deleteRecursively()
            }
        }
    }

    internal inline fun <T> withDirectoryLock(dir: File, action: () -> T): T {
        dir.mkdirs()
        val lockPath = dir.toPath().resolve(".fetch.lock")
        FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                return action()
            }
        }
    }

    internal data class ZipEntryLocation(
        val compressionMethod: Int,
        val crc32: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
        val nameLength: Int
    )

    internal fun findZipEntryInCentralDirectory(centralDir: ByteArray, expectedEntryPath: String): ZipEntryLocation? {
        val target = expectedEntryPath.replace('\\', '/')
        var pos = 0
        while (pos <= centralDir.size - 46) {
            if (readIntLE(centralDir, pos) != 0x02014B50) {
                throw GradleException("远程 ZIP 中央目录签名无效（offset=$pos）")
            }
            val method = readUnsignedShortLE(centralDir, pos + 10)
            val crc32 = readUnsignedIntLE(centralDir, pos + 16)
            val compSize = readUnsignedIntLE(centralDir, pos + 20)
            val uncompSize = readUnsignedIntLE(centralDir, pos + 24)
            val nameLen = readUnsignedShortLE(centralDir, pos + 28)
            val extraLen = readUnsignedShortLE(centralDir, pos + 30)
            val commentLen = readUnsignedShortLE(centralDir, pos + 32)
            val localOffset = readUnsignedIntLE(centralDir, pos + 42)
            val nextPos = pos.toLong() + 46L + nameLen.toLong() + extraLen.toLong() + commentLen.toLong()
            if (nextPos > centralDir.size.toLong()) {
                throw GradleException("远程 ZIP 中央目录条目截断（offset=$pos）")
            }
            val name = String(centralDir, pos + 46, nameLen, StandardCharsets.UTF_8).replace('\\', '/')
            if (name == target) {
                return ZipEntryLocation(method, crc32, compSize, uncompSize, localOffset, nameLen)
            }
            pos = nextPos.toInt()
        }
        return null
    }

    internal fun extractZipEntryViaRange(client: HttpClient, zipUrl: String, entryPath: String): ByteArray {
        val (probeTotalSize, resolvedUrl) = probeRemoteContentLength(client, zipUrl)
        if (probeTotalSize < 22L) {
            throw GradleException("远程 ZIP 文件大小无效（size=$probeTotalSize）：$zipUrl")
        }
        val tailLen = minOf(65558L, probeTotalSize)
        val tail = fetchRange(client, resolvedUrl, probeTotalSize - tailLen, probeTotalSize - 1L)

        var eocd = -1
        for (i in tail.size - 22 downTo 0) {
            if (readIntLE(tail, i) == 0x06054B50) {
                eocd = i
                break
            }
        }
        if (eocd < 0) {
            throw GradleException("远程 ZIP 缺少 EOCD 目录尾记录：$zipUrl")
        }
        val cdSize = readUnsignedIntLE(tail, eocd + 12)
        val cdOffset = readUnsignedIntLE(tail, eocd + 16)
        if (cdSize <= 0L || cdSize > MAX_RANGE_BYTES || cdOffset > probeTotalSize - cdSize) {
            throw GradleException("远程 ZIP 中央目录范围无效（offset=$cdOffset, size=$cdSize, total=$probeTotalSize）：$zipUrl")
        }
        val centralDir = fetchRange(client, resolvedUrl, cdOffset, cdOffset + cdSize - 1L)
        val entry = findZipEntryInCentralDirectory(centralDir, entryPath)
            ?: throw GradleException("远程 ZIP 中未找到条目 $entryPath：$zipUrl")
        if (entry.compressedSize > MAX_RANGE_BYTES || entry.uncompressedSize > MAX_INFLATE_OUTPUT_BYTES.toLong()) {
            throw GradleException("远程 ZIP 条目体积超出限制：$entryPath（comp=${entry.compressedSize}, uncomp=${entry.uncompressedSize}）")
        }

        val initialReadEnd = minOf(
            probeTotalSize - 1L,
            entry.localHeaderOffset + 30L + entry.nameLength.toLong() + 512L + entry.compressedSize
        )
        if (entry.localHeaderOffset < 0L || initialReadEnd < entry.localHeaderOffset + 29L) {
            throw GradleException("远程 ZIP 本地文件头偏移无效：$entryPath（offset=${entry.localHeaderOffset}）")
        }
        var localBuf = fetchRange(client, resolvedUrl, entry.localHeaderOffset, initialReadEnd)
        if (localBuf.size < 30 || readIntLE(localBuf, 0) != 0x04034B50) {
            throw GradleException("远程 ZIP 本地文件头签名无效：$entryPath")
        }
        val localNameLen = readUnsignedShortLE(localBuf, 26)
        val localExtraLen = readUnsignedShortLE(localBuf, 28)
        val dataStartLong = 30L + localNameLen.toLong() + localExtraLen.toLong()
        val neededTotalLong = dataStartLong + entry.compressedSize
        if (neededTotalLong > MAX_RANGE_BYTES + 65536L || entry.localHeaderOffset + neededTotalLong > probeTotalSize) {
            throw GradleException("远程 ZIP 条目数据区越界：$entryPath（needed=$neededTotalLong）")
        }
        val neededTotal = neededTotalLong.toInt()
        if (localBuf.size < neededTotal) {
            localBuf += fetchRange(
                client,
                resolvedUrl,
                entry.localHeaderOffset + localBuf.size.toLong(),
                entry.localHeaderOffset + neededTotalLong - 1L
            )
        }
        val compData = localBuf.copyOfRange(dataStartLong.toInt(), neededTotal)
        val raw = when (entry.compressionMethod) {
            0 -> compData
            8 -> tryStandardRawInflate(compData)
                ?: throw GradleException("远程 ZIP 条目解压失败：$entryPath（$zipUrl）")
            else -> throw GradleException("不支持的远程 ZIP 压缩方法 ${entry.compressionMethod}：$entryPath")
        }
        val crc = CRC32().apply { update(raw) }.value
        if (crc != entry.crc32 || raw.size.toLong() != entry.uncompressedSize) {
            throw GradleException("远程 ZIP 条目校验失败：$entryPath（crc/size 不匹配）")
        }
        return raw
    }

    internal data class NsisFirstHeader(
        val uncompressedHeaderLength: Int,
        val archiveLength: Long,
        val headerBlockCompressed: Boolean,
        val headerBlockSize: Int
    )

    internal fun parsePeOverlayOffset(peHeader: ByteArray): Long {
        if (peHeader.size < 0x40 || peHeader[0] != 'M'.code.toByte() || peHeader[1] != 'Z'.code.toByte()) {
            throw GradleException("安装包不是有效的 Windows PE 可执行文件")
        }
        val peOffset = readIntLE(peHeader, 0x3C)
        if (peOffset < 0 || peOffset > peHeader.size - 24 ||
            peHeader[peOffset] != 'P'.code.toByte() || peHeader[peOffset + 1] != 'E'.code.toByte() ||
            peHeader[peOffset + 2] != 0.toByte() || peHeader[peOffset + 3] != 0.toByte()
        ) {
            throw GradleException("无法定位有效的 PE 签名头（peOffset=$peOffset）")
        }
        val numSections = readUnsignedShortLE(peHeader, peOffset + 6)
        val optionalHeaderSize = readUnsignedShortLE(peHeader, peOffset + 20)
        val sectionTableOffset = peOffset.toLong() + 24L + optionalHeaderSize.toLong()
        if (sectionTableOffset + numSections.toLong() * 40L > peHeader.size.toLong()) {
            throw GradleException("PE 区段表超出读取范围（sections=$numSections）")
        }
        var maxEnd = 0L
        val secTableInt = sectionTableOffset.toInt()
        for (i in 0 until numSections) {
            val sec = secTableInt + i * 40
            val rawSize = readUnsignedIntLE(peHeader, sec + 16)
            val rawPtr = readUnsignedIntLE(peHeader, sec + 20)
            val end = rawPtr + rawSize
            if (end > maxEnd) {
                maxEnd = end
            }
        }
        if (maxEnd <= 0L) {
            throw GradleException("无法从 PE 区段表计算 NSIS overlay 偏移")
        }
        return maxEnd
    }

    internal fun parseNsisFirstHeader(buf: ByteArray): NsisFirstHeader {
        if (buf.size < 32) {
            throw GradleException("NSIS 头部数据长度不足：${buf.size}")
        }
        val magic = readIntLE(buf, 4)
        if (magic != NSIS_MAGIC) {
            throw GradleException("NSIS 魔数不匹配：0x${magic.toUInt().toString(16)}")
        }
        for (i in NSIS_SIGNATURE.indices) {
            if (buf[8 + i] != NSIS_SIGNATURE[i]) {
                throw GradleException("未在 PE overlay 起点找到 NullsoftInst 签名")
            }
        }
        val headerLength = readIntLE(buf, 20)
        val archiveLength = readUnsignedIntLE(buf, 24)
        val firstWord = readIntLE(buf, 28)
        val compressed = (firstWord and Int.MIN_VALUE) != 0
        val blockSize = firstWord and 0x7FFFFFFF
        if (headerLength <= 0 || blockSize <= 0 || blockSize > 16 * 1024 * 1024) {
            throw GradleException("NSIS 头部块长度异常（headerLength=$headerLength, blockSize=$blockSize）")
        }
        return NsisFirstHeader(headerLength, archiveLength, compressed, blockSize)
    }

    internal fun parseCoreDirJarOffsets(headerBytes: ByteArray): Map<String, Long> {
        if (headerBytes.size < 4 + 4 * 8) {
            throw GradleException("NSIS 公共头长度不足：${headerBytes.size}")
        }
        val entriesOffset = readIntLE(headerBytes, 4 + 2 * 8)
        val entriesCount = readIntLE(headerBytes, 4 + 2 * 8 + 4)
        val stringsOffset = readIntLE(headerBytes, 4 + 3 * 8)
        if (entriesOffset < 0 || entriesCount <= 0 ||
            entriesOffset.toLong() + entriesCount.toLong() * 28L > headerBytes.size.toLong()
        ) {
            throw GradleException("NSIS 指令表范围无效（offset=$entriesOffset, count=$entriesCount）")
        }
        if (stringsOffset < 0 || stringsOffset >= headerBytes.size) {
            throw GradleException("NSIS 字符串表偏移无效：$stringsOffset")
        }

        val result = LinkedHashMap<String, Long>()
        var inCoreDir = false
        for (i in 0 until entriesCount) {
            val base = entriesOffset + i * 28
            val which = readIntLE(headerBytes, base)
            if (which == EW_CREATEDIR) {
                val dir = readNsisString(headerBytes, stringsOffset, readIntLE(headerBytes, base + 4))
                val lower = dir.lowercase(Locale.ROOT)
                inCoreDir = lower == "starsector-core" || lower.endsWith("\\starsector-core") || lower.endsWith("/starsector-core")
            } else if (which == EW_EXTRACTFILE && inCoreDir) {
                val fileName = readNsisString(headerBytes, stringsOffset, readIntLE(headerBytes, base + 8))
                val lower = fileName.lowercase(Locale.ROOT)
                if (lower.endsWith(".jar") && !lower.endsWith("-sources.jar") && !lower.endsWith("-javadoc.jar")) {
                    if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) {
                        throw GradleException("NSIS 指令包含不安全的 JAR 文件名：$fileName")
                    }
                    val dataOffset = readUnsignedIntLE(headerBytes, base + 12)
                    result[fileName] = dataOffset
                }
            }
        }
        return result
    }

    /**
     * 解压 NSIS raw deflate 数据块。
     * 优先尝试标准 JDK Inflater(nowrap=true)；若包含 NSIS 省去 2 字节 NLEN 的 stored block，则转入兼容实现。
     */
    internal fun inflateNsisDeflate(compressed: ByteArray): ByteArray {
        val standard = tryStandardRawInflate(compressed)
        if (standard != null) {
            return standard
        }
        return inflateNsisDeflateFallback(compressed)
    }

    private fun tryStandardRawInflate(compressed: ByteArray): ByteArray? {
        val inflater = Inflater(true)
        try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size)
            val buffer = ByteArray(16384)
            var totalOut = 0L
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    totalOut += count.toLong()
                    if (totalOut > MAX_INFLATE_OUTPUT_BYTES.toLong()) {
                        throw GradleException("解压输出超出安全上限（$MAX_INFLATE_OUTPUT_BYTES 字节）")
                    }
                    out.write(buffer, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    return null
                }
            }
            return out.toByteArray()
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    private fun inflateNsisDeflateFallback(data: ByteArray): ByteArray {
        val out = GrowingByteBuffer(data.size)
        val reader = BitReader(data)
        while (true) {
            val bfinal = reader.readBits(1)
            val btype = reader.readBits(2)
            when (btype) {
                0 -> {
                    reader.alignToByte()
                    val len = reader.readUnsignedShortLE()
                    // NSIS deflate 省略了标准 RFC 1951 的 2 字节 NLEN 反码。
                    reader.copyBytesTo(out, len)
                }
                1 -> {
                    decodeHuffmanBlock(reader, out, FIXED_LIT_TREE, FIXED_DIST_TREE)
                }
                2 -> {
                    val hlit = reader.readBits(5) + 257
                    val hdist = reader.readBits(5) + 1
                    val hclen = reader.readBits(4) + 4
                    val codeLengths = IntArray(19)
                    for (i in 0 until hclen) {
                        codeLengths[CODE_LENGTH_ORDER[i]] = reader.readBits(3)
                    }
                    val clTree = HuffmanTree.build(codeLengths)
                    val total = hlit + hdist
                    val lengths = IntArray(total)
                    var idx = 0
                    while (idx < total) {
                        val sym = clTree.decode(reader)
                        when {
                            sym < 16 -> lengths[idx++] = sym
                            sym == 16 -> {
                                if (idx == 0) throw GradleException("NSIS deflate 动态码表非法重复")
                                val repeat = reader.readBits(2) + 3
                                if (idx + repeat > total) {
                                    throw GradleException("NSIS deflate 动态码表游程越界（idx=$idx, repeat=$repeat, total=$total）")
                                }
                                val prev = lengths[idx - 1]
                                repeat(repeat) { lengths[idx++] = prev }
                            }
                            sym == 17 -> {
                                val repeat = reader.readBits(3) + 3
                                if (idx + repeat > total) {
                                    throw GradleException("NSIS deflate 动态码表零游程越界（idx=$idx, repeat=$repeat, total=$total）")
                                }
                                idx += repeat
                            }
                            sym == 18 -> {
                                val repeat = reader.readBits(7) + 11
                                if (idx + repeat > total) {
                                    throw GradleException("NSIS deflate 动态码表长零游程越界（idx=$idx, repeat=$repeat, total=$total）")
                                }
                                idx += repeat
                            }
                            else -> throw GradleException("NSIS deflate 非法码长符号：$sym")
                        }
                    }
                    val litTree = HuffmanTree.build(lengths.copyOfRange(0, hlit))
                    val distTree = HuffmanTree.build(lengths.copyOfRange(hlit, total))
                    decodeHuffmanBlock(reader, out, litTree, distTree)
                }
                else -> throw GradleException("NSIS deflate 遇到非法块类型：$btype")
            }
            if (bfinal != 0) {
                break
            }
        }
        return out.toByteArray()
    }

    private fun decodeHuffmanBlock(
        reader: BitReader,
        out: GrowingByteBuffer,
        litTree: HuffmanTree,
        distTree: HuffmanTree
    ) {
        while (true) {
            val sym = litTree.decode(reader)
            when {
                sym < 256 -> out.writeByte(sym)
                sym == 256 -> return
                sym <= 285 -> {
                    val lenIndex = sym - 257
                    val length = LENGTH_BASE[lenIndex] + reader.readBits(LENGTH_EXTRA[lenIndex])
                    val distSym = distTree.decode(reader)
                    if (distSym >= DIST_BASE.size) {
                        throw GradleException("NSIS deflate 距离符号越界：$distSym")
                    }
                    val distance = DIST_BASE[distSym] + reader.readBits(DIST_EXTRA[distSym])
                    out.copyBackReference(distance, length)
                }
                else -> throw GradleException("NSIS deflate 字面/长度符号越界：$sym")
            }
        }
    }

    private class BitReader(private val data: ByteArray) {
        private var pos = 0
        private var bitBuf = 0
        private var bitCount = 0

        fun readBits(count: Int): Int {
            if (count == 0) return 0
            while (bitCount < count) {
                if (pos >= data.size) {
                    throw GradleException("NSIS deflate 数据流提前结束")
                }
                bitBuf = bitBuf or ((data[pos++].toInt() and 0xFF) shl bitCount)
                bitCount += 8
            }
            val result = bitBuf and ((1 shl count) - 1)
            bitBuf = bitBuf ushr count
            bitCount -= count
            return result
        }

        fun alignToByte() {
            bitBuf = 0
            bitCount = 0
        }

        fun readUnsignedShortLE(): Int {
            if (pos + 2 > data.size) {
                throw GradleException("NSIS deflate stored block 长度字段截断")
            }
            val lo = data[pos++].toInt() and 0xFF
            val hi = data[pos++].toInt() and 0xFF
            return lo or (hi shl 8)
        }

        fun copyBytesTo(out: GrowingByteBuffer, length: Int) {
            if (length < 0 || pos.toLong() + length.toLong() > data.size.toLong()) {
                throw GradleException("NSIS deflate stored block 数据截断（需要 $length 字节）")
            }
            out.writeBytes(data, pos, length)
            pos += length
        }
    }

    private class GrowingByteBuffer(initialCapacity: Int) {
        private var buf = ByteArray(initialCapacity.coerceIn(1024, MAX_INFLATE_OUTPUT_BYTES))
        private var size = 0

        fun writeByte(value: Int) {
            ensureCapacity(size.toLong() + 1L)
            buf[size++] = value.toByte()
        }

        fun writeBytes(src: ByteArray, offset: Int, length: Int) {
            ensureCapacity(size.toLong() + length.toLong())
            System.arraycopy(src, offset, buf, size, length)
            size += length
        }

        fun copyBackReference(distance: Int, length: Int) {
            if (distance <= 0 || distance > size) {
                throw GradleException("NSIS deflate 回溯距离非法：distance=$distance, size=$size")
            }
            ensureCapacity(size.toLong() + length.toLong())
            var src = size - distance
            var dst = size
            repeat(length) {
                buf[dst++] = buf[src++]
            }
            size = dst
        }

        fun toByteArray(): ByteArray = buf.copyOf(size)

        private fun ensureCapacity(requiredLong: Long) {
            if (requiredLong > MAX_INFLATE_OUTPUT_BYTES.toLong()) {
                throw GradleException("NSIS deflate 输出超过安全上限（$MAX_INFLATE_OUTPUT_BYTES 字节）")
            }
            val required = requiredLong.toInt()
            if (required <= buf.size) return
            var next = buf.size.toLong()
            while (next < requiredLong) {
                next = minOf(next shl 1, MAX_INFLATE_OUTPUT_BYTES.toLong())
            }
            buf = buf.copyOf(next.toInt())
        }
    }

    private class HuffmanTree(
        private val maxBits: Int,
        private val counts: IntArray,
        private val symbols: IntArray
    ) {
        fun decode(reader: BitReader): Int {
            var code = 0
            var first = 0
            var index = 0
            for (len in 1..maxBits) {
                code = (code shl 1) or reader.readBits(1)
                val count = counts[len]
                if (code - count < first) {
                    return symbols[index + (code - first)]
                }
                index += count
                first = (first + count) shl 1
            }
            throw GradleException("NSIS deflate 无法解码 Huffman 符号")
        }

        companion object {
            fun build(lengths: IntArray): HuffmanTree {
                var maxBits = 0
                for (len in lengths) {
                    if (len > maxBits) maxBits = len
                }
                val counts = IntArray(maxBits + 1)
                for (len in lengths) {
                    if (len > 0) counts[len]++
                }
                val offsets = IntArray(maxBits + 1)
                var total = 0
                for (len in 1..maxBits) {
                    offsets[len] = total
                    total += counts[len]
                }
                val symbols = IntArray(total)
                for (sym in lengths.indices) {
                    val len = lengths[sym]
                    if (len > 0) {
                        symbols[offsets[len]++] = sym
                    }
                }
                return HuffmanTree(maxBits, counts, symbols)
            }
        }
    }

    private val FIXED_LIT_TREE: HuffmanTree = HuffmanTree.build(
        IntArray(288) { sym ->
            when {
                sym <= 143 -> 8
                sym <= 255 -> 9
                sym <= 279 -> 7
                else -> 8
            }
        }
    )

    private val FIXED_DIST_TREE: HuffmanTree = HuffmanTree.build(IntArray(32) { 5 })

    internal fun newHttpClient(): HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    internal fun fetchRange(client: HttpClient, url: String, start: Long, end: Long): ByteArray {
        return fetchRangeWithUri(client, url, start, end).first
    }

    internal fun fetchRangeWithUri(client: HttpClient, url: String, start: Long, end: Long): Pair<ByteArray, String> {
        if (start < 0L || end < start) {
            throw GradleException("无效的 HTTP Range 范围：bytes=$start-$end")
        }
        val expectedLengthLong = end - start + 1L
        if (expectedLengthLong > MAX_RANGE_BYTES) {
            throw GradleException("单次 HTTP Range 请求超出限制：$expectedLengthLong 字节")
        }
        val expectedLength = expectedLengthLong.toInt()
        var lastError: Exception? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                val request = HttpRequest.newBuilder(URI.create(url))
                    .header("Range", "bytes=$start-$end")
                    .header("User-Agent", "SSOptimizer-Gradle-Build")
                    .timeout(Duration.ofSeconds(60))
                    .GET()
                    .build()
                val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
                val status = response.statusCode()
                val finalUrl = response.uri().toString()
                response.body().use { input ->
                    if (status != 206) {
                        throw IOException("源站未返回 HTTP 206 Partial Content（status=$status，Range bytes=$start-$end）")
                    }
                    val body = input.readNBytes(expectedLength + 1)
                    if (body.size != expectedLength) {
                        throw IOException("HTTP 206 返回长度不匹配：期望 $expectedLength，实际 ${body.size}")
                    }
                    return body to finalUrl
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw GradleException("HTTP Range 下载被中断（$url）", e)
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_ATTEMPTS) {
                    sleepWithInterruptCheck(1500L * attempt, url)
                }
            }
        }
        throw GradleException("HTTP Range 下载失败（$url, bytes=$start-$end）：${lastError?.message}", lastError)
    }

    private fun probeRemoteContentLength(client: HttpClient, url: String): Pair<Long, String> {
        var lastError: Exception? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                val request = HttpRequest.newBuilder(URI.create(url))
                    .header("Range", "bytes=0-0")
                    .header("User-Agent", "SSOptimizer-Gradle-Build")
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build()
                val response = client.send(request, HttpResponse.BodyHandlers.discarding())
                val status = response.statusCode()
                if (status != 206) {
                    throw IOException("源站不支持 Range 探测（status=$status）")
                }
                val contentRange = response.headers().firstValue("Content-Range").orElse("")
                val totalSize = contentRange.substringAfter('/', "").toLongOrNull()
                    ?: throw IOException("Content-Range 无法解析总大小：$contentRange")
                return totalSize to response.uri().toString()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw GradleException("远程文件大小探测被中断（$url）", e)
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_ATTEMPTS) {
                    sleepWithInterruptCheck(1500L * attempt, url)
                }
            }
        }
        throw GradleException("远程文件大小探测失败（$url）：${lastError?.message}", lastError)
    }

    internal fun downloadFile(client: HttpClient, url: String, target: Path) {
        var lastError: Exception? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                val request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "SSOptimizer-Gradle-Build")
                    .timeout(Duration.ofSeconds(120))
                    .GET()
                    .build()
                val response = client.send(request, HttpResponse.BodyHandlers.ofFile(target))
                if (response.statusCode() !in 200..299) {
                    throw IOException("HTTP 状态码 ${response.statusCode()}")
                }
                return
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw GradleException("下载被中断（$url）", e)
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_ATTEMPTS) {
                    sleepWithInterruptCheck(1500L * attempt, url)
                }
            }
        }
        throw GradleException("下载失败（$url）：${lastError?.message}", lastError)
    }

    private fun sleepWithInterruptCheck(millis: Long, url: String) {
        try {
            Thread.sleep(millis)
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
            throw GradleException("下载重试等待被中断（$url）", ie)
        }
    }

    internal fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16384)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return toHex(digest.digest())
    }

    internal fun sha256Hex(bytes: ByteArray): String {
        return toHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(Character.forDigit(v ushr 4, 16))
            sb.append(Character.forDigit(v and 0x0F, 16))
        }
        return sb.toString()
    }

    private fun readNsisString(header: ByteArray, stringsOffset: Int, relativeOffset: Int): String {
        if (relativeOffset <= 0) return ""
        val startLong = stringsOffset.toLong() + relativeOffset.toLong()
        if (startLong < 0L || startLong >= header.size.toLong()) return ""
        val start = startLong.toInt()
        var end = start
        while (end < header.size && header[end] != 0.toByte()) {
            end++
        }
        return String(header, start, end - start, StandardCharsets.ISO_8859_1)
    }

    private fun readIntLE(data: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun readUnsignedIntLE(data: ByteArray, offset: Int): Long =
        readIntLE(data, offset).toLong() and 0xFFFFFFFFL

    private fun readUnsignedShortLE(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
}
