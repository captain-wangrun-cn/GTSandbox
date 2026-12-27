package work.wstudio.gtsandbox.client.model;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.core.animation.Animation;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

/**
 * 巨大娘模型渲染提供者抽象接口：
 * 统一隔离「内置 GeckoLib 预设」「外置热加载模型包」以及未来可能接入的官方第三方渲染后端，
 * 让核心实体、12 块 3D OBB 碰撞箱与 2-Bone IK 管线完全解耦。
 */
public interface GiantessRenderProvider {

    /**
     * 判断该提供者是否接管指定模型 ID。
     */
    boolean supports(String modelId);

    /**
     * 获取模型逻辑资源定位符（用于 GeckoLib 渲染管线标识）。
     */
    ResourceLocation getModelResource(GiantessDummyEntity animatable, String modelId);

    /**
     * 获取贴图资源定位符（内置 PNG 或运行时注册的 DynamicTexture）。
     */
    ResourceLocation getTextureResource(GiantessDummyEntity animatable, String modelId);

    /**
     * 获取动画逻辑资源定位符。
     */
    ResourceLocation getAnimationResource(GiantessDummyEntity animatable, String modelId);

    /**
     * 可选：直接提供运行时烘焙好的 {@link BakedGeoModel}；返回 {@code null} 时由 GeckoLib 默认缓存加载。
     */
    @Nullable
    BakedGeoModel resolveBakedModel(ResourceLocation modelLocation, String modelId);

    /**
     * 可选：直接解析动画对象；返回 {@code null} 时回退至 GeckoLib 默认缓存。
     */
    @Nullable
    Animation resolveAnimation(GiantessDummyEntity animatable, String modelId, String requestedName);

    /**
     * 获取当前模型的骨架映射与层级画像，用于驱动 2-Bone IK 与次级物理。
     */
    SkeletonRigProfile getRigProfile(String modelId);

    /**
     * 获取当前模型与标准 32px OBB 骨架的几何对齐参数。
     */
    ModelAlignmentMetrics getAlignment(String modelId);
}
