package work.wstudio.gtsandbox.client.model;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.core.animation.Animation;
import software.bernie.geckolib.core.keyframe.BoneAnimation;
import software.bernie.geckolib.core.keyframe.event.data.CustomInstructionKeyframeData;
import software.bernie.geckolib.core.keyframe.event.data.ParticleKeyframeData;
import software.bernie.geckolib.core.keyframe.event.data.SoundKeyframeData;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.horizon.GiantessLodCache;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 客户端外置模型包热加载注册中心，同时实现 {@link GiantessRenderProvider} 与 {@link ResourceManagerReloadListener}：
 * <ul>
 *   <li>游戏启动与按 {@code F3+T} 重载资源时自动同步热加载 {@code data/gtsandbox/models/}；</li>
 *   <li>支持游戏内任意时刻调用 {@link #reloadNow()} 无重启热重载，自动释放旧 {@code DynamicTexture} 防止显存泄漏；</li>
 *   <li>维护额外的 {@link GiantessRenderProvider} 扩展链，便于未来无缝接入其他合规第三方模型渲染后端。</li>
 * </ul>
 */
public final class ExternalModelRegistry implements GiantessRenderProvider, ResourceManagerReloadListener {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ExternalModelRegistry INSTANCE = new ExternalModelRegistry();

    /** 外置模型缺少 .animation.json 时的零开销空循环动画，彻底避免 GeckoLib 控制台刷屏 */
    public static final Animation EMPTY_LOOP_ANIMATION = new Animation(
            "gtsandbox_empty_idle",
            20.0D,
            Animation.LoopType.LOOP,
            new BoneAnimation[0],
            new Animation.Keyframes(
                    new SoundKeyframeData[0],
                    new ParticleKeyframeData[0],
                    new CustomInstructionKeyframeData[0]
            )
    );

    private static final ResourceLocation FALLBACK_ANIME_MODEL =
            new ResourceLocation(Gtsandbox.MODID, "geo/giantess_anime.geo.json");
    private static final ResourceLocation FALLBACK_ANIME_TEXTURE =
            new ResourceLocation(Gtsandbox.MODID, "textures/entity/giantess_anime.png");
    private static final ResourceLocation FALLBACK_ANIME_ANIMATION =
            new ResourceLocation(Gtsandbox.MODID, "animations/giantess_anime.animation.json");

    private final AtomicInteger generationCounter = new AtomicInteger(0);
    private final List<GiantessRenderProvider> customProviders = new ArrayList<>();

    private volatile Map<String, ExternalModelEntry> entriesById = Collections.emptyMap();
    private volatile Map<ResourceLocation, ExternalModelEntry> entriesByModelRes = Collections.emptyMap();
    private volatile List<ResourceLocation> ownedDynamicTextures = Collections.emptyList();
    private volatile ExternalModelPackLoader.LoadReport lastReport = new ExternalModelPackLoader.LoadReport(
            ExternalModelPackLoader.getModelsDirectory(),
            List.of(),
            List.of(),
            0,
            0,
            List.of()
    );

    private ExternalModelRegistry() {
    }

    public static ExternalModelRegistry getInstance() {
        return INSTANCE;
    }

    /**
     * 预留扩展点：允许未来其他合规模块注册自定义 {@link GiantessRenderProvider}。
     */
    public synchronized void registerCustomProvider(GiantessRenderProvider provider) {
        if (provider != null && provider != this && !this.customProviders.contains(provider)) {
            this.customProviders.add(provider);
        }
    }

    /**
     * 按优先级查找接管指定 modelId 的渲染提供者（内置高精模型 -> 外部扩展 -> 本外置包注册表 -> null 表示交由经典内置模型）。
     */
    @Nullable
    public GiantessRenderProvider resolveProvider(@Nullable String rawModelId) {
        String modelId = GiantessModelCatalog.normalizeModelId(rawModelId);
        BuiltinRigModelProvider builtinRig = BuiltinRigModelProvider.getInstance();
        if (builtinRig.supports(modelId)) {
            return builtinRig;
        }
        if (GiantessModelCatalog.isBuiltin(modelId)) {
            return null;
        }
        for (GiantessRenderProvider provider : this.customProviders) {
            if (provider.supports(modelId)) {
                return provider;
            }
        }
        if (this.supports(modelId)) {
            return this;
        }
        return null;
    }

    @Override
    public void onResourceManagerReload(ResourceManager resourceManager) {
        BuiltinRigModelProvider.getInstance().reload(resourceManager);
        this.reloadNow();
    }

    /**
     * 立即在客户端主线程执行外置模型包热重载，返回最新扫描报告。
     */
    public ExternalModelPackLoader.LoadReport reloadNow() {
        if (!RenderSystem.isOnRenderThread()) {
            Minecraft.getInstance().execute(this::reloadOnRenderThread);
            return this.lastReport;
        }
        return this.reloadOnRenderThread();
    }

    private synchronized ExternalModelPackLoader.LoadReport reloadOnRenderThread() {
        // 1. 释放上一轮注册的全部动态贴图，避免重复热重载造成显存泄漏
        TextureManager textureManager = Minecraft.getInstance().getTextureManager();
        for (ResourceLocation oldTex : this.ownedDynamicTextures) {
            try {
                textureManager.release(oldTex);
            } catch (Exception ex) {
                LOGGER.debug("[GTSandbox][ModelPack] 释放旧动态纹理时忽略异常: {}", oldTex, ex);
            }
        }

        // 2. 重新扫描并烘焙全部外置模型包
        int gen = this.generationCounter.incrementAndGet();
        ExternalModelPackLoader.LoadReport report = ExternalModelPackLoader.scanAndLoad(gen);

        Map<String, ExternalModelEntry> nextMap = new LinkedHashMap<>();
        Map<ResourceLocation, ExternalModelEntry> nextByModelRes = new LinkedHashMap<>();
        List<GiantessModelDescriptor> descriptors = new ArrayList<>(report.entries().size());
        for (ExternalModelEntry entry : report.entries()) {
            String id = entry.descriptor().modelId();
            nextMap.put(id, entry);
            nextByModelRes.put(entry.modelResource(), entry);
            descriptors.add(entry.descriptor());
        }

        this.entriesById = Collections.unmodifiableMap(nextMap);
        this.entriesByModelRes = Collections.unmodifiableMap(nextByModelRes);
        this.ownedDynamicTextures = List.copyOf(report.registeredTextures());
        this.lastReport = report;

        // 3. 同步更新双端共享目录（供 GUI、指令与远景地平线渲染使用）并刷新自动 LOD 缓存
        GiantessModelCatalog.setExternalDescriptors(descriptors);
        GiantessLodCache.invalidateAll();
        return report;
    }

    @Nullable
    public ExternalModelEntry getEntry(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        return this.entriesById.get(GiantessModelCatalog.normalizeModelId(modelId));
    }

    /**
     * 按模型逻辑 ResourceLocation 直接解析外置或内置高精烘焙模型（多实体并发渲染零串台）。
     */
    @Nullable
    public BakedGeoModel resolveBakedModelByLocation(@Nullable ResourceLocation modelLocation) {
        if (modelLocation == null) {
            return null;
        }
        BakedGeoModel builtinRig = BuiltinRigModelProvider.getInstance().resolveBakedModelByLocation(modelLocation);
        if (builtinRig != null) {
            return builtinRig;
        }
        ExternalModelEntry entry = this.entriesByModelRes.get(modelLocation);
        if (entry != null) {
            return entry.bakedModel();
        }
        for (GiantessRenderProvider provider : this.customProviders) {
            BakedGeoModel custom = provider.resolveBakedModel(modelLocation, modelLocation.getPath());
            if (custom != null) {
                return custom;
            }
        }
        return null;
    }

    public List<ExternalModelEntry> getAllEntries() {
        return List.copyOf(this.entriesById.values());
    }

    public ExternalModelPackLoader.LoadReport getLastReport() {
        return this.lastReport;
    }

    public Path getModelsDirectory() {
        return ExternalModelPackLoader.getModelsDirectory();
    }

    // ==================== GiantessRenderProvider 实现 ====================

    @Override
    public boolean supports(String modelId) {
        return this.entriesById.containsKey(GiantessModelCatalog.normalizeModelId(modelId));
    }

    @Override
    public ResourceLocation getModelResource(GiantessDummyEntity animatable, String modelId) {
        ExternalModelEntry entry = this.getEntry(modelId);
        return entry != null ? entry.modelResource() : FALLBACK_ANIME_MODEL;
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable, String modelId) {
        ExternalModelEntry entry = this.getEntry(modelId);
        return entry != null ? entry.textureResource() : FALLBACK_ANIME_TEXTURE;
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable, String modelId) {
        ExternalModelEntry entry = this.getEntry(modelId);
        return entry != null ? entry.animationResource() : FALLBACK_ANIME_ANIMATION;
    }

    @Override
    @Nullable
    public BakedGeoModel resolveBakedModel(ResourceLocation modelLocation, String modelId) {
        ExternalModelEntry entry = this.getEntry(modelId);
        return entry != null ? entry.bakedModel() : null;
    }

    @Override
    @Nullable
    public Animation resolveAnimation(GiantessDummyEntity animatable, String modelId, String requestedName) {
        ExternalModelEntry entry = this.getEntry(modelId);
        if (entry == null) {
            return null;
        }
        if (entry.bakedAnimations() != null) {
            Animation exact = entry.bakedAnimations().getAnimation(requestedName);
            if (exact != null) {
                return exact;
            }
            if (entry.preferredIdleAnimation() != null) {
                Animation preferred = entry.bakedAnimations().getAnimation(entry.preferredIdleAnimation());
                if (preferred != null) {
                    return preferred;
                }
            }
        }
        // 没有附带动画文件时返回空循环动画，由程序化 2-Bone IK / 次级物理全权驱动
        return EMPTY_LOOP_ANIMATION;
    }

    @Override
    public SkeletonRigProfile getRigProfile(String modelId) {
        ExternalModelEntry entry = this.getEntry(modelId);
        return entry != null ? entry.rigProfile() : SkeletonRigProfile.NATIVE_PROFILE;
    }

    @Override
    public ModelAlignmentMetrics getAlignment(String modelId) {
        ExternalModelEntry entry = this.getEntry(modelId);
        return entry != null ? entry.rigProfile().getAlignment() : ModelAlignmentMetrics.IDENTITY;
    }
}
