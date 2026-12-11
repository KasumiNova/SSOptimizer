package sso

import net.fabricmc.mappingio.MappingReader
import net.fabricmc.mappingio.tree.MemoryMappingTree
import net.fabricmc.tinyremapper.InputTag
import net.fabricmc.tinyremapper.TinyRemapper
import net.fabricmc.tinyremapper.TinyUtils
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.Attributes
import java.util.jar.Manifest
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 使用 TinyRemapper 将本地原版 Starsector 核心 JAR 从 obf 重映射为 named，
 * 并同步清洗非法 JVM 成员标识符，产出增量缓存至 build/game-workspace/<abi>/named/。
 */
abstract class PrepareNamedGameJarsTask : DefaultTask() {
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mappingFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val obfCoreJars: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val libraryJars: ConfigurableFileCollection

    @get:Input
    abstract val sanitizerVersion: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun prepare() {
        val mapping = mappingFile.orNull?.asFile
        if (mapping == null || !mapping.isFile) {
            throw GradleException(
                "未找到可用的映射文件：${mapping?.absolutePath ?: "<未配置>"}。\n" +
                    "请通过以下任一方式提供映射文件：\n" +
                    "  1. -Pssoptimizer.mapping=<路径> 或环境变量 SSOPTIMIZER_MAPPING\n" +
                    "  2. -Pssoptimizer.privateMappingDir=<目录> / SSOPTIMIZER_PRIVATE_MAPPING_DIR / local.properties\n" +
                    "  3. 公开仓库内置子集 mappings/windows-rc8-subset.tiny.gz"
            )
        }

        val obfByName = obfCoreJars.files.associateBy { it.name }
        val missingCore = GameWorkspaceLayout.CORE_JAR_NAMES.filter { name ->
            val file = obfByName[name]
            file == null || !file.isFile
        }
        if (missingCore.isNotEmpty()) {
            throw GradleException(
                "未找到完整的原版 Starsector 核心 JAR（缺少：${missingCore.joinToString(", ")}）。\n" +
                    "请通过以下任一方式指定本地游戏目录（支持 Windows starsector-core 布局、Linux 根目录布局或纯 JAR 目录）：\n" +
                    "  1. -Pstarsector.gameDir=<Starsector 安装目录>\n" +
                    "  2. 环境变量 SSOPTIMIZER_GAME_DIR=<Starsector 安装目录>\n" +
                    "  3. 项目根 local.properties 中添加 starsector.gameDir=<Starsector 安装目录>\n" +
                    "  4. -Pssoptimizer.obfGameDir=<仅含 4 核心 JAR 的目录>"
            )
        }

        val orderedCoreJars = GameWorkspaceLayout.CORE_JAR_NAMES.map { obfByName.getValue(it) }
        val libraries = libraryJars.files.filter { it.isFile }.sortedBy { it.name }

        val tree = readTinyMapping(mapping.toPath())
        val namedNs = tree.getNamespaceId("named")
        val classMap = HashMap<String, String>(tree.classes.size * 2)
        for (entry in tree.classes) {
            val src = entry.srcName
            val dst = entry.getDstName(namedNs) ?: src
            classMap[src] = dst
        }

        val hierarchy = SimpleClassHierarchy()
        for (lib in libraries) {
            indexArchiveHierarchy(lib, hierarchy)
        }

        val outDirFile = outputDir.get().asFile
        outDirFile.mkdirs()
        val tempDir = Files.createTempDirectory(outDirFile.toPath(), ".prepare-named-")
        try {
            val owners = HashMap<String, File>()
            val filteredInputs = LinkedHashMap<File, Path>()
            for ((index, coreJar) in orderedCoreJars.withIndex()) {
                val filtered = tempDir.resolve("input-$index-${coreJar.name}")
                filterJarClasses(coreJar, filtered, classMap, owners)
                filteredInputs[coreJar] = filtered
            }

            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            val remapper = TinyRemapper.newRemapper()
                .withMappings(TinyUtils.createMappingProvider(tree, "obf", "named"))
                .ignoreConflicts(false)
                .ignoreFieldDesc(false)
                .renameInvalidLocals(true)
                .rebuildSourceFilenames(true)
                .removeFrames(false)
                .fixPackageAccess(true)
                .threads(threads)
                .build()

            val remappedByJar = LinkedHashMap<File, ConcurrentHashMap<String, ByteArray>>()
            try {
                if (libraries.isNotEmpty()) {
                    remapper.readClassPath(*libraries.map { it.toPath() }.toTypedArray())
                }
                val tags = LinkedHashMap<File, InputTag>()
                for ((coreJar, filteredPath) in filteredInputs) {
                    val tag = remapper.createInputTag()
                    tags[coreJar] = tag
                    remapper.readInputs(tag, filteredPath)
                }
                for ((coreJar, tag) in tags) {
                    val classes = ConcurrentHashMap<String, ByteArray>()
                    remapper.apply({ name, bytes ->
                        val entryName = (if (name.startsWith("/META-INF/versions/")) name.substring(1) else name) + ".class"
                        classes[entryName] = bytes
                    }, tag)
                    classes.values.forEach { hierarchy.addClassBytes(it) }
                    remappedByJar[coreJar] = classes
                }
            } finally {
                remapper.finish()
            }

            for ((coreJar, classes) in remappedByJar) {
                val sanitized = ConcurrentHashMap<String, ByteArray>(classes.size)
                classes.entries.parallelStream().forEach { (entryName, bytes) ->
                    try {
                        sanitized[entryName] = GameBytecodeSanitizer.sanitize(bytes, hierarchy)
                    } catch (e: RuntimeException) {
                        throw GradleException("清洗游戏类失败：${coreJar.name}!$entryName：${e.message}", e)
                    }
                }
                val orderedClasses = TreeMap(sanitized)
                val targetFile = File(outDirFile, coreJar.name).toPath()
                val staging = tempDir.resolve("out-${coreJar.name}")
                writeNamedJar(coreJar, staging, orderedClasses, classMap)
                Files.move(staging, targetFile, StandardCopyOption.REPLACE_EXISTING)
            }

            logger.lifecycle("✓ 已生成 4 个 named 游戏 JAR -> ${outDirFile.absolutePath}")
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    private fun readTinyMapping(path: Path): MemoryMappingTree {
        val tree = MemoryMappingTree()
        BufferedInputStream(Files.newInputStream(path)).use { raw ->
            raw.mark(2)
            val gzipped = raw.read() == 0x1f && raw.read() == 0x8b
            raw.reset()
            val stream = if (gzipped) GZIPInputStream(raw) else raw
            InputStreamReader(stream, StandardCharsets.UTF_8).use { reader ->
                MappingReader.read(reader, tree)
            }
        }
        if (tree.srcNamespace != "obf" || !tree.dstNamespaces.contains("named")) {
            throw GradleException("映射文件命名空间不符合预期（需要 obf -> named）：$path")
        }
        return tree
    }

    private fun indexArchiveHierarchy(jar: File, hierarchy: SimpleClassHierarchy) {
        ZipFile(jar).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (entry.isDirectory || !name.endsWith(".class") || isModuleDescriptor(name)) {
                    continue
                }
                if (name.startsWith("META-INF/versions/")) {
                    continue
                }
                zip.getInputStream(entry).use { stream ->
                    hierarchy.addClassBytes(stream.readAllBytes())
                }
            }
        }
    }

    private fun filterJarClasses(
        sourceJar: File,
        filteredPath: Path,
        classMap: Map<String, String>,
        owners: MutableMap<String, File>
    ) {
        val crc = CRC32()
        val seenEntries = HashSet<String>()
        ZipFile(sourceJar).use { zip ->
            ZipOutputStream(Files.newOutputStream(filteredPath)).use { out ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (entry.isDirectory || !name.endsWith(".class") || isModuleDescriptor(name)) {
                        continue
                    }
                    if (name.startsWith("META-INF/versions/")) {
                        continue
                    }
                    val internalName = name.removeSuffix(".class")
                    val targetName = classMap[internalName] ?: internalName
                    val owner = owners.putIfAbsent(targetName, sourceJar)
                    if (owner != null && owner != sourceJar) {
                        continue
                    }
                    if (!seenEntries.add(name)) {
                        continue
                    }
                    val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                    putStored(out, crc, name, bytes)
                }
            }
        }
    }

    private fun writeNamedJar(
        sourceJar: File,
        targetPath: Path,
        classes: Map<String, ByteArray>,
        classMap: Map<String, String>
    ) {
        val written = HashSet<String>()
        val crc = CRC32()
        ZipFile(sourceJar).use { zip ->
            ZipOutputStream(Files.newOutputStream(targetPath)).use { out ->
                val originalManifest = zip.getEntry("META-INF/MANIFEST.MF")
                val manifest = if (originalManifest != null) {
                    zip.getInputStream(originalManifest).use { Manifest(it) }
                } else {
                    Manifest()
                }
                val attrs = manifest.mainAttributes
                attrs[Attributes.Name.MANIFEST_VERSION] = "1.0"
                stripDigests(attrs)
                manifest.entries.values.forEach(::stripDigests)
                for (key in listOf("Main-Class", "Premain-Class", "Agent-Class", "Launcher-Agent-Class")) {
                    val value = attrs.getValue(key)
                    if (value != null) {
                        val mapped = classMap[value.replace('.', '/')] ?: value.replace('.', '/')
                        attrs.putValue(key, mapped.replace('/', '.'))
                    }
                }
                attrs.putValue("SSOptimizer-Namespace", "named")
                val manifestBytes = ByteArrayOutputStream()
                manifest.write(manifestBytes)
                putEntry(out, crc, written, "META-INF/MANIFEST.MF", manifestBytes.toByteArray())

                for ((entryName, bytes) in classes) {
                    putEntry(out, crc, written, entryName, bytes)
                }

                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    var name = entry.name
                    if (entry.isDirectory) {
                        continue
                    }
                    if (name.endsWith(".class") || name.equals("META-INF/MANIFEST.MF", ignoreCase = true) || isSignatureFile(name)) {
                        continue
                    }
                    var bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                    if (name.startsWith("META-INF/services/")) {
                        val serviceName = name.substring("META-INF/services/".length).replace('.', '/')
                        val mappedService = (classMap[serviceName] ?: serviceName).replace('/', '.')
                        name = "META-INF/services/$mappedService"
                        bytes = remapServiceProviders(bytes, classMap)
                    }
                    if (name !in written) {
                        putEntry(out, crc, written, name, bytes)
                    }
                }
            }
        }
    }

    private fun remapServiceProviders(bytes: ByteArray, classMap: Map<String, String>): ByteArray {
        val text = String(bytes, StandardCharsets.UTF_8)
        val output = StringBuilder()
        for (line in text.split(Regex("\\R"))) {
            val comment = line.indexOf('#')
            val provider = (if (comment < 0) line else line.substring(0, comment)).trim()
            if (provider.isEmpty()) {
                output.append(line)
            } else {
                val internal = provider.replace('.', '/')
                val mapped = (classMap[internal] ?: internal).replace('/', '.')
                output.append(mapped)
                if (comment >= 0) {
                    output.append(' ').append(line.substring(comment))
                }
            }
            output.append('\n')
        }
        return output.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun putEntry(out: ZipOutputStream, crc: CRC32, written: MutableSet<String>, name: String, bytes: ByteArray) {
        var slash = name.indexOf('/')
        while (slash >= 0) {
            val dir = name.substring(0, slash + 1)
            if (written.add(dir)) {
                val dirEntry = ZipEntry(dir)
                dirEntry.time = 0L
                dirEntry.method = ZipEntry.STORED
                dirEntry.size = 0L
                dirEntry.compressedSize = 0L
                dirEntry.crc = 0L
                out.putNextEntry(dirEntry)
                out.closeEntry()
            }
            slash = name.indexOf('/', slash + 1)
        }
        if (name.endsWith("/") || !written.add(name)) {
            return
        }
        putStored(out, crc, name, bytes)
    }

    private fun putStored(out: ZipOutputStream, crc: CRC32, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        entry.time = 0L
        entry.method = ZipEntry.STORED
        entry.size = bytes.size.toLong()
        entry.compressedSize = bytes.size.toLong()
        crc.reset()
        crc.update(bytes)
        entry.crc = crc.value
        out.putNextEntry(entry)
        out.write(bytes)
        out.closeEntry()
    }

    private fun isModuleDescriptor(name: String): Boolean {
        return name == "module-info.class" || name.endsWith("/module-info.class")
    }

    private fun isSignatureFile(name: String): Boolean {
        val upper = name.uppercase(Locale.ROOT)
        if (!upper.startsWith("META-INF/")) {
            return false
        }
        val file = upper.substring("META-INF/".length)
        return '/' !in file && (file.startsWith("SIG-") || file.endsWith(".SF") || file.endsWith(".RSA") ||
            file.endsWith(".DSA") || file.endsWith(".EC"))
    }

    private fun stripDigests(attrs: Attributes) {
        attrs.keys.removeIf { key ->
            val upper = key.toString().uppercase(Locale.ROOT)
            upper == "SIGNATURE-VERSION" || upper.endsWith("-DIGEST") || upper.contains("-DIGEST-")
        }
    }
}
