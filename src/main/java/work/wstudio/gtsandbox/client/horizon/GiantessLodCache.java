package work.wstudio.gtsandbox.client.horizon;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.loading.json.raw.Model;
import software.bernie.geckolib.loading.object.BakedModelFactory;
import software.bernie.geckolib.loading.object.GeometryTree;
import software.bernie.geckolib.util.JsonUtil;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.client.model.BedrockGeoNormalizer;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;

import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端巨大娘多级 LOD 资产缓存（按需自动烘焙 + 资源热重载自动失效）：
 * <ul>
 *   <li>通过 {@link GiantessRenderRegistry} 统一覆盖内置白模（{@code dummy}）、内置秦弦（{@code anime}）、
 *       内置沙林精模（{@code shalin}）、纯数据模型包（{@code pack:}）以及所有经服务器权威激活的附属模型（{@code ext:}）；</li>
 *   <li>联机环境中遇到未激活或缺失的扩展模型 ID 时，自动回退至与近景一致的内置模型 LOD，杜绝崩溃与退化色块；</li>
 *   <li>每个模型仅在首次进入中远距渲染时按需烘焙一次（通常 1～4ms），并随 {@code F3+T} 与扩展包同步重载自动重建。</li>
 * </ul>
 */
public final class GiantessLodCache {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ResourceLocation DUMMY_GEO =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_dummy.geo.json");
    private static final ResourceLocation DUMMY_TEX =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_dummy.png");

    private static final ResourceLocation ANIME_GEO =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_anime.geo.json");
    private static final ResourceLocation ANIME_TEX =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_anime.png");

    private static final Map<String, GiantessModelLodSet> CACHE = new ConcurrentHashMap<>();
    private static final Set<String> FAILED_IDS = ConcurrentHashMap.newKeySet();

    private GiantessLodCache() {
    }

    /**
     * 清空全部已烘焙的 LOD 缓存（在资源包重载 F3+T、扩展包重载或退出服务器时调用）。
     */
    public static void invalidateAll() {
        CACHE.clear();
        FAILED_IDS.clear();
    }

    /**
     * 获取或按需自动烘焙指定模型的三档 LOD 资产集；若烘焙失败则返回 {@code null}。
     */
    @Nullable
    public static GiantessModelLodSet getOrBake(@Nullable String rawModelId) {
        String normalized = GiantessModelCatalog.normalizeModelId(rawModelId);
        GiantessModelLodSet cached = CACHE.get(normalized);
        if (cached != null) {
            return cached;
        }
        if (FAILED_IDS.contains(normalized)) {
            return null;
        }

        // 未激活或未安装的扩展模型与 GiantessDummyModel 保持完全一致的回退目标（内置秦弦精模）
        String resolvedKey = resolveEffectiveModelKey(normalized);
        if (!resolvedKey.equals(normalized)) {
            GiantessModelLodSet fallback = getOrBake(resolvedKey);
            if (fallback != null) {
                CACHE.put(normalized, fallback);
            }
            return fallback;
        }

        GiantessModelLodSet baked = bakeModel(normalized);
        if (baked != null && baked.isValid()) {
            CACHE.put(normalized, baked);
            return baked;
        }
        FAILED_IDS.add(normalized);
        return null;
    }

    private static String resolveEffectiveModelKey(String normalizedId) {
        if (GiantessModelCatalog.isBuiltin(normalizedId)) {
            return normalizedId;
        }
        if (GiantessRenderRegistry.getInstance().resolveProvider(normalizedId) != null) {
            return normalizedId;
        }
        return GiantessModelCatalog.MODEL_ANIME;
    }

    @Nullable
    private static GiantessModelLodSet bakeModel(String modelId) {
        long startNs = System.nanoTime();
        try {
            // 1. 内置高精模型（艾琳）及所有扩展包 API 注册的渲染提供者（含自定义后端）
            GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
            if (provider != null) {
                ResourceLocation modelRes = provider.getModelResource(null, modelId);
                BakedGeoModel geo = provider.resolveBakedModel(modelRes, modelId);
                if (geo == null && modelRes != null) {
                    geo = GiantessRenderRegistry.getInstance().resolveBakedModelByLocation(modelRes);
                }
                if (geo == null && modelRes != null) {
                    geo = loadGeoModelFromResources(modelRes);
                }
                if (geo == null) {
                    return null;
                }
                ResourceLocation texRes = provider.getTextureResource(null, modelId);
                SkeletonRigProfile rig = provider.getRigProfile(modelId);
                return bakeWithBestAvailableTexture(modelId, geo, texRes, rig, startNs);
            }

            // 2. 经典内置模型（体素白模 dummy / 内置秦弦 anime）
            boolean isDummy = GiantessModelCatalog.MODEL_DUMMY.equals(modelId);
            ResourceLocation geoRes = isDummy ? DUMMY_GEO : ANIME_GEO;
            ResourceLocation texRes = isDummy ? DUMMY_TEX : ANIME_TEX;
            BakedGeoModel geo = loadGeoModelFromResources(geoRes);
            if (geo == null) {
                return null;
            }
            return bakeWithBestAvailableTexture(modelId, geo, texRes, SkeletonRigProfile.NATIVE_PROFILE, startNs);
        } catch (Exception ex) {
            LOGGER.warn("[Horizon][LOD] 自动烘焙模型 {} 的多级 LOD 失败: {}", modelId, ex.getMessage());
            return null;
        }
    }

    @Nullable
    private static GiantessModelLodSet bakeWithBestAvailableTexture(
            String modelId,
            BakedGeoModel geo,
            ResourceLocation texRes,
            SkeletonRigProfile rig,
            long startNs
    ) {
        // 若自定义渲染后端使用 DynamicTexture，直接借用内存像素（不释放其生命周期）
        NativeImage borrowed = peekDynamicTexturePixels(texRes);
        if (borrowed != null) {
            GiantessModelLodSet set = GiantessAutoLodBaker.bake(modelId, geo, texRes, borrowed, rig);
            logBaked(modelId, set, startNs);
            return set;
        }
        NativeImage ownedImage = loadResourceTextureImage(texRes);
        try {
            GiantessModelLodSet set = GiantessAutoLodBaker.bake(modelId, geo, texRes, ownedImage, rig);
            logBaked(modelId, set, startNs);
            return set;
        } finally {
            if (ownedImage != null) {
                ownedImage.close();
            }
        }
    }

    @Nullable
    private static BakedGeoModel loadGeoModelFromResources(ResourceLocation geoRes) throws Exception {
        ResourceManager manager = Minecraft.getInstance().getResourceManager();
        Optional<Resource> resOpt = manager.getResource(geoRes);
        if (resOpt.isEmpty()) {
            return null;
        }
        String rawText;
        try (InputStream in = resOpt.get().open()) {
            rawText = BedrockGeoNormalizer.decodeUtf8StrippingBom(in.readAllBytes());
        }
        JsonObject normalized = BedrockGeoNormalizer.normalizeGeoJson(rawText);
        Model rawModel = JsonUtil.GEO_GSON.fromJson(normalized, Model.class);
        if (rawModel == null || rawModel.minecraftGeometry() == null || rawModel.minecraftGeometry().length == 0) {
            return null;
        }
        GeometryTree tree = GeometryTree.fromModel(rawModel);
        return BakedModelFactory.getForNamespace(Gtsandbox.MODID).constructGeoModel(tree);
    }

    @Nullable
    private static NativeImage loadResourceTextureImage(ResourceLocation texRes) {
        try {
            ResourceManager manager = Minecraft.getInstance().getResourceManager();
            Optional<Resource> resOpt = manager.getResource(texRes);
            if (resOpt.isEmpty()) {
                return null;
            }
            try (InputStream in = resOpt.get().open()) {
                return NativeImage.read(in);
            }
        } catch (Exception ex) {
            LOGGER.debug("[Horizon][LOD] 读取贴图 {} 像素失败，将使用默认面色: {}", texRes, ex.getMessage());
            return null;
        }
    }

    @Nullable
    private static NativeImage peekDynamicTexturePixels(ResourceLocation texRes) {
        try {
            AbstractTexture tex = Minecraft.getInstance().getTextureManager().getTexture(texRes);
            if (tex instanceof DynamicTexture dynamicTexture) {
                return dynamicTexture.getPixels();
            }
        } catch (Exception ex) {
            // 非动态纹理或尚未绑定时安全回退，由资源管理器读取 PNG
            return null;
        }
        return null;
    }

    private static void logBaked(String modelId, GiantessModelLodSet set, long startNs) {
        double elapsedMs = (System.nanoTime() - startNs) * 1.0E-6D;
        LOGGER.info("[Horizon][LOD] 自动生成模型 {} 多级 LOD 完成 ({} ms): {}",
                modelId, String.format("%.2f", elapsedMs), set.summary());
    }
}
