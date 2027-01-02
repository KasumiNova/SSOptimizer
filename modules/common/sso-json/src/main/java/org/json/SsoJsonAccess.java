package org.json;

import github.kasuminova.ssoptimizer.util.collection.SchemaStringMap;
import org.jspecify.annotations.Nullable;

/**
 * 供 SSOptimizer 内部模块调用的高速 JSON 扩展入口，不污染公开 {@link JSONObject} API 表面。
 */
public final class SsoJsonAccess {

    private SsoJsonAccess() {
    }

    /**
     * 单遍跳过 {@code #} 行注释并直接解析为 {@link JSONObject}，避免整份预处理字符串分配。
     */
    public static JSONObject parseObjectStrippingComments(final @Nullable String text) throws JSONException {
        return JSONObject.parseStrippingComments(text);
    }

    /**
     * 将基于共享表头的 {@link SchemaStringMap} 零拷贝包装为 {@link JSONObject}。
     */
    public static JSONObject wrapSchemaMap(final SchemaStringMap<Object> backing) {
        return JSONObject.wrapSchemaMap(backing);
    }

    /**
     * 构造指定初始容量的 {@link JSONArray}，减少大表构建期扩容。
     */
    public static JSONArray newArrayWithCapacity(final int initialCapacity) {
        return new JSONArray(initialCapacity);
    }

}
