package work.wstudio.gtsandbox.client.modelpack;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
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
import work.wstudio.gtsandbox.client.model.BedrockGeoNormalizer;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonBoneMapper;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;
import work.wstudio.gtsandbox.modelpack.ModelPackContentReader;
import work.wstudio.gtsandbox.modelpack.ModelPackManifest;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 纯数据模型包（{@code data/gtsandbox/models/}）客户端渲染提供者（仅物理客户端）：
 * <ul>
 *   <li>直接从 {@code .zip} 或解压目录加载 {@code .geo.json}、{@code .png}（运行时 {@link DynamicTexture}）
 *       与可选 {@code .animation.json}，无需打包 Forge {@code .jar} 即可热重载；</li>
 *   <li>完整复用 {@link BedrockGeoNormalizer} 与 {@link SkeletonBoneMapper} 自动对齐与 3D OBB 烘焙管线；</li>
 *   <li>重载时自动释放旧 {@link DynamicTexture}，防止反复执行 {@code F3+T} 或 {@code /gtsaddons reload} 泄漏显存。</li>
 * </ul>
 */
public final class ModelPackRenderProvider implements GiantessRenderProvider {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ModelPackRenderProvider INSTANCE = new ModelPackRenderProvider();

    private static final ResourceLocation FALLBACK_MODEL =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_dummy.geo.json");
    private static final ResourceLocation FALLBACK_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_dummy.png");
    private static final ResourceLocation FALLBACK_ANIMATION =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "animations/giantess_dummy.animation.json");

    private record LoadedClientPackModel(
            ModelPackManifest.ModelEntry entry,
            ResourceLocation modelLocation,
            ResourceLocation textureLocation,
            ResourceLocation animationLocation,
            BakedGeoModel bakedModel,
            @Nullable BakedAnimations bakedAnimations,
            SkeletonRigProfile rigProfile
    ) {
    }

    private volatile Map<String, LoadedClientPackModel> loadedById = Collections.emptyMap();
    private volatile Map<ResourceLocation, LoadedClientPackModel> loadedByRes = Collections.emptyMap();
    private final Map<ResourceLocation, DynamicTexture> registeredTextures = new LinkedHashMap<>();

    private ModelPackRenderProvider() {
    }

    public static ModelPackRenderProvider getInstance() {
        return INSTANCE;
    }

    /**
     * 重新扫描模型包目录并在客户端烘焙所有纯数据模型的几何、贴图与动画。
     */
    public synchronized void reload() {
        // 1. 先刷新双端纯数据清单（元信息、台词表、音效槽位映射、别名表）
        ModelPackRegistry.getInstance().reload();

        Minecraft minecraft = Minecraft.getInstance();
        TextureManager textureManager = minecraft != null ? minecraft.getTextureManager() : null;
        if (textureManager == null) {
            return;
        }

        // 2. 释放上一次热重载登记的动态纹理
        for (Map.Entry<ResourceLocation, DynamicTexture> oldTex : this.registeredTextures.entrySet()) {
            textureManager.release(oldTex.getKey());
            oldTex.getValue().close();
        }
        this.registeredTextures.clear();

        Map<String, LoadedClientPackModel> nextById = new LinkedHashMap<>();
        Map<ResourceLocation, LoadedClientPackModel> nextByRes = new LinkedHashMap<>();

        // 3. 逐个模型烘焙几何、贴图、动画与 32px OBB 对齐参数
        for (ModelPackRegistry.LoadedModel loaded : ModelPackRegistry.getInstance().getLoadedModels()) {
            ModelPackManifest.ModelEntry entry = loaded.entry();
            try {
                LoadedClientPackModel clientModel = bakePackModel(textureManager, entry, loaded.reader());
                if (clientModel == null) {
                    continue;
                }
                nextById.put(entry.modelId(), clientModel);
                nextByRes.put(clientModel.modelLocation(), clientModel);
            } catch (Exception ex) {
                LOGGER.error("[GTSandbox][ModelPackRender] 烘焙模型包角色 {} 失败", entry.modelId(), ex);
            }
        }

        this.loadedById = Collections.unmodifiableMap(nextById);
        this.loadedByRes = Collections.unmodifiableMap(nextByRes);
    }

    @Nullable
    private LoadedClientPackModel bakePackModel(
            TextureManager textureManager,
            ModelPackManifest.ModelEntry entry,
            ModelPackContentReader reader
    ) throws Exception {
        // 1. 读取并规范化几何体（双保险拒收 YSGP 加密头）
        byte[] geoBytes = reader.readBytes(entry.geoPath());
        if (geoBytes == null || geoBytes.length == 0) {
            LOGGER.warn("[GTSandbox][ModelPackRender] 无法读取几何文件: {} -> {}", entry.modelId(), entry.geoPath());
            return null;
        }
        if (BedrockGeoNormalizer.isEncryptedYsmHeader(geoBytes)) {
            LOGGER.warn("[GTSandbox][ModelPackRender] 拒收加密 YSM 几何文件（不做解密）: {} -> {}",
                    entry.modelId(), entry.geoPath());
            return null;
        }
        String rawGeo = BedrockGeoNormalizer.decodeUtf8StrippingBom(geoBytes);
        if (rawGeo.isBlank()) {
            LOGGER.warn("[GTSandbox][ModelPackRender] 几何文件为空: {} -> {}", entry.modelId(), entry.geoPath());
            return null;
        }
        JsonObject normalizedGeo = BedrockGeoNormalizer.normalizeGeoJson(rawGeo);
        Model rawModel = JsonUtil.GEO_GSON.fromJson(normalizedGeo, Model.class);
        if (rawModel == null || rawModel.minecraftGeometry() == null || rawModel.minecraftGeometry().length == 0) {
            LOGGER.warn("[GTSandbox][ModelPackRender] 几何文件解析为空: {}", entry.modelId());
            return null;
        }
        GeometryTree tree = GeometryTree.fromModel(rawModel);
        BakedGeoModel bakedGeo = BakedModelFactory.getForNamespace(Gtsandbox.MODID).constructGeoModel(tree);

        // 2. 读取 PNG 贴图并注册为运行时 DynamicTexture
        byte[] pngBytes = reader.readBytes(entry.texturePath());
        if (pngBytes == null || pngBytes.length == 0) {
            LOGGER.warn("[GTSandbox][ModelPackRender] 无法读取贴图文件: {} -> {}", entry.modelId(), entry.texturePath());
            return null;
        }
        String safePack = sanitizeResourcePath(entry.packId());
        String safeName = sanitizeResourcePath(entry.name());
        ResourceLocation modelLoc = ResourceLocation.fromNamespaceAndPath(
                Gtsandbox.MODID, "modelpack/" + safePack + "/" + safeName + ".geo.json");
        ResourceLocation textureLoc = ResourceLocation.fromNamespaceAndPath(
                Gtsandbox.MODID, "textures/modelpack/" + safePack + "/" + safeName + ".png");
        ResourceLocation animLoc = ResourceLocation.fromNamespaceAndPath(
                Gtsandbox.MODID, "modelpack/" + safePack + "/" + safeName + ".animation.json");

        NativeImage image = NativeImage.read(new ByteArrayInputStream(pngBytes));
        DynamicTexture dynamicTexture = new DynamicTexture(image);
        textureManager.register(textureLoc, dynamicTexture);
        this.registeredTextures.put(textureLoc, dynamicTexture);

        // 3. 解析可选动画 JSON（若为 YSGP 加密头则跳过并回退程序化 IK）
        BakedAnimations bakedAnimations = null;
        if (entry.animationPath() != null) {
            byte[] animBytes = reader.readBytes(entry.animationPath());
            if (animBytes != null && BedrockGeoNormalizer.isEncryptedYsmHeader(animBytes)) {
                LOGGER.warn("[GTSandbox][ModelPackRender] 跳过加密 YSM 动画文件（不做解密）: {} -> {}",
                        entry.modelId(), entry.animationPath());
                animBytes = null;
            }
            String rawAnim = animBytes != null ? BedrockGeoNormalizer.decodeUtf8StrippingBom(animBytes) : null;
            if (rawAnim != null && !rawAnim.isBlank()) {
                try {
                    JsonObject normalizedAnim = BedrockGeoNormalizer.normalizeAnimationJson(rawAnim);
                    bakedAnimations = JsonUtil.GEO_GSON.fromJson(
                            GsonHelper.getAsJsonObject(normalizedAnim, "animations"),
                            BakedAnimations.class
                    );
                } catch (Exception ex) {
                    LOGGER.warn("[GTSandbox][ModelPackRender] 模型包动画解析失败（回退至程序化 IK）: {} -> {}",
                            entry.modelId(), ex.getMessage());
                }
            }
        }

        // 4. 自动骨架映射与 32px 脚底贴地归一化
        ModelPackManifest.AlignmentConfig cfg = entry.alignment();
        SkeletonBoneMapper.AlignmentOverride override = cfg != null
                ? new SkeletonBoneMapper.AlignmentOverride(
                        cfg.autoNormalize(),
                        cfg.scaleOverride(),
                        cfg.yOffsetPx(),
                        cfg.forwardFlip180())
                : SkeletonBoneMapper.AlignmentOverride.DEFAULT;
        SkeletonRigProfile rigProfile = SkeletonBoneMapper.analyze(bakedGeo, entry.boneOverrides(), override);

        GiantessModelCatalog.updateModelRigData(
                entry.modelId(),
                rigProfile.getAlignment(),
                rigProfile.getProportions(),
                rigProfile.getShortSummary()
        );
        LOGGER.info("[GTSandbox][ModelPackRender] 已烘焙模型包角色 {}: {}",
                entry.modelId(), rigProfile.getShortSummary());

        return new LoadedClientPackModel(
                entry,
                modelLoc,
                textureLoc,
                animLoc,
                bakedGeo,
                bakedAnimations,
                rigProfile
        );
    }

    private static String sanitizeResourcePath(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-' || ch == '.') {
                sb.append(ch);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "pack" : sb.toString();
    }

    @Nullable
    public BakedGeoModel resolveBakedModelByLocation(@Nullable ResourceLocation modelLocation) {
        if (modelLocation == null) {
            return null;
        }
        LoadedClientPackModel loaded = this.loadedByRes.get(modelLocation);
        return loaded != null ? loaded.bakedModel() : null;
    }

    @Nullable
    private LoadedClientPackModel getLoaded(@Nullable String modelId) {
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
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.modelLocation() : FALLBACK_MODEL;
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable, String modelId) {
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.textureLocation() : FALLBACK_TEXTURE;
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable, String modelId) {
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.animationLocation() : FALLBACK_ANIMATION;
    }

    @Override
    @Nullable
    public BakedGeoModel resolveBakedModel(ResourceLocation modelLocation, String modelId) {
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.bakedModel() : this.resolveBakedModelByLocation(modelLocation);
    }

    @Override
    @Nullable
    public Animation resolveAnimation(GiantessDummyEntity animatable, String modelId, String requestedName) {
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        if (loaded != null && loaded.bakedAnimations() != null) {
            Animation exact = loaded.bakedAnimations().getAnimation(requestedName);
            if (exact != null) {
                return exact;
            }
            String preferred = loaded.entry().idleAnimation();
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
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.rigProfile() : SkeletonRigProfile.NATIVE_PROFILE;
    }

    @Override
    public ModelAlignmentMetrics getAlignment(String modelId) {
        LoadedClientPackModel loaded = this.getLoaded(modelId);
        return loaded != null ? loaded.rigProfile().getAlignment() : ModelAlignmentMetrics.IDENTITY;
    }
}
