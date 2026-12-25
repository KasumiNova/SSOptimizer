package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.util.io.ResourcePaths;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class OriginalGameFontOverrides {
    static final String MOD_ID            = "ssoptimizer";
    static final String MOD_FONT_DIR_NAME = "fonts";
    public static final String FONT_DIR_PROPERTY = "ssoptimizer.font.ttf.dir";

    static final String PRIMARY_ADVANCE_SAMPLE    = "HNM0UI";
    static final String FALLBACK_VISUAL_SAMPLE    = "汉界测港";
    static final float  MIN_PRIMARY_ADVANCE_SCALE = 0.88f;
    static final float  MAX_PRIMARY_ADVANCE_SCALE = 1.08f;

    private static final List<String> INSIGNIA_PRIMARY = List.of("lte50549.ttf", "MiSans-Regular.ttf");
    private static final List<String> ORBITRON_REGULAR_PRIMARY = List.of(
            "orbitron-semibold.ttf", "orbitron-medium.ttf", "MiSans-Regular.ttf");
    private static final List<String> ORBITRON_BOLD_PRIMARY = List.of(
            "orbitron-bold.ttf", "orbitron-semibold.ttf", "MiSans-Regular.ttf");
    private static final List<String> VICTOR_PRIMARY = List.of("Oxanium-Medium.ttf", "MiSans-Regular.ttf");
    private static final List<String> VICTOR_FALLBACK = List.of("MiSans-Regular.ttf");
    private static final List<String> DEFAULT_FALLBACK = List.of("MiSans-Regular.ttf", "font.ttf");

    private static final Map<String, FontOverrideSpec> OVERRIDES = createOverrideSpecs();
    private static volatile boolean ttfEnabled = SsoConfig.getBoolean(SsoConfigSchema.FONT_TTF_ENABLE);

    static {
        SsoConfig.addChangeListener(next -> ttfEnabled = next.getBoolean(SsoConfigSchema.FONT_TTF_ENABLE));
    }

    private OriginalGameFontOverrides() {
    }

    public static boolean isEnabled() {
        return ttfEnabled;
    }

    static void syncEnabledFromConfig() {
        ttfEnabled = SsoConfig.getBoolean(SsoConfigSchema.FONT_TTF_ENABLE);
    }

    public static boolean isOverriddenPath(final String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return false;
        }
        final String normalized = normalize(resourcePath);
        if (OVERRIDES.containsKey(normalized)) {
            return true;
        }
        for (final FontOverrideSpec spec : OVERRIDES.values()) {
            if (spec.ownsResource(normalized)) {
                return true;
            }
        }
        return false;
    }

    public static String normalize(final String resourcePath) {
        return ResourcePaths.normalize(resourcePath);
    }

    static boolean isVictorManagedFontPath(final String fontPath) {
        return normalize(fontPath).toLowerCase(Locale.ROOT).startsWith("graphics/fonts/victor");
    }

    static int substituteVictorLowercaseCodePoint(final int codePoint) {
        return codePoint >= 'a' && codePoint <= 'z' ? Character.toUpperCase(codePoint) : codePoint;
    }

    static boolean shouldTreatAsSpaceGlyph(final int codePoint) {
        return codePoint == '{' || codePoint == '}';
    }

    static boolean shouldPreserveControlGlyph(final int codePoint) {
        return codePoint >= 0 && codePoint < ' ';
    }

    static boolean shouldPreserveSourceSpecialGlyph(final int width, final int height) {
        return width == 0 || height == 0 || (width <= 1 && height <= 1);
    }

    static Path resolveDefaultFontDir(final String modsPath, final Path workingDir) {
        final String normalizedModsPath = modsPath == null || modsPath.isBlank() ? "./mods" : modsPath;
        return workingDir.resolve(normalizedModsPath)
                .normalize()
                .resolve(MOD_ID)
                .resolve(MOD_FONT_DIR_NAME)
                .normalize();
    }

    static Path currentFontDir() {
        final String configured = System.getProperty(FONT_DIR_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return resolveDefaultFontDir(
                    System.getProperty("com.fs.starfarer.settings.paths.mods", "./mods"),
                    Path.of("").toAbsolutePath().normalize());
        }
        return Path.of(configured).toAbsolutePath().normalize();
    }

    static FontOverrideSpec specForPath(final String resourcePath) {
        return OVERRIDES.get(normalize(resourcePath));
    }

    private static Map<String, FontOverrideSpec> createOverrideSpecs() {
        final Map<String, FontOverrideSpec> specs = new LinkedHashMap<>();

        registerFamily(specs, INSIGNIA_PRIMARY, DEFAULT_FALLBACK,
                "graphics/fonts/insignia12.fnt",
                "graphics/fonts/insignia12a.fnt",
                "graphics/fonts/insignia12bold.fnt",
                "graphics/fonts/insignia15LTaa.fnt",
                "graphics/fonts/insignia16.fnt",
                "graphics/fonts/insignia16a.fnt",
                "graphics/fonts/insignia17LTaa.fnt",
                "graphics/fonts/insignia17LTAaa.fnt",
                "graphics/fonts/insignia21LTaa.fnt",
                "graphics/fonts/insignia25LTaa.fnt",
                "graphics/fonts/insignia42LTaa.fnt"
        );
        registerFamily(specs, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK,
                "graphics/fonts/orbitron10.fnt",
                "graphics/fonts/orbitron12condensed.fnt",
                "graphics/fonts/orbitron12.fnt",
                "graphics/fonts/orbitron16.fnt",
                "graphics/fonts/orbitron20.fnt",
                "graphics/fonts/orbitron20aa.fnt",
                "graphics/fonts/orbitron24aa.fnt"
        );
        registerFamily(specs, ORBITRON_BOLD_PRIMARY, DEFAULT_FALLBACK,
                "graphics/fonts/orbitron12bold.fnt",
                "graphics/fonts/orbitron20bold.fnt",
                "graphics/fonts/orbitron20aabold.fnt",
                "graphics/fonts/orbitron24aabold.fnt"
        );
        registerFamily(specs, VICTOR_PRIMARY, VICTOR_FALLBACK,
                "graphics/fonts/victor10.fnt",
                "graphics/fonts/victor12.fnt",
                "graphics/fonts/victor14.fnt",
                "graphics/fonts/victor16.fnt",
                "graphics/fonts/victor21.fnt"
        );

        return Collections.unmodifiableMap(specs);
    }

    private static void registerFamily(final Map<String, FontOverrideSpec> specs,
                                       final List<String> primary,
                                       final List<String> fallback,
                                       final String... originalFontPaths) {
        for (final String path : originalFontPaths) {
            specs.put(path, new FontOverrideSpec(path, primary, fallback));
        }
    }

    record FontOverrideSpec(String originalFontPath,
                            List<String> primaryFontCandidates,
                            List<String> fallbackFontCandidates) {
        FontOverrideSpec {
            primaryFontCandidates = List.copyOf(primaryFontCandidates);
            fallbackFontCandidates = List.copyOf(fallbackFontCandidates);
        }

        String normalizedOriginalFontPath() {
            return normalize(originalFontPath);
        }

        List<String> allFontCandidates() {
            final List<String> result = new ArrayList<>(primaryFontCandidates.size() + fallbackFontCandidates.size());
            result.addAll(primaryFontCandidates);
            result.addAll(fallbackFontCandidates);
            return result;
        }

        boolean ownsResource(final String normalized) {
            if (normalized.equals(normalizedOriginalFontPath())) {
                return true;
            }
            return normalized.startsWith(atlasPrefix())
                    && normalized.toLowerCase(Locale.ROOT).endsWith(".png");
        }

        private String atlasPrefix() {
            final int slash = originalFontPath.lastIndexOf('/') + 1;
            final int dot = originalFontPath.lastIndexOf('.');
            return originalFontPath.substring(0, slash) + originalFontPath.substring(slash, dot) + '_';
        }

        Path resolveCandidate(final Path fontDir, final String fileName) {
            return fontDir.resolve(fileName).normalize();
        }
    }
}
