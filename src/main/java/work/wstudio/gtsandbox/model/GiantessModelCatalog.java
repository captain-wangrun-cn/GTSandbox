package work.wstudio.gtsandbox.model;

import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 巨大娘模型统一目录（双端安全，无任何 net.minecraft.client.* 引用）：
 * - 始终内置 {@code dummy}（体素白模）、{@code anime}（秦弦）、{@code aileen_coat}（艾琳白外套）与 {@code aileen_nocoat}（艾琳无外套）；
 * - 客户端热加载 {@code data/gtsandbox/models/} 外置模型包后，将外置模型描述符注册到此目录；
 * - 服务端不强制拦截外置模型 ID，确保任意合法外置 ID 可正常写入 NBT 并在联机时透传同步，
 *   未安装该外置包的客户端会自动回退至内置模型渲染而不崩溃。
 */
public final class GiantessModelCatalog {

    public static final String MODEL_DUMMY = "dummy";
    public static final String MODEL_ANIME = "anime";
    public static final String MODEL_AILEEN_COAT = "aileen_coat";
    public static final String MODEL_AILEEN_NOCOAT = "aileen_nocoat";
    public static final String MODEL_SHALIN = "shalin";
    public static final String MODEL_SHALIN_BASE = "shalin_base";
    public static final String DEFAULT_MODEL_ID = MODEL_DUMMY;
    public static final String EXTERNAL_PREFIX = "ext:";
    public static final int MAX_MODEL_ID_LENGTH = 96;

    public static final GiantessModelDescriptor BUILTIN_DUMMY = new GiantessModelDescriptor(
            MODEL_DUMMY,
            "体素白模",
            "GTSandbox",
            "MITNC-1.1",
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
            "MITNC-1.1",
            "128x128 二次元体素精模（含满帧发丝/百褶裙次级物理与眨眼）",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "原生 14/14 核心骨 + 11 次级物理骨"
    );

    public static final GiantessModelDescriptor BUILTIN_AILEEN_COAT = new GiantessModelDescriptor(
            MODEL_AILEEN_COAT,
            "艾琳",
            "WR",
            "All Rights Reserved",
            "白色露肩战术风衣版，含衣摆次级物理与原创眨眼呼吸动画",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.AILEEN_COAT_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "内置 16/16 双段 IK + 脚踝贴地 + 衣摆/发丝物理"
    );

    public static final GiantessModelDescriptor BUILTIN_AILEEN_NOCOAT = new GiantessModelDescriptor(
            MODEL_AILEEN_NOCOAT,
            "艾琳（无外套）",
            "WR",
            "All Rights Reserved",
            "战术常服无外套版，含腰间飘带与原创眨眼呼吸动画",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.AILEEN_NOCOAT_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "内置 16/16 双段 IK + 脚踝贴地 + 发丝/飘带物理"
    );

    public static final GiantessModelDescriptor BUILTIN_SHALIN = new GiantessModelDescriptor(
            MODEL_SHALIN,
            "沙林",
            "GTSandbox",
            "All Rights Reserved",
            "看板娘沙林常服版，含雾白滚边简裙（4片物理裙摆）、深蓝三角巾、棕色斜挎小腰包与立体眼耳尾动画",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.SHALIN_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "内置 16/16 双段 IK + 脚踝贴地 + 裙摆/发丝/耳尾动画"
    );

    public static final GiantessModelDescriptor BUILTIN_SHALIN_BASE = new GiantessModelDescriptor(
            MODEL_SHALIN_BASE,
            "沙林（素体）",
            "GTSandbox",
            "All Rights Reserved",
            "看板娘沙林素体版，含立体大眼、大圆鼠耳、3D 打底内衣与鼠尾动画",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.SHALIN_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "内置 16/16 双段 IK + 脚踝贴地 + 发丝/耳尾动画"
    );

    private static final Map<String, GiantessModelDescriptor> BUILTIN_DEFAULTS = createDefaultBuiltinMap();
    private static volatile Map<String, GiantessModelDescriptor> builtinOverrides = new LinkedHashMap<>(BUILTIN_DEFAULTS);
    private static volatile List<GiantessModelDescriptor> externalCache = List.of();
    private static volatile Map<String, GiantessModelDescriptor> catalogById = Collections.unmodifiableMap(new LinkedHashMap<>(BUILTIN_DEFAULTS));
    private static volatile List<GiantessModelDescriptor> orderedCatalog = List.copyOf(BUILTIN_DEFAULTS.values());

    private GiantessModelCatalog() {
    }

    private static Map<String, GiantessModelDescriptor> createDefaultBuiltinMap() {
        Map<String, GiantessModelDescriptor> map = new LinkedHashMap<>();
        map.put(MODEL_DUMMY, BUILTIN_DUMMY);
        map.put(MODEL_ANIME, BUILTIN_ANIME);
        map.put(MODEL_AILEEN_COAT, BUILTIN_AILEEN_COAT);
        map.put(MODEL_AILEEN_NOCOAT, BUILTIN_AILEEN_NOCOAT);
        map.put(MODEL_SHALIN, BUILTIN_SHALIN);
        map.put(MODEL_SHALIN_BASE, BUILTIN_SHALIN_BASE);
        return Collections.unmodifiableMap(map);
    }

    /**
     * 更新指定模型（内置或扩展包）的运行时烘焙对齐参数与 12 块 OBB 比例。
     */
    public static synchronized void updateModelRigData(
            String modelId,
            ModelAlignmentMetrics alignment,
            GiantessRigProportions proportions,
            String rigSummary
    ) {
        String normalized = normalizeModelId(modelId);
        GiantessModelDescriptor base = BUILTIN_DEFAULTS.get(normalized);
        if (base != null) {
            GiantessModelDescriptor updated = new GiantessModelDescriptor(
                    base.modelId(),
                    base.displayName(),
                    base.author(),
                    base.license(),
                    base.description(),
                    false,
                    base.softClothStyle(),
                    base.horizonPalette(),
                    alignment != null ? alignment : base.alignment(),
                    proportions != null ? proportions : base.rigProportions(),
                    rigSummary != null && !rigSummary.isBlank() ? rigSummary : base.rigSummary()
            );
            Map<String, GiantessModelDescriptor> nextBuiltins = new LinkedHashMap<>(builtinOverrides);
            nextBuiltins.put(normalized, updated);
            builtinOverrides = nextBuiltins;
            rebuildCatalogLocked();
            return;
        }
        List<GiantessModelDescriptor> nextExternal = new ArrayList<>(externalCache.size());
        boolean changed = false;
        for (GiantessModelDescriptor ext : externalCache) {
            if (normalizeModelId(ext.modelId()).equals(normalized)) {
                nextExternal.add(new GiantessModelDescriptor(
                        ext.modelId(),
                        ext.displayName(),
                        ext.author(),
                        ext.license(),
                        ext.description(),
                        true,
                        ext.softClothStyle(),
                        ext.horizonPalette(),
                        alignment != null ? alignment : ext.alignment(),
                        proportions != null ? proportions : ext.rigProportions(),
                        rigSummary != null && !rigSummary.isBlank() ? rigSummary : ext.rigSummary()
                ));
                changed = true;
            } else {
                nextExternal.add(ext);
            }
        }
        if (changed) {
            externalCache = List.copyOf(nextExternal);
            rebuildCatalogLocked();
        }
    }

    /**
     * 更新内置高精模型的运行时烘焙对齐参数与 12 块 OBB 比例（保留给内置提供者兼容调用）。
     */
    public static synchronized void updateBuiltinRigData(
            String modelId,
            ModelAlignmentMetrics alignment,
            GiantessRigProportions proportions,
            String rigSummary
    ) {
        updateModelRigData(modelId, alignment, proportions, rigSummary);
    }

    /**
     * 更新扩展包激活模型目录（由 {@code GtsandboxAddonRegistry} 同步调用）。
     */
    public static synchronized void setAddonDescriptors(List<GiantessModelDescriptor> addonList) {
        List<GiantessModelDescriptor> safeList = new ArrayList<>();
        if (addonList != null) {
            for (GiantessModelDescriptor descriptor : addonList) {
                if (descriptor == null) {
                    continue;
                }
                String normalizedId = normalizeModelId(descriptor.modelId());
                if (isBuiltin(normalizedId)) {
                    continue;
                }
                safeList.add(descriptor);
            }
        }
        externalCache = List.copyOf(safeList);
        rebuildCatalogLocked();
    }

    private static void rebuildCatalogLocked() {
        Map<String, GiantessModelDescriptor> nextMap = new LinkedHashMap<>(builtinOverrides);
        for (GiantessModelDescriptor descriptor : externalCache) {
            String normalizedId = normalizeModelId(descriptor.modelId());
            if (!isBuiltin(normalizedId)) {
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
        if (BUILTIN_DEFAULTS.containsKey(trimmed)) {
            return trimmed;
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
        return BUILTIN_DEFAULTS.containsKey(normalized);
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
        int count = 0;
        for (GiantessModelDescriptor descriptor : orderedCatalog) {
            if (descriptor.external()) {
                count++;
            }
        }
        return count;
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

    /** 返回内置模型的名称翻译键；外置或未知模型返回 {@code null}。 */
    @Nullable
    public static String getNameTranslationKey(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        if (BUILTIN_DEFAULTS.containsKey(normalized)) {
            return "gtsandbox.model." + normalized + ".name";
        }
        return null;
    }

    /** 返回内置模型的描述翻译键；外置或未知模型返回 {@code null}。 */
    @Nullable
    public static String getDescriptionTranslationKey(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        if (BUILTIN_DEFAULTS.containsKey(normalized)) {
            return "gtsandbox.model." + normalized + ".desc";
        }
        return null;
    }

    /** 返回内置模型的骨架摘要翻译键；外置或未知模型返回 {@code null}。 */
    @Nullable
    public static String getRigSummaryTranslationKey(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        if (BUILTIN_DEFAULTS.containsKey(normalized)) {
            return "gtsandbox.model." + normalized + ".rig_summary";
        }
        return null;
    }

    /** 返回双端安全的模型显示名组件（内置自动随语言切换，未安装外置包显示本地化提示）。 */
    public static Component getDisplayNameComponent(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        String nameKey = getNameTranslationKey(normalized);
        if (nameKey != null) {
            return Component.translatable(nameKey);
        }
        GiantessModelDescriptor descriptor = catalogById.get(normalized);
        if (descriptor != null) {
            return Component.literal(descriptor.displayName());
        }
        if (normalized.startsWith(EXTERNAL_PREFIX)) {
            return Component.translatable(
                    "gtsandbox.model.uninstalled",
                    normalized.substring(EXTERNAL_PREFIX.length())
            );
        }
        return Component.literal(normalized);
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
