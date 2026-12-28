package work.wstudio.gtsandbox.mixin;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.Collections;
import java.util.List;

/**
 * 生物寻路节点 OBB 避障钩子：
 * 在单次 A* 寻路 {@code prepare()} 时缓存附近巨大娘的 3D 旋转 OBB，
 * 将被 OBB 占据的网格标记为 {@link BlockPathTypes#BLOCKED} 并参与 {@code hasCollisions} 判定，
 * 使马匹、村民、动物与怪物能主动绕行巨大娘脚掌与躯体，而非顶在鞋面上卡死。
 */
@Mixin(WalkNodeEvaluator.class)
public abstract class WalkNodeEvaluatorObbMixin {

    @Unique
    private List<OrientedBox> gtsandbox$obstacleObbs = Collections.emptyList();

    @Inject(method = "prepare(Lnet/minecraft/world/level/PathNavigationRegion;Lnet/minecraft/world/entity/Mob;)V",
            at = @At("TAIL"))
    private void gtsandbox$cacheNearbyGiantessObbs(PathNavigationRegion region, Mob mob, CallbackInfo ci) {
        AttributeInstance followAttr = mob.getAttribute(Attributes.FOLLOW_RANGE);
        double followRange = followAttr != null ? followAttr.getValue() : 32.0D;
        double searchRange = Mth.clamp(followRange, 16.0D, 64.0D) + 4.0D;
        this.gtsandbox$obstacleObbs = GiantessObbCollisionManager.collectNearbyObstacleObbs(mob, searchRange);
    }

    @Inject(method = "done()V", at = @At("TAIL"))
    private void gtsandbox$clearNearbyGiantessObbs(CallbackInfo ci) {
        this.gtsandbox$obstacleObbs = Collections.emptyList();
    }

    @Inject(method = "hasCollisions(Lnet/minecraft/world/phys/AABB;)Z",
            at = @At("RETURN"),
            cancellable = true)
    private void gtsandbox$checkObbCollisions(AABB aabb, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue() && !this.gtsandbox$obstacleObbs.isEmpty()
                && GiantessObbCollisionManager.intersectsAnyObb(this.gtsandbox$obstacleObbs, aabb)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "getBlockPathType(Lnet/minecraft/world/level/BlockGetter;III)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;",
            at = @At("RETURN"),
            cancellable = true)
    private void gtsandbox$blockObbCells(BlockGetter level, int x, int y, int z,
                                         CallbackInfoReturnable<BlockPathTypes> cir) {
        if (this.gtsandbox$obstacleObbs.isEmpty()) {
            return;
        }
        if (GiantessObbCollisionManager.isBlockBlockedByObbs(this.gtsandbox$obstacleObbs, x, y, z)) {
            cir.setReturnValue(BlockPathTypes.BLOCKED);
        }
    }
}
