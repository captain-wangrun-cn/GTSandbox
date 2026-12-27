package work.wstudio.gtsandbox.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;

/**
 * 轻量侵入式实体碰撞钩子：
 * 在原版 {@code Entity.collide(Vec3)} 返回方块与原版碰撞箱解析后的位移向量前，
 * 追加巨大娘全身 12 块真·3D 旋转 OBB 的连续子步 SAT 碰撞与斜面攀走解算。
 */
@Mixin(Entity.class)
public abstract class EntityObbCollisionMixin {

    @Inject(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
            at = @At("RETURN"),
            cancellable = true)
    private void gtsandbox$collideWithGiantessObbs(Vec3 movement, CallbackInfoReturnable<Vec3> cir) {
        Entity self = (Entity) (Object) this;
        Vec3 vanillaResolved = cir.getReturnValue();
        Vec3 obbResolved = GiantessObbCollisionManager.collideWithGiantessObbs(
                self, self.getBoundingBox(), vanillaResolved);
        if (obbResolved != vanillaResolved) {
            cir.setReturnValue(obbResolved);
        }
    }
}
