package work.wstudio.gtsandbox.mixin;

import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import work.wstudio.gtsandbox.client.renderer.ColossalRenderHelper;

/**
 * 客户端防切头动态远裁面 Mixin：
 * 当视野范围内存在 {@code scale > 60.0F} 的已加载巨娘时，
 * 将 {@link GameRenderer#getDepthFar()} 返回值平滑拉大至最高 {@code 5200.0F}，
 * 避免 200x ～ 500x 破云泰坦近距站立或仰视时上半身/头部被远裁面截断。
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererColossalMixin {

    @Inject(method = "getDepthFar", at = @At("RETURN"), cancellable = true)
    private void gtsandbox$expandColossalDepthFar(CallbackInfoReturnable<Float> cir) {
        float vanillaDepthFar = cir.getReturnValueF();
        float expandedDepthFar = ColossalRenderHelper.computeDesiredDepthFar(vanillaDepthFar);
        if (expandedDepthFar != vanillaDepthFar) {
            cir.setReturnValue(expandedDepthFar);
        }
    }
}
