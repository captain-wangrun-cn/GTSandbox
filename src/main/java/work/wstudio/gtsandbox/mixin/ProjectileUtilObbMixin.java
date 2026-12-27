package work.wstudio.gtsandbox.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;

import java.util.function.Predicate;

/**
 * 统一射线受击与交互钩子：
 * 让箭矢、三叉戟、雪球等全部投射物，以及玩家准星拾取、近战攻击与右键交互，
 * 全部跳过巨大娘的原版轴对齐主 AABB，统一使用 12 块真·3D 旋转 OBB 精确射线求交！
 */
@Mixin(ProjectileUtil.class)
public abstract class ProjectileUtilObbMixin {

    // ==================== 1. 玩家准星拾取 / 近战攻击 / 右键交互 ====================

    @ModifyVariable(
            method = "getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private static Predicate<Entity> gtsandbox$skipGiantessInPick(Predicate<Entity> filter) {
        return GiantessObbCollisionManager.wrapFilterSkippingGiantess(filter);
    }

    @Inject(
            method = "getEntityHitResult(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;D)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("RETURN"),
            cancellable = true
    )
    private static void gtsandbox$raycastGiantessObbsInPick(
            Entity shooter, Vec3 start, Vec3 end, AABB searchBox, Predicate<Entity> filter, double maxDistSqr,
            CallbackInfoReturnable<EntityHitResult> cir) {
        if (shooter == null || shooter.level() == null) {
            return;
        }
        EntityHitResult vanillaHit = cir.getReturnValue();
        double limitSq = maxDistSqr;
        if (vanillaHit != null) {
            limitSq = Math.min(limitSq, start.distanceToSqr(vanillaHit.getLocation()));
        }
        Predicate<Entity> realFilter = GiantessObbCollisionManager.unwrapFilter(filter);
        EntityHitResult obbHit = GiantessObbCollisionManager.findClosestGiantessRayHit(
                shooter.level(), shooter, start, end, searchBox, realFilter, 0.0D, true, limitSq);
        if (obbHit != null) {
            cir.setReturnValue(obbHit);
        }
    }

    // ==================== 2. 箭矢 / 三叉戟 / 雪球等全部投射物 ====================

    @ModifyVariable(
            method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private static Predicate<Entity> gtsandbox$skipGiantessInProjectile(Predicate<Entity> filter) {
        return GiantessObbCollisionManager.wrapFilterSkippingGiantess(filter);
    }

    @Inject(
            method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("RETURN"),
            cancellable = true
    )
    private static void gtsandbox$raycastGiantessObbsInProjectile(
            Level level, Entity projectile, Vec3 start, Vec3 end, AABB searchBox, Predicate<Entity> filter, float margin,
            CallbackInfoReturnable<EntityHitResult> cir) {
        if (level == null) {
            return;
        }
        EntityHitResult vanillaHit = cir.getReturnValue();
        double limitSq = Double.MAX_VALUE;
        if (vanillaHit != null) {
            Entity hitEntity = vanillaHit.getEntity();
            limitSq = hitEntity.getBoundingBox().inflate(margin)
                    .clip(start, end)
                    .map(start::distanceToSqr)
                    .orElseGet(() -> start.distanceToSqr(vanillaHit.getLocation()));
        }
        Predicate<Entity> realFilter = GiantessObbCollisionManager.unwrapFilter(filter);
        EntityHitResult obbHit = GiantessObbCollisionManager.findClosestGiantessRayHit(
                level, projectile, start, end, searchBox, realFilter, margin, false, limitSq);
        if (obbHit != null) {
            cir.setReturnValue(obbHit);
        }
    }
}
