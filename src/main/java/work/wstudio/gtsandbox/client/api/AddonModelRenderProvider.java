package work.wstudio.gtsandbox.client.api;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.GsonHelper;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.core.animation.Animation;
import software.bernie.geckolib.loading.json.raw.Model;
import software.bernie.geckolib.loading.object.BakedAnimations;
import software.bernie.geckolib.loading.object.BakedModelFactory;
import software.bernie.geckolib.loading.object.GeometryTree;
import software.bernie.geckolib.util.JsonUtil;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.model.BedrockGeoNormalizer;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonBoneMapper;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 扩展包标准 GeckoLib 模型渲染提供者（仅客户端）：
 * 从 Minecraft {@link ResourceManager} 读取附属 Mod 打包在 {@code assets/<modid>/} 下的几何、贴图与动画，
 * 并自动复用 {@link SkeletonBoneMapper} 完成 32px 脚底贴地归一化与 3D OBB 烘焙。
 */
public final class AddonModelRenderProvider implements GiantessRenderProvider {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ResourceLocation FALLBACK_MODEL =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_dummy.geo.json");
    private static final ResourceLocation FALLBACK_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_dummy.png");
    private static final ResourceLocation FALLBACK_ANIMATION =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "animations/giantess_dummy.animation.json");

    private record LoadedAddonModel(
            GtsandboxClientAddonEvents.ClientModelSpec spec,
            BakedGeoModel bakedModel,
            @Nullable BakedAnimations bakedAnimations,
            SkeletonRigProfile rigProfile
    ) {
    }

    private final Map<String, GtsandboxClientAddonEvents.ClientModelSpec> specsById = new LinkedHashMap<>();
    private volatile Map<String, LoadedAddonModel> loadedById = Collections.emptyMap();
    private volatile Map<ResourceLocation, LoadedAddonModel> loadedByRes = Collections.emptyMap();

    synchronized void registerSpec(GtsandboxClientAddonEvents.ClientModelSpec spec) {
        if (spec == null || spec.modelId() == null || spec.modelId().isBlank()) {
            return;
        }
        String normalized = GiantessModelCatalog.normalizeModelId(spec.modelId());
        if (GiantessModelCatalog.isBuiltin(normalized)) {
            LOGGER.warn("[GTSandbox][AddonRender] 忽略覆盖内置模型 ID 的客户端规格: {}", normalized);
            return;
        }
        this.specsById.put(normalized, new GtsandboxClientAddonEvents.ClientModelSpec(
                normalized,
                spec.modelResource(),
                spec.textureResource(),
                spec.animationResource(),
                spec.preferredIdleAnimation(),
                spec.boneOverrides() != null ? Map.copyOf(spec.boneOverrides()) : Map.of(),
                spec.alignmentOverride() != null
                        ? spec.alignmentOverride()
                        : SkeletonBoneMapper.AlignmentOverride.DEFAULT
        ));
    }

    /**
     * 在客户端资源加载/重载（F3+T）时重新烘焙所有已注册的扩展模型。
     */
    public synchronized void reload(@Nullable ResourceManager resourceManager) {
        ResourceManager manager = resourceManager != null
                ? resourceManager
                : Minecraft.getInstance().getResourceManager();
        if (manager == null) {
            return;
        }

        Map<String, LoadedAddonModel> nextById = new LinkedHashMap<>();
        Map<ResourceLocation, LoadedAddonModel> nextByRes = new LinkedHashMap<>();

        for (Map.Entry<String, GtsandboxClientAddonEvents.ClientModelSpec> entry : this.specsById.entrySet()) {
            String modelId = entry.getKey();
            GtsandboxClientAddonEvents.ClientModelSpec spec = entry.getValue();
            try {
                LoadedAddonModel loaded = bakeSpec(manager, spec);
                if (loaded == null) {
                    continue;
                }
                nextById.put(modelId, loaded);
                nextByRes.put(spec.modelResource(), loaded);
                GiantessModelCatalog.updateModelRigData(
                        modelId,
                        loaded.rigProfile().getAlignment(),
                        loaded.rigProfile().getProportions(),
                        loaded.rigProfile().getShortSummary()
                );
                LOGGER.info("[GTSandbox][AddonRender] 已烘焙扩展模型 {}: {}",
                        modelId, loaded.rigProfile().getShortSummary());
            } catch (Exception ex) {
                LOGGER.error("[GTSandbox][AddonRender] 烘焙扩展模型 {} 失败", modelId, ex);
            }
        }

        this.loadedById = Collections.unmodifiableMap(nextById);
        this.loadedByRes = Collections.unmodifiableMap(nextByRes);
    }

    @Nullable
    private static LoadedAddonModel bakeSpec(
            ResourceManager manager,
            GtsandboxClientAddonEvents.ClientModelSpec spec
    ) throws Exception {
        String rawGeo = readResourceText(manager, spec.modelResource());
        if (rawGeo == null) {
            LOGGER.warn("[GTSandbox][AddonRender] 未找到扩展模型几何资源: {}", spec.modelResource());
            return null;
        }
        JsonObject normalizedGeo = BedrockGeoNormalizer.normalizeGeoJson(rawGeo);
        Model rawModel = JsonUtil.GEO_GSON.fromJson(normalizedGeo, Model.class);
        if (rawModel == null || rawModel.minecraftGeometry() == null || rawModel.minecraftGeometry().length == 0) {
            LOGGER.warn("[GTSandbox][AddonRender] 扩展模型几何解析为空: {}", spec.modelResource());
            return null;
        }
        GeometryTree tree = GeometryTree.fromModel(rawModel);
        BakedGeoModel bakedGeo = BakedModelFactory.getForNamespace(Gtsandbox.MODID).constructGeoModel(tree);

        BakedAnimations bakedAnimations = null;
        if (spec.animationResource() != null) {
            String rawAnim = readResourceText(manager, spec.animationResource());
            if (rawAnim != null) {
                try {
                    JsonObject normalizedAnim = BedrockGeoNormalizer.normalizeAnimationJson(rawAnim);
                    bakedAnimations = JsonUtil.GEO_GSON.fromJson(
                            GsonHelper.getAsJsonObject(normalizedAnim, "animations"),
                            BakedAnimations.class
                    );
                } catch (Exception ex) {
                    LOGGER.warn("[GTSandbox][AddonRender] 扩展模型动画解析失败（回退至程序化 IK）: {} -> {}",
                            spec.animationResource(), ex.getMessage());
                }
            }
        }

        SkeletonRigProfile rigProfile = SkeletonBoneMapper.analyze(
                bakedGeo,
                spec.boneOverrides(),
                spec.alignmentOverride()
        );
        return new LoadedAddonModel(spec, bakedGeo, bakedAnimations, rigProfile);
    }

    @Nullable
    private static String readResourceText(ResourceManager manager, ResourceLocation location) throws Exception {
        Optional<Resource> resOpt = manager.getResource(location);
        if (resOpt.isEmpty()) {
            return null;
        }
        try (InputStream in = resOpt.get().open()) {
            return BedrockGeoNormalizer.decodeUtf8StrippingBom(in.readAllBytes());
        }
    }

    @Nullable
    public BakedGeoModel resolveBakedModelByLocation(@Nullable ResourceLocation modelLocation) {
        if (modelLocation == null) {
            return null;
        }
        LoadedAddonModel loaded = this.loadedByRes.get(modelLocation);
        return loaded != null ? loaded.bakedModel() : null;
    }

    public boolean hasAnimation(@Nullable String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        return loaded != null && loaded.bakedAnimations() != null;
    }

    public int getRegisteredCount() {
        return this.specsById.size();
    }

    @Nullable
    private LoadedAddonModel getLoaded(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        return this.loadedById.get(GiantessModelCatalog.normalizeModelId(modelId));
    }

    // ==================== GiantessRenderProvider 实现 ====================

    @Override
    public boolean supports(String modelId) {
        return this.loadedById.containsKey(GiantessModelCatalog.normalizeModelId(modelId));
    }

    @Override
    public ResourceLocation getModelResource(GiantessDummyEntity animatable, String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.spec().modelResource() : FALLBACK_MODEL;
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable, String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.spec().textureResource() : FALLBACK_TEXTURE;
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable, String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        if (loaded != null && loaded.spec().animationResource() != null) {
            return loaded.spec().animationResource();
        }
        return FALLBACK_ANIMATION;
    }

    @Override
    @Nullable
    public BakedGeoModel resolveBakedModel(ResourceLocation modelLocation, String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.bakedModel() : this.resolveBakedModelByLocation(modelLocation);
    }

    @Override
    @Nullable
    public Animation resolveAnimation(GiantessDummyEntity animatable, String modelId, String requestedName) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        if (loaded != null && loaded.bakedAnimations() != null) {
            Animation exact = loaded.bakedAnimations().getAnimation(requestedName);
            if (exact != null) {
                return exact;
            }
            String preferred = loaded.spec().preferredIdleAnimation();
            if (preferred != null) {
                Animation fallback = loaded.bakedAnimations().getAnimation(preferred);
                if (fallback != null) {
                    return fallback;
                }
            }
        }
        return GiantessRenderRegistry.EMPTY_LOOP_ANIMATION;
    }

    @Override
    public SkeletonRigProfile getRigProfile(String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.rigProfile() : SkeletonRigProfile.NATIVE_PROFILE;
    }

    @Override
    public ModelAlignmentMetrics getAlignment(String modelId) {
        LoadedAddonModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.rigProfile().getAlignment() : ModelAlignmentMetrics.IDENTITY;
    }
}
