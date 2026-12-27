package work.wstudio.gtsandbox.client.model;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.loading.object.BakedAnimations;

import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

/**
 * 客户端运行时已加载的一条外置模型包记录（包含烘焙模型、动态贴图、可选动画与骨架对齐画像）。
 */
public record ExternalModelEntry(
        GiantessModelDescriptor descriptor,
        ResourceLocation modelResource,
        ResourceLocation textureResource,
        ResourceLocation animationResource,
        BakedGeoModel bakedModel,
        @Nullable BakedAnimations bakedAnimations,
        @Nullable String preferredIdleAnimation,
        SkeletonRigProfile rigProfile,
        String sourceSummary
) {
}
