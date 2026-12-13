package github.kasuminova.ssoptimizer.common.font;

public record NativeFontFaceInfo(int faceIndex,
                                 String familyName,
                                 String localizedFamilyName,
                                 String styleName,
                                 boolean supportsCjk) {
    public NativeFontFaceInfo {
        familyName = familyName == null ? "" : familyName.trim();
        localizedFamilyName = localizedFamilyName == null ? "" : localizedFamilyName.trim();
        styleName = styleName == null ? "" : styleName.trim();
    }

    public String preferredFamilyName() {
        return !localizedFamilyName.isEmpty() ? localizedFamilyName : familyName;
    }
}
