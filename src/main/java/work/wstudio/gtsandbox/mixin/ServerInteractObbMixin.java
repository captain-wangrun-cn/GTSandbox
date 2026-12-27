package work.wstudio.gtsandbox.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;

/**
 * 服务端交互/近战距离 OBB 校验钩子：
 * 当玩家在巨大娘远端头部、伸出的手指或蜷缩脚尖旁进行右键交互/攻击时，
 * 按玩家眼睛到最近 3D 旋转 OBB 表面的真实距离校验可达性，避免因原版中轴主 AABB 过远而被服务端静默拦截。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerInteractObbMixin {

    @Redirect(
            method = "handleInteract(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerPlayer;canReachRaw(Lnet/minecraft/world/entity/Entity;D)Z"
            )
    )
    private boolean gtsandbox$canReachGiantessObbSurface(ServerPlayer player, Entity target, double extraPadding) {
        if (target instanceof GiantessDummyEntity giantess) {
            return GiantessObbCollisionManager.canPlayerReachGiantess(player, giantess, extraPadding);
        }
        return player.canReachRaw(target, extraPadding);
    }
}
