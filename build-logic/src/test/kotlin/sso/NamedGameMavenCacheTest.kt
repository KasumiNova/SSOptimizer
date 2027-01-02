package sso

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

class NamedGameMavenCacheTest {

    @Test
    fun computeVersionSeparatesSourcesToggleAndTracksInputs(@TempDir tempDir: Path) {
        val mappingA = tempDir.resolve("a.tiny").also { Files.writeString(it, "tiny\t2\t0\tobf\tnamed\n") }
        val mappingB = tempDir.resolve("b.tiny").also { Files.writeString(it, "tiny\t2\t0\tobf\tnamed\nc\ta\tb\n") }
        val coreFp = mapOf(
            "starfarer_obf.jar" to "1111",
            "starfarer.api.jar" to "2222",
            "fs.common_obf.jar" to "3333",
            "fs.sound_obf.jar" to "4444"
        )

        val withSources = NamedGameMavenCache.computeVersion(
            abi = "windows-0985-rc10",
            mappingFile = mappingA.toFile(),
            obfCoreFingerprint = coreFp,
            sanitizerVersion = "1",
            withSources = true,
            vineflowerVersion = "1.12.0",
            decompilerOptionsVersion = "2"
        )
        val withoutSources = NamedGameMavenCache.computeVersion(
            abi = "windows-0985-rc10",
            mappingFile = mappingA.toFile(),
            obfCoreFingerprint = coreFp,
            sanitizerVersion = "1",
            withSources = false,
            vineflowerVersion = "1.12.0",
            decompilerOptionsVersion = "2"
        )
        val mappingChanged = NamedGameMavenCache.computeVersion(
            abi = "windows-0985-rc10",
            mappingFile = mappingB.toFile(),
            obfCoreFingerprint = coreFp,
            sanitizerVersion = "1",
            withSources = true,
            vineflowerVersion = "1.12.0",
            decompilerOptionsVersion = "2"
        )
        val decompilerChanged = NamedGameMavenCache.computeVersion(
            abi = "windows-0985-rc10",
            mappingFile = mappingA.toFile(),
            obfCoreFingerprint = coreFp,
            sanitizerVersion = "1",
            withSources = true,
            vineflowerVersion = "1.13.0",
            decompilerOptionsVersion = "2"
        )
        val reorderedCoreFp = NamedGameMavenCache.computeVersion(
            abi = "windows-0985-rc10",
            mappingFile = mappingA.toFile(),
            obfCoreFingerprint = coreFp.entries.reversed().associate { it.key to it.value },
            sanitizerVersion = "1",
            withSources = true,
            vineflowerVersion = "1.12.0",
            decompilerOptionsVersion = "2"
        )

        assertTrue(withSources.startsWith("windows-0985-rc10-"))
        assertTrue(withSources.endsWith("-src"))
        assertFalse(withoutSources.endsWith("-src"))
        assertNotEquals(withSources, withoutSources)
        assertNotEquals(withSources, mappingChanged)
        assertNotEquals(withSources, decompilerChanged)
        assertEquals(withSources, reorderedCoreFp)
    }

    @Test
    fun entryCacheKeyIsOrderIndependentForExternalCoreDependencies() {
        val first = VineflowerDecompiler.computeEntryCacheKey(
            jarName = "starfarer_obf.jar",
            jarSha256 = "aaaa",
            depCoreHashes = listOf("starfarer.api.jar" to "bbbb", "fs.common_obf.jar" to "cccc"),
            vineflowerVersion = "1.12.0",
            optionsVersion = "2"
        )
        val second = VineflowerDecompiler.computeEntryCacheKey(
            jarName = "starfarer_obf.jar",
            jarSha256 = "aaaa",
            depCoreHashes = listOf("fs.common_obf.jar" to "cccc", "starfarer.api.jar" to "bbbb"),
            vineflowerVersion = "1.12.0",
            optionsVersion = "2"
        )
        val mutatedDep = VineflowerDecompiler.computeEntryCacheKey(
            jarName = "starfarer_obf.jar",
            jarSha256 = "aaaa",
            depCoreHashes = listOf("fs.common_obf.jar" to "dddd", "starfarer.api.jar" to "bbbb"),
            vineflowerVersion = "1.12.0",
            optionsVersion = "2"
        )

        assertTrue(first.matches(Regex("[0-9a-f]+")))
        assertEquals(first, second)
        assertNotEquals(first, mutatedDep)
    }

    @Test
    fun renderPomProducesValidMavenPomXml() {
        val pomXml = NamedGameMavenCache.renderPom("starsector.named", "starfarer-obf", "windows-0985-rc10-deadbeefcafe-src")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(ByteArrayInputStream(pomXml.toByteArray(StandardCharsets.UTF_8)))

        assertEquals("project", doc.documentElement.localName)
        assertEquals("starsector.named", doc.getElementsByTagName("groupId").item(0).textContent)
        assertEquals("starfarer-obf", doc.getElementsByTagName("artifactId").item(0).textContent)
        assertEquals("windows-0985-rc10-deadbeefcafe-src", doc.getElementsByTagName("version").item(0).textContent)
        assertEquals("jar", doc.getElementsByTagName("packaging").item(0).textContent)
    }

}
