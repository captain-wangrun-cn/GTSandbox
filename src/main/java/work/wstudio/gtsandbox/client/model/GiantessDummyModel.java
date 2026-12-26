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

    private static final ResourceLocation DUMMY_MODEL_RES =
            new ResourceLocation(Gtsandbox.MODID, "geo/giantess_dummy.geo.json");
    private static final ResourceLocation DUMMY_TEXTURE_RES =
            new ResourceLocation(Gtsandbox.MODID, "textures/entity/giantess_dummy.png");
    private static final ResourceLocation DUMMY_ANIMATION_RES =
            new ResourceLocation(Gtsandbox.MODID, "animations/giantess_dummy.animation.json");

    private static final ResourceLocation ANIME_MODEL_RES =
            new ResourceLocation(Gtsandbox.MODID, "geo/giantess_anime.geo.json");
    private static final ResourceLocation ANIME_TEXTURE_RES =
            new ResourceLocation(Gtsandbox.MODID, "textures/entity/giantess_anime.png");
    private static final ResourceLocation ANIME_ANIMATION_RES =
            new ResourceLocation(Gtsandbox.MODID, "animations/giantess_anime.animation.json");

    private static boolean isAnimeModel(GiantessDummyEntity animatable) {
        return animatable != null && GiantessDummyEntity.MODEL_ANIME.equals(animatable.getModelPreset());
    }

    @Override
    public ResourceLocation getModelResource(GiantessDummyEntity animatable) {
        return isAnimeModel(animatable) ? ANIME_MODEL_RES : DUMMY_MODEL_RES;
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable) {
        return isAnimeModel(animatable) ? ANIME_TEXTURE_RES : DUMMY_TEXTURE_RES;
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable) {
        return isAnimeModel(animatable) ? ANIME_ANIMATION_RES : DUMMY_ANIMATION_RES;
    }

    @Override
    public void setCustomAnimations(GiantessDummyEntity animatable, long instanceId,
                                    AnimationState<GiantessDummyEntity> animationState) {
        super.setCustomAnimations(animatable, instanceId, animationState);

        float torsoPitchDeg = animatable.getTorsoPitchDeg();
        float torsoRollDeg = animatable.getTorsoRollDeg();

        // 1. 头部注视（LookAt）与「陡坡/高低差低头看路」平滑融合
        CoreGeoBone head = this.getAnimationProcessor().getBone("head");
        if (head != null) {
            EntityModelData entityData = animationState.getData(DataTickets.ENTITY_MODEL_DATA);
            float basePitchDeg = entityData != null ? entityData.headPitch() : 0.0F;
            float baseYawDeg = entityData != null ? entityData.netHeadYaw() : 0.0F;

            float watchW = animatable.getGrabState() == GiantessDummyEntity.GRAB_IDLE
                    ? animatable.getHeadWatchWeight() : 0.0F;
            float watchPitchDeg = Mth.clamp(-animatable.getHeadWatchPitchDeg() - torsoPitchDeg * 0.45F, -62.0F, 52.0F);
            float watchYawDeg = animatable.getHeadWatchYawDeg();

            float finalHeadPitch = Mth.lerp(watchW, basePitchDeg, watchPitchDeg);
            float finalHeadYaw = Mth.lerp(watchW, baseYawDeg, watchYawDeg);

            head.setRotX(finalHeadPitch * Mth.DEG_TO_RAD);
            head.setRotY(finalHeadYaw * Mth.DEG_TO_RAD);
            head.setRotZ(-torsoRollDeg * 0.45F * Mth.DEG_TO_RAD);
        }

        // 2. 骨盆高度跟随 + 重心侧移 + 躯干惯性平衡俯仰/侧倾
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

        // 3. 双腿 3D 2-Bone Leg IK（含髋部转角 rotY：转髋迈步转身 + 攀岩外展防穿模，经服务端关节惯性滤波）
        CoreGeoBone leftLegUpper = this.getAnimationProcessor().getBone("left_leg_upper");
        CoreGeoBone leftLegLower = this.getAnimationProcessor().getBone("left_leg_lower");
        if (leftLegUpper != null) {
            leftLegUpper.setRotX(animatable.getLeftLegUpperRotX() * Mth.DEG_TO_RAD);
            leftLegUpper.setRotY(-animatable.getLeftLegUpperRotY() * Mth.DEG_TO_RAD);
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
            rightLegUpper.setRotY(-animatable.getRightLegUpperRotY() * Mth.DEG_TO_RAD);
            rightLegUpper.setRotZ(animatable.getRightLegUpperRotZ() * Mth.DEG_TO_RAD);
        }
        if (rightLegLower != null) {
            rightLegLower.setRotX(animatable.getRightLegLowerRotX() * Mth.DEG_TO_RAD);
            rightLegLower.setRotY(0.0F);
            rightLegLower.setRotZ(0.0F);
        }

        // 3.5 分片百褶裙随大腿抬腿/后摆/外展实时掀动防穿模（必须基于 getInitialSnapshot 绝对赋值，严禁累加 getRotX 导致每帧旋转飞舞！）
        float lLegX = animatable.getLeftLegUpperRotX();
        float rLegX = animatable.getRightLegUpperRotX();
        float lLegZ = animatable.getLeftLegUpperRotZ();
        float rLegZ = animatable.getRightLegUpperRotZ();
        CoreGeoBone skirtFront = this.getAnimationProcessor().getBone("skirt_front");
        if (skirtFront != null) {
            float maxForwardLeg = Math.max(0.0F, Math.max(lLegX, rLegX));
            // 大腿前抬超过 10° 后再轻柔顶起前裙摆，避免平站时过度翘起，最高 46° 绝不翻飞
            float liftFront = Mth.clamp((maxForwardLeg - 10.0F) * 0.65F, 0.0F, 46.0F);
            skirtFront.setRotX(skirtFront.getInitialSnapshot().getRotX() + liftFront * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtBack = this.getAnimationProcessor().getBone("skirt_back");
        if (skirtBack != null) {
            float maxBackLeg = Math.max(0.0F, Math.max(-lLegX, -rLegX));
            float liftBack = Mth.clamp((maxBackLeg - 10.0F) * 0.58F, 0.0F, 32.0F);
            skirtBack.setRotX(skirtBack.getInitialSnapshot().getRotX() - liftBack * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtLeft = this.getAnimationProcessor().getBone("skirt_left");
        if (skirtLeft != null) {
            float liftLeft = lLegZ < -6.0F ? Mth.clamp((lLegZ + 6.0F) * 0.55F, -24.0F, 0.0F) : 0.0F;
            skirtLeft.setRotZ(skirtLeft.getInitialSnapshot().getRotZ() + liftLeft * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtRight = this.getAnimationProcessor().getBone("skirt_right");
        if (skirtRight != null) {
            float liftRight = rLegZ > 6.0F ? Mth.clamp((rLegZ - 6.0F) * 0.55F, 0.0F, 24.0F) : 0.0F;
            skirtRight.setRotZ(skirtRight.getInitialSnapshot().getRotZ() + liftRight * Mth.DEG_TO_RAD);
        }

        // 4. 双臂直接读取服务端统一惯性执行器输出（已统一融合自然摆臂 / 配重平衡 / 避让山壁 / 抓取与攀爬 IK，与 21 碰撞箱 100% 同步）
        CoreGeoBone leftArmUpper = this.getAnimationProcessor().getBone("left_arm_upper");
        CoreGeoBone leftArmLower = this.getAnimationProcessor().getBone("left_arm_lower");
        if (leftArmUpper != null) {
            leftArmUpper.setRotX(animatable.getLeftArmIkUpperRotX() * Mth.DEG_TO_RAD);
            leftArmUpper.setRotY(-animatable.getLeftArmIkUpperRotY() * Mth.DEG_TO_RAD);
            leftArmUpper.setRotZ(animatable.getLeftArmUpperRotZ() * Mth.DEG_TO_RAD);
        }
        if (leftArmLower != null) {
            leftArmLower.setRotX(animatable.getLeftArmIkLowerRotX() * Mth.DEG_TO_RAD);
            leftArmLower.setRotY(0.0F);
            leftArmLower.setRotZ(0.0F);
        }

        CoreGeoBone rightUpper = this.getAnimationProcessor().getBone("right_arm_upper");
        CoreGeoBone rightLower = this.getAnimationProcessor().getBone("right_arm_lower");
        if (rightUpper != null) {
            rightUpper.setRotX(animatable.getRightArmIkUpperRotX() * Mth.DEG_TO_RAD);
            rightUpper.setRotY(-animatable.getRightArmIkUpperRotY() * Mth.DEG_TO_RAD);
            rightUpper.setRotZ(animatable.getRightArmUpperRotZ() * Mth.DEG_TO_RAD);
        }
        if (rightLower != null) {
            rightLower.setRotX(animatable.getRightArmIkLowerRotX() * Mth.DEG_TO_RAD);
            rightLower.setRotY(0.0F);
            rightLower.setRotZ(0.0F);
        }
    }
}
