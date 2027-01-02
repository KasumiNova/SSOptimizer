package github.kasuminova.ssoglib.pipeline;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public final class SpecJsonMetadataReader {

    private static final Logger LOGGER = Logger.getLogger(SpecJsonMetadataReader.class);

    private static final int MAX_WORKERS = 16;

    private static final int PARALLEL_READ_THRESHOLD = 16;
    private static final int MAX_NESTING_DEPTH       = 512;

    private static final String[] SPEC_SUBDIRS = {
            "data/hulls",
            "data/weapons",
            "data/shipsystems"
    };

    public record ShipStyleResult(@Nullable String style, boolean foundOnDisk, boolean parseError) {
    }

    public record WeaponMetaResult(
            @Nullable String turretGunSprite,
            @Nullable String hardpointGunSprite,
            @Nullable Integer numFrames,
            boolean foundOnDisk,
            boolean parseError
    ) {
    }

    public record ProjSpriteResult(@Nullable String sprite, boolean foundOnDisk, boolean parseError) {
    }

    public record BatchResult(
            Map<String, ShipStyleResult> shipStyles,
            Map<String, WeaponMetaResult> weaponMetas,
            Map<String, ProjSpriteResult> projSprites
    ) {
    }

    private record IndexedSpecFile(String relativePath, String lowerPath, Path file) {
    }

    private record RootScanTarget(Path root, List<Path> subdirs) {
    }

    private record SpecIndex(Map<String, Path> exactIndex, Map<String, Path> lowerIndex) {

        @Nullable
        Path resolve(String relativePath) {
            String normalized = ModResourceResolver.normalizeRelativePath(relativePath);
            if (normalized == null) {
                return null;
            }
            Path found = exactIndex.get(normalized);
            if (found != null) {
                return found;
            }
            return lowerIndex.get(normalized.toLowerCase(Locale.ROOT));
        }

    }

    private enum ReadKind {
        SHIP,
        WEAPON,
        PROJ
    }

    private record ReadTask(ReadKind kind, String id, Path file) {
    }

    private SpecJsonMetadataReader() {
    }

    public static BatchResult readBatchForModPaths(@Nullable List<String> enabledModPaths,
                                                   @Nullable List<String> baseHullIds,
                                                   @Nullable List<String> weaponIds,
                                                   @Nullable List<String> mirvIds) {
        List<Path> rootsLowToHigh = NormalBakeExecutor.buildRootsLowToHigh(enabledModPaths);
        return readBatch(rootsLowToHigh, baseHullIds, weaponIds, mirvIds);
    }

    public static BatchResult readBatch(@Nullable List<Path> rootsLowToHigh,
                                        @Nullable List<String> baseHullIds,
                                        @Nullable List<String> weaponIds,
                                        @Nullable List<String> mirvIds) {
        Set<String> uniqueShips = collectNonEmptyIds(baseHullIds);
        Set<String> uniqueWeapons = collectNonEmptyIds(weaponIds);
        Set<String> uniqueMirvs = collectNonEmptyIds(mirvIds);
        if (uniqueShips.isEmpty() && uniqueWeapons.isEmpty() && uniqueMirvs.isEmpty()) {
            return new BatchResult(Map.of(), Map.of(), Map.of());
        }

        List<Path> validRoots = normalizeValidRoots(rootsLowToHigh);
        List<RootScanTarget> scanTargets = collectScanTargets(validRoots);

        int estimatedTotalReads = uniqueShips.size() + uniqueWeapons.size() + uniqueMirvs.size();
        int maxParallelUnits = Math.max(scanTargets.size(), estimatedTotalReads);
        boolean needPool = scanTargets.size() >= 2 || estimatedTotalReads >= PARALLEL_READ_THRESHOLD;
        ExecutorService pool = needPool ? createWorkerPool(maxParallelUnits) : null;
        boolean interrupted = false;
        try {
            SpecIndex specIndex = buildSpecIndex(scanTargets, pool);
            if (Thread.currentThread().isInterrupted()) {
                interrupted = true;
                return new BatchResult(Map.of(), Map.of(), Map.of());
            }

            Map<String, ShipStyleResult> shipStyles = new HashMap<>(mapCapacity(uniqueShips.size()));
            Map<String, WeaponMetaResult> weaponMetas = new HashMap<>(mapCapacity(uniqueWeapons.size()));
            Map<String, ProjSpriteResult> projSprites = new HashMap<>(mapCapacity(uniqueMirvs.size()));

            List<ReadTask> tasks = new ArrayList<>(estimatedTotalReads);

            for (String hullId : uniqueShips) {
                Path file = specIndex.resolve("data/hulls/" + hullId + ".ship");
                if (file != null) {
                    tasks.add(new ReadTask(ReadKind.SHIP, hullId, file));
                } else {
                    shipStyles.put(hullId, new ShipStyleResult(null, false, false));
                }
            }

            for (String weaponId : uniqueWeapons) {
                Path file = specIndex.resolve("data/weapons/" + weaponId + ".wpn");
                if (file == null) {
                    file = specIndex.resolve("data/shipsystems/wpn/" + weaponId + ".wpn");
                }
                if (file != null) {
                    tasks.add(new ReadTask(ReadKind.WEAPON, weaponId, file));
                } else {
                    weaponMetas.put(weaponId, new WeaponMetaResult(null, null, null, false, false));
                }
            }

            for (String mirvId : uniqueMirvs) {
                Path file = specIndex.resolve("data/weapons/proj/" + mirvId + ".proj");
                if (file == null) {
                    file = specIndex.resolve("data/shipsystems/proj/" + mirvId + ".proj");
                }
                if (file != null) {
                    tasks.add(new ReadTask(ReadKind.PROJ, mirvId, file));
                } else {
                    projSprites.put(mirvId, new ProjSpriteResult(null, false, false));
                }
            }

            if (!tasks.isEmpty()) {
                @Nullable Object[] parsedResults = executeReadTasks(tasks, pool);
                for (int i = 0; i < tasks.size(); i++) {
                    ReadTask task = tasks.get(i);
                    Object result = parsedResults[i];
                    if (task.kind() == ReadKind.SHIP) {
                        shipStyles.put(task.id(), result instanceof ShipStyleResult r
                                ? r
                                : new ShipStyleResult(null, true, true));
                    } else if (task.kind() == ReadKind.WEAPON) {
                        weaponMetas.put(task.id(), result instanceof WeaponMetaResult r
                                ? r
                                : new WeaponMetaResult(null, null, null, true, true));
                    } else {
                        projSprites.put(task.id(), result instanceof ProjSpriteResult r
                                ? r
                                : new ProjSpriteResult(null, true, true));
                    }
                }
            }

            interrupted = Thread.currentThread().isInterrupted();
            return new BatchResult(
                    Collections.unmodifiableMap(shipStyles),
                    Collections.unmodifiableMap(weaponMetas),
                    Collections.unmodifiableMap(projSprites)
            );
        } finally {
            if (pool != null) {
                if (interrupted) {
                    pool.shutdownNow();
                } else {
                    pool.shutdown();
                }
            }
        }
    }

    public static ShipStyleResult parseShipStyle(@Nullable String content) {
        if (content == null) {
            return new ShipStyleResult(null, true, true);
        }
        TopLevelScanner scanner = new TopLevelScanner(content);
        return scanner.parseShipStyle();
    }

    public static WeaponMetaResult parseWeaponMeta(@Nullable String content) {
        if (content == null) {
            return new WeaponMetaResult(null, null, null, true, true);
        }
        TopLevelScanner scanner = new TopLevelScanner(content);
        return scanner.parseWeaponMeta();
    }

    public static ProjSpriteResult parseProjSprite(@Nullable String content) {
        if (content == null) {
            return new ProjSpriteResult(null, true, true);
        }
        TopLevelScanner scanner = new TopLevelScanner(content);
        return scanner.parseProjSprite();
    }

    private static ExecutorService createWorkerPool(int workItems) {
        int workers = Math.max(1, Math.min(Math.min(MAX_WORKERS, Runtime.getRuntime().availableProcessors()), workItems));
        AtomicInteger threadId = new AtomicInteger(1);
        return Executors.newFixedThreadPool(workers, runnable -> {
            Thread thread = new Thread(runnable, "SSO-Glib-SpecIO-" + threadId.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    private static List<Path> normalizeValidRoots(@Nullable List<Path> rootsLowToHigh) {
        List<Path> validRoots = new ArrayList<>();
        if (rootsLowToHigh == null) {
            return validRoots;
        }
        for (Path root : rootsLowToHigh) {
            if (root == null) {
                continue;
            }
            Path normalized = root.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized) && !validRoots.contains(normalized)) {
                validRoots.add(normalized);
            }
        }
        return validRoots;
    }

    private static List<RootScanTarget> collectScanTargets(List<Path> validRoots) {
        List<RootScanTarget> targets = new ArrayList<>(validRoots.size());
        for (Path root : validRoots) {
            List<Path> existingSubdirs = null;
            for (String sub : SPEC_SUBDIRS) {
                Path dir = root.resolve(sub);
                if (Files.isDirectory(dir)) {
                    if (existingSubdirs == null) {
                        existingSubdirs = new ArrayList<>(3);
                    }
                    existingSubdirs.add(dir);
                }
            }
            if (existingSubdirs != null) {
                targets.add(new RootScanTarget(root, existingSubdirs));
            }
        }
        return targets;
    }

    private static SpecIndex buildSpecIndex(List<RootScanTarget> scanTargets, @Nullable ExecutorService pool) {
        if (scanTargets.isEmpty()) {
            return new SpecIndex(Map.of(), Map.of());
        }

        List<List<IndexedSpecFile>> perRootEntries;
        if (scanTargets.size() == 1 || pool == null) {
            perRootEntries = new ArrayList<>(scanTargets.size());
            for (RootScanTarget target : scanTargets) {
                perRootEntries.add(scanRootSpecSubdirs(target));
            }
        } else {
            List<Future<List<IndexedSpecFile>>> futures = new ArrayList<>(scanTargets.size());
            for (RootScanTarget target : scanTargets) {
                futures.add(pool.submit(() -> scanRootSpecSubdirs(target)));
            }
            perRootEntries = new ArrayList<>(scanTargets.size());
            for (int i = 0; i < scanTargets.size(); i++) {
                RootScanTarget target = scanTargets.get(i);
                try {
                    perRootEntries.add(futures.get(i).get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    LOGGER.warn("[SSO-GraphicsLib] 并行扫描 Spec 目录被中断，已跳过剩余目录: " + target.root());
                    break;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    LOGGER.warn("[SSO-GraphicsLib] 并行扫描 Spec 目录失败，已跳过: "
                            + target.root() + " (" + cause.getMessage() + ")");
                    perRootEntries.add(List.of());
                }
            }
        }

        int totalFiles = 0;
        for (List<IndexedSpecFile> list : perRootEntries) {
            totalFiles += list.size();
        }
        int capacity = mapCapacity(totalFiles);
        Map<String, Path> exactIndex = new HashMap<>(capacity);
        Map<String, Path> lowerIndex = new HashMap<>(capacity);

        // 严格按低到高优先级合并，确保高优先级模组的 Spec 文件覆盖低优先级。
        for (List<IndexedSpecFile> entries : perRootEntries) {
            for (IndexedSpecFile entry : entries) {
                exactIndex.put(entry.relativePath(), entry.file());
                lowerIndex.put(entry.lowerPath(), entry.file());
            }
        }
        return new SpecIndex(exactIndex, lowerIndex);
    }

    private static List<IndexedSpecFile> scanRootSpecSubdirs(RootScanTarget target) {
        List<IndexedSpecFile> entries = new ArrayList<>(128);
        Path root = target.root();
        for (Path subdir : target.subdirs()) {
            try {
                Files.walkFileTree(subdir, new SimpleFileVisitor<>() {

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (!attrs.isRegularFile()) {
                            return FileVisitResult.CONTINUE;
                        }
                        Path fileName = file.getFileName();
                        if (fileName == null || !isTargetSpecExtension(fileName.toString())) {
                            return FileVisitResult.CONTINUE;
                        }
                        String rel = ModResourceResolver.normalizeRelativePath(root.relativize(file).toString());
                        if (rel != null) {
                            entries.add(new IndexedSpecFile(rel, rel.toLowerCase(Locale.ROOT), file));
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        LOGGER.warn("[SSO-GraphicsLib] 访问 Spec 文件失败，已跳过: " + file + " (" + exc.getMessage() + ")");
                        return FileVisitResult.CONTINUE;
                    }

                });
            } catch (IOException e) {
                LOGGER.warn("[SSO-GraphicsLib] 扫描 Spec 目录失败，已跳过: " + subdir + " (" + e.getMessage() + ")");
            }
        }
        return entries;
    }

    private static boolean isTargetSpecExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return false;
        }
        int extLen = fileName.length() - dot - 1;
        if (extLen == 3) {
            return fileName.regionMatches(true, dot + 1, "wpn", 0, 3);
        }
        if (extLen == 4) {
            return fileName.regionMatches(true, dot + 1, "ship", 0, 4)
                    || fileName.regionMatches(true, dot + 1, "proj", 0, 4);
        }
        return false;
    }

    private static @Nullable Object[] executeReadTasks(List<ReadTask> tasks, @Nullable ExecutorService pool) {
        int total = tasks.size();
        @Nullable Object[] results = new Object[total];
        if (pool == null || total < PARALLEL_READ_THRESHOLD) {
            for (int i = 0; i < total; i++) {
                results[i] = readAndParseSingle(tasks.get(i));
            }
            return results;
        }

        int workerCount = Math.max(1, Math.min(Math.min(MAX_WORKERS, Runtime.getRuntime().availableProcessors()), total));
        AtomicInteger nextIndex = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>(workerCount);
        for (int w = 0; w < workerCount; w++) {
            futures.add(pool.submit(() -> {
                while (true) {
                    int idx = nextIndex.getAndIncrement();
                    if (idx >= total) {
                        break;
                    }
                    results[idx] = readAndParseSingle(tasks.get(idx));
                }
            }));
        }

        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                LOGGER.warn("[SSO-GraphicsLib] 并行读取 Spec JSON 被中断，未完成项将交由原版路径处理");
                break;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                LOGGER.warn("[SSO-GraphicsLib] 并行读取 Spec JSON 工作线程异常: " + cause.getMessage());
            }
        }
        return results;
    }

    private static @Nullable Object readAndParseSingle(ReadTask task) {
        String content;
        try {
            content = Files.readString(task.file(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[SSO-GraphicsLib] 读取 Spec JSON 失败，交由原版加载处理: "
                    + task.file() + " (" + e.getMessage() + ")");
            return null;
        }
        if (task.kind() == ReadKind.SHIP) {
            return parseShipStyle(content);
        }
        if (task.kind() == ReadKind.WEAPON) {
            return parseWeaponMeta(content);
        }
        return parseProjSprite(content);
    }

    private static Set<String> collectNonEmptyIds(@Nullable List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Set.of();
        }
        Set<String> unique = new LinkedHashSet<>(ids.size());
        for (String id : ids) {
            if (id != null && !id.isEmpty()) {
                unique.add(id);
            }
        }
        return unique;
    }

    private static int mapCapacity(int expectedSize) {
        return Math.max(16, (int) (expectedSize / 0.75f) + 1);
    }

    private static final class TopLevelScanner {

        private final String src;
        private final int    len;
        private int          pos;

        private byte @Nullable [] bracketStack;

        private TopLevelScanner(String src) {
            this.src = src;
            this.len = src.length();
            if (len > 0 && src.charAt(0) == '\uFEFF') {
                this.pos = 1;
            }
        }

        private ShipStyleResult parseShipStyle() {
            if (!consumeRootOpenBrace()) {
                return new ShipStyleResult(null, true, true);
            }
            String style = null;
            boolean seenStyle = false;

            while (true) {
                if (!skipWhitespaceAndComments() || pos >= len) {
                    return new ShipStyleResult(null, true, true);
                }
                if (src.charAt(pos) == '}') {
                    pos++;
                    break;
                }
                String key = readKey();
                if (key == null || !consumeColon()) {
                    return new ShipStyleResult(null, true, true);
                }
                if ("style".equals(key)) {
                    if (seenStyle) {
                        return new ShipStyleResult(null, true, true);
                    }
                    String val = readRequiredQuotedString();
                    if (val == null) {
                        return new ShipStyleResult(null, true, true);
                    }
                    style = val;
                    seenStyle = true;
                } else if (!skipValue()) {
                    return new ShipStyleResult(null, true, true);
                }

                int sep = consumeEntrySeparator();
                if (sep < 0) {
                    return new ShipStyleResult(null, true, true);
                }
                if (sep == 0) {
                    break;
                }
            }

            if (!consumeTrailingContent()) {
                return new ShipStyleResult(null, true, true);
            }
            return new ShipStyleResult(style, true, false);
        }

        private WeaponMetaResult parseWeaponMeta() {
            if (!consumeRootOpenBrace()) {
                return new WeaponMetaResult(null, null, null, true, true);
            }
            String turretGunSprite = null;
            String hardpointGunSprite = null;
            Integer numFrames = null;
            boolean seenTurretGun = false;
            boolean seenHardpointGun = false;
            boolean seenNumFrames = false;

            while (true) {
                if (!skipWhitespaceAndComments() || pos >= len) {
                    return new WeaponMetaResult(null, null, null, true, true);
                }
                if (src.charAt(pos) == '}') {
                    pos++;
                    break;
                }
                String key = readKey();
                if (key == null || !consumeColon()) {
                    return new WeaponMetaResult(null, null, null, true, true);
                }
                if ("turretGunSprite".equals(key)) {
                    if (seenTurretGun) {
                        return new WeaponMetaResult(null, null, null, true, true);
                    }
                    String val = readRequiredQuotedString();
                    if (val == null) {
                        return new WeaponMetaResult(null, null, null, true, true);
                    }
                    turretGunSprite = val;
                    seenTurretGun = true;
                } else if ("hardpointGunSprite".equals(key)) {
                    if (seenHardpointGun) {
                        return new WeaponMetaResult(null, null, null, true, true);
                    }
                    String val = readRequiredQuotedString();
                    if (val == null) {
                        return new WeaponMetaResult(null, null, null, true, true);
                    }
                    hardpointGunSprite = val;
                    seenHardpointGun = true;
                } else if ("numFrames".equals(key)) {
                    if (seenNumFrames) {
                        return new WeaponMetaResult(null, null, null, true, true);
                    }
                    Integer val = readStrictInt();
                    if (val == null) {
                        return new WeaponMetaResult(null, null, null, true, true);
                    }
                    numFrames = val;
                    seenNumFrames = true;
                } else if (!skipValue()) {
                    return new WeaponMetaResult(null, null, null, true, true);
                }

                int sep = consumeEntrySeparator();
                if (sep < 0) {
                    return new WeaponMetaResult(null, null, null, true, true);
                }
                if (sep == 0) {
                    break;
                }
            }

            if (!consumeTrailingContent()) {
                return new WeaponMetaResult(null, null, null, true, true);
            }
            return new WeaponMetaResult(turretGunSprite, hardpointGunSprite, numFrames, true, false);
        }

        private ProjSpriteResult parseProjSprite() {
            if (!consumeRootOpenBrace()) {
                return new ProjSpriteResult(null, true, true);
            }
            String sprite = null;
            boolean seenSprite = false;

            while (true) {
                if (!skipWhitespaceAndComments() || pos >= len) {
                    return new ProjSpriteResult(null, true, true);
                }
                if (src.charAt(pos) == '}') {
                    pos++;
                    break;
                }
                String key = readKey();
                if (key == null || !consumeColon()) {
                    return new ProjSpriteResult(null, true, true);
                }
                if ("sprite".equals(key)) {
                    if (seenSprite) {
                        return new ProjSpriteResult(null, true, true);
                    }
                    String val = readRequiredQuotedString();
                    if (val == null) {
                        return new ProjSpriteResult(null, true, true);
                    }
                    sprite = val;
                    seenSprite = true;
                } else if (!skipValue()) {
                    return new ProjSpriteResult(null, true, true);
                }

                int sep = consumeEntrySeparator();
                if (sep < 0) {
                    return new ProjSpriteResult(null, true, true);
                }
                if (sep == 0) {
                    break;
                }
            }

            if (!consumeTrailingContent()) {
                return new ProjSpriteResult(null, true, true);
            }
            return new ProjSpriteResult(sprite, true, false);
        }

        private boolean consumeRootOpenBrace() {
            if (!skipWhitespaceAndComments() || pos >= len || src.charAt(pos) != '{') {
                return false;
            }
            pos++;
            return true;
        }

        private boolean consumeColon() {
            if (!skipWhitespaceAndComments() || pos >= len || src.charAt(pos) != ':') {
                return false;
            }
            pos++;
            return skipWhitespaceAndComments() && pos < len;
        }

        /**
         * 返回 1 表示遇到分隔符继续读下一个字段，0 表示对象闭合，-1 表示语法错误。
         */
        private int consumeEntrySeparator() {
            if (!skipWhitespaceAndComments() || pos >= len) {
                return -1;
            }
            char c = src.charAt(pos);
            if (c == ',' || c == ';') {
                pos++;
                return 1;
            }
            if (c == '}') {
                pos++;
                return 0;
            }
            return -1;
        }

        private boolean consumeTrailingContent() {
            return skipWhitespaceAndComments() && pos == len;
        }

        private @Nullable String readKey() {
            if (pos >= len) {
                return null;
            }
            char c = src.charAt(pos);
            if (c == '"' || c == '\'') {
                return readQuotedString(c);
            }
            int start = pos;
            while (pos < len) {
                char ch = src.charAt(pos);
                if (ch <= ' ' || isKeyDelimiter(ch)) {
                    break;
                }
                if (ch == '/' && pos + 1 < len) {
                    char next = src.charAt(pos + 1);
                    if (next == '/' || next == '*') {
                        break;
                    }
                }
                pos++;
            }
            if (pos == start) {
                return null;
            }
            return src.substring(start, pos);
        }

        private @Nullable String readRequiredQuotedString() {
            if (pos >= len) {
                return null;
            }
            char c = src.charAt(pos);
            if (c != '"' && c != '\'') {
                return null;
            }
            return readQuotedString(c);
        }

        private @Nullable String readQuotedString(char quote) {
            pos++;
            int start = pos;
            StringBuilder sb = null;
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == quote) {
                    String result = sb == null ? src.substring(start, pos) : sb.toString();
                    pos++;
                    return result;
                }
                if (c == '\n' || c == '\r') {
                    return null;
                }
                if (c == '\\') {
                    if (sb == null) {
                        sb = new StringBuilder(Math.max(16, pos - start + 16));
                        sb.append(src, start, pos);
                    }
                    pos++;
                    if (pos >= len) {
                        return null;
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\'', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            int codePoint = readHex4();
                            if (codePoint < 0) {
                                return null;
                            }
                            sb.append((char) codePoint);
                        }
                        default -> {
                            return null;
                        }
                    }
                    continue;
                }
                if (sb != null) {
                    sb.append(c);
                }
                pos++;
            }
            return null;
        }

        private int readHex4() {
            if (pos + 4 > len) {
                return -1;
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = hexDigit(src.charAt(pos++));
                if (digit < 0) {
                    return -1;
                }
                value = (value << 4) | digit;
            }
            return value;
        }

        private boolean skipQuotedString(char quote) {
            pos++;
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == quote) {
                    pos++;
                    return true;
                }
                if (c == '\n' || c == '\r') {
                    return false;
                }
                if (c == '\\') {
                    pos++;
                    if (pos >= len) {
                        return false;
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\'', '\\', '/', 'b', 'f', 'n', 'r', 't' -> {
                        }
                        case 'u' -> {
                            if (readHex4() < 0) {
                                return false;
                            }
                        }
                        default -> {
                            return false;
                        }
                    }
                    continue;
                }
                pos++;
            }
            return false;
        }

        private @Nullable Integer readStrictInt() {
            if (pos >= len) {
                return null;
            }
            int start = pos;
            boolean negative = false;
            char first = src.charAt(pos);
            if (first == '-') {
                negative = true;
                pos++;
            } else if (first == '+') {
                pos++;
            }
            int digitsStart = pos;
            long value = 0;
            while (pos < len) {
                char ch = src.charAt(pos);
                if (ch <= ' ' || ch == ',' || ch == ';' || ch == '}' || ch == ']' || ch == '#') {
                    break;
                }
                if (ch == '/' && pos + 1 < len) {
                    char next = src.charAt(pos + 1);
                    if (next == '/' || next == '*') {
                        break;
                    }
                }
                if (ch < '0' || ch > '9') {
                    pos = start;
                    return null;
                }
                value = value * 10 + (ch - '0');
                if ((!negative && value > Integer.MAX_VALUE) || (negative && -value < Integer.MIN_VALUE)) {
                    pos = start;
                    return null;
                }
                pos++;
            }
            if (pos == digitsStart) {
                pos = start;
                return null;
            }
            return negative ? (int) -value : (int) value;
        }

        private boolean skipValue() {
            if (pos >= len) {
                return false;
            }
            char c = src.charAt(pos);
            if (c == '"' || c == '\'') {
                return skipQuotedString(c);
            }
            if (c == '{' || c == '[') {
                return skipComposite();
            }
            int start = pos;
            while (pos < len) {
                char ch = src.charAt(pos);
                if (ch <= ' ' || ch == ',' || ch == ';' || ch == '}' || ch == ']' || ch == '#') {
                    break;
                }
                if (ch == '/' && pos + 1 < len) {
                    char next = src.charAt(pos + 1);
                    if (next == '/' || next == '*') {
                        break;
                    }
                }
                if (ch == '"' || ch == '\'' || ch == '{' || ch == '[' || ch == ':') {
                    return false;
                }
                pos++;
            }
            return pos > start;
        }

        private boolean skipComposite() {
            byte[] stack = bracketStack;
            if (stack == null) {
                stack = new byte[32];
                bracketStack = stack;
            }
            int depth = 0;
            stack[depth++] = src.charAt(pos) == '{' ? (byte) 0 : (byte) 1;
            pos++;

            while (depth > 0) {
                if (!skipWhitespaceAndComments() || pos >= len) {
                    return false;
                }
                char c = src.charAt(pos);
                if (c == '"' || c == '\'') {
                    if (!skipQuotedString(c)) {
                        return false;
                    }
                } else if (c == '{' || c == '[') {
                    if (depth >= MAX_NESTING_DEPTH) {
                        return false;
                    }
                    if (depth == stack.length) {
                        stack = Arrays.copyOf(stack, Math.min(MAX_NESTING_DEPTH, stack.length * 2));
                        bracketStack = stack;
                    }
                    stack[depth++] = c == '{' ? (byte) 0 : (byte) 1;
                    pos++;
                } else if (c == '}') {
                    if (stack[depth - 1] != 0) {
                        return false;
                    }
                    depth--;
                    pos++;
                } else if (c == ']') {
                    if (stack[depth - 1] != 1) {
                        return false;
                    }
                    depth--;
                    pos++;
                } else {
                    pos++;
                }
            }
            return true;
        }

        private boolean skipWhitespaceAndComments() {
            while (pos < len) {
                char c = src.charAt(pos);
                if (c <= ' ') {
                    pos++;
                    continue;
                }
                if (c == '#') {
                    pos++;
                    while (pos < len) {
                        char ch = src.charAt(pos++);
                        if (ch == '\n' || ch == '\r') {
                            break;
                        }
                    }
                    continue;
                }
                if (c == '/' && pos + 1 < len) {
                    char next = src.charAt(pos + 1);
                    if (next == '/') {
                        pos += 2;
                        while (pos < len) {
                            char ch = src.charAt(pos++);
                            if (ch == '\n' || ch == '\r') {
                                break;
                            }
                        }
                        continue;
                    }
                    if (next == '*') {
                        pos += 2;
                        boolean closed = false;
                        while (pos + 1 < len) {
                            if (src.charAt(pos) == '*' && src.charAt(pos + 1) == '/') {
                                pos += 2;
                                closed = true;
                                break;
                            }
                            pos++;
                        }
                        if (!closed) {
                            return false;
                        }
                        continue;
                    }
                }
                break;
            }
            return true;
        }

        private static boolean isKeyDelimiter(char ch) {
            return ch == ',' || ch == ':' || ch == ']' || ch == '}' || ch == '"'
                    || ch == '\'' || ch == '[' || ch == '{' || ch == ';' || ch == '=' || ch == '#';
        }

        private static int hexDigit(char ch) {
            if (ch >= '0' && ch <= '9') {
                return ch - '0';
            }
            if (ch >= 'a' && ch <= 'f') {
                return ch - 'a' + 10;
            }
            if (ch >= 'A' && ch <= 'F') {
                return ch - 'A' + 10;
            }
            return -1;
        }

    }

}
