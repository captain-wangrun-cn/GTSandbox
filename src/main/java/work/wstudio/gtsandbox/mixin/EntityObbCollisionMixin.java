package work.wstudio.gtsandbox.mixin;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;

/**
 * 轻量侵入式实体碰撞钩子：
 * <ol>
 *   <li>在原版 {@code Entity.collide(Vec3)} 返回方块与原版碰撞箱解析后的位移向量前，
 *       追加巨大娘全身真·3D 旋转 OBB 的连续子步 SAT 碰撞与斜面攀走解算；</li>
 *   <li>记录旋转 OBB 侧壁碰撞后的切向保留速度，并在 {@code Entity.move} 末尾恢复，
 *       避免原版轴对齐碰撞假设因 X/Z 同时变化而误将玩家水平速度归零，彻底消除贴近碰撞箱粘死感。</li>
 * </ol>
 */
@Mixin(Entity.class)
public abstract class EntityObbCollisionMixin {

    @Unique
    @Nullable
    private Vec3 gtsandbox$moveInput;
    @Unique
    @Nullable
    private Vec3 gtsandbox$obbSlideVel;
    @Unique
    private boolean gtsandbox$vanillaBlockedX;
    @Unique
    private boolean gtsandbox$vanillaBlockedZ;

    @Inject(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("HEAD"))
    private void gtsandbox$onMoveHead(MoverType type, Vec3 movement, CallbackInfo ci) {
        this.gtsandbox$moveInput = movement;
        this.gtsandbox$obbSlideVel = null;
        this.gtsandbox$vanillaBlockedX = false;
        this.gtsandbox$vanillaBlockedZ = false;
    }

    @Inject(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
            at = @At("RETURN"),
            cancellable = true)
    private void gtsandbox$collideWithGiantessObbs(Vec3 movement, CallbackInfoReturnable<Vec3> cir) {
        Entity self = (Entity) (Object) this;
        Vec3 vanillaResolved = cir.getReturnValue();
        GiantessObbCollisionManager.ObbCollideResult result = GiantessObbCollisionManager.collideWithGiantessObbsDetailed(
                self, self.getBoundingBox(), vanillaResolved);
        Vec3 obbResolved = result.movement();
        if (obbResolved != vanillaResolved) {
            if (result.horizontalSlideVelocity() != null && this.gtsandbox$moveInput != null) {
                this.gtsandbox$vanillaBlockedX = !Mth.equal(this.gtsandbox$moveInput.x, vanillaResolved.x);
                this.gtsandbox$vanillaBlockedZ = !Mth.equal(this.gtsandbox$moveInput.z, vanillaResolved.z);
                this.gtsandbox$obbSlideVel = result.horizontalSlideVelocity();
            }
            cir.setReturnValue(obbResolved);
        }
    }

    @Inject(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("TAIL"))
    private void gtsandbox$onMoveTail(MoverType type, Vec3 movement, CallbackInfo ci) {
        Vec3 slideVel = this.gtsandbox$obbSlideVel;
        boolean blockedX = this.gtsandbox$vanillaBlockedX;
        boolean blockedZ = this.gtsandbox$vanillaBlockedZ;
        this.gtsandbox$moveInput = null;
        this.gtsandbox$obbSlideVel = null;
        this.gtsandbox$vanillaBlockedX = false;
        this.gtsandbox$vanillaBlockedZ = false;

        if (slideVel == null || (blockedX && blockedZ)) {
            return;
        }
        Entity self = (Entity) (Object) this;
        Vec3 curVel = self.getDeltaMovement();
        double restoredX = blockedX ? curVel.x : slideVel.x;
        double restoredZ = blockedZ ? curVel.z : slideVel.z;
        if (restoredX * restoredX + restoredZ * restoredZ > curVel.x * curVel.x + curVel.z * curVel.z + 1.0E-8D) {
            self.setDeltaMovement(restoredX, curVel.y, restoredZ);
        }
    }
}
