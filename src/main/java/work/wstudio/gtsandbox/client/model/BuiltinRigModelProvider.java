package work.wstudio.gtsandbox.client.model;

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
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.client.horizon.GiantessLodCache;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.io.InputStream;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 模组内置高精骨架模型提供者（仅客户端）：
 * <ul>
 *   <li>为随模组内置分发的非 32px 精模（如艾琳白外套版与无外套版）直接从 {@code assets/gtsandbox/} 加载几何、贴图与原创动画；</li>
 *   <li>复用 {@link SkeletonBoneMapper} 自动完成 16 根核心/脚掌骨映射、外套衣摆/发丝次级物理绑定、
 *       32px 脚底贴地归一化与 12 块精确 3D OBB 比例烘焙，并将烘焙结果回写至 {@link GiantessModelCatalog}；</li>
 *   <li>原生使用标准内置纹理 {@link ResourceLocation}，无需额外 {@code DynamicTexture} 显存且支持资源包覆盖。</li>
 * </ul>
 */
public final class BuiltinRigModelProvider implements GiantessRenderProvider {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final BuiltinRigModelProvider INSTANCE = new BuiltinRigModelProvider();

    private static final ResourceLocation AILEEN_ANIMATION_RES =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "animations/giantess_aileen.animation.json");
    private static final ResourceLocation SHALIN_ANIMATION_RES =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "animations/giantess_shalin.animation.json");
    private static final String DEFAULT_IDLE_ANIM_NAME = "animation.giantess_dummy.idle";

    private record BuiltinModelSpec(
            String modelId,
            ResourceLocation modelResource,
            ResourceLocation textureResource,
            ResourceLocation animationResource,
            Map<GiantessBoneSlot, String> boneOverrides
    ) {
    }

    private record LoadedBuiltinModel(
            BuiltinModelSpec spec,
            BakedGeoModel bakedModel,
            @Nullable BakedAnimations bakedAnimations,
            SkeletonRigProfile rigProfile
    ) {
    }

    private static final List<BuiltinModelSpec> SPECS = List.of(
            new BuiltinModelSpec(
                    GiantessModelCatalog.MODEL_AILEEN_COAT,
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_aileen_coat.geo.json"),
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_aileen_coat.png"),
                    AILEEN_ANIMATION_RES,
                    buildAileenOverrides(true)
            ),
            new BuiltinModelSpec(
                    GiantessModelCatalog.MODEL_AILEEN_NOCOAT,
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_aileen_nocoat.geo.json"),
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_aileen_nocoat.png"),
                    AILEEN_ANIMATION_RES,
                    buildAileenOverrides(false)
            ),
            new BuiltinModelSpec(
                    GiantessModelCatalog.MODEL_SHALIN,
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_shalin.geo.json"),
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_shalin.png"),
                    SHALIN_ANIMATION_RES,
                    buildShalinOverrides(true)
            ),
            new BuiltinModelSpec(
                    GiantessModelCatalog.MODEL_SHALIN_BASE,
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_shalin_base.geo.json"),
                    ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_shalin.png"),
                    SHALIN_ANIMATION_RES,
                    buildShalinOverrides(false)
            )
    );

    private volatile Map<String, LoadedBuiltinModel> loadedById = Collections.emptyMap();
    private volatile Map<ResourceLocation, LoadedBuiltinModel> loadedByModelRes = Collections.emptyMap();
    private volatile boolean initialized = false;

    private BuiltinRigModelProvider() {
    }

    public static BuiltinRigModelProvider getInstance() {
        return INSTANCE;
    }

    private static Map<GiantessBoneSlot, String> buildAileenOverrides(boolean withCoat) {
        EnumMap<GiantessBoneSlot, String> map = new EnumMap<>(GiantessBoneSlot.class);
        map.put(GiantessBoneSlot.HAIR_BACK, "LongHair");
        map.put(GiantessBoneSlot.HAIR_BANGS, "front_h1");
        if (withCoat) {
            // 将白外套三片下摆绑定到裙摆物理槽位，走路抬腿自动顶起防穿模并伴随空气摆动
            map.put(GiantessBoneSlot.SKIRT_BACK, "CoatSkirtBack");
            map.put(GiantessBoneSlot.SKIRT_LEFT, "CoatSkirtLeft");
            map.put(GiantessBoneSlot.SKIRT_RIGHT, "CoatSkirtRight");
        }
        return Collections.unmodifiableMap(map);
    }

    private static Map<GiantessBoneSlot, String> buildShalinOverrides(boolean withOutfit) {
        EnumMap<GiantessBoneSlot, String> map = new EnumMap<>(GiantessBoneSlot.class);
        map.put(GiantessBoneSlot.HAIR_BACK, "HairBack");
        map.put(GiantessBoneSlot.HAIR_SIDE_LEFT, "HairSideLeft");
        map.put(GiantessBoneSlot.HAIR_SIDE_RIGHT, "HairSideRight");
        map.put(GiantessBoneSlot.HAIR_BANGS, "HairBangs");
        if (withOutfit) {
            map.put(GiantessBoneSlot.SKIRT_FRONT, "SkirtFront");
            map.put(GiantessBoneSlot.SKIRT_BACK, "SkirtBack");
            map.put(GiantessBoneSlot.SKIRT_LEFT, "SkirtLeft");
            map.put(GiantessBoneSlot.SKIRT_RIGHT, "SkirtRight");
        }
        return Collections.unmodifiableMap(map);
    }

    @Nullable
    private static BuiltinModelSpec findSpec(@Nullable String modelId) {
        String normalized = GiantessModelCatalog.normalizeModelId(modelId);
        for (BuiltinModelSpec spec : SPECS) {
            if (spec.modelId().equals(normalized)) {
                return spec;
            }
        }
        return null;
    }

    /**
     * 在客户端启动与资源重载（F3+T）时重新从资源管理器加载并烘焙全部内置精模。
     */
    public synchronized void reload(@Nullable ResourceManager resourceManager) {
        ResourceManager manager = resourceManager != null
                ? resourceManager
                : Minecraft.getInstance().getResourceManager();
        if (manager == null) {
            return;
        }

        Map<String, LoadedBuiltinModel> nextById = new LinkedHashMap<>();
        Map<ResourceLocation, LoadedBuiltinModel> nextByRes = new LinkedHashMap<>();

        for (BuiltinModelSpec spec : SPECS) {
            try {
                LoadedBuiltinModel loaded = bakeBuiltinModel(manager, spec);
                if (loaded == null) {
                    continue;
                }
                nextById.put(spec.modelId(), loaded);
                nextByRes.put(spec.modelResource(), loaded);

                // 回写烘焙后的精确 OBB 比例与对齐摘要，确保 GUI/指令切换模型时立即同步至服务端
                GiantessModelCatalog.updateBuiltinRigData(
                        spec.modelId(),
                        loaded.rigProfile().getAlignment(),
                        loaded.rigProfile().getProportions(),
                        loaded.rigProfile().getShortSummary()
                );
                LOGGER.info("[GTSandbox][BuiltinModel] 已烘焙内置精模 {}: {}",
                        spec.modelId(), loaded.rigProfile().getShortSummary());
            } catch (Exception ex) {
                LOGGER.error("[GTSandbox][BuiltinModel] 加载内置精模 {} 失败", spec.modelId(), ex);
            }
        }

        this.loadedById = Collections.unmodifiableMap(nextById);
        this.loadedByModelRes = Collections.unmodifiableMap(nextByRes);
        this.initialized = true;
        GiantessLodCache.invalidateAll();
    }

    private void ensureLoaded() {
        if (!this.initialized) {
            this.reload(null);
        }
    }

    @Nullable
    private static LoadedBuiltinModel bakeBuiltinModel(ResourceManager manager, BuiltinModelSpec spec) throws Exception {
        // 1. 读取并烘焙内置 .geo.json
        String rawGeo = readResourceText(manager, spec.modelResource());
        if (rawGeo == null) {
            LOGGER.warn("[GTSandbox][BuiltinModel] 未找到内置几何资源: {}", spec.modelResource());
            return null;
        }
        JsonObject normalizedGeo = BedrockGeoNormalizer.normalizeGeoJson(rawGeo);
        Model rawModel = JsonUtil.GEO_GSON.fromJson(normalizedGeo, Model.class);
        if (rawModel == null || rawModel.minecraftGeometry() == null || rawModel.minecraftGeometry().length == 0) {
            LOGGER.warn("[GTSandbox][BuiltinModel] 内置几何资源解析为空: {}", spec.modelResource());
            return null;
        }
        GeometryTree tree = GeometryTree.fromModel(rawModel);
        BakedGeoModel bakedGeo = BakedModelFactory.getForNamespace(Gtsandbox.MODID).constructGeoModel(tree);

        // 2. 读取并烘焙原创 GeckoLib 动画
        BakedAnimations bakedAnimations = null;
        String rawAnim = readResourceText(manager, spec.animationResource());
        if (rawAnim != null) {
            try {
                JsonObject normalizedAnim = BedrockGeoNormalizer.normalizeAnimationJson(rawAnim);
                bakedAnimations = JsonUtil.GEO_GSON.fromJson(
                        GsonHelper.getAsJsonObject(normalizedAnim, "animations"),
                        BakedAnimations.class
                );
            } catch (Exception ex) {
                LOGGER.warn("[GTSandbox][BuiltinModel] 解析内置动画失败（回退至程序化 IK）: {} -> {}",
                        spec.animationResource(), ex.getMessage());
            }
        }

        // 3. 自动骨架映射与 32px 严格 OBB 几何对齐
        SkeletonRigProfile rigProfile = SkeletonBoneMapper.analyze(
                bakedGeo,
                spec.boneOverrides(),
                SkeletonBoneMapper.AlignmentOverride.DEFAULT
        );

        return new LoadedBuiltinModel(spec, bakedGeo, bakedAnimations, rigProfile);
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
    private LoadedBuiltinModel getLoaded(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        this.ensureLoaded();
        return this.loadedById.get(GiantessModelCatalog.normalizeModelId(modelId));
    }

    /**
     * 按模型逻辑 ResourceLocation 直接解析内置精模烘焙体。
     */
    @Nullable
    public BakedGeoModel resolveBakedModelByLocation(@Nullable ResourceLocation modelLocation) {
        if (modelLocation == null) {
            return null;
        }
        this.ensureLoaded();
        LoadedBuiltinModel loaded = this.loadedByModelRes.get(modelLocation);
        return loaded != null ? loaded.bakedModel() : null;
    }

    // ==================== GiantessRenderProvider 实现 ====================

    @Override
    public boolean supports(String modelId) {
        return findSpec(modelId) != null;
    }

    @Override
    public ResourceLocation getModelResource(GiantessDummyEntity animatable, String modelId) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        if (loaded != null) {
            return loaded.spec().modelResource();
        }
        BuiltinModelSpec spec = findSpec(modelId);
        return spec != null ? spec.modelResource() : SPECS.get(0).modelResource();
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable, String modelId) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        if (loaded != null) {
            return loaded.spec().textureResource();
        }
        BuiltinModelSpec spec = findSpec(modelId);
        return spec != null ? spec.textureResource() : SPECS.get(0).textureResource();
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable, String modelId) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        if (loaded != null) {
            return loaded.spec().animationResource();
        }
        BuiltinModelSpec spec = findSpec(modelId);
        return spec != null ? spec.animationResource() : AILEEN_ANIMATION_RES;
    }

    @Override
    @Nullable
    public BakedGeoModel resolveBakedModel(ResourceLocation modelLocation, String modelId) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        if (loaded != null) {
            return loaded.bakedModel();
        }
        return this.resolveBakedModelByLocation(modelLocation);
    }

    @Override
    @Nullable
    public Animation resolveAnimation(GiantessDummyEntity animatable, String modelId, String requestedName) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        if (loaded != null && loaded.bakedAnimations() != null) {
            Animation exact = loaded.bakedAnimations().getAnimation(requestedName);
            if (exact != null) {
                return exact;
            }
            Animation fallback = loaded.bakedAnimations().getAnimation(DEFAULT_IDLE_ANIM_NAME);
            if (fallback != null) {
                return fallback;
            }
        }
        return GiantessRenderRegistry.EMPTY_LOOP_ANIMATION;
    }

    @Override
    public SkeletonRigProfile getRigProfile(String modelId) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.rigProfile() : SkeletonRigProfile.NATIVE_PROFILE;
    }

    @Override
    public ModelAlignmentMetrics getAlignment(String modelId) {
        LoadedBuiltinModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.rigProfile().getAlignment() : ModelAlignmentMetrics.IDENTITY;
    }
}
