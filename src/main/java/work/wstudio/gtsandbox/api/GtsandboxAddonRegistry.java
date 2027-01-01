package work.wstudio.gtsandbox.api;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventListener;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueSet;
import work.wstudio.gtsandbox.api.model.AddonModelDefinition;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSet;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * GTSandbox 扩展包统一注册中心（双端安全）：
 * <ul>
 *   <li>启动时通过 {@code MinecraftForge.EVENT_BUS} 派发注册事件收集本机已安装的附属 Mod；</li>
 *   <li>联机模式下严格遵循「服务器权威」策略：服务端会校验客户端扩展包，缺失或版本不符直接拒绝进入；
 *       客户端独有的扩展包不会在联机世界中激活；</li>
 *   <li>单机或尚未收到服务器清单时（{@code serverActiveAddonIds == null}），激活本机全部扩展包。</li>
 * </ul>
 */
public final class GtsandboxAddonRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final GtsandboxAddonRegistry INSTANCE = new GtsandboxAddonRegistry();

    /** 本机已注册扩展包档案。 */
    public record LocalAddonRecord(GtsandboxAddonMeta meta) {
        public AddonManifestEntry toManifestEntry() {
            return new AddonManifestEntry(
                    this.meta.addonId(),
                    this.meta.displayName(),
                    this.meta.version()
            );
        }
    }

    private boolean bootstrapped = false;
    private final Map<String, LocalAddonRecord> localAddons = new LinkedHashMap<>();
    private final Map<String, AddonModelDefinition> localModels = new LinkedHashMap<>();
    private final Map<String, GiantessSoundSet> localSoundSets = new LinkedHashMap<>();
    private final Map<String, GiantessDialogueSet> localDialogueSets = new LinkedHashMap<>();

    /**
     * 当前联机服务器允许激活的扩展包 ID 集合；{@code null} 表示未受服务端限制（单机/本地模式）。
     */
    @Nullable
    private volatile Set<String> serverActiveAddonIds = null;

    private GtsandboxAddonRegistry() {
    }

    public static GtsandboxAddonRegistry getInstance() {
        return INSTANCE;
    }

    /**
     * 在 {@code FMLCommonSetupEvent} 中调用一次，触发所有附属 Mod 的事件注册流程。
     */
    public synchronized void bootstrap() {
        if (this.bootstrapped) {
            return;
        }
        this.bootstrapped = true;

        postRegistrationEvent(new GtsandboxAddonEvents.RegisterAddonsEvent(this));
        postRegistrationEvent(new GtsandboxAddonEvents.RegisterSoundSetsEvent(this));
        postRegistrationEvent(new GtsandboxAddonEvents.RegisterDialogueSetsEvent(this));
        postRegistrationEvent(new GtsandboxAddonEvents.RegisterModelsEvent(this));

        this.syncActiveModelsToCatalog();
        LOGGER.info("[GTSandbox][Addon] 扩展包初始化完成: 扩展包={}, 模型={}, 音效集={}, 台词集={}",
                this.localAddons.size(),
                this.localModels.size(),
                this.localSoundSets.size(),
                this.localDialogueSets.size());
    }

    /**
     * 派发 GTSandbox 扩展包注册事件。
     * <p>Forge 1.20.1 在 {@code FMLCommonSetupEvent} / {@code FMLClientSetupEvent} 阶段尚未调用
     * {@code MinecraftForge.EVENT_BUS.start()}（总线处于 {@code shutdown} 状态，直接 {@code post()} 会静默丢弃）。
     * 此处仅针对 GTSandbox 自身注册事件直接调用已挂载监听器，避免提前开启全局总线影响其他模组。</p>
     */
    public static void postRegistrationEvent(Event event) {
        try {
            Class<?> busClass = MinecraftForge.EVENT_BUS.getClass();
            Field shutdownField = busClass.getDeclaredField("shutdown");
            shutdownField.setAccessible(true);
            if (!shutdownField.getBoolean(MinecraftForge.EVENT_BUS)) {
                MinecraftForge.EVENT_BUS.post(event);
                return;
            }
            Field busIdField = busClass.getDeclaredField("busID");
            busIdField.setAccessible(true);
            int forgeBusId = busIdField.getInt(MinecraftForge.EVENT_BUS);
            IEventListener[] listeners = event.getListenerList().getListeners(forgeBusId);
            for (IEventListener listener : listeners) {
                if (listener == null || listener.getClass() == EventPriority.class) {
                    continue;
                }
                listener.invoke(event);
            }
        } catch (ReflectiveOperationException ex) {
            LOGGER.error("[GTSandbox][Addon] 启动阶段派发注册事件 {} 失败，回退常规 post",
                    event.getClass().getSimpleName(), ex);
            MinecraftForge.EVENT_BUS.post(event);
        }
    }

    void registerAddonMeta(GtsandboxAddonMeta meta) {
        if (meta == null || meta.addonId() == null || meta.addonId().isBlank()) {
            return;
        }
        String normalizedId = normalizeId(meta.addonId());
        if (meta.apiVersion() != GtsandboxAddonMeta.CURRENT_API_VERSION) {
            LOGGER.warn("[GTSandbox][Addon] 扩展包 {} 声明的 API 版本 {} 与当前 {} 不一致，仍尝试兼容加载",
                    normalizedId, meta.apiVersion(), GtsandboxAddonMeta.CURRENT_API_VERSION);
        }
        GtsandboxAddonMeta cleanMeta = new GtsandboxAddonMeta(
                normalizedId,
                meta.displayName(),
                meta.version(),
                meta.author(),
                meta.license(),
                meta.description(),
                meta.apiVersion()
        );
        this.localAddons.put(normalizedId, new LocalAddonRecord(cleanMeta));
        LOGGER.info("[GTSandbox][Addon] 已注册扩展包: {} v{}", normalizedId, cleanMeta.version());
    }

    void registerModel(AddonModelDefinition definition) {
        if (definition == null || definition.modelId() == null || definition.modelId().isBlank()) {
            return;
        }
        String normalizedModelId = GiantessModelCatalog.normalizeModelId(definition.modelId());
        if (GiantessModelCatalog.isBuiltin(normalizedModelId)) {
            LOGGER.warn("[GTSandbox][Addon] 忽略与内置模型 ID 冲突的扩展模型: {}", normalizedModelId);
            return;
        }
        String addonId = normalizeId(definition.addonId());
        AddonModelDefinition normalized = new AddonModelDefinition(
                normalizedModelId,
                addonId,
                definition.displayName(),
                definition.author(),
                definition.license(),
                definition.description(),
                definition.softClothStyle(),
                definition.horizonPalette(),
                definition.defaultProportions(),
                definition.soundSetId(),
                definition.dialogueSetId(),
                definition.rigSummary()
        );
        this.localModels.put(normalizedModelId, normalized);
    }

    void registerSoundSet(GiantessSoundSet soundSet) {
        if (soundSet == null || soundSet.getSoundSetId() == null || soundSet.getSoundSetId().isBlank()) {
            return;
        }
        this.localSoundSets.put(normalizeId(soundSet.getSoundSetId()), soundSet);
    }

    void registerDialogueSet(GiantessDialogueSet dialogueSet) {
        if (dialogueSet == null || dialogueSet.getDialogueSetId() == null || dialogueSet.getDialogueSetId().isBlank()) {
            return;
        }
        this.localDialogueSets.put(normalizeId(dialogueSet.getDialogueSetId()), dialogueSet);
    }

    /**
     * 应用服务器下发的权威扩展包白名单（仅客户端联机时调用）。
     * 传 {@code null} 可恢复本地全激活模式（如退出服务器或进入单机世界）。
     */
    public synchronized void applyServerActiveAddons(@Nullable List<AddonManifestEntry> serverManifest) {
        if (serverManifest == null) {
            this.serverActiveAddonIds = null;
        } else {
            Set<String> allowed = new LinkedHashSet<>();
            for (AddonManifestEntry entry : serverManifest) {
                if (entry == null || entry.addonId() == null || entry.addonId().isBlank()) {
                    continue;
                }
                String normalized = normalizeId(entry.addonId());
                if (normalized.startsWith(GiantessModelCatalog.MODEL_PACK_PREFIX)) {
                    continue;
                }
                allowed.add(normalized);
            }
            this.serverActiveAddonIds = Collections.unmodifiableSet(allowed);
        }
        this.syncActiveModelsToCatalog();
    }

    /**
     * 重置为本地全激活模式（断开多人连接时调用）。
     */
    public void clearServerFilter() {
        this.applyServerActiveAddons(null);
    }

    public boolean isServerFiltered() {
        return this.serverActiveAddonIds != null;
    }

    /**
     * 判断指定扩展包在当前世界是否处于激活状态。
     */
    public boolean isAddonActive(@Nullable String addonId) {
        if (addonId == null || addonId.isBlank()) {
            return false;
        }
        String normalized = normalizeId(addonId);
        if (!this.localAddons.containsKey(normalized)) {
            return false;
        }
        Set<String> filter = this.serverActiveAddonIds;
        return filter == null || filter.contains(normalized);
    }

    /**
     * 判断指定模型 ID 在当前世界是否允许激活（内置模型恒为 true）。
     */
    public boolean isModelActive(@Nullable String modelId) {
        String normalized = GiantessModelCatalog.normalizeModelId(modelId);
        if (GiantessModelCatalog.isBuiltin(normalized)) {
            return true;
        }
        AddonModelDefinition def = this.localModels.get(normalized);
        if (def == null) {
            return false;
        }
        return this.isAddonActive(def.addonId());
    }

    /**
     * 将当前激活的扩展模型描述符同步写入共享 {@link GiantessModelCatalog}。
     */
    public synchronized void syncActiveModelsToCatalog() {
        List<GiantessModelDescriptor> activeDescriptors = new ArrayList<>();
        for (AddonModelDefinition def : this.localModels.values()) {
            if (this.isAddonActive(def.addonId())) {
                activeDescriptors.add(def.toDescriptor());
            }
        }
        GiantessModelCatalog.setAddonDescriptors(activeDescriptors);
    }

    public List<LocalAddonRecord> getLocalAddons() {
        return List.copyOf(this.localAddons.values());
    }

    /**
     * 获取指定扩展包注册的全部外置模型定义（不包含内置模型）。
     */
    public List<AddonModelDefinition> getModelsForAddon(@Nullable String addonId) {
        if (addonId == null || addonId.isBlank()) {
            return List.of();
        }
        String normalized = normalizeId(addonId);
        List<AddonModelDefinition> result = new ArrayList<>();
        for (AddonModelDefinition def : this.localModels.values()) {
            if (normalized.equals(def.addonId())) {
                result.add(def);
            }
        }
        return List.copyOf(result);
    }

    @Nullable
    public LocalAddonRecord getLocalAddon(@Nullable String addonId) {
        if (addonId == null || addonId.isBlank()) {
            return null;
        }
        return this.localAddons.get(normalizeId(addonId));
    }

    public List<AddonManifestEntry> buildManifestSnapshot() {
        List<AddonManifestEntry> snapshot = new ArrayList<>(this.localAddons.size());
        for (LocalAddonRecord record : this.localAddons.values()) {
            snapshot.add(record.toManifestEntry());
        }
        return List.copyOf(snapshot);
    }

    @Nullable
    public AddonModelDefinition getActiveModelDefinition(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        String normalized = GiantessModelCatalog.normalizeModelId(modelId);
        AddonModelDefinition def = this.localModels.get(normalized);
        if (def == null || !this.isAddonActive(def.addonId())) {
            return null;
        }
        return def;
    }

    @Nullable
    public GiantessSoundSet getSoundSetForModel(@Nullable String modelId) {
        AddonModelDefinition def = this.getActiveModelDefinition(modelId);
        if (def == null || def.soundSetId() == null || def.soundSetId().isBlank()) {
            return null;
        }
        GiantessSoundSet set = this.localSoundSets.get(normalizeId(def.soundSetId()));
        if (set == null || !this.isAddonActive(set.getAddonId())) {
            return null;
        }
        return set;
    }

    @Nullable
    public GiantessDialogueSet getDialogueSetForModel(@Nullable String modelId) {
        AddonModelDefinition def = this.getActiveModelDefinition(modelId);
        if (def == null || def.dialogueSetId() == null || def.dialogueSetId().isBlank()) {
            return null;
        }
        GiantessDialogueSet set = this.localDialogueSets.get(normalizeId(def.dialogueSetId()));
        if (set == null || !this.isAddonActive(set.getAddonId())) {
            return null;
        }
        return set;
    }

    public static String normalizeId(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
