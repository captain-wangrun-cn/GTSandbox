package work.wstudio.gtsandbox.client.api;

import com.mojang.logging.LogUtils;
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

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.client.horizon.GiantessLodCache;
import work.wstudio.gtsandbox.client.model.BuiltinRigModelProvider;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.modelpack.ModelPackRenderProvider;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端统一巨大娘渲染注册中心（取代旧 {@code ExternalModelRegistry}）：
 * <ul>
 *   <li>启动与按 {@code F3+T} 重载资源时，同步重新烘焙内置精模（艾琳）与所有扩展包模型；</li>
 *   <li>严格遵循「服务器权威」策略：非内置模型必须 {@link GtsandboxAddonRegistry#isModelActive(String)}
 *       为 {@code true} 才允许激活渲染，客户端独有扩展包在联机世界自动回退至内置模型。</li>
 * </ul>
 */
public final class GiantessRenderRegistry implements ResourceManagerReloadListener {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final GiantessRenderRegistry INSTANCE = new GiantessRenderRegistry();

    /** 扩展或内置精模缺少 .animation.json 时的零开销空循环动画，避免 GeckoLib 报错刷屏。 */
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

    private final AddonModelRenderProvider addonSpecProvider = new AddonModelRenderProvider();
    private final List<GiantessRenderProvider> customProviders = new ArrayList<>();
    private boolean eventsDispatched = false;

    private GiantessRenderRegistry() {
    }

    public static GiantessRenderRegistry getInstance() {
        return INSTANCE;
    }

    /**
     * 在客户端初始化阶段派发一次客户端扩展渲染注册事件。
     */
    public synchronized void dispatchClientRegistrationEvents() {
        if (this.eventsDispatched) {
            return;
        }
        this.eventsDispatched = true;
        GtsandboxAddonRegistry.postRegistrationEvent(
                new GtsandboxClientAddonEvents.RegisterClientModelSpecsEvent(this.addonSpecProvider));
        GtsandboxAddonRegistry.postRegistrationEvent(
                new GtsandboxClientAddonEvents.RegisterClientModelRenderersEvent(this));
        LOGGER.info("[GTSandbox][AddonRender] 客户端扩展渲染事件派发完成: 规格模型={}, 自定义后端={}",
                this.addonSpecProvider.getRegisteredCount(), this.customProviders.size());
    }

    public synchronized void registerCustomProvider(GiantessRenderProvider provider) {
        if (provider != null && !this.customProviders.contains(provider)) {
            this.customProviders.add(provider);
        }
    }

    /**
     * 按优先级解析接管指定 modelId 的渲染提供者：
     * 内置高精模型 -> 纯数据模型包（pack:，联机宽松回退） -> 服务器允许激活的扩展包自定义后端 ->
     * 服务器允许激活的规格型扩展模型 -> null（经典内置模型）。
     */
    @Nullable
    public GiantessRenderProvider resolveProvider(@Nullable String rawModelId) {
        String modelId = GiantessModelCatalog.normalizeModelId(rawModelId);
        // 仅核心兜底白模（dummy）直接走经典内置渲染；其余官方内置人物与第三方模型均走统一模型包管线
        if (GiantessModelCatalog.isCoreBuiltin(modelId)) {
            return null;
        }
        ModelPackRenderProvider packProvider = ModelPackRenderProvider.getInstance();
        if (packProvider.supports(modelId)) {
            return packProvider;
        }
        if (GiantessModelCatalog.isModelPack(modelId)) {
            return null;
        }
        BuiltinRigModelProvider builtinRig = BuiltinRigModelProvider.getInstance();
        if (builtinRig.supports(modelId)) {
            return builtinRig;
        }
        // 代码扩展包严格遵循服务器权威：未在当前服务器清单中激活的扩展包模型一律不生效
        if (!GtsandboxAddonRegistry.getInstance().isModelActive(modelId)) {
            return null;
        }
        for (GiantessRenderProvider provider : this.customProviders) {
            if (provider.supports(modelId)) {
                return provider;
            }
        }
        if (this.addonSpecProvider.supports(modelId)) {
            return this.addonSpecProvider;
        }
        return null;
    }

    @Nullable
    public BakedGeoModel resolveBakedModelByLocation(@Nullable net.minecraft.resources.ResourceLocation modelLocation) {
        if (modelLocation == null) {
            return null;
        }
        BakedGeoModel builtinRig = BuiltinRigModelProvider.getInstance().resolveBakedModelByLocation(modelLocation);
        if (builtinRig != null) {
            return builtinRig;
        }
        BakedGeoModel packBaked = ModelPackRenderProvider.getInstance().resolveBakedModelByLocation(modelLocation);
        if (packBaked != null) {
            return packBaked;
        }
        BakedGeoModel addonBaked = this.addonSpecProvider.resolveBakedModelByLocation(modelLocation);
        if (addonBaked != null) {
            return addonBaked;
        }
        for (GiantessRenderProvider provider : this.customProviders) {
            BakedGeoModel custom = provider.resolveBakedModel(modelLocation, modelLocation.getPath());
            if (custom != null) {
                return custom;
            }
        }
        return null;
    }

    public boolean isAddonSpecWithAnimation(@Nullable String modelId) {
        return this.addonSpecProvider.hasAnimation(modelId);
    }

    /**
     * 立即重新烘焙内置高精模型与扩展包模型，并刷新目录快照。
     */
    public void reloadNow() {
        this.reloadInternal(null);
    }

    @Override
    public void onResourceManagerReload(ResourceManager resourceManager) {
        this.dispatchClientRegistrationEvents();
        this.reloadInternal(resourceManager);
    }

    private void reloadInternal(@Nullable ResourceManager resourceManager) {
        BuiltinRigModelProvider.getInstance().reload(resourceManager);
        ModelPackRenderProvider.getInstance().reload();
        GtsandboxAddonRegistry.getInstance().syncActiveModelsToCatalog();
        this.addonSpecProvider.reload(resourceManager);
        GiantessLodCache.invalidateAll();
    }
}
