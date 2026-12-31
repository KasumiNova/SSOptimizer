package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;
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

    public enum FontFamily {
        INSIGNIA,
        ORBITRON,
        VICTOR,
        ARIAL
    }

    public enum FontSizeTier {
        LARGE,
        BODY,
        COMPACT,
        SMALL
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

    static int substituteVictorLowercaseCodePoint(final int codePoint) {
        return codePoint >= 'a' && codePoint <= 'z' ? Character.toUpperCase(codePoint) : codePoint;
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

    public static FontOverrideSpec specForPath(final String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return null;
        }
        return OVERRIDES.get(normalize(resourcePath));
    }

    private static Map<String, FontOverrideSpec> createOverrideSpecs() {
        final Map<String, FontOverrideSpec> specs = new LinkedHashMap<>();

        // 原版英文 .fnt 的标准名义字号、行高、基线与大写字母高度，避免受不同汉化发行版修改 .fnt 影响。
        registerSpec(specs, "graphics/fonts/insignia12.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.COMPACT, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 12, 12, 10, 8.0f);
        registerSpec(specs, "graphics/fonts/insignia12a.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.COMPACT, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 12, 12, 10, 8.0f);
        registerSpec(specs, "graphics/fonts/insignia15LTaa.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.BODY, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 15, 15, 12, 10.0f);
        registerSpec(specs, "graphics/fonts/insignia16.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.BODY, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 16, 16, 13, 10.0f);
        registerSpec(specs, "graphics/fonts/insignia16a.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.BODY, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 16, 16, 13, 10.0f);
        registerSpec(specs, "graphics/fonts/insignia17LTaa.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.BODY, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 17, 17, 14, 11.0f);
        registerSpec(specs, "graphics/fonts/insignia17LTAaa.fnt", FontRole.BODY_REGULAR, FontFamily.INSIGNIA,
                FontSizeTier.BODY, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 17, 17, 14, 11.0f);

        registerSpec(specs, "graphics/fonts/insignia12bold.fnt", FontRole.BODY_EMPHASIS, FontFamily.INSIGNIA,
                FontSizeTier.COMPACT, true, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 12, 12, 10, 8.0f);
        registerSpec(specs, "graphics/fonts/insignia21LTaa.fnt", FontRole.BODY_EMPHASIS, FontFamily.INSIGNIA,
                FontSizeTier.LARGE, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 21, 21, 17, 13.0f);
        registerSpec(specs, "graphics/fonts/insignia25LTaa.fnt", FontRole.BODY_EMPHASIS, FontFamily.INSIGNIA,
                FontSizeTier.LARGE, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 24, 24, 20, 16.0f);
        registerSpec(specs, "graphics/fonts/insignia42LTaa.fnt", FontRole.BODY_EMPHASIS, FontFamily.INSIGNIA,
                FontSizeTier.LARGE, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 42, 42, 34, 26.0f);

        registerSpec(specs, "graphics/fonts/orbitron10.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.COMPACT, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 10, 13, 10, 7.0f);
        registerSpec(specs, "graphics/fonts/orbitron12condensed.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.COMPACT, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 12, 15, 12, 9.0f);
        registerSpec(specs, "graphics/fonts/orbitron12.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.COMPACT, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 12, 15, 12, 9.0f);
        registerSpec(specs, "graphics/fonts/orbitron16.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.COMPACT, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 16, 20, 16, 12.0f);
        registerSpec(specs, "graphics/fonts/orbitron20.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.LARGE, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 20, 25, 20, 14.0f);
        registerSpec(specs, "graphics/fonts/orbitron20aa.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.LARGE, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 20, 20, 17, 13.0f);
        registerSpec(specs, "graphics/fonts/orbitron24aa.fnt", FontRole.TITLE_REGULAR, FontFamily.ORBITRON,
                FontSizeTier.LARGE, false, ORBITRON_REGULAR_PRIMARY, DEFAULT_FALLBACK, 24, 24, 20, 15.0f);

        registerSpec(specs, "graphics/fonts/orbitron12bold.fnt", FontRole.TITLE_BOLD, FontFamily.ORBITRON,
                FontSizeTier.COMPACT, true, ORBITRON_BOLD_PRIMARY, DEFAULT_FALLBACK, 12, 15, 12, 9.0f);
        registerSpec(specs, "graphics/fonts/orbitron20aabold.fnt", FontRole.TITLE_BOLD, FontFamily.ORBITRON,
                FontSizeTier.LARGE, true, ORBITRON_BOLD_PRIMARY, DEFAULT_FALLBACK, 20, 20, 16, 12.0f);
        registerSpec(specs, "graphics/fonts/orbitron24aabold.fnt", FontRole.TITLE_BOLD, FontFamily.ORBITRON,
                FontSizeTier.LARGE, true, ORBITRON_BOLD_PRIMARY, DEFAULT_FALLBACK, 24, 24, 20, 15.0f);

        registerSpec(specs, "graphics/fonts/orbitron20bold.fnt", FontRole.COMBAT_FLOATING, FontFamily.ORBITRON,
                FontSizeTier.LARGE, true, ORBITRON_BOLD_PRIMARY, DEFAULT_FALLBACK, 20, 25, 20, 14.0f);

        registerSpec(specs, "graphics/fonts/victor10.fnt", FontRole.TACTICAL_MONO, FontFamily.VICTOR,
                FontSizeTier.SMALL, false, VICTOR_PRIMARY, VICTOR_FALLBACK, 10, 9, 8, 5.0f);
        registerSpec(specs, "graphics/fonts/victor12.fnt", FontRole.TACTICAL_MONO, FontFamily.VICTOR,
                FontSizeTier.SMALL, false, VICTOR_PRIMARY, VICTOR_FALLBACK, 12, 12, 11, 7.0f);
        registerSpec(specs, "graphics/fonts/victor14.fnt", FontRole.TACTICAL_MONO, FontFamily.VICTOR,
                FontSizeTier.SMALL, false, VICTOR_PRIMARY, VICTOR_FALLBACK, 14, 13, 11, 7.0f);
        registerSpec(specs, "graphics/fonts/victor16.fnt", FontRole.TACTICAL_MONO, FontFamily.VICTOR,
                FontSizeTier.SMALL, false, VICTOR_PRIMARY, VICTOR_FALLBACK, 16, 14, 12, 8.0f);
        registerSpec(specs, "graphics/fonts/victor21.fnt", FontRole.TACTICAL_MONO, FontFamily.VICTOR,
                FontSizeTier.SMALL, false, VICTOR_PRIMARY, VICTOR_FALLBACK, 21, 19, 16, 10.0f);

        registerSpec(specs, "graphics/fonts/arial10.fnt", FontRole.AUX_SMALL, FontFamily.ARIAL,
                FontSizeTier.COMPACT, false, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 10, 13, 10, 7.0f);
        registerSpec(specs, "graphics/fonts/arial12bold.fnt", FontRole.AUX_SMALL, FontFamily.ARIAL,
                FontSizeTier.COMPACT, true, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 12, 15, 12, 9.0f);
        registerSpec(specs, "graphics/fonts/arial16bold.fnt", FontRole.AUX_SMALL, FontFamily.ARIAL,
                FontSizeTier.BODY, true, INSIGNIA_PRIMARY, DEFAULT_FALLBACK, 16, 19, 15, 12.0f);
        registerSpec(specs, "graphics/fonts/small_fonts8.fnt", FontRole.AUX_SMALL, FontFamily.ARIAL,
                FontSizeTier.SMALL, false, VICTOR_PRIMARY, DEFAULT_FALLBACK, 8, 10, 8, 6.0f);

        return Collections.unmodifiableMap(specs);
    }

    private static void registerSpec(final Map<String, FontOverrideSpec> specs,
                                     final String originalFontPath,
                                     final FontRole role,
                                     final FontFamily family,
                                     final FontSizeTier sizeTier,
                                     final boolean defaultBold,
                                     final List<String> primary,
                                     final List<String> fallback,
                                     final int nominalFontSize,
                                     final int lineHeight,
                                     final int base,
                                     final float targetCapHeight) {
        specs.put(originalFontPath, new FontOverrideSpec(
                originalFontPath, role, family, sizeTier, defaultBold, primary, fallback,
                nominalFontSize, lineHeight, base, targetCapHeight));
    }

    public record FontOverrideSpec(String originalFontPath,
                                   FontRole role,
                                   FontFamily family,
                                   FontSizeTier sizeTier,
                                   boolean defaultBold,
                                   List<String> primaryFontCandidates,
                                   List<String> fallbackFontCandidates,
                                   int nominalFontSize,
                                   int lineHeight,
                                   int base,
                                   float targetCapHeight) {
        public FontOverrideSpec {
            primaryFontCandidates = List.copyOf(primaryFontCandidates);
            fallbackFontCandidates = List.copyOf(fallbackFontCandidates);
        }

        public String normalizedOriginalFontPath() {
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
