package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

import work.wstudio.gtsandbox.client.GiantessHoldAimController;
import work.wstudio.gtsandbox.client.model.GiantessDummyModel;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.Locale;

public class GiantessDummyRenderer extends GeoEntityRenderer<GiantessDummyEntity> {

    private float activeHandFadeAlpha = 1.0F;
    @Nullable
    private ResourceLocation activeFadeTexture = null;
    @Nullable
    private String fadePrimaryBoneName = null;
    @Nullable
    private String fadeSecondaryBoneName = null;
    private boolean inFadedHandSubtree = false;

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
            this.prepareNearCameraHandFade(animatable, dummyModel);
        }

        super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender,
                partialTick, packedLight, packedOverlay, red, green, blue, alpha);
    }

    @Override
    public void render(GiantessDummyEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        int safeLight = ColossalRenderHelper.computeColossalPackedLight(entity, packedLight);
        try {
            super.render(entity, entityYaw, partialTick, poseStack, bufferSource, safeLight);
        } finally {
            this.resetHandFadeState();
        }
    }

    @Override
    public void renderRecursively(PoseStack poseStack, GiantessDummyEntity animatable, GeoBone bone,
                                  RenderType renderType, MultiBufferSource bufferSource, VertexConsumer buffer,
                                  boolean isReRender, float partialTick, int packedLight, int packedOverlay,
                                  float red, float green, float blue, float alpha) {
        if (!this.inFadedHandSubtree
                && this.activeHandFadeAlpha < 0.99F
                && this.activeFadeTexture != null
                && this.isRightHandFadeBone(bone)) {
            RenderType translucentType = RenderType.entityTranslucent(this.activeFadeTexture);
            VertexConsumer translucentBuffer = bufferSource.getBuffer(translucentType);
            this.inFadedHandSubtree = true;
            try {
                super.renderRecursively(poseStack, animatable, bone, translucentType, bufferSource,
                        translucentBuffer, isReRender, partialTick, packedLight, packedOverlay,
                        red, green, blue, alpha * this.activeHandFadeAlpha);
            } finally {
                this.inFadedHandSubtree = false;
            }
            return;
        }
        super.renderRecursively(poseStack, animatable, bone, renderType, bufferSource, buffer,
                isReRender, partialTick, packedLight, packedOverlay, red, green, blue, alpha);
    }

    /**
     * 计算第一人称被当前巨娘捧在掌心时的右手前臂/手掌局部半透明系数：
     * - 仅在第一人称且无 GUI 遮挡时生效，第三人称与控制终端 3D 预览保持完全不透明；
     * - 掌心「放到/丢向」选点模式下固定高透（0.20），便于隔掌瞄准下方地形；
     * - 其余时刻按体型大小与低头俯视角度平滑淡化（最低 0.26），兼顾巨掌沉浸感与俯瞰视野通透。
     */
    private void prepareNearCameraHandFade(GiantessDummyEntity animatable, GiantessDummyModel dummyModel) {
        this.resetHandFadeState();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null || !mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        int grabState = animatable.getGrabState();
        if (grabState == GiantessDummyEntity.GRAB_IDLE
                || grabState == GiantessDummyEntity.GRAB_REACHING
                || animatable.getGrabbedEntity() != mc.player) {
            return;
        }

        float fadeAlpha;
        if (GiantessHoldAimController.isInAimMode()) {
            fadeAlpha = 0.20F;
        } else {
            float scale = animatable.getGiantessScale();
            float scaleFactor = Mth.clamp((scale - 12.0F) / 28.0F, 0.0F, 1.0F);
            float lookDownFactor = Mth.clamp((mc.player.getXRot() - 2.0F) / 30.0F, 0.0F, 1.0F);
            float baseFade = scaleFactor * 0.45F;
            float downFade = Math.max(scaleFactor, 0.55F) * lookDownFactor;
            float fadeStrength = Mth.clamp(Math.max(baseFade, downFade), 0.0F, 1.0F);
            fadeAlpha = Mth.lerp(fadeStrength, 1.0F, 0.26F);
        }

        if (fadeAlpha >= 0.99F) {
            return;
        }

        SkeletonRigProfile rig = dummyModel.getRigProfile(animatable);
        this.fadePrimaryBoneName = rig.hasRightArmLower()
                ? rig.getBoneName(GiantessBoneSlot.RIGHT_ARM_LOWER)
                : rig.getBoneName(GiantessBoneSlot.RIGHT_ARM_UPPER);
        this.fadeSecondaryBoneName = rig.getBoneName(GiantessBoneSlot.RIGHT_GRAB_ANCHOR);
        this.activeFadeTexture = this.getTextureLocation(animatable);
        this.activeHandFadeAlpha = fadeAlpha;
    }

    private boolean isRightHandFadeBone(GeoBone bone) {
        String name = bone.getName();
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.equals(this.fadePrimaryBoneName) || name.equals(this.fadeSecondaryBoneName)) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("right_arm_lower")
                || lower.equals("right_hand")
                || lower.equals("righthand")
                || lower.equals("hand_r");
    }

    private void resetHandFadeState() {
        this.activeHandFadeAlpha = 1.0F;
        this.activeFadeTexture = null;
        this.fadePrimaryBoneName = null;
        this.fadeSecondaryBoneName = null;
        this.inFadedHandSubtree = false;
    }
}
