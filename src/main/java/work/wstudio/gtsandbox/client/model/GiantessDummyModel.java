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

        // 1. 头部注视（LookAt）
        CoreGeoBone head = this.getAnimationProcessor().getBone("head");
        if (head != null) {
            EntityModelData entityData = animationState.getData(DataTickets.ENTITY_MODEL_DATA);
            if (entityData != null) {
                head.setRotX(entityData.headPitch() * Mth.DEG_TO_RAD);
                head.setRotY(entityData.netHeadYaw() * Mth.DEG_TO_RAD);
            }
        }

        // 2. 骨盆地形高度跟随 + 躯干前倾俯仰（双手撑地脱困 / 后续奔跑前倾统一通道）
        CoreGeoBone pelvis = this.getAnimationProcessor().getBone("pelvis");
        if (pelvis != null) {
            pelvis.setPosY(pelvis.getPosY() + animatable.getPelvisOffsetPx());
        }
        CoreGeoBone torso = this.getAnimationProcessor().getBone("torso");
        if (torso != null) {
            torso.setRotX(torso.getRotX() + animatable.getTorsoPitchDeg() * Mth.DEG_TO_RAD);
        }

        // 3. 双脚分立 3D 下肢 2-Bone Leg IK 实时覆盖（含外展分腿 rotZ 与屈膝 rotX，渲染与碰撞箱严格统一）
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

        // 4. 左臂：步态反相摆臂 与 2-Bone Arm IK（双手撑地脱困等）按权重平滑混合
        float armSwing = animatable.getArmSwingFactor();
        CoreGeoBone leftArmUpper = this.getAnimationProcessor().getBone("left_arm_upper");
        CoreGeoBone leftArmLower = this.getAnimationProcessor().getBone("left_arm_lower");
        float leftIkWeight = animatable.getLeftArmIkWeight();
        if (leftArmUpper != null) {
            float walkRotX = leftArmUpper.getRotX() + (-22.0F * armSwing) * Mth.DEG_TO_RAD;
            float targetRotX = animatable.getLeftArmIkUpperRotX() * Mth.DEG_TO_RAD;
            float targetRotY = -animatable.getLeftArmIkUpperRotY() * Mth.DEG_TO_RAD;
            leftArmUpper.setRotX(Mth.lerp(leftIkWeight, walkRotX, targetRotX));
            leftArmUpper.setRotY(Mth.lerp(leftIkWeight, leftArmUpper.getRotY(), targetRotY));
            leftArmUpper.setRotZ(Mth.lerp(leftIkWeight, leftArmUpper.getRotZ(), 0.0F));
        }
        if (leftArmLower != null) {
            float walkLowerRotX = (8.0F + 14.0F * Math.max(0.0F, -armSwing)) * Mth.DEG_TO_RAD;
            float targetLowerRotX = animatable.getLeftArmIkLowerRotX() * Mth.DEG_TO_RAD;
            leftArmLower.setRotX(Mth.lerp(leftIkWeight, walkLowerRotX, targetLowerRotX));
            leftArmLower.setRotY(Mth.lerp(leftIkWeight, leftArmLower.getRotY(), 0.0F));
            leftArmLower.setRotZ(Mth.lerp(leftIkWeight, leftArmLower.getRotZ(), 0.0F));
        }

        // 5. 右臂：步态反相摆臂 与 2-Bone Arm IK 按权重平滑混合
        CoreGeoBone rightUpper = this.getAnimationProcessor().getBone("right_arm_upper");
        CoreGeoBone rightLower = this.getAnimationProcessor().getBone("right_arm_lower");
        float ikWeight = animatable.getRightArmIkWeight();
        if (rightUpper != null) {
            float walkRotX = rightUpper.getRotX() + (22.0F * armSwing) * Mth.DEG_TO_RAD;
            float targetRotX = animatable.getRightArmIkUpperRotX() * Mth.DEG_TO_RAD;
            // GeckoLib 加载模型时对 X 轴取反，传入骨骼的 rotY 需取反以与世界坐标严格重合
            float targetRotY = -animatable.getRightArmIkUpperRotY() * Mth.DEG_TO_RAD;
            rightUpper.setRotX(Mth.lerp(ikWeight, walkRotX, targetRotX));
            rightUpper.setRotY(Mth.lerp(ikWeight, rightUpper.getRotY(), targetRotY));
            rightUpper.setRotZ(Mth.lerp(ikWeight, rightUpper.getRotZ(), 0.0F));
        }
        if (rightLower != null) {
            float walkLowerRotX = (8.0F + 14.0F * Math.max(0.0F, armSwing)) * Mth.DEG_TO_RAD;
            float targetLowerRotX = animatable.getRightArmIkLowerRotX() * Mth.DEG_TO_RAD;
            rightLower.setRotX(Mth.lerp(ikWeight, walkLowerRotX, targetLowerRotX));
            rightLower.setRotY(Mth.lerp(ikWeight, rightLower.getRotY(), 0.0F));
            rightLower.setRotZ(Mth.lerp(ikWeight, rightLower.getRotZ(), 0.0F));
        }
    }
}
