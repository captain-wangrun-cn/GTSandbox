package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

import work.wstudio.gtsandbox.client.GiantessHoldAimController;
import work.wstudio.gtsandbox.client.horizon.ClientHorizonStore;
import work.wstudio.gtsandbox.client.horizon.GiantessHorizonRenderer;
import work.wstudio.gtsandbox.client.model.GiantessDummyModel;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class GiantessDummyRenderer extends GeoEntityRenderer<GiantessDummyEntity> {

    private float activeHandFadeAlpha = 1.0F;
    @Nullable
    private ResourceLocation activeFadeTexture = null;
    @Nullable
    private String fadeRightPrimaryBoneName = null;
    @Nullable
    private String fadeRightSecondaryBoneName = null;
    @Nullable
    private String fadeLeftPrimaryBoneName = null;
    @Nullable
    private String fadeLeftSecondaryBoneName = null;
    private boolean fadeLeftHand = false;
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

        // 实时记录真实实体位姿，供跨区块卸载或进入中远距雾区时平滑交接给自动 LOD 管线（3D GUI 预览替身始终保持 LOD0）
        if (!entity.isClientPreviewDummy()) {
            ClientHorizonStore.recordLiveEntityHandover(entity, partialTick, safeLight);
            if (GiantessHorizonRenderer.shouldTakeOverLoadedEntity(entity, partialTick)) {
                this.shadowRadius = 0.0F;
                GiantessHorizonRenderer.markDelegatedToLod(entity, safeLight);
                return;
            }
            GiantessHorizonRenderer.markRenderedAsLod0(entity.getUUID());
        }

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
                && this.isHandFadeBone(bone)) {
            RenderType translucentType = HandFadeRenderTypes.get(this.activeFadeTexture);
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
     * 计算第一人称被当前巨娘捧在掌心时的前臂/手掌局部半透明系数：
     * - 仅在第一人称且无 GUI 遮挡时生效，第三人称与控制终端 3D 预览保持完全不透明；
     * - 双手捧持态（{@code GRAB_HOLDING / GRAB_PLACING / GRAB_WALK_AND_PLACE}）同步淡化左右双手及袖口子树；
     * - 单手托举/蓄力投掷态仅淡化右手；
     * - 掌心「放到/丢向」选点模式下固定高透（0.20），其余时刻按体型与俯视角度平滑淡化（最低 0.26）。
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
            fadeAlpha = 0.14F;
        } else {
            float scale = animatable.getGiantessScale();
            float scaleFactor = Mth.clamp((scale - 12.0F) / 28.0F, 0.0F, 1.0F);
            float lookDownFactor = Mth.clamp((mc.player.getXRot() - 2.0F) / 30.0F, 0.0F, 1.0F);
            float baseFade = scaleFactor * 0.58F;
            float downFade = Math.max(scaleFactor, 0.68F) * lookDownFactor;
            float fadeStrength = Mth.clamp(Math.max(baseFade, downFade), 0.0F, 1.0F);
            fadeAlpha = Mth.lerp(fadeStrength, 1.0F, 0.16F);
        }

        if (fadeAlpha >= 0.99F) {
            return;
        }

        boolean palmSlamHold = grabState == GiantessDummyEntity.GRAB_HOLDING
                && animatable.getDirectedAttackMode() == GiantessDirectedAttackController.MODE_PALM_SLAM;

        SkeletonRigProfile rig = dummyModel.getRigProfile(animatable);
        if (!palmSlamHold) {
            this.fadeRightPrimaryBoneName = rig.hasRightArmLower()
                    ? rig.getBoneName(GiantessBoneSlot.RIGHT_ARM_LOWER)
                    : rig.getBoneName(GiantessBoneSlot.RIGHT_ARM_UPPER);
            this.fadeRightSecondaryBoneName = rig.getBoneName(GiantessBoneSlot.RIGHT_GRAB_ANCHOR);
        }

        this.fadeLeftHand = palmSlamHold
                || (grabState == GiantessDummyEntity.GRAB_HOLDING && !animatable.isGrabSingleHand())
                || grabState == GiantessDummyEntity.GRAB_PLACING
                || grabState == GiantessDummyEntity.GRAB_WALK_AND_PLACE;
        if (this.fadeLeftHand) {
            this.fadeLeftPrimaryBoneName = rig.hasLeftArmLower()
                    ? rig.getBoneName(GiantessBoneSlot.LEFT_ARM_LOWER)
                    : rig.getBoneName(GiantessBoneSlot.LEFT_ARM_UPPER);
            this.fadeLeftSecondaryBoneName = rig.getBoneName(GiantessBoneSlot.LEFT_GRAB_ANCHOR);
        }

        this.activeFadeTexture = this.getTextureLocation(animatable);
        this.activeHandFadeAlpha = fadeAlpha;
    }

    private boolean isHandFadeBone(GeoBone bone) {
        String name = bone.getName();
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.equals(this.fadeRightPrimaryBoneName) || name.equals(this.fadeRightSecondaryBoneName)) {
            return true;
        }
        if (this.fadeLeftHand
                && (name.equals(this.fadeLeftPrimaryBoneName) || name.equals(this.fadeLeftSecondaryBoneName))) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("right_arm_lower")
                || lower.equals("right_hand")
                || lower.equals("righthand")
                || lower.equals("hand_r")
                || lower.equals("rightforearm")
                || lower.equals("forearm_r")) {
            return true;
        }
        return this.fadeLeftHand && (lower.equals("left_arm_lower")
                || lower.equals("left_hand")
                || lower.equals("lefthand")
                || lower.equals("hand_l")
                || lower.equals("leftforearm")
                || lower.equals("forearm_l"));
    }

    private void resetHandFadeState() {
        this.activeHandFadeAlpha = 1.0F;
        this.activeFadeTexture = null;
        this.fadeRightPrimaryBoneName = null;
        this.fadeRightSecondaryBoneName = null;
        this.fadeLeftPrimaryBoneName = null;
        this.fadeLeftSecondaryBoneName = null;
        this.fadeLeftHand = false;
        this.inFadedHandSubtree = false;
    }

    /**
     * 第一人称掌心半透明淡化专用 RenderType：
     * 保留 {@code entityTranslucent} 的光照、双面与半透明混合，但关闭深度写入（{@code COLOR_WRITE}），
     * 避免透明手臂写入深度缓冲后遮挡背后的 F3+B 碰撞箱 debug、视锥线框、预览着陆点与抛投轨迹。
     */
    private static final class HandFadeRenderTypes extends RenderStateShard {
        private static final Map<ResourceLocation, RenderType> CACHE = new ConcurrentHashMap<>();

        private HandFadeRenderTypes() {
            super("gtsandbox_hand_fade", () -> {
            }, () -> {
            });
        }

        private static RenderType get(ResourceLocation texture) {
            return CACHE.computeIfAbsent(texture, HandFadeRenderTypes::create);
        }

        private static RenderType create(ResourceLocation texture) {
            RenderType.CompositeState state = RenderType.CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_SHADER)
                    .setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setCullState(NO_CULL)
                    .setLightmapState(LIGHTMAP)
                    .setOverlayState(OVERLAY)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false);
            return RenderType.create(
                    "gtsandbox_hand_fade_translucent",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    256,
                    true,
                    true,
                    state
            );
        }
    }
}
