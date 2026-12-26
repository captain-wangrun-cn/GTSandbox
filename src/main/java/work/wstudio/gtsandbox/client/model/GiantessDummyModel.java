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

        // 2. 右臂 2-Bone IK 渲染覆盖（按 ikWeight 从基础动画平滑混合到 IK 解算角）
        float ikWeight = animatable.getRightArmIkWeight();
        if (ikWeight > 0.005F) {
            CoreGeoBone rightUpper = this.getAnimationProcessor().getBone("right_arm_upper");
            CoreGeoBone rightLower = this.getAnimationProcessor().getBone("right_arm_lower");

            if (rightUpper != null) {
                // GeckoLib 绕 +X 正角向前抬起，与 Bedrock 负角相反
                float targetRotX = -animatable.getRightArmIkUpperPitch() * Mth.DEG_TO_RAD;
                float targetRotZ = animatable.getRightArmIkUpperRoll() * Mth.DEG_TO_RAD;
                rightUpper.setRotX(Mth.lerp(ikWeight, rightUpper.getRotX(), targetRotX));
                rightUpper.setRotZ(Mth.lerp(ikWeight, rightUpper.getRotZ(), targetRotZ));
            }
            if (rightLower != null) {
                float targetLowerRotX = -animatable.getRightArmIkLowerPitch() * Mth.DEG_TO_RAD;
                rightLower.setRotX(Mth.lerp(ikWeight, rightLower.getRotX(), targetLowerRotX));
            }
        }
    }
}
