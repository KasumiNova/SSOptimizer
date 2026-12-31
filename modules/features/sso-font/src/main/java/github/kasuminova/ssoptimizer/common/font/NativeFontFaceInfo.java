package github.kasuminova.ssoptimizer.common.font;

public record NativeFontFaceInfo(int faceIndex,
                                 int namedInstanceIndex,
                                 String familyName,
                                 String localizedFamilyName,
                                 String styleName,
                                 String localizedStyleName,
                                 String postScriptName,
                                 int weightClass,
                                 boolean variableFont,
                                 int minWeight,
                                 int maxWeight,
                                 boolean supportsCjk) {
    public NativeFontFaceInfo {
        faceIndex = Math.max(0, faceIndex);
        namedInstanceIndex = Math.max(0, namedInstanceIndex);
        familyName = familyName == null ? "" : familyName.trim();
        localizedFamilyName = localizedFamilyName == null ? "" : localizedFamilyName.trim();
        styleName = styleName == null ? "" : styleName.trim();
        localizedStyleName = localizedStyleName == null ? "" : localizedStyleName.trim();
        postScriptName = postScriptName == null ? "" : postScriptName.trim();
        weightClass = weightClass > 0 ? Math.max(100, Math.min(1000, weightClass)) : 400;
        minWeight = Math.max(0, minWeight);
        maxWeight = Math.max(minWeight, maxWeight);
    }

    public String preferredFamilyName() {
        return !localizedFamilyName.isEmpty() ? localizedFamilyName : familyName;
    }

    public String preferredStyleName() {
        return !localizedStyleName.isEmpty() ? localizedStyleName : styleName;
    }
}
