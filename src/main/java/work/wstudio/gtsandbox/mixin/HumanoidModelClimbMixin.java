package work.wstudio.gtsandbox.mixin;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import work.wstudio.gtsandbox.client.GiantessBodyClimbRenderHandler;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;

/**
 * 客户端第三人称攀爬巨娘身体动画钩子：
 * <ul>
 *   <li>读取 60+ FPS 平滑插值后的曲面倾角、运动强度与横移占比，按 {@code blend} 丝滑混入攀爬姿态；</li>
 *   <li>区分“静止稳抓（含轻柔呼吸）”、“上下攀爬（非对称发力波形 + 躯干扭转 + 手脚对侧协同）”与“左右横移（交替展臂侧探）”；</li>
 *   <li>根据表面坡度动态调整手臂抓附高度与头部抬头补偿，贴合大腿、胸口、后背与挑檐弧度。</li>
 * </ul>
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

        GiantessBodyClimbRenderHandler.RenderClimbPose renderPose = GiantessBodyClimbRenderHandler.getRenderPose(player);
        float blend;
        float phase;
        float surfacePitchDeg;
        float moveIntensity;
        float lateralRatio;

        if (renderPose != null) {
            blend = renderPose.blend();
            phase = renderPose.phase();
            surfacePitchDeg = renderPose.surfacePitchDeg();
            moveIntensity = renderPose.moveIntensity();
            lateralRatio = renderPose.lateralRatio();
        } else {
            BodyClimbStateRegistry.ClimbVisualState state = BodyClimbStateRegistry.getClientState(player);
            if (!state.climbing()) {
                return;
            }
            blend = 1.0F;
            phase = state.phase();
            surfacePitchDeg = state.surfacePitchDeg();
            moveIntensity = state.moveIntensity();
            lateralRatio = state.lateralRatio();
        }

        HumanoidModel<?> self = (HumanoidModel<?>) (Object) this;

        // 1. 构造有机非对称攀爬波形（探手快、拉升稳）与轻柔呼吸节律
        float rawSin = Mth.sin(phase);
        float organicWave = (rawSin + 0.16F * Mth.sin(phase * 2.0F)) * moveIntensity;
        float strideCos = Mth.cos(phase) * moveIntensity;
        float breath = Mth.sin(ageInTicks * 0.085F) * 0.032F;

        float latAbs = Mth.clamp(Math.abs(lateralRatio), 0.0F, 1.0F);
        float vertWeight = 1.0F - latAbs * 0.65F;
        // 表面坡度系数：0 = 垂墙，正 = 缓坡前倾（大腿/胸/背），负 = 倒挂挑檐
        float slopeFactor = Mth.clamp(surfacePitchDeg / 55.0F, -0.55F, 1.0F);

        // 2. 躯干随手脚发力自然扭转与侧倾（消除直挺僵硬感）
        float targetBodyX = 0.10F + Math.max(0.0F, slopeFactor) * 0.10F + breath * 0.35F;
        float targetBodyY = (-organicWave * 0.14F * vertWeight) + (lateralRatio * 0.16F * moveIntensity);
        float targetBodyZ = (organicWave * 0.065F * vertWeight) + (lateralRatio * 0.08F * moveIntensity);

        // 3. 双臂姿态：静止时自然错落稳抓，上下爬时交替高抓下拉，横移时横向展臂探抓，缓坡时前撑爬行
        float restAsym = (1.0F - moveIntensity) * 0.14F;
        float baseArmX = -2.18F + slopeFactor * 0.52F;
        float armVertSwing = organicWave * 0.56F * vertWeight;
        float armLatReach = strideCos * 0.24F * latAbs;

        float targetLeftArmX = baseArmX + restAsym + armVertSwing + armLatReach + breath;
        float targetRightArmX = baseArmX - restAsym - armVertSwing - armLatReach - breath;

        float liftL = Math.max(0.0F, organicWave);
        float liftR = Math.max(0.0F, -organicWave);
        float latSpread = 0.28F * latAbs * moveIntensity;
        float targetLeftArmZ = -0.24F - liftL * 0.16F - latSpread - Math.max(0.0F, -lateralRatio) * 0.18F * moveIntensity;
        float targetRightArmZ = 0.24F + liftR * 0.16F + latSpread + Math.max(0.0F, lateralRatio) * 0.18F * moveIntensity;

        float targetLeftArmY = 0.18F - liftL * 0.12F + lateralRatio * 0.18F * moveIntensity;
        float targetRightArmY = -0.18F + liftR * 0.12F + lateralRatio * 0.18F * moveIntensity;

        // 4. 双腿姿态：与对侧手臂协同蹬踏，适度外展贴面踩稳
        float baseLegX = -0.34F - Math.max(0.0F, slopeFactor) * 0.18F;
        float legVertSwing = organicWave * 0.52F * vertWeight;
        float legLatStep = strideCos * 0.30F * latAbs;

        float targetLeftLegX = baseLegX - restAsym * 0.65F - legVertSwing - legLatStep;
        float targetRightLegX = baseLegX + restAsym * 0.65F + legVertSwing + legLatStep;

        float targetLeftLegZ = -0.12F - Math.max(0.0F, -organicWave) * 0.10F - latSpread * 0.55F;
        float targetRightLegZ = 0.12F + Math.max(0.0F, organicWave) * 0.10F + latSpread * 0.55F;

        // 5. 头部保留玩家自由观察视角，仅做生理转角限幅并补偿表面前倾（趴斜坡时自然抬头看前方）
        float targetHeadX = Mth.clamp(self.head.xRot - surfacePitchDeg * Mth.DEG_TO_RAD * 0.55F, -1.15F, 0.85F);
        float targetHeadY = Mth.clamp(self.head.yRot, -1.25F, 1.25F);

        // 6. 按 blend 权重丝滑混入原版骨骼，进出攀爬零突兀跳变
        self.body.xRot = Mth.lerp(blend, self.body.xRot, targetBodyX);
        self.body.yRot = Mth.lerp(blend, self.body.yRot, targetBodyY);
        self.body.zRot = Mth.lerp(blend, self.body.zRot, targetBodyZ);

        self.leftArm.xRot = Mth.lerp(blend, self.leftArm.xRot, targetLeftArmX);
        self.leftArm.yRot = Mth.lerp(blend, self.leftArm.yRot, targetLeftArmY);
        self.leftArm.zRot = Mth.lerp(blend, self.leftArm.zRot, targetLeftArmZ);

        self.rightArm.xRot = Mth.lerp(blend, self.rightArm.xRot, targetRightArmX);
        self.rightArm.yRot = Mth.lerp(blend, self.rightArm.yRot, targetRightArmY);
        self.rightArm.zRot = Mth.lerp(blend, self.rightArm.zRot, targetRightArmZ);

        self.leftLeg.xRot = Mth.lerp(blend, self.leftLeg.xRot, targetLeftLegX);
        self.leftLeg.zRot = Mth.lerp(blend, self.leftLeg.zRot, targetLeftLegZ);

        self.rightLeg.xRot = Mth.lerp(blend, self.rightLeg.xRot, targetRightLegX);
        self.rightLeg.zRot = Mth.lerp(blend, self.rightLeg.zRot, targetRightLegZ);

        self.head.xRot = Mth.lerp(blend, self.head.xRot, targetHeadX);
        self.head.yRot = Mth.lerp(blend, self.head.yRot, targetHeadY);
        self.hat.copyFrom(self.head);
    }
}
