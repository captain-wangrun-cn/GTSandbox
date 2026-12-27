package work.wstudio.gtsandbox.client.model;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import software.bernie.geckolib.core.animatable.model.CoreGeoBone;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.model.GeoModel;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessClientPoseSmoother;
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

        // 驱动客户端原生满帧平滑器（partialTick 内插 + 帧率无关解析临界阻尼微滤 + 满帧发丝/裙摆次级物理）
        GiantessClientPoseSmoother s = animatable.getClientPoseSmoother();
        s.advanceToRenderFrame(animatable, animationState.getPartialTick());

        float torsoPitchDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_PITCH);
        float torsoRollDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_ROLL);

        // 1. 头部注视（高精度 32-bit 浮点朝向 + 满帧平滑，彻底消除原版 1.4° 旋转包量化锯齿）与低头看路平滑融合
        CoreGeoBone head = this.getAnimationProcessor().getBone("head");
        if (head != null) {
            float basePitchDeg = -s.get(GiantessClientPoseSmoother.CH_HEAD_PITCH);
            float baseYawDeg = -s.get(GiantessClientPoseSmoother.CH_HEAD_REL_YAW);

            float watchW = animatable.getGrabState() == GiantessDummyEntity.GRAB_IDLE
                    ? s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_WEIGHT) : 0.0F;
            float watchPitchDeg = Mth.clamp(
                    -s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_PITCH) - torsoPitchDeg * 0.45F,
                    -62.0F, 52.0F);
            float watchYawDeg = s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_YAW);

            float finalHeadPitch = Mth.lerp(watchW, basePitchDeg, watchPitchDeg);
            float finalHeadYaw = Mth.lerp(watchW, baseYawDeg, watchYawDeg);

            head.setRotX(finalHeadPitch * Mth.DEG_TO_RAD);
            head.setRotY(finalHeadYaw * Mth.DEG_TO_RAD);
            head.setRotZ(-torsoRollDeg * 0.45F * Mth.DEG_TO_RAD);
        }

        // 1.5 猫咪蜷缩睡眠态温柔闭眼（覆盖 idle 眨眼通道，安详合上眼睑）
        if (animatable.areEyesClosed()) {
            CoreGeoBone eyelids = this.getAnimationProcessor().getBone("eyelids");
            if (eyelids != null) {
                eyelids.setPosZ(eyelids.getInitialSnapshot().getOffsetZ() - 0.22F);
                eyelids.setScaleY(1.0F);
            }
        }

        // 2. 骨盆高度跟随 + 重心侧移 + 躯干惯性平衡俯仰/侧倾（满帧平滑）
        CoreGeoBone pelvis = this.getAnimationProcessor().getBone("pelvis");
        if (pelvis != null) {
            pelvis.setPosX(pelvis.getPosX() + s.get(GiantessClientPoseSmoother.CH_PELVIS_SHIFT_X));
            pelvis.setPosY(pelvis.getPosY() + s.get(GiantessClientPoseSmoother.CH_PELVIS_OFFSET));
        }
        CoreGeoBone torso = this.getAnimationProcessor().getBone("torso");
        if (torso != null) {
            torso.setRotX(torso.getRotX() + torsoPitchDeg * Mth.DEG_TO_RAD);
            torso.setRotZ(torso.getRotZ() + torsoRollDeg * Mth.DEG_TO_RAD);
        }

        // 3. 双腿 3D 2-Bone Leg IK（满帧平滑，与 21 碰撞箱精准对齐）
        float lLegX = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_X);
        float lLegY = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_Y);
        float lLegZ = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_Z);
        float lLegLowX = s.get(GiantessClientPoseSmoother.CH_L_LEG_LOW_X);

        float rLegX = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_X);
        float rLegY = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_Y);
        float rLegZ = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_Z);
        float rLegLowX = s.get(GiantessClientPoseSmoother.CH_R_LEG_LOW_X);

        CoreGeoBone leftLegUpper = this.getAnimationProcessor().getBone("left_leg_upper");
        CoreGeoBone leftLegLower = this.getAnimationProcessor().getBone("left_leg_lower");
        if (leftLegUpper != null) {
            leftLegUpper.setRotX(lLegX * Mth.DEG_TO_RAD);
            leftLegUpper.setRotY(-lLegY * Mth.DEG_TO_RAD);
            leftLegUpper.setRotZ(lLegZ * Mth.DEG_TO_RAD);
        }
        if (leftLegLower != null) {
            leftLegLower.setRotX(lLegLowX * Mth.DEG_TO_RAD);
            leftLegLower.setRotY(0.0F);
            leftLegLower.setRotZ(0.0F);
        }

        CoreGeoBone rightLegUpper = this.getAnimationProcessor().getBone("right_leg_upper");
        CoreGeoBone rightLegLower = this.getAnimationProcessor().getBone("right_leg_lower");
        if (rightLegUpper != null) {
            rightLegUpper.setRotX(rLegX * Mth.DEG_TO_RAD);
            rightLegUpper.setRotY(-rLegY * Mth.DEG_TO_RAD);
            rightLegUpper.setRotZ(rLegZ * Mth.DEG_TO_RAD);
        }
        if (rightLegLower != null) {
            rightLegLower.setRotX(rLegLowX * Mth.DEG_TO_RAD);
            rightLegLower.setRotY(0.0F);
            rightLegLower.setRotZ(0.0F);
        }

        // 3.5 分片百褶裙：满帧大腿顶起防穿模 + 轻柔空气次级微摆（始终基于 getInitialSnapshot 绝对赋值，绝不累加飞舞！）
        float skPitch = s.getSkirtPitchDeg();
        float skRoll = s.getSkirtRollDeg();
        CoreGeoBone skirtFront = this.getAnimationProcessor().getBone("skirt_front");
        if (skirtFront != null) {
            float maxForwardLeg = Math.max(0.0F, Math.max(lLegX, rLegX));
            // 坐下/蜷缩时大腿高达 86°~96°，柔和放宽前裙摆顶起上限至 66° 保证坐姿自然贴合大腿不穿模！
            float liftFront = Mth.clamp((maxForwardLeg - 10.0F) * 0.72F, 0.0F, 66.0F);
            // 前裙摆只叠极轻正向轻弹（绝不反向压进大腿）
            float frontAir = Math.max(0.0F, skPitch * 0.45F);
            skirtFront.setRotX(skirtFront.getInitialSnapshot().getRotX() + (liftFront + frontAir) * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtBack = this.getAnimationProcessor().getBone("skirt_back");
        if (skirtBack != null) {
            float maxBackLeg = Math.max(0.0F, Math.max(-lLegX, -rLegX));
            float liftBack = Mth.clamp((maxBackLeg - 10.0F) * 0.58F, 0.0F, 32.0F);
            // 前进时 skPitch < 0 使后裙自然微微向后飘扬
            float backAir = Math.min(0.0F, skPitch);
            skirtBack.setRotX(skirtBack.getInitialSnapshot().getRotX() + (-liftBack + backAir) * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtLeft = this.getAnimationProcessor().getBone("skirt_left");
        if (skirtLeft != null) {
            float liftLeft = lLegZ < -6.0F ? Mth.clamp((lLegZ + 6.0F) * 0.55F, -24.0F, 0.0F) : 0.0F;
            float leftAir = Math.min(0.0F, skRoll * 0.75F);
            skirtLeft.setRotZ(skirtLeft.getInitialSnapshot().getRotZ() + (liftLeft + leftAir) * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtRight = this.getAnimationProcessor().getBone("skirt_right");
        if (skirtRight != null) {
            float liftRight = rLegZ > 6.0F ? Mth.clamp((rLegZ - 6.0F) * 0.55F, 0.0F, 24.0F) : 0.0F;
            float rightAir = Math.max(0.0F, skRoll * 0.75F);
            skirtRight.setRotZ(skirtRight.getInitialSnapshot().getRotZ() + (liftRight + rightAir) * Mth.DEG_TO_RAD);
        }

        // 3.6 动漫模型发丝/高马尾/呆毛满帧次级弹性物理（在 idle 轻柔呼吸微风基础上叠加，体素白模自动跳过）
        CoreGeoBone ponytail = this.getAnimationProcessor().getBone("hair_ponytail");
        if (ponytail != null) {
            ponytail.setRotX(ponytail.getRotX() + s.getPonytailPitchDeg() * Mth.DEG_TO_RAD);
            ponytail.setRotZ(ponytail.getRotZ() + s.getPonytailRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone ahoge = this.getAnimationProcessor().getBone("ahoge");
        if (ahoge != null) {
            ahoge.setRotX(ahoge.getRotX() + s.getAhogePitchDeg() * Mth.DEG_TO_RAD);
            ahoge.setRotZ(ahoge.getRotZ() + s.getAhogeRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairBack = this.getAnimationProcessor().getBone("hair_back");
        if (hairBack != null) {
            hairBack.setRotX(hairBack.getRotX() + s.getBackHairPitchDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairSideL = this.getAnimationProcessor().getBone("hair_side_left");
        if (hairSideL != null) {
            hairSideL.setRotZ(hairSideL.getRotZ() + s.getSideHairRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairSideR = this.getAnimationProcessor().getBone("hair_side_right");
        if (hairSideR != null) {
            hairSideR.setRotZ(hairSideR.getRotZ() + s.getSideHairRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairBangs = this.getAnimationProcessor().getBone("hair_bangs");
        if (hairBangs != null) {
            hairBangs.setRotX(hairBangs.getRotX() + s.getBangsPitchDeg() * Mth.DEG_TO_RAD);
        }

        // 4. 双臂满帧平滑输出（完整融合自然摆臂 / 配重平衡 / 山壁避让 / 抓取与攀爬 IK）
        CoreGeoBone leftArmUpper = this.getAnimationProcessor().getBone("left_arm_upper");
        CoreGeoBone leftArmLower = this.getAnimationProcessor().getBone("left_arm_lower");
        if (leftArmUpper != null) {
            leftArmUpper.setRotX(s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_X) * Mth.DEG_TO_RAD);
            leftArmUpper.setRotY(-s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_Y) * Mth.DEG_TO_RAD);
            leftArmUpper.setRotZ(s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_Z) * Mth.DEG_TO_RAD);
        }
        if (leftArmLower != null) {
            leftArmLower.setRotX(s.get(GiantessClientPoseSmoother.CH_L_ARM_LOW_X) * Mth.DEG_TO_RAD);
            leftArmLower.setRotY(0.0F);
            leftArmLower.setRotZ(0.0F);
        }

        CoreGeoBone rightUpper = this.getAnimationProcessor().getBone("right_arm_upper");
        CoreGeoBone rightLower = this.getAnimationProcessor().getBone("right_arm_lower");
        if (rightUpper != null) {
            rightUpper.setRotX(s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_X) * Mth.DEG_TO_RAD);
            rightUpper.setRotY(-s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_Y) * Mth.DEG_TO_RAD);
            rightUpper.setRotZ(s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_Z) * Mth.DEG_TO_RAD);
        }
        if (rightLower != null) {
            rightLower.setRotX(s.get(GiantessClientPoseSmoother.CH_R_ARM_LOW_X) * Mth.DEG_TO_RAD);
            rightLower.setRotY(0.0F);
            rightLower.setRotZ(0.0F);
        }
    }
}
