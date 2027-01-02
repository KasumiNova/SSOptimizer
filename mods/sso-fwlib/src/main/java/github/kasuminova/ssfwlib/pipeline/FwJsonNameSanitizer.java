package github.kasuminova.ssfwlib.pipeline;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.Objects;

public final class FwJsonNameSanitizer {

    private static final Logger LOGGER = Logger.getLogger(FwJsonNameSanitizer.class);

    private static volatile boolean enabled;
    private static volatile String  activeNamespace = "";

    private static volatile @Nullable RuntimeSymbolTranslator activeTranslator;

    public record SanitizeResult(JSONObject sanitized, int totalStrings, int rewrittenCount) {
    }

    private FwJsonNameSanitizer() {
    }

    public static void enable(final String namespace, final RuntimeSymbolTranslator translator) {
        activeNamespace = Objects.requireNonNull(namespace, "namespace");
        activeTranslator = Objects.requireNonNull(translator, "translator");
        enabled = true;
    }

    public static void disable() {
        enabled = false;
        activeNamespace = "";
        activeTranslator = null;
    }

    public static @Nullable JSONObject sanitizeIfEnabled(final @Nullable JSONObject raw,
                                                         final boolean method,
                                                         final String tableName) {
        if (raw == null || !enabled) {
            return raw;
        }
        final RuntimeSymbolTranslator translator = activeTranslator;
        if (translator == null) {
            LOGGER.warn("[SSO-FWLib] 符号翻译器未就绪，跳过净化 " + tableName);
            return raw;
        }
        final SanitizeResult result = sanitize(raw, translator, method);
        LOGGER.info("[SSO-FWLib] " + activeNamespace + " 模式净化 " + tableName
                + ": 共 " + result.totalStrings() + " 项，改写非法成员名 " + result.rewrittenCount() + " 项");
        return result.sanitized();
    }

    public static SanitizeResult sanitize(final JSONObject source,
                                          final RuntimeSymbolTranslator translator,
                                          final boolean method) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(translator, "translator");
        final JSONObject copy = new JSONObject();
        int totalStrings = 0;
        int rewrittenCount = 0;
        final Iterator<?> keys = source.keys();
        while (keys.hasNext()) {
            final String key = String.valueOf(keys.next());
            try {
                final Object rawValue = source.get(key);
                if (rawValue instanceof String text) {
                    totalStrings++;
                    final String mapped = translator.sanitizeMemberName(text, method);
                    final String effective = mapped != null ? mapped : text;
                    if (!text.equals(effective)) {
                        rewrittenCount++;
                    }
                    copy.put(key, effective);
                } else {
                    copy.put(key, rawValue);
                }
            } catch (final JSONException failure) {
                throw new IllegalStateException("读取或写入 FWLib 配置项失败: key=" + key, failure);
            }
        }
        return new SanitizeResult(copy, totalStrings, rewrittenCount);
    }

}
