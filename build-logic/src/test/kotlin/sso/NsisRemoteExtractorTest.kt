package sso

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater

class NsisRemoteExtractorTest {

    @Test
    fun parsesPeOverlayOffsetFromSectionTable() {
        val pe = ByteArray(512)
        pe[0] = 'M'.code.toByte()
        pe[1] = 'Z'.code.toByte()
        putIntLE(pe, 0x3C, 0x80)
        pe[0x80] = 'P'.code.toByte()
        pe[0x81] = 'E'.code.toByte()
        putShortLE(pe, 0x80 + 6, 2)
        putShortLE(pe, 0x80 + 20, 0x20)
        val secBase = 0x80 + 24 + 0x20
        // section 0: rawSize=0x1000, rawPtr=0x400 -> end 0x1400
        putIntLE(pe, secBase + 16, 0x1000)
        putIntLE(pe, secBase + 20, 0x400)
        // section 1: rawSize=0x2800, rawPtr=0x1400 -> end 0x3C00
        putIntLE(pe, secBase + 40 + 16, 0x2800)
        putIntLE(pe, secBase + 40 + 20, 0x1400)

        assertEquals(0x3C00L, NsisRemoteExtractor.parsePeOverlayOffset(pe))
    }

    @Test
    fun parsesCoreDirJarOffsetsAndSkipsJreAndSources() {
        val strings = ByteArrayOutputStream()
        strings.write(0) // offset 0 empty
        fun addStr(value: String): Int {
            val off = strings.size()
            strings.write(value.toByteArray(StandardCharsets.ISO_8859_1))
            strings.write(0)
            return off
        }

        val dirRoot = addStr("\$INSTDIR")
        val dirCore = addStr("\$INSTDIR\\starsector-core")
        val dirJre = addStr("\$INSTDIR\\jre\\lib")
        val jarCore = addStr("starfarer_obf.jar")
        val jarSources = addStr("jaxb-api-sources.jar")
        val jarJre = addStr("jrt-fs.jar")
        val txtLicense = addStr("LICENSE.txt")

        val entries = listOf(
            intArrayOf(11, dirRoot, 0, 0, 0, 0, 0),
            intArrayOf(11, dirCore, 0, 0, 0, 0, 0),
            intArrayOf(20, 0, txtLicense, 100, 0, 0, 0),
            intArrayOf(20, 0, jarCore, 2048, 0, 0, 0),
            intArrayOf(20, 0, jarSources, 4096, 0, 0, 0),
            intArrayOf(11, dirJre, 0, 0, 0, 0, 0),
            intArrayOf(20, 0, jarJre, 8192, 0, 0, 0)
        )

        val entriesOffset = 68
        val stringsOffset = entriesOffset + entries.size * 28
        val stringBytes = strings.toByteArray()
        val header = ByteArray(stringsOffset + stringBytes.size)
        putIntLE(header, 4 + 2 * 8, entriesOffset)
        putIntLE(header, 4 + 2 * 8 + 4, entries.size)
        putIntLE(header, 4 + 3 * 8, stringsOffset)
        for ((index, entry) in entries.withIndex()) {
            for (field in 0 until 7) {
                putIntLE(header, entriesOffset + index * 28 + field * 4, entry[field])
            }
        }
        System.arraycopy(stringBytes, 0, header, stringsOffset, stringBytes.size)

        val offsets = NsisRemoteExtractor.parseCoreDirJarOffsets(header)
        assertEquals(mapOf("starfarer_obf.jar" to 2048L), offsets)
    }

    @Test
    fun inflatesNsisStoredBlockWithoutNlenAndStandardDeflate() {
        val part1 = "PK\u0003\u0004hello-nsis-stored-block".toByteArray(StandardCharsets.UTF_8)
        val part2 = "second-final-stored-chunk-0123456789".toByteArray(StandardCharsets.UTF_8)

        val nsisStored = ByteArrayOutputStream()
        // Non-final stored block (0x00) + 2-byte LE length (NO NLEN) + payload
        nsisStored.write(0x00)
        nsisStored.write(part1.size and 0xFF)
        nsisStored.write((part1.size ushr 8) and 0xFF)
        nsisStored.write(part1)
        // Final stored block (0x01) + 2-byte LE length (NO NLEN) + payload
        nsisStored.write(0x01)
        nsisStored.write(part2.size and 0xFF)
        nsisStored.write((part2.size ushr 8) and 0xFF)
        nsisStored.write(part2)

        assertArrayEquals(part1 + part2, NsisRemoteExtractor.inflateNsisDeflate(nsisStored.toByteArray()))

        // Standard raw deflate (dynamic Huffman) must also inflate cleanly.
        val repeated = ("Starsector-SSOptimizer-Deflate-Test-Payload\n".repeat(200)).toByteArray(StandardCharsets.UTF_8)
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(repeated)
        deflater.finish()
        val compOut = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            if (count > 0) compOut.write(buf, 0, count)
        }
        deflater.end()

        assertArrayEquals(repeated, NsisRemoteExtractor.inflateNsisDeflate(compOut.toByteArray()))
    }

    @Test
    fun parsesFossicGamesAndModsApiJson() {
        val gamesJson = """
            [
              {
                "game_allow_direct_download": true,
                "game_releases": [
                  {
                    "is_full_game": true,
                    "platform": "windows",
                    "language": "zh-Hans",
                    "package_type": "self_extracting",
                    "file_name": "starsector_install-0.98.5a-RC10.exe",
                    "download_url": "https://www.fossic.org/wrong-lang"
                  },
                  {
                    "is_full_game": true,
                    "platform": "windows",
                    "language": "en",
                    "package_type": "self_extracting",
                    "file_name": "starsector_install-0.98.5a-RC10.exe",
                    "download_url": "https://www.fossic.org/forum.php?mod=misc&action=gamedownload&aid=115711"
                  }
                ]
              }
            ]
        """.trimIndent()
        assertEquals(
            "https://www.fossic.org/forum.php?mod=misc&action=gamedownload&aid=115711",
            FossicMirrorResolver.parseGameInstallerUrl(gamesJson, "starsector_install-0.98.5a-RC10.exe")
        )

        val modsJson = """
            [
              {
                "mod_id": "shaderLib",
                "mod_allow_direct_download": true,
                "mod_releases": [
                  {
                    "mod_version": "1.12.2",
                    "file_name": "GraphicsLib_1.12.2.zip",
                    "download_url": "https://www.fossic.org/old"
                  },
                  {
                    "mod_version": "1.12.4",
                    "file_name": "[0.98.5][C][前置] 图形前置 [GraphicsLib] 1.12.4.zip",
                    "download_url": "https://www.fossic.org/forum.php?mod=misc&action=moddownload&aid=118100"
                  }
                ]
              }
            ]
        """.trimIndent()
        assertEquals(
            "https://www.fossic.org/forum.php?mod=misc&action=moddownload&aid=118100",
            FossicMirrorResolver.parseModZipUrl(modsJson, "shaderLib", "1.12.4")
        )
    }

    @Test
    fun findsZipEntryLocationInCentralDirectory() {
        val entryName = "GraphicsLib/jars/Graphics.jar".toByteArray(StandardCharsets.UTF_8)
        val cd = ByteArray(46 + entryName.size)
        putIntLE(cd, 0, 0x02014B50)
        putShortLE(cd, 10, 8)
        putIntLE(cd, 16, 0x12345678)
        putIntLE(cd, 20, 209713)
        putIntLE(cd, 24, 220460)
        putShortLE(cd, 28, entryName.size)
        putIntLE(cd, 42, 65536)
        System.arraycopy(entryName, 0, cd, 46, entryName.size)

        val loc = NsisRemoteExtractor.findZipEntryInCentralDirectory(cd, "GraphicsLib/jars/Graphics.jar")
        assertEquals(8, loc?.compressionMethod)
        assertEquals(0x12345678L, loc?.crc32)
        assertEquals(209713L, loc?.compressedSize)
        assertEquals(220460L, loc?.uncompressedSize)
        assertEquals(65536L, loc?.localHeaderOffset)
    }

    @Test
    fun rejectsTruncatedCentralDirectoryAndUnsafeNsisJarPath() {
        val truncatedCd = ByteArray(46)
        putIntLE(truncatedCd, 0, 0x02014B50)
        putShortLE(truncatedCd, 28, 32)
        assertThrows(GradleException::class.java) {
            NsisRemoteExtractor.findZipEntryInCentralDirectory(truncatedCd, "GraphicsLib/jars/Graphics.jar")
        }

        val strings = ByteArrayOutputStream()
        strings.write(0)
        val dirCore = strings.size()
        strings.write("\$INSTDIR\\starsector-core".toByteArray(StandardCharsets.ISO_8859_1))
        strings.write(0)
        val badName = strings.size()
        strings.write("../escape.jar".toByteArray(StandardCharsets.ISO_8859_1))
        strings.write(0)
        val entriesOffset = 68
        val stringsOffset = entriesOffset + 2 * 28
        val header = ByteArray(stringsOffset + strings.size())
        putIntLE(header, 4 + 2 * 8, entriesOffset)
        putIntLE(header, 4 + 2 * 8 + 4, 2)
        putIntLE(header, 4 + 3 * 8, stringsOffset)
        putIntLE(header, entriesOffset, 11)
        putIntLE(header, entriesOffset + 4, dirCore)
        putIntLE(header, entriesOffset + 28, 20)
        putIntLE(header, entriesOffset + 28 + 8, badName)
        System.arraycopy(strings.toByteArray(), 0, header, stringsOffset, strings.size())

        assertThrows(GradleException::class.java) {
            NsisRemoteExtractor.parseCoreDirJarOffsets(header)
        }
    }

    private fun putIntLE(buf: ByteArray, offset: Int, value: Int) {
        ByteBuffer.wrap(buf, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
    }

    private fun putShortLE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

}
