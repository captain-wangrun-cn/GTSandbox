package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

/**
 * 巨大娘 Goto / 奔袭目标地点标记渲染器：
 * 当玩家下达「走到指定位置」或「大步奔袭」指令后，在目标点绘制醒目的脉动光环、十字准星与垂直指引光柱，
 * 抵达、停止或切换为其他指令后自动消失。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessGotoMarkerRenderer {

    private GiantessGotoMarkerRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }

        Vec3 cam = event.getCamera().getPosition();
        float time = (mc.player != null ? mc.player.tickCount : 0) + event.getPartialTick();
        float pulse = 0.90F + 0.10F * Mth.sin(time * 0.20F);

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = null;
        Matrix4f mat4 = null;

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            Vec3 target = giantess.getSyncedGotoTarget();
            if (target == null) {
                continue;
            }
            if (consumer == null) {
                poseStack.pushPose();
                poseStack.translate(-cam.x, -cam.y, -cam.z);
                mat4 = poseStack.last().pose();
                consumer = buffers.getBuffer(RenderType.debugQuads());
            }

            boolean isRush = giantess.isSyncedGotoRush();
            // 普通前往：天青蓝；压迫大步奔袭：琥珀橙
            float r = isRush ? 1.00F : 0.22F;
            float g = isRush ? 0.62F : 0.82F;
            float b = isRush ? 0.14F : 1.00F;
            float hiR = isRush ? 1.00F : 0.80F;
            float hiG = isRush ? 0.92F : 0.98F;
            float hiB = isRush ? 0.68F : 1.00F;

            double camDist = cam.distanceTo(target);
            double scaleBias = Mth.clamp(giantess.getGiantessScale() * 0.12D, 1.0D, 3.2D);
            double radiusScale = Math.max(scaleBias, Mth.clamp(camDist / 28.0D, 1.0D, 2.8D));
            double thickScale = Mth.clamp(camDist / 20.0D, 1.0D, 3.6D);
            double ringY = target.y + 0.08D + Math.min(0.45D, camDist * 0.004D);

            double outerRadius = 1.65D * pulse * radiusScale;
            double outerThickness = 0.20D * thickScale;

            drawThickHorizontalRing(consumer, mat4, target.x, ringY, target.z,
                    outerRadius, outerThickness, 36, r, g, b, 0.88F);
            drawRingWall(consumer, mat4, target.x, ringY, ringY + 0.22D * thickScale, target.z,
                    outerRadius + outerThickness * 0.5D, 36, r, g, b, 0.60F);
            drawThickHorizontalRing(consumer, mat4, target.x, ringY + 0.04D, target.z,
                    0.52D * radiusScale, 0.13D * thickScale, 24, hiR, hiG, hiB, 0.92F);
            drawCrosshairBars(consumer, mat4, target.x, ringY + 0.03D, target.z,
                    0.82D * radiusScale, 0.07D * thickScale, hiR, hiG, hiB, 0.86F);

            double pillarH = 3.6D * Math.max(1.0D, radiusScale * 1.15D);
            drawVerticalPillar(consumer, mat4, target.x, ringY, ringY + pillarH,
                    target.z, 0.11D * thickScale, r, g, b, 0.80F);
        }

        if (consumer != null) {
            poseStack.popPose();
            buffers.endBatch(RenderType.debugQuads());
        }
    }

    private static void drawThickHorizontalRing(VertexConsumer consumer, Matrix4f mat4,
                                                double cx, double cy, double cz,
                                                double radius, double thickness, int segments,
                                                float r, float g, float b, float a) {
        double innerR = Math.max(0.05D, radius - thickness * 0.5D);
        double outerR = radius + thickness * 0.5D;
        for (int i = 0; i < segments; i++) {
            double ang0 = (Mth.TWO_PI * i) / segments;
            double ang1 = (Mth.TWO_PI * (i + 1)) / segments;
            float cos0 = (float) Math.cos(ang0);
            float sin0 = (float) Math.sin(ang0);
            float cos1 = (float) Math.cos(ang1);
            float sin1 = (float) Math.sin(ang1);

            consumer.vertex(mat4, (float) (cx + cos0 * innerR), (float) cy, (float) (cz + sin0 * innerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos0 * outerR), (float) cy, (float) (cz + sin0 * outerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos1 * outerR), (float) cy, (float) (cz + sin1 * outerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos1 * innerR), (float) cy, (float) (cz + sin1 * innerR))
                    .color(r, g, b, a).endVertex();
        }
    }

    private static void drawRingWall(VertexConsumer consumer, Matrix4f mat4,
                                     double cx, double yBottom, double yTop, double cz,
                                     double radius, int segments, float r, float g, float b, float a) {
        for (int i = 0; i < segments; i++) {
            double ang0 = (Mth.TWO_PI * i) / segments;
            double ang1 = (Mth.TWO_PI * (i + 1)) / segments;
            float x0 = (float) (cx + Math.cos(ang0) * radius);
            float z0 = (float) (cz + Math.sin(ang0) * radius);
            float x1 = (float) (cx + Math.cos(ang1) * radius);
            float z1 = (float) (cz + Math.sin(ang1) * radius);

            consumer.vertex(mat4, x0, (float) yBottom, z0).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, x1, (float) yBottom, z1).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, x1, (float) yTop, z1).color(r, g, b, 0.0F).endVertex();
            consumer.vertex(mat4, x0, (float) yTop, z0).color(r, g, b, 0.0F).endVertex();
        }
    }

    private static void drawCrosshairBars(VertexConsumer consumer, Matrix4f mat4,
                                          double cx, double cy, double cz,
                                          double halfLen, double halfW, float r, float g, float b, float a) {
        float y = (float) cy;
        consumer.vertex(mat4, (float) (cx - halfLen), y, (float) (cz - halfW)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfLen), y, (float) (cz - halfW)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfLen), y, (float) (cz + halfW)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx - halfLen), y, (float) (cz + halfW)).color(r, g, b, a).endVertex();

        consumer.vertex(mat4, (float) (cx - halfW), y, (float) (cz - halfLen)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfW), y, (float) (cz - halfLen)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfW), y, (float) (cz + halfLen)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx - halfW), y, (float) (cz + halfLen)).color(r, g, b, a).endVertex();
    }

    private static void drawVerticalPillar(VertexConsumer consumer, Matrix4f mat4,
                                           double cx, double yBottom, double yTop, double cz,
                                           double halfW, float r, float g, float b, float a) {
        float x = (float) cx;
        float z = (float) cz;
        float hw = (float) halfW;
        float yb = (float) yBottom;
        float yt = (float) yTop;

        consumer.vertex(mat4, x - hw, yb, z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x + hw, yb, z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x + hw, yt, z).color(r, g, b, 0.0F).endVertex();
        consumer.vertex(mat4, x - hw, yt, z).color(r, g, b, 0.0F).endVertex();

        consumer.vertex(mat4, x, yb, z - hw).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x, yb, z + hw).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x, yt, z + hw).color(r, g, b, 0.0F).endVertex();
        consumer.vertex(mat4, x, yt, z - hw).color(r, g, b, 0.0F).endVertex();
    }
}
