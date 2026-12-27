package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.util.Mth;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

import work.wstudio.gtsandbox.client.model.GiantessDummyModel;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

public class GiantessDummyRenderer extends GeoEntityRenderer<GiantessDummyEntity> {

    public GiantessDummyRenderer(EntityRendererProvider.Context renderManager) {
        super(renderManager, new GiantessDummyModel());
        this.shadowRadius = 2.5F;
    }

    @Override
    public void preRender(PoseStack poseStack, GiantessDummyEntity animatable, BakedGeoModel model,
                          MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
                          float partialTick, int packedLight, int packedOverlay,
                          float red, float green, float blue, float alpha) {
        float scale = animatable.getGiantessScale();
        this.shadowRadius = Mth.clamp(scale * 0.25F, 0.6F, 12.0F);
        poseStack.scale(scale, scale, scale);
        super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender,
                partialTick, packedLight, packedOverlay, red, green, blue, alpha);
    }
}
