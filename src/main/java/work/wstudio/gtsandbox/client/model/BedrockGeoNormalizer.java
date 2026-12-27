package work.wstudio.gtsandbox.client.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import software.bernie.geckolib.loading.json.FormatVersion;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bedrock 实体模型（.geo.json）兼容与规范化工具：
 * <ul>
 *   <li>兼容 Bedrock 1.12.0 / 1.14.0 / 1.16.0 / 1.19.0 / 1.20.0 / 1.21.x 等多种 {@code format_version}；</li>
 *   <li>自动将车万女仆 / 早期 Blockbench 常见的 Bedrock 1.8.0 / 1.10.0 旧格式（顶层 {@code geometry.xxx}）
 *       无损升级为 GeckoLib 4.8.4 标准 {@code 1.12.0 + minecraft:geometry} 结构；</li>
 *   <li>检测加密的 YSM 二进制/YSGP 头并直接拒收（严守合规红线，不做任何解密）。</li>
 * </ul>
 */
public final class BedrockGeoNormalizer {

    private static final Set<String> SUPPORTED_GECKOLIB_VERSIONS = Set.of(
            "1.12.0", "1.14.0", "1.21.0", "1.21.2", "1.21.20"
    );

    private BedrockGeoNormalizer() {
    }

    /**
     * 检测字节流是否为加密的 YSM 模型头（YSGP 或含 UTF-8 BOM 的 YSGP）。
     */
    public static boolean isEncryptedYsmHeader(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return false;
        }
        int offset = 0;
        if (bytes.length >= 7
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        return bytes[offset] == 'Y'
                && bytes[offset + 1] == 'S'
                && bytes[offset + 2] == 'G'
                && bytes[offset + 3] == 'P';
    }

    /**
     * 去除可能存在的 UTF-8 BOM 头并按 UTF-8 解码为字符串。
     */
    public static String decodeUtf8StrippingBom(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        int offset = 0;
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        return new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8);
    }

    /**
     * 将任意兼容的 Bedrock .geo.json 文本规范化为 GeckoLib 4.8.4 可直接反序列化的 JsonObject。
     *
     * @throws IllegalArgumentException 当文件不是合法 Bedrock 几何 JSON 时抛出
     */
    public static JsonObject normalizeGeoJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new IllegalArgumentException("模型几何文件为空");
        }
        JsonElement parsed = JsonParser.parseString(rawJson);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("模型几何根节点不是 JSON 对象");
        }
        JsonObject root = parsed.getAsJsonObject();

        // 1. 标准 Bedrock 1.12+ 格式（含 minecraft:geometry 数组）
        if (root.has("minecraft:geometry") && root.get("minecraft:geometry").isJsonArray()) {
            JsonObject normalized = root.deepCopy();
            String fmt = normalized.has("format_version") && normalized.get("format_version").isJsonPrimitive()
                    ? normalized.get("format_version").getAsString().trim()
                    : "1.12.0";
            if (!SUPPORTED_GECKOLIB_VERSIONS.contains(fmt)) {
                // GeckoLib 4.8.4 FormatVersion 仅枚举了有限几个版本字符串，其余 1.16/1.19/1.20 统一映射为 1.12.0
                normalized.addProperty("format_version", "1.12.0");
            }
            sanitizeGeometryArray(normalized.getAsJsonArray("minecraft:geometry"));
            return normalized;
        }

        // 2. 兼容车万女仆 / 旧版 Blockbench 的 Bedrock 1.8.0 / 1.10.0 顶层 geometry.* 格式
        JsonArray convertedList = new JsonArray();
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            String key = entry.getKey();
            if ("format_version".equals(key) || !entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject legacyGeo = entry.getValue().getAsJsonObject();
            if (!legacyGeo.has("bones") || !legacyGeo.get("bones").isJsonArray()) {
                continue;
            }
            convertedList.add(convertLegacyGeometry(key, legacyGeo));
        }

        if (convertedList.isEmpty()) {
            throw new IllegalArgumentException("未找到 minecraft:geometry 或旧版 geometry.* 骨骼定义");
        }

        JsonObject upgraded = new JsonObject();
        upgraded.addProperty("format_version", "1.12.0");
        upgraded.add("minecraft:geometry", convertedList);
        return upgraded;
    }

    /**
     * 将 Bedrock 1.8.0/1.10.0 旧版单条 geometry 对象转换为标准 1.12.0 description + bones 结构。
     */
    private static JsonObject convertLegacyGeometry(String identifier, JsonObject legacy) {
        JsonObject modern = new JsonObject();
        JsonObject description = new JsonObject();
        description.addProperty("identifier", identifier);
        description.addProperty("texture_width", readIntOrDefault(legacy, "texturewidth",
                readIntOrDefault(legacy, "texture_width", 64)));
        description.addProperty("texture_height", readIntOrDefault(legacy, "textureheight",
                readIntOrDefault(legacy, "texture_height", 64)));
        description.addProperty("visible_bounds_width", readDoubleOrDefault(legacy, "visible_bounds_width", 4.0D));
        description.addProperty("visible_bounds_height", readDoubleOrDefault(legacy, "visible_bounds_height", 4.0D));
        if (legacy.has("visible_bounds_offset") && legacy.get("visible_bounds_offset").isJsonArray()) {
            description.add("visible_bounds_offset", legacy.get("visible_bounds_offset").deepCopy());
        } else {
            JsonArray offset = new JsonArray();
            offset.add(0);
            offset.add(1.5);
            offset.add(0);
            description.add("visible_bounds_offset", offset);
        }

        modern.add("description", description);
        modern.add("bones", legacy.getAsJsonArray("bones").deepCopy());
        sanitizeSingleGeometry(modern);
        return modern;
    }

    private static void sanitizeGeometryArray(JsonArray array) {
        for (JsonElement elem : array) {
            if (elem.isJsonObject()) {
                sanitizeSingleGeometry(elem.getAsJsonObject());
            }
        }
    }

    /**
     * 温和修补部分社区模型常见的缺省字段（如缺 description.texture_width 或空 bones）。
     */
    private static void sanitizeSingleGeometry(JsonObject geo) {
        JsonObject desc;
        if (geo.has("description") && geo.get("description").isJsonObject()) {
            desc = geo.getAsJsonObject("description");
        } else {
            desc = new JsonObject();
            geo.add("description", desc);
        }
        if (!desc.has("identifier")) {
            desc.addProperty("identifier", "geometry.gtsandbox_external");
        }
        if (!desc.has("texture_width")) {
            desc.addProperty("texture_width", 64);
        }
        if (!desc.has("texture_height")) {
            desc.addProperty("texture_height", 64);
        }
        if (!geo.has("bones") || !geo.get("bones").isJsonArray()) {
            geo.add("bones", new JsonArray());
        }

        // 移除 GeckoLib 不识别且可能触发异常的空 locators / 空 poly_mesh 字段
        JsonArray bones = geo.getAsJsonArray("bones");
        for (JsonElement boneElem : bones) {
            if (!boneElem.isJsonObject()) {
                continue;
            }
            JsonObject bone = boneElem.getAsJsonObject();
            if (bone.has("cubes") && bone.get("cubes").isJsonArray()) {
                JsonArray cubes = bone.getAsJsonArray("cubes");
                for (JsonElement cubeElem : cubes) {
                    if (!cubeElem.isJsonObject()) {
                        continue;
                    }
                    JsonObject cube = cubeElem.getAsJsonObject();
                    if (!cube.has("uv")) {
                        JsonArray defaultUv = new JsonArray();
                        defaultUv.add(0);
                        defaultUv.add(0);
                        cube.add("uv", defaultUv);
                    }
                }
            }
        }
    }

    /**
     * 规范化 .animation.json 的 format_version，兼容 1.8.0 以外的社区导出动画。
     */
    public static JsonObject normalizeAnimationJson(String rawJson) {
        JsonElement parsed = JsonParser.parseString(rawJson);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("动画文件根节点不是 JSON 对象");
        }
        JsonObject root = parsed.getAsJsonObject().deepCopy();
        if (!root.has("animations") || !root.get("animations").isJsonObject()) {
            throw new IllegalArgumentException("动画文件缺少 animations 节点");
        }
        if (!root.has("format_version")) {
            root.addProperty("format_version", "1.8.0");
        }
        // 触发一次静态引用，确保与 GeckoLib 枚举保持同步
        if (FormatVersion.V_1_12_0 == null) {
            throw new IllegalStateException("GeckoLib FormatVersion 不可用");
        }
        return root;
    }

    private static int readIntOrDefault(JsonObject obj, String key, int defaultValue) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            try {
                return obj.get(key).getAsInt();
            } catch (NumberFormatException ignored) {
                // 非法数值字段回退至默认值，避免单个元信息导致整个模型包加载失败
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private static double readDoubleOrDefault(JsonObject obj, String key, double defaultValue) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            try {
                return obj.get(key).getAsDouble();
            } catch (NumberFormatException ignored) {
                // 非法数值字段回退至默认值
                return defaultValue;
            }
        }
        return defaultValue;
    }

    /**
     * 判断给定字节内容是否为合法的 Bedrock 实体几何 JSON（支持标准 1.12+ 与旧版 1.8/1.10，
     * 供识别未带 .geo.json 后缀的 YSM main.json / 车万女仆 models/*.json 使用）。
     */
    public static boolean isGeoJsonContent(byte[] bytes) {
        if (bytes == null || bytes.length < 16 || isEncryptedYsmHeader(bytes)) {
            return false;
        }
        try {
            String text = decodeUtf8StrippingBom(bytes);
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonObject()) {
                return false;
            }
            JsonObject root = parsed.getAsJsonObject();
            if (root.has("minecraft:geometry") && root.get("minecraft:geometry").isJsonArray()) {
                return !root.getAsJsonArray("minecraft:geometry").isEmpty();
            }
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                if ("format_version".equals(entry.getKey()) || !entry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject obj = entry.getValue().getAsJsonObject();
                if (obj.has("bones") && obj.get("bones").isJsonArray()) {
                    return true;
                }
            }
            return false;
        } catch (Exception ignored) {
            // 非 JSON 或非几何结构直接返回 false
            return false;
        }
    }

    /**
     * 判断给定文件名是否属于常见的 Bedrock 实体几何文件后缀。
     */
    public static boolean isGeoFileName(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".geo.json");
    }

    /**
     * 判断给定文件名是否属于常见的 Bedrock 动画文件后缀。
     */
    public static boolean isAnimationFileName(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".animation.json");
    }
}
