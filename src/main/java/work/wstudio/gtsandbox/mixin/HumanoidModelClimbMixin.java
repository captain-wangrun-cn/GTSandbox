package work.wstudio.gtsandbox.mixin;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;

/**
 * 客户端第三人称攀爬巨娘身体动画钩子：
 * 在 {@code HumanoidModel.setupAnim} 末尾覆写双手交替向上扒抓与双腿交替蹬爬姿态
 * （因 {@code PlayerModel.setupAnim} 在调用 {@code super.setupAnim} 后会自动拷贝至衣袖/裤腿外层，
 * 全身皮肤外层同步生效，零额外开销！）。
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelClimbMixin<T extends LivingEntity> {

    @Inject(
            method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
            at = @At("TAIL")
    )
    private void gtsandbox$applyGiantessBodyClimbPose(
            T entity, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch,
            CallbackInfo ci) {
        if (!(entity instanceof Player player)) {
            return;
        }
        BodyClimbStateRegistry.ClimbVisualState state = BodyClimbStateRegistry.getClientState(player);
        if (!state.climbing()) {
            return;
        }

        HumanoidModel<?> self = (HumanoidModel<?>) (Object) this;
        float phase = state.phase();
        float swing = Mth.sin(phase);
        float liftL = Math.max(0.0F, swing);
        float liftR = Math.max(0.0F, -swing);

        // 躯干微贴前倾，贴近巨娘衣物/皮肤表面
        self.body.xRot = 0.14F;

        // 双臂高举交替向上抓握攀爬（停驻抓稳时双手自然高举扒住）
        self.leftArm.xRot = -2.25F + swing * 0.58F;
        self.rightArm.xRot = -2.25F - swing * 0.58F;
        self.leftArm.zRot = -0.22F - liftL * 0.12F;
        self.rightArm.zRot = 0.22F + liftR * 0.12F;
        self.leftArm.yRot = 0.14F;
        self.rightArm.yRot = -0.14F;

        // 双腿与双臂异相交替屈膝蹬踏
        self.leftLeg.xRot = -0.32F - swing * 0.52F;
        self.rightLeg.xRot = -0.32F + swing * 0.52F;
        self.leftLeg.zRot = -0.10F;
        self.rightLeg.zRot = 0.10F;
    }
}
