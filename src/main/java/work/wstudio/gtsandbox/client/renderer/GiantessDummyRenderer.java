package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.util.Mth;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

import work.wstudio.gtsandbox.client.model.GiantessDummyModel;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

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

        // 施加外置模型的 32px OBB 严格对齐变换（脚底精准贴地 + 可选 180° 朝向修正 + 身高归一化缩放）
        if (this.getGeoModel() instanceof GiantessDummyModel dummyModel) {
            ModelAlignmentMetrics align = dummyModel.getAlignment(animatable);
            if (align.yOffsetBlocks() != 0.0F) {
                poseStack.translate(0.0D, align.yOffsetBlocks(), 0.0D);
            }
            if (align.forwardFlip180()) {
                poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
            }
            if (align.visualScale() != 1.0F) {
                float vs = align.visualScale();
                poseStack.scale(vs, vs, vs);
            }
        }

        super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender,
                partialTick, packedLight, packedOverlay, red, green, blue, alpha);
    }

    @Override
    public void render(GiantessDummyEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        int safeLight = ColossalRenderHelper.computeColossalPackedLight(entity, packedLight);
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, safeLight);
    }
}
