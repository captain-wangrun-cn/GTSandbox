package work.wstudio.gtsandbox.client.model;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import software.bernie.geckolib.constant.DataTickets;
import software.bernie.geckolib.core.animatable.model.CoreGeoBone;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.model.data.EntityModelData;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

public class GiantessDummyModel extends GeoModel<GiantessDummyEntity> {

    private static final ResourceLocation MODEL_RES =
            new ResourceLocation(Gtsandbox.MODID, "geo/giantess_dummy.geo.json");
    private static final ResourceLocation TEXTURE_RES =
            new ResourceLocation(Gtsandbox.MODID, "textures/entity/giantess_dummy.png");
    private static final ResourceLocation ANIMATION_RES =
            new ResourceLocation(Gtsandbox.MODID, "animations/giantess_dummy.animation.json");

    @Override
    public ResourceLocation getModelResource(GiantessDummyEntity animatable) {
        return MODEL_RES;
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable) {
        return TEXTURE_RES;
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable) {
        return ANIMATION_RES;
    }

    @Override
    public void setCustomAnimations(GiantessDummyEntity animatable, long instanceId,
                                    AnimationState<GiantessDummyEntity> animationState) {
        super.setCustomAnimations(animatable, instanceId, animationState);

        float torsoPitchDeg = animatable.getTorsoPitchDeg();
        float torsoRollDeg = animatable.getTorsoRollDeg();

        // 1. 头部注视（LookAt）与「行走低头观察地面落脚点」平滑融合
        //    注意：GeckoLib EntityModelData.headPitch 已取反，负角为低头；netHeadYaw 正角为向左看
        CoreGeoBone head = this.getAnimationProcessor().getBone("head");
        if (head != null) {
            EntityModelData entityData = animationState.getData(DataTickets.ENTITY_MODEL_DATA);
            float basePitchDeg = entityData != null ? entityData.headPitch() : 0.0F;
            float baseYawDeg = entityData != null ? entityData.netHeadYaw() : 0.0F;

            float watchW = animatable.getGrabState() == GiantessDummyEntity.GRAB_IDLE
                    && animatable.getClimbState() == GiantessDummyEntity.CLIMB_NONE
                    ? animatable.getHeadWatchWeight() : 0.0F;
            float watchPitchDeg = Mth.clamp(-animatable.getHeadWatchPitchDeg() - torsoPitchDeg * 0.45F, -62.0F, 28.0F);
            float watchYawDeg = animatable.getHeadWatchYawDeg();

            float finalHeadPitch = Mth.lerp(watchW, basePitchDeg, watchPitchDeg);
            float finalHeadYaw = Mth.lerp(watchW, baseYawDeg, watchYawDeg);

            head.setRotX(finalHeadPitch * Mth.DEG_TO_RAD);
            head.setRotY(finalHeadYaw * Mth.DEG_TO_RAD);
            // 轻微抵消躯干侧倾，保持头部水平感（真人前庭稳定反射）
            head.setRotZ(-torsoRollDeg * 0.45F * Mth.DEG_TO_RAD);
        }

        // 2. 骨盆地形高度跟随 + 支撑脚侧向重心转移 + 躯干平衡俯仰/侧倾
        CoreGeoBone pelvis = this.getAnimationProcessor().getBone("pelvis");
        if (pelvis != null) {
            pelvis.setPosX(pelvis.getPosX() + animatable.getPelvisShiftXPx());
            pelvis.setPosY(pelvis.getPosY() + animatable.getPelvisOffsetPx());
        }
        CoreGeoBone torso = this.getAnimationProcessor().getBone("torso");
        if (torso != null) {
            torso.setRotX(torso.getRotX() + torsoPitchDeg * Mth.DEG_TO_RAD);
            torso.setRotZ(torso.getRotZ() + torsoRollDeg * Mth.DEG_TO_RAD);
        }

        // 3. 双脚分立 3D 下肢 2-Bone Leg IK 实时覆盖
        CoreGeoBone leftLegUpper = this.getAnimationProcessor().getBone("left_leg_upper");
        CoreGeoBone leftLegLower = this.getAnimationProcessor().getBone("left_leg_lower");
        if (leftLegUpper != null) {
            leftLegUpper.setRotX(animatable.getLeftLegUpperRotX() * Mth.DEG_TO_RAD);
            leftLegUpper.setRotY(0.0F);
            leftLegUpper.setRotZ(animatable.getLeftLegUpperRotZ() * Mth.DEG_TO_RAD);
        }
        if (leftLegLower != null) {
            leftLegLower.setRotX(animatable.getLeftLegLowerRotX() * Mth.DEG_TO_RAD);
            leftLegLower.setRotY(0.0F);
            leftLegLower.setRotZ(0.0F);
        }

        CoreGeoBone rightLegUpper = this.getAnimationProcessor().getBone("right_leg_upper");
        CoreGeoBone rightLegLower = this.getAnimationProcessor().getBone("right_leg_lower");
        if (rightLegUpper != null) {
            rightLegUpper.setRotX(animatable.getRightLegUpperRotX() * Mth.DEG_TO_RAD);
            rightLegUpper.setRotY(0.0F);
            rightLegUpper.setRotZ(animatable.getRightLegUpperRotZ() * Mth.DEG_TO_RAD);
        }
        if (rightLegLower != null) {
            rightLegLower.setRotX(animatable.getRightLegLowerRotX() * Mth.DEG_TO_RAD);
            rightLegLower.setRotY(0.0F);
            rightLegLower.setRotZ(0.0F);
        }

        float armSwing = animatable.getArmSwingFactor();
        float bal = animatable.getBalanceArmLevel();

        // 4. 左臂：步态反相摆臂 + 崎岖坡面张臂平衡 与 2-Bone Arm IK 按权重融合（与 21 碰撞箱公式 100% 统一）
        CoreGeoBone leftArmUpper = this.getAnimationProcessor().getBone("left_arm_upper");
        CoreGeoBone leftArmLower = this.getAnimationProcessor().getBone("left_arm_lower");
        float leftIkWeight = animatable.getLeftArmIkWeight();
        if (leftArmUpper != null) {
            float walkRotX = (-22.0F * armSwing + 18.0F * bal) * Mth.DEG_TO_RAD;
            float walkRotZ = -(3.0F + 38.0F * bal + 6.0F * Math.max(0.0F, -armSwing) * bal) * Mth.DEG_TO_RAD;
            float targetRotX = animatable.getLeftArmIkUpperRotX() * Mth.DEG_TO_RAD;
            float targetRotY = -animatable.getLeftArmIkUpperRotY() * Mth.DEG_TO_RAD;
            leftArmUpper.setRotX(Mth.lerp(leftIkWeight, leftArmUpper.getRotX() + walkRotX, targetRotX));
            leftArmUpper.setRotY(Mth.lerp(leftIkWeight, 0.0F, targetRotY));
            leftArmUpper.setRotZ(Mth.lerp(leftIkWeight, walkRotZ, 0.0F));
        }
        if (leftArmLower != null) {
            float walkLowerRotX = (8.0F + 14.0F * Math.max(0.0F, -armSwing) + 18.0F * bal) * Mth.DEG_TO_RAD;
            float targetLowerRotX = animatable.getLeftArmIkLowerRotX() * Mth.DEG_TO_RAD;
            leftArmLower.setRotX(Mth.lerp(leftIkWeight, walkLowerRotX, targetLowerRotX));
            leftArmLower.setRotY(0.0F);
            leftArmLower.setRotZ(0.0F);
        }

        // 5. 右臂：步态反相摆臂 + 崎岖坡面张臂平衡 与 2-Bone Arm IK 按权重融合
        CoreGeoBone rightUpper = this.getAnimationProcessor().getBone("right_arm_upper");
        CoreGeoBone rightLower = this.getAnimationProcessor().getBone("right_arm_lower");
        float ikWeight = animatable.getRightArmIkWeight();
        if (rightUpper != null) {
            float walkRotX = (22.0F * armSwing + 18.0F * bal) * Mth.DEG_TO_RAD;
            float walkRotZ = (3.0F + 38.0F * bal + 6.0F * Math.max(0.0F, armSwing) * bal) * Mth.DEG_TO_RAD;
            float targetRotX = animatable.getRightArmIkUpperRotX() * Mth.DEG_TO_RAD;
            float targetRotY = -animatable.getRightArmIkUpperRotY() * Mth.DEG_TO_RAD;
            rightUpper.setRotX(Mth.lerp(ikWeight, rightUpper.getRotX() + walkRotX, targetRotX));
            rightUpper.setRotY(Mth.lerp(ikWeight, 0.0F, targetRotY));
            rightUpper.setRotZ(Mth.lerp(ikWeight, walkRotZ, 0.0F));
        }
        if (rightLower != null) {
            float walkLowerRotX = (8.0F + 14.0F * Math.max(0.0F, armSwing) + 18.0F * bal) * Mth.DEG_TO_RAD;
            float targetLowerRotX = animatable.getRightArmIkLowerRotX() * Mth.DEG_TO_RAD;
            rightLower.setRotX(Mth.lerp(ikWeight, walkLowerRotX, targetLowerRotX));
            rightLower.setRotY(0.0F);
            rightLower.setRotZ(0.0F);
        }
    }
}
