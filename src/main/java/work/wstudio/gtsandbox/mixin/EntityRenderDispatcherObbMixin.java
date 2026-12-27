package work.wstudio.gtsandbox.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

/**
 * 客户端 F3+B 判定箱纯净显示钩子：
 * 屏蔽巨大娘原版无物理碰撞意义的中轴白色柱形 AABB 与半空视线红框，
 * 由 {@code GiantessObbDebugRenderer} 统一绘制与真实碰撞/受击 100% 一致的 12 块真·3D 旋转 OBB 线框。
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherObbMixin {

    @Inject(
            method = "renderHitbox(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/entity/Entity;F)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void gtsandbox$suppressVanillaGiantessHitbox(
            PoseStack poseStack, VertexConsumer buffer, Entity entity, float partialTicks, CallbackInfo ci) {
        if (entity instanceof GiantessDummyEntity) {
            ci.cancel();
        }
    }
}
