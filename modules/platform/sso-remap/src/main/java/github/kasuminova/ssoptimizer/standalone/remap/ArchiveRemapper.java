package github.kasuminova.ssoptimizer.standalone.remap;

import github.kasuminova.ssoptimizer.util.jvm.ClassHierarchyResolver;
import github.kasuminova.ssoptimizer.util.jvm.StackMapTableValidator;
import net.fabricmc.tinyremapper.InputTag;
import net.fabricmc.tinyremapper.TinyRemapper;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class ArchiveRemapper {

    private static final System.Logger LOG = System.getLogger(ArchiveRemapper.class.getName());

    private ArchiveRemapper() {
    }

    static void remap(final Path mappingFile, final List<Source> sources, final List<Path> hierarchyPaths,
                      final List<Path> namedPaths, final List<Path> order, final Path output)
            throws IOException {
        remap(mappingFile, sources, hierarchyPaths, namedPaths, Map.of(), order, output);
    }

    /**
     * 仅对 sources 中的归档执行重映射与写出；contextObfToNamed 中的其他 obf 归档（键为原始 obf 路径，值为对应已缓存的 named 路径）
     * 仅参与类归属、TinyRemapper 类路径与 ClassHierarchy 公共超类解析。
     */
    static void remap(final Path mappingFile, final List<Source> sources, final List<Path> hierarchyPaths,
                      final List<Path> namedPaths, final Map<Path, Path> contextObfToNamed, final List<Path> order,
                      final Path output)
            throws IOException {
        final MappingProjection mapping = MappingProjection.read(mappingFile);
        final var byPath = new HashMap<Path, Source>();
        for (Source source : sources) {
            byPath.put(source.original(), source);
        }
        final var namedSet = new HashSet<>(namedPaths);
        final var hierarchy = new ClassHierarchy();
        final var owners = new HashMap<String, Path>();
        for (Path path : hierarchyPaths) {
            ArchiveEntries.readClasses(path, (entry, bytes) -> {
                if (!ModuleMetadata.isDescriptor(entry)) {
                    owners.putIfAbsent(ArchiveEntries.className(entry), path);
                    hierarchy.add(bytes, ArchiveEntries.release(entry), path.toString());
                }
            });
        }

        final var namedHeaders = new TreeMap<String, byte[]>();
        final var descriptors = new HashMap<Source, Map<String, byte[]>>();
        final var originalEntries = new HashMap<Source, Set<String>>();
        final var classInputs = new LinkedHashMap<Source, Path>();
        final var extraObfClassPath = new ArrayList<Path>();
        final Path outputParent = Objects.requireNonNull(output.toAbsolutePath().getParent(), "output parent");
        final @Nullable ClassHierarchy[] obfHierarchyRef = {null};
        int inputIndex = 0;

        for (Path path : order) {
            final Source source = byPath.get(path);
            if (source == null) {
                if (namedSet.contains(path)) {
                    ArchiveEntries.readClasses(path, (entry, bytes) -> {
                        if (ModuleMetadata.isDescriptor(entry)) {
                            return;
                        }
                        final Path owner = owners.computeIfAbsent(ArchiveEntries.className(entry), ignored -> path);
                        if (!owner.equals(path)) {
                            return;
                        }
                        hierarchy.add(bytes, ArchiveEntries.release(entry), path.toString());
                        namedHeaders.putIfAbsent(entry, NamedHierarchy.header(bytes));
                    });
                } else if (contextObfToNamed.containsKey(path)) {
                    ArchiveEntries.readClasses(path, (entry, bytes) -> {
                        if (ModuleMetadata.isDescriptor(entry)) {
                            return;
                        }
                        final String target = mapping.mapClass(ArchiveEntries.className(entry));
                        owners.putIfAbsent(target, path);
                    });
                    final Path namedArchive = contextObfToNamed.get(path);
                    if (namedArchive != null && Files.isRegularFile(namedArchive)) {
                        ArchiveEntries.readClasses(namedArchive, (entry, bytes) -> {
                            if (!ModuleMetadata.isDescriptor(entry)) {
                                hierarchy.add(bytes, ArchiveEntries.release(entry), namedArchive.toString());
                            }
                        });
                    }
                    extraObfClassPath.add(path);
                }
                continue;
            }
            final var modules = new TreeMap<String, byte[]>();
            final Set<String> entries = new HashSet<>();
            final Path classes = outputParent.resolve("classes-" + (inputIndex++) + "-" + source.outputName());
            try (var filtered = new ZipOutputStream(Files.newOutputStream(classes))) {
                final CRC32 crc = new CRC32();
                ArchiveEntries.readClasses(path, (entry, bytes) -> {
                    if (ModuleMetadata.isDescriptor(entry)) {
                        modules.put(entry, bytes);
                        return;
                    }
                    final String target = mapping.mapClass(ArchiveEntries.className(entry));
                    if (!owners.computeIfAbsent(target, ignored -> path).equals(path) || !entries.add(entry)) {
                        return;
                    }
                    byte[] inputBytes = bytes;
                    if (source.mod()) {
                        final String malformedReason = StackMapTableValidator.findMalformedReason(bytes);
                        if (malformedReason != null) {
                            try {
                                ClassHierarchy obfHierarchy = obfHierarchyRef[0];
                                if (obfHierarchy == null) {
                                    obfHierarchy = buildObfHierarchy(hierarchyPaths, order, namedSet);
                                    obfHierarchyRef[0] = obfHierarchy;
                                }
                                inputBytes = BytecodeRepair.repairMalformedStackMapTable(
                                        bytes, obfHierarchy, ArchiveEntries.release(entry));
                                LOG.log(System.Logger.Level.WARNING,
                                        "检测到模组类 StackMapTable 损坏，已自动重建帧表: " + path + "!" + entry + " (" + malformedReason + ")");
                            } catch (RuntimeException failure) {
                                throw new PreparationException.Conflict(
                                        "StackMapTable repair failed for " + path + "!" + entry + " (" + malformedReason + "): "
                                                + failure.getMessage(),
                                        failure);
                            }
                        }
                    }
                    putStored(filtered, crc, entry, inputBytes);
                });
            }
            descriptors.put(source, modules);
            originalEntries.put(source, entries);
            classInputs.put(source, classes);
        }

        final int threads = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        final TinyRemapper remapper = TinyRemapper.newRemapper()
                .withMappings(mapping.provider())
                .ignoreConflicts(false)
                .ignoreFieldDesc(false)
                .renameInvalidLocals(true)
                .rebuildSourceFilenames(true)
                .removeFrames(false)
                .fixPackageAccess(true)
                .threads(threads)
                .build();
        final Map<Source, Map<String, byte[]>> transformed = new LinkedHashMap<>();
        try {
            final List<Path> analysisPaths = new ArrayList<>();
            if (!namedHeaders.isEmpty()) {
                analysisPaths.add(NamedHierarchy.project(mapping, namedHeaders, hierarchyPaths,
                        outputParent.resolve("named-hierarchy.jar")));
            }
            analysisPaths.addAll(hierarchyPaths);
            analysisPaths.addAll(extraObfClassPath);
            if (!analysisPaths.isEmpty()) {
                remapper.readClassPath(analysisPaths.toArray(Path[]::new));
            }
            final Map<Source, InputTag> tags = new LinkedHashMap<>();
            for (Source source : sources) {
                final InputTag tag = remapper.createInputTag();
                tags.put(source, tag);
                remapper.readInputs(tag, Objects.requireNonNull(classInputs.get(source)));
            }
            for (Source source : sources) {
                final Map<String, byte[]> classes = new ConcurrentHashMap<>();
                remapper.apply((name, bytes) -> {
                    final String entry = (name.startsWith("/META-INF/versions/") ? name.substring(1) : name) + ".class";
                    classes.put(entry, bytes);
                }, Objects.requireNonNull(tags.get(source)));
                transformed.put(source, classes);
                classes.forEach((entry, bytes) -> hierarchy.add(bytes, ArchiveEntries.release(entry),
                        source.original() + "!" + entry));
            }
        } catch (RuntimeException error) {
            throw new PreparationException.Conflict("Remapping failed for " + sources.stream().map(Source::original).toList()
                    + ": " + error.getMessage(), error);
        } finally {
            remapper.finish();
        }

        for (Source source : sources) {
            final boolean mod = source.mod();
            final Map<String, byte[]> sourceClasses = Objects.requireNonNull(transformed.get(source));
            final Map<String, byte[]> repairedMap = new ConcurrentHashMap<>(sourceClasses.size());
            try {
                sourceClasses.entrySet().parallelStream().forEach(entry -> {
                    try {
                        repairedMap.put(entry.getKey(),
                                BytecodeRepair.rewrite(entry.getValue(), hierarchy, ArchiveEntries.release(entry.getKey()), mapping, mod));
                    } catch (RuntimeException error) {
                        throw new RepairFailure(source.original() + "!" + entry.getKey(), error);
                    }
                });
            } catch (RepairFailure failure) {
                throw new PreparationException.Conflict("Bytecode repair failed for " + failure.where
                        + ": " + failure.cause.getMessage(), failure.cause);
            }
            final Map<String, byte[]> repaired = new TreeMap<>(repairedMap);
            final Map<String, byte[]> sourceDescriptors = Objects.requireNonNull(descriptors.get(source));
            final Set<String> sourceEntries = Objects.requireNonNull(originalEntries.get(source));
            for (var descriptor : sourceDescriptors.entrySet()) {
                try {
                    repaired.put(descriptor.getKey(), ModuleMetadata.rewrite(descriptor.getValue(), sourceEntries, mapping));
                } catch (RuntimeException error) {
                    throw new PreparationException.Conflict("Module metadata rewrite failed for " + source.original()
                            + "!" + descriptor.getKey() + ": " + error.getMessage(), error);
                }
            }
            write(source, output.resolve(source.outputName()), repaired, mapping);
        }
    }

    private static void write(final Source source, final Path output, final Map<String, byte[]> classes,
                              final MappingProjection mapping)
            throws IOException {
        final Set<String> written = new HashSet<>();
        final CRC32 crc = new CRC32();
        try (ZipFile input = new ZipFile(source.original().toFile());
             ZipOutputStream target = new ZipOutputStream(Files.newOutputStream(output))) {
            final boolean multi = ArchiveEntries.multiRelease(input);
            final ZipEntry originalManifest = ArchiveEntries.manifestEntry(input);
            final Manifest manifest;
            if (originalManifest == null) {
                manifest = new Manifest();
            } else {
                try (var stream = input.getInputStream(originalManifest)) {
                    manifest = new Manifest(stream);
                }
            }
            final Attributes attributes = manifest.getMainAttributes();
            attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            ArchiveEntries.stripDigests(attributes);
            manifest.getEntries().values().forEach(ArchiveEntries::stripDigests);
            for (String name : List.of("Main-Class", "Premain-Class", "Agent-Class", "Launcher-Agent-Class")) {
                final String value = attributes.getValue(name);
                if (value != null) {
                    attributes.putValue(name, mapping.mapClass(value.replace('.', '/')).replace('/', '.'));
                }
            }
            attributes.putValue(ArchiveEntries.NAMESPACE, "named");
            attributes.putValue("SSOptimizer-Remap-ABI", ArchivePreparation.REMAP_ABI);
            final ByteArrayOutputStream manifestBytes = new ByteArrayOutputStream();
            manifest.write(manifestBytes);
            put(target, crc, written, "META-INF/MANIFEST.MF", manifestBytes.toByteArray(), source.original());
            for (var entry : classes.entrySet()) {
                put(target, crc, written, entry.getKey(), entry.getValue(), source.original());
            }
            final var entries = input.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.endsWith(".class") && (ArchiveEntries.visible(name, multi) || ModuleMetadata.isDescriptor(name))
                        || ArchiveEntries.isManifest(name)
                        || ArchiveEntries.invalidSignature(name)) {
                    continue;
                }
                byte[] bytes;
                try (var stream = input.getInputStream(entry)) {
                    bytes = stream.readAllBytes();
                }
                if (name.startsWith("META-INF/services/")) {
                    name = "META-INF/services/" + mapping.mapClass(name.substring(18).replace('.', '/')).replace('/', '.');
                    bytes = serviceProviders(bytes, mapping);
                }
                put(target, crc, written, name, bytes, source.original());
            }
        }
    }

    static byte[] serviceProviders(final byte[] bytes, final MappingProjection mapping) {
        final String text = new String(bytes, StandardCharsets.UTF_8);
        final StringBuilder output = new StringBuilder();
        for (String line : text.split("\\R", -1)) {
            final int comment = line.indexOf('#');
            final String provider = (comment < 0 ? line : line.substring(0, comment)).trim();
            if (provider.isEmpty()) {
                output.append(line);
            } else {
                output.append(mapping.mapClass(provider.replace('.', '/')).replace('/', '.'));
                if (comment >= 0) {
                    output.append(' ').append(line.substring(comment));
                }
            }
            output.append('\n');
        }
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void put(final ZipOutputStream stream, final CRC32 crc, final Set<String> written, final String name,
                            final byte[] bytes, final Path origin)
            throws IOException {
        ArchiveEntries.validateName(name);
        for (int slash = name.indexOf('/'); slash >= 0; slash = name.indexOf('/', slash + 1)) {
            final String directory = name.substring(0, slash + 1);
            if (written.contains(directory.substring(0, directory.length() - 1))) {
                throw new PreparationException.Conflict("Output file/directory collision in " + origin + ": " + directory);
            }
            if (written.add(directory)) {
                final ZipEntry directoryEntry = new ZipEntry(directory);
                directoryEntry.setTime(0);
                directoryEntry.setMethod(ZipEntry.STORED);
                directoryEntry.setSize(0);
                directoryEntry.setCompressedSize(0);
                directoryEntry.setCrc(0);
                stream.putNextEntry(directoryEntry);
                stream.closeEntry();
            }
        }
        if (name.endsWith("/")) {
            return;
        }
        if (written.contains(name + "/") || !written.add(name)) {
            throw new PreparationException.Conflict("Output resource collision in " + origin + ": " + name);
        }
        putStored(stream, crc, name, bytes);
    }

    private static void putStored(final ZipOutputStream stream, final CRC32 crc, final String name,
                                  final byte[] bytes)
            throws IOException {
        final ZipEntry entry = new ZipEntry(name);
        entry.setTime(0);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        entry.setCompressedSize(bytes.length);
        crc.reset();
        crc.update(bytes);
        entry.setCrc(crc.getValue());
        stream.putNextEntry(entry);
        stream.write(bytes);
        stream.closeEntry();
    }

    private static ClassHierarchy buildObfHierarchy(final List<Path> hierarchyPaths,
                                                    final List<Path> order,
                                                    final Set<Path> namedSet)
            throws IOException {
        final ClassHierarchy obfHierarchy = new ClassHierarchy();
        for (Path path : hierarchyPaths) {
            addArchiveHeadersSafely(obfHierarchy, path);
        }
        for (Path path : order) {
            // namedSet 中的归档属于 named 命名空间，跳过以免与 obf 内部名混杂。
            if (namedSet.contains(path)) {
                continue;
            }
            addArchiveHeadersSafely(obfHierarchy, path);
        }
        return obfHierarchy;
    }

    private static void addArchiveHeadersSafely(final ClassHierarchy target, final Path archive) throws IOException {
        ArchiveEntries.readClasses(archive, (entry, bytes) -> {
            if (ModuleMetadata.isDescriptor(entry)) {
                return;
            }
            if (ClassHierarchyResolver.parseHeader(bytes) == null) {
                LOG.log(System.Logger.Level.WARNING, "构建 obf 类层级时跳过类头损坏条目: " + archive + "!" + entry);
                return;
            }
            try {
                target.add(bytes, ArchiveEntries.release(entry), archive.toString());
            } catch (RuntimeException invalid) {
                LOG.log(System.Logger.Level.WARNING, "构建 obf 类层级时跳过无法解析的类条目: " + archive + "!" + entry, invalid);
            }
        });
    }

    private static final class RepairFailure extends RuntimeException {

        final String           where;
        final RuntimeException cause;

        RepairFailure(final String where, final RuntimeException cause) {
            super(cause);
            this.where = where;
            this.cause = cause;
        }

    }

    record Source(
            Path original,
            boolean mod,
            String outputName
    ) {
    }

}
