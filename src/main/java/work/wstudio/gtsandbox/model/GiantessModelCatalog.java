package work.wstudio.gtsandbox.model;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 巨大娘模型统一目录（双端安全，无任何 net.minecraft.client.* 引用）：
 * - 始终内置 {@code dummy}（体素白模）与 {@code anime}（秦弦）；
 * - 客户端热加载 {@code data/gtsandbox/models/} 外置模型包后，将外置模型描述符注册到此目录；
 * - 服务端不强制拦截外置模型 ID，确保任意合法外置 ID 可正常写入 NBT 并在联机时透传同步，
 *   未安装该外置包的客户端会自动回退至内置模型渲染而不崩溃。
 */
public final class GiantessModelCatalog {

    public static final String MODEL_DUMMY = "dummy";
    public static final String MODEL_ANIME = "anime";
    public static final String DEFAULT_MODEL_ID = MODEL_DUMMY;
    public static final String EXTERNAL_PREFIX = "ext:";
    public static final int MAX_MODEL_ID_LENGTH = 96;

    public static final GiantessModelDescriptor BUILTIN_DUMMY = new GiantessModelDescriptor(
            MODEL_DUMMY,
            "体素白模",
            "GTSandbox",
            "标准 32px 原生 14 骨体素白模（精确对齐 12 块 3D OBB）",
            false,
            false,
            GiantessModelDescriptor.HorizonPalette.DUMMY_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "原生 14/14 完整双段 IK 骨架"
    );

    public static final GiantessModelDescriptor BUILTIN_ANIME = new GiantessModelDescriptor(
            MODEL_ANIME,
            "秦弦 (内置精模)",
            "GTSandbox",
            "128x128 二次元体素精模（含满帧发丝/百褶裙次级物理与眨眼）",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "原生 14/14 核心骨 + 11 次级物理骨"
    );

    private static volatile Map<String, GiantessModelDescriptor> catalogById = createBuiltinMap();
    private static volatile List<GiantessModelDescriptor> orderedCatalog = List.of(BUILTIN_DUMMY, BUILTIN_ANIME);

    private GiantessModelCatalog() {
    }

    private static Map<String, GiantessModelDescriptor> createBuiltinMap() {
        Map<String, GiantessModelDescriptor> map = new LinkedHashMap<>();
        map.put(MODEL_DUMMY, BUILTIN_DUMMY);
        map.put(MODEL_ANIME, BUILTIN_ANIME);
        return Collections.unmodifiableMap(map);
    }

    /**
     * 更新外置模型包目录（由客户端外置模型管理器在启动和热重载时调用）。
     */
    public static synchronized void setExternalDescriptors(List<GiantessModelDescriptor> externalList) {
        Map<String, GiantessModelDescriptor> nextMap = new LinkedHashMap<>();
        nextMap.put(MODEL_DUMMY, BUILTIN_DUMMY);
        nextMap.put(MODEL_ANIME, BUILTIN_ANIME);

        if (externalList != null) {
            for (GiantessModelDescriptor descriptor : externalList) {
                if (descriptor == null) {
                    continue;
                }
                String normalizedId = normalizeModelId(descriptor.modelId());
                if (MODEL_DUMMY.equals(normalizedId) || MODEL_ANIME.equals(normalizedId)) {
                    continue;
                }
                nextMap.put(normalizedId, descriptor);
            }
        }

        catalogById = Collections.unmodifiableMap(nextMap);
        orderedCatalog = List.copyOf(nextMap.values());
    }

    /**
     * 校验并规范化模型 ID（允许内置 ID 与合法外置 ID，防 NBT / 指令注入非法字符）。
     */
    public static String normalizeModelId(@Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return DEFAULT_MODEL_ID;
        }
        String trimmed = rawId.trim().toLowerCase(Locale.ROOT);
        if (MODEL_DUMMY.equals(trimmed)) {
            return MODEL_DUMMY;
        }
        if (MODEL_ANIME.equals(trimmed)) {
            return MODEL_ANIME;
        }
        if (trimmed.length() > MAX_MODEL_ID_LENGTH) {
            trimmed = trimmed.substring(0, MAX_MODEL_ID_LENGTH);
        }

        StringBuilder safe = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if ((ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '.' || ch == '/' || ch == ':') {
                safe.append(ch);
            }
        }
        String result = safe.toString();
        if (result.isEmpty() || result.contains("..")) {
            return DEFAULT_MODEL_ID;
        }
        return result;
    }

    /**
     * 将任意包名/文件名清洗为合法 ID 片段（允许中文目录名回退为稳定短哈希，避免非 ASCII 冲突）。
     */
    public static String sanitizeIdSegment(@Nullable String rawName, String fallbackPrefix) {
        if (rawName == null || rawName.isBlank()) {
            return fallbackPrefix;
        }
        String lower = rawName.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        boolean lastUnderscore = false;
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '-' || ch == '.') {
                sb.append(ch);
                lastUnderscore = false;
            } else if (ch == '_' || ch == ' ') {
                if (!lastUnderscore && sb.length() > 0) {
                    sb.append('_');
                    lastUnderscore = true;
                }
            }
        }
        while (sb.length() > 0 && (sb.charAt(sb.length() - 1) == '_' || sb.charAt(sb.length() - 1) == '.')) {
            sb.deleteCharAt(sb.length() - 1);
        }
        if (sb.isEmpty()) {
            return fallbackPrefix + "_" + Integer.toHexString(rawName.hashCode());
        }
        return sb.toString();
    }

    public static boolean isBuiltin(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        return MODEL_DUMMY.equals(normalized) || MODEL_ANIME.equals(normalized);
    }

    public static List<GiantessModelDescriptor> getAllModels() {
        return orderedCatalog;
    }

    public static List<String> getAllModelIds() {
        List<GiantessModelDescriptor> list = orderedCatalog;
        List<String> ids = new ArrayList<>(list.size());
        for (GiantessModelDescriptor d : list) {
            ids.add(d.modelId());
        }
        return ids;
    }

    public static int getExternalModelCount() {
        return Math.max(0, orderedCatalog.size() - 2);
    }

    @Nullable
    public static GiantessModelDescriptor findDescriptor(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return BUILTIN_DUMMY;
        }
        return catalogById.get(normalizeModelId(modelId));
    }

    /**
     * 获取面向玩家展示的模型名称；若本地未安装对应外置包，明确标注未安装以方便排查。
     */
    public static String getDisplayName(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        GiantessModelDescriptor descriptor = catalogById.get(normalized);
        if (descriptor != null) {
            return descriptor.displayName();
        }
        if (normalized.startsWith(EXTERNAL_PREFIX)) {
            return normalized.substring(EXTERNAL_PREFIX.length()) + " (未安装)";
        }
        return normalized;
    }

    /**
     * 按当前已加载列表索引取模型 ID（循环取模，安全越界保护）。
     */
    public static String getModelIdByIndex(int index) {
        List<GiantessModelDescriptor> list = orderedCatalog;
        if (list.isEmpty()) {
            return DEFAULT_MODEL_ID;
        }
        return list.get(Math.floorMod(index, list.size())).modelId();
    }

    /**
     * 判断攀爬该模型时是否使用柔和布料音效（内置白模用梯子声，其余动漫/外置精模用布料声）。
     */
    public static boolean isSoftClothStyle(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        GiantessModelDescriptor descriptor = catalogById.get(normalized);
        if (descriptor != null) {
            return descriptor.softClothStyle();
        }
        return !MODEL_DUMMY.equals(normalized);
    }

    /**
     * 获取模型对应的 12 块 3D OBB 与 2-Bone IK 解剖比例；内置模型及未安装外置包返回标准比例。
     */
    public static GiantessRigProportions getRigProportions(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        GiantessModelDescriptor descriptor = catalogById.get(normalized);
        if (descriptor != null && descriptor.rigProportions() != null) {
            return descriptor.rigProportions();
        }
        return GiantessRigProportions.STANDARD;
    }

    /**
     * 获取远景地平线剪影调色板；未找到时非白模回退到动漫剪影。
     */
    public static GiantessModelDescriptor.HorizonPalette getHorizonPalette(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        GiantessModelDescriptor descriptor = catalogById.get(normalized);
        if (descriptor != null) {
            return descriptor.horizonPalette();
        }
        return MODEL_DUMMY.equals(normalized)
                ? GiantessModelDescriptor.HorizonPalette.DUMMY_DEFAULT
                : GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT;
    }
}
