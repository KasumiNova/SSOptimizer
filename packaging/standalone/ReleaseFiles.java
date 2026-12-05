import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

class ReleaseFiles {
    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "mapping" -> mapping(Path.of(args[1]), Path.of(args[2]));
            case "jdk" -> jdk(Path.of(args[1]), args[2], args[3], args[4], Path.of(args[5]), Boolean.parseBoolean(args[6]));
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static void mapping(Path source, Path output) throws Exception {
        Files.createDirectories(output.getParent());
        var tmp = Files.createTempFile(output.getParent(), "mapping-", ".tmp");
        try {
            try (var raw = new BufferedInputStream(Files.newInputStream(source))) {
                raw.mark(2);
                boolean gzip = raw.read() == 0x1f && raw.read() == 0x8b;
                raw.reset();
                try (var in = gzip ? new GZIPInputStream(raw) : raw;
                     var out = new GZIPOutputStream(Files.newOutputStream(tmp))) {
                    in.transferTo(out);
                }
            }
            Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void download(String url, Path target) throws Exception {
        Files.createDirectories(target.getParent());
        var tmp = Files.createTempFile(target.getParent(), "jdk-", ".part");
        try {
            var response = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(30))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build()
                    .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(15)).GET().build(),
                            HttpResponse.BodyHandlers.ofFile(tmp));
            if (response.statusCode() != 200) throw new IOException("Windows JDK 下载失败（HTTP " + response.statusCode() + "）：" + url);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void jdk(Path output, String localHome, String localZip, String url, Path cache, boolean offline) throws Exception {
        Files.createDirectories(output.getParent());
        var temp = Files.createTempDirectory(output.getParent(), "jdk-");
        try {
            if (!localHome.isEmpty()) {
                Path home = Path.of(localHome);
                try (var paths = Files.walk(home)) {
                    for (var p : paths.filter(Files::isRegularFile).toList()) {
                        Path to = temp.resolve(home.relativize(p));
                        Files.createDirectories(to.getParent());
                        Files.copy(p, to);
                    }
                }
            } else {
                Path archive = localZip.isEmpty() ? cache : Path.of(localZip);
                if (localZip.isEmpty() && !Files.exists(cache) && !offline) download(url, cache);
                try (var zip = new ZipFile(archive.toFile())) {
                    List<? extends ZipEntry> entries = Collections.list(zip.entries());
                    String prefix = detectJdkPrefix(entries);
                    for (var entry : entries) {
                        String name = entry.getName();
                        if (!prefix.isEmpty() && !name.startsWith(prefix)) continue;
                        String relative = name.substring(prefix.length());
                        if (relative.isEmpty()) continue;
                        var dest = temp.resolve(relative).normalize();
                        if (!dest.startsWith(temp)) throw new IOException("JDK ZIP 条目越界：" + name);
                        if (entry.isDirectory()) {
                            Files.createDirectories(dest);
                            continue;
                        }
                        Files.createDirectories(dest.getParent());
                        try (var in = zip.getInputStream(entry)) { Files.copy(in, dest); }
                    }
                }
            }
            deleteTree(output);
            Files.move(temp, output, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            deleteTree(temp);
        }
    }

    private static String detectJdkPrefix(List<? extends ZipEntry> entries) throws IOException {
        for (var entry : entries) {
            String name = entry.getName();
            if (name.equals("bin/java.exe")) return "";
            if (name.endsWith("/bin/java.exe")) {
                return name.substring(0, name.length() - "bin/java.exe".length());
            }
        }
        throw new IOException("JDK ZIP 中未找到 bin/java.exe");
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
