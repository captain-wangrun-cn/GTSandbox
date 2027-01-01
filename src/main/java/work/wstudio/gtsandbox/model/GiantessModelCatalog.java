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
 * <ul>
 *   <li>内置模型（{@code BUILTIN}）：{@code dummy}、{@code anime}、{@code shalin}；</li>
 *   <li>纯数据模型包（{@code MODEL_PACK}，前缀 {@code pack:}）：来自 {@code data/gtsandbox/models/}，零代码、可热重载；</li>
 *   <li>代码扩展包模型（{@code ADDON}，前缀 {@code ext:}）：来自 Forge 附属 Mod {@code .jar}，严格服务器权威；</li>
 *   <li>支持模型 ID 别名表（{@link #registerModelAlias(String, String)}），便于未来将内置角色迁出至模型包时兼容旧存档 NBT。</li>
 * </ul>
 */
public final class GiantessModelCatalog {

    public static final String MODEL_DUMMY = "dummy";
    public static final String MODEL_ANIME = "anime";
    public static final String MODEL_SHALIN = "shalin";
    public static final String DEFAULT_MODEL_ID = MODEL_DUMMY;
    public static final String MODEL_PACK_PREFIX = "pack:";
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

    public static final GiantessModelDescriptor BUILTIN_SHALIN = new GiantessModelDescriptor(
            MODEL_SHALIN,
            "沙林（素体测试）",
            "GTSandbox",
            "All Rights Reserved",
            "看板娘沙林第一阶段 YSM 风格素体测试版，含立体大眼、大圆鼠耳、3D 打底内衣与鼠尾动画",
            false,
            true,
            GiantessModelDescriptor.HorizonPalette.SHALIN_DEFAULT,
            ModelAlignmentMetrics.IDENTITY,
            GiantessRigProportions.STANDARD,
            "内置 16/16 双段 IK + 脚踝贴地 + 发丝/耳尾动画"
    );

    private static final Map<String, GiantessModelDescriptor> BUILTIN_DEFAULTS = createDefaultBuiltinMap();
    private static volatile Map<String, GiantessModelDescriptor> builtinOverrides = new LinkedHashMap<>(BUILTIN_DEFAULTS);
    private static volatile List<GiantessModelDescriptor> modelPackCache = List.of();
    private static volatile List<GiantessModelDescriptor> addonCache = List.of();
    private static volatile Map<String, String> modelAliases = Collections.emptyMap();
    private static volatile Map<String, GiantessModelDescriptor> catalogById = Collections.unmodifiableMap(new LinkedHashMap<>(BUILTIN_DEFAULTS));
    private static volatile List<GiantessModelDescriptor> orderedCatalog = List.copyOf(BUILTIN_DEFAULTS.values());

    private GiantessModelCatalog() {
    }

    private static Map<String, GiantessModelDescriptor> createDefaultBuiltinMap() {
        Map<String, GiantessModelDescriptor> map = new LinkedHashMap<>();
        map.put(MODEL_DUMMY, BUILTIN_DUMMY);
        map.put(MODEL_ANIME, BUILTIN_ANIME);
        map.put(MODEL_SHALIN, BUILTIN_SHALIN);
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
        List<GiantessModelDescriptor> nextPacks = updateListRigData(modelPackCache, normalized, alignment, proportions, rigSummary);
        if (nextPacks != null) {
            modelPackCache = nextPacks;
            rebuildCatalogLocked();
            return;
        }
        List<GiantessModelDescriptor> nextAddons = updateListRigData(addonCache, normalized, alignment, proportions, rigSummary);
        if (nextAddons != null) {
            addonCache = nextAddons;
            rebuildCatalogLocked();
        }
    }

    @Nullable
    private static List<GiantessModelDescriptor> updateListRigData(
            List<GiantessModelDescriptor> sourceList,
            String normalizedId,
            ModelAlignmentMetrics alignment,
            GiantessRigProportions proportions,
            String rigSummary
    ) {
        List<GiantessModelDescriptor> nextList = new ArrayList<>(sourceList.size());
        boolean changed = false;
        for (GiantessModelDescriptor ext : sourceList) {
            if (normalizeModelId(ext.modelId()).equals(normalizedId)) {
                nextList.add(new GiantessModelDescriptor(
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
                        rigSummary != null && !rigSummary.isBlank() ? rigSummary : ext.rigSummary(),
                        ext.source()
                ));
                changed = true;
            } else {
                nextList.add(ext);
            }
        }
        return changed ? List.copyOf(nextList) : null;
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
     * 更新纯数据模型包（{@code data/gtsandbox/models/}）激活目录。
     */
    public static synchronized void setModelPackDescriptors(
            List<GiantessModelDescriptor> packList,
            Map<String, String> aliasMap
    ) {
        List<GiantessModelDescriptor> safeList = new ArrayList<>();
        if (packList != null) {
            for (GiantessModelDescriptor descriptor : packList) {
                if (descriptor == null) {
                    continue;
                }
                String normalizedId = sanitizeRawId(descriptor.modelId());
                if (BUILTIN_DEFAULTS.containsKey(normalizedId)) {
                    continue;
                }
                safeList.add(descriptor);
            }
        }
        Map<String, String> cleanAliases = new LinkedHashMap<>();
        if (aliasMap != null) {
            for (Map.Entry<String, String> entry : aliasMap.entrySet()) {
                String from = sanitizeRawId(entry.getKey());
                String to = sanitizeRawId(entry.getValue());
                if (!from.isEmpty() && !to.isEmpty() && !from.equals(to)) {
                    cleanAliases.put(from, to);
                }
            }
        }
        modelPackCache = List.copyOf(safeList);
        modelAliases = Collections.unmodifiableMap(cleanAliases);
        rebuildCatalogLocked();
    }

    /**
     * 注册单个模型 ID 别名（如旧存档 {@code aileen_coat} 重定向至 {@code pack:aileen/coat}）。
     */
    public static synchronized void registerModelAlias(String oldId, String newId) {
        String from = sanitizeRawId(oldId);
        String to = sanitizeRawId(newId);
        if (from.isEmpty() || to.isEmpty() || from.equals(to)) {
            return;
        }
        Map<String, String> next = new LinkedHashMap<>(modelAliases);
        next.put(from, to);
        modelAliases = Collections.unmodifiableMap(next);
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
                String normalizedId = sanitizeRawId(descriptor.modelId());
                if (BUILTIN_DEFAULTS.containsKey(normalizedId)) {
                    continue;
                }
                safeList.add(descriptor);
            }
        }
        addonCache = List.copyOf(safeList);
        rebuildCatalogLocked();
    }

    private static void rebuildCatalogLocked() {
        Map<String, GiantessModelDescriptor> nextMap = new LinkedHashMap<>(builtinOverrides);
        for (GiantessModelDescriptor descriptor : modelPackCache) {
            String normalizedId = sanitizeRawId(descriptor.modelId());
            if (!BUILTIN_DEFAULTS.containsKey(normalizedId)) {
                nextMap.put(normalizedId, descriptor);
            }
        }
        for (GiantessModelDescriptor descriptor : addonCache) {
            String normalizedId = sanitizeRawId(descriptor.modelId());
            if (!BUILTIN_DEFAULTS.containsKey(normalizedId)) {
                nextMap.put(normalizedId, descriptor);
            }
        }
        catalogById = Collections.unmodifiableMap(nextMap);
        orderedCatalog = List.copyOf(nextMap.values());
    }

    /**
     * 校验并规范化模型 ID（允许内置 ID 与合法模型包/扩展包 ID，自动解析已注册别名）。
     */
    public static String normalizeModelId(@Nullable String rawId) {
        String cleaned = sanitizeRawId(rawId);
        if (cleaned.isEmpty()) {
            return DEFAULT_MODEL_ID;
        }
        // 仅在目标模型真实已加载时解析别名，避免未安装目标包时误改写原 ID
        String aliased = modelAliases.get(cleaned);
        if (aliased != null && catalogById.containsKey(aliased)) {
            return aliased;
        }
        return cleaned;
    }

    private static String sanitizeRawId(@Nullable String rawId) {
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

    public static boolean isModelPack(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        return normalized.startsWith(MODEL_PACK_PREFIX);
    }

    public static int getModelPackModelCount() {
        return modelPackCache.size();
    }

    public static int getAddonModelCount() {
        return addonCache.size();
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
     * 获取面向玩家展示的模型名称；若本地未安装对应模型包或扩展包，明确标注未安装以方便排查。
     */
    public static String getDisplayName(@Nullable String modelId) {
        String normalized = normalizeModelId(modelId);
        GiantessModelDescriptor descriptor = catalogById.get(normalized);
        if (descriptor != null) {
            return descriptor.displayName();
        }
        if (normalized.startsWith(MODEL_PACK_PREFIX)) {
            return normalized.substring(MODEL_PACK_PREFIX.length()) + " (未安装)";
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
        if (normalized.startsWith(MODEL_PACK_PREFIX)) {
            return Component.translatable(
                    "gtsandbox.model.uninstalled",
                    normalized.substring(MODEL_PACK_PREFIX.length())
            );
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
