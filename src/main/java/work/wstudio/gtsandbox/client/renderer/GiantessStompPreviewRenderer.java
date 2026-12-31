package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.GiantessHoldAimController;
import work.wstudio.gtsandbox.client.GiantessPointSelectController;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.item.GiantessControllerItem;

import java.util.UUID;

/**
 * 「指哪踩哪 / 连续踩扁 / 俯身掌拍」客户端实时预览与活跃目标光柱渲染器：
 * <ul>
 *   <li>手持创造/契约控制器且当前快捷模式为定点破坏类时，实时在准星落点绘制按绑定巨娘真实体型缩放的脚掌/掌拍预览轮廓；</li>
 *   <li>准星命中存活生物时额外绘制生物锁定框，便于精准触发「直接踩踏实体追踪」；</li>
 *   <li>巨娘正在执行定点破坏指令期间，持续渲染醒目的猩红/烈焰靶环、光柱与锁定标记，任务结束后自动消失。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessStompPreviewRenderer {

    private static final double PREVIEW_RAYCAST_RANGE = 260.0D;

    private GiantessStompPreviewRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }

        Vec3 cam = event.getCamera().getPosition();
        float partialTick = event.getPartialTick();
        float time = mc.player.tickCount + partialTick;
        float pulse = 0.90F + 0.10F * Mth.sin(time * 0.24F);

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = null;
        Matrix4f mat4 = null;

        // 1. 渲染所有正在执行定点重踏 / 连踩 / 掌拍的巨娘目标光柱与锁定框
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            if (!giantess.isDirectedAttackActive()) {
                continue;
            }
            Vec3 syncedTarget = giantess.getSyncedDirectedTarget();
            if (syncedTarget == null) {
                continue;
            }
            int mode = giantess.getDirectedAttackMode();
            int trackedId = giantess.getSyncedDirectedTargetEntityId();
            Entity tracked = trackedId >= 0 ? mc.level.getEntity(trackedId) : null;
            Vec3 markerPos = (tracked != null && tracked.isAlive())
                    ? tracked.getPosition(partialTick)
                    : syncedTarget;

            if (consumer == null) {
                poseStack.pushPose();
                poseStack.translate(-cam.x, -cam.y, -cam.z);
                mat4 = poseStack.last().pose();
                consumer = buffers.getBuffer(RenderType.debugQuads());
            }

            float yawDeg = giantess.hasSyncedDirectedCustomYaw()
                    ? giantess.getSyncedDirectedCustomYawDeg()
                    : computeApproachYaw(giantess.position(), markerPos, giantess.yBodyRot);
            drawAttackMarker(consumer, mat4, cam, markerPos, tracked, giantess.getGiantessScale(),
                    yawDeg, mode, pulse, true, partialTick);
        }

        // 2. 实时渲染准星落点脚印/掌拍预览轮廓（优先响应主面板选点模式，其次响应快捷破坏模式）
        if (mc.screen == null && !GiantessHoldAimController.isInAimMode()) {
            int selectingAttackMode = GiantessPointSelectController.getSelectingDirectedAttackMode();
            if (selectingAttackMode != GiantessDirectedAttackController.MODE_NONE) {
                GiantessDummyEntity bound = resolveGiantessByUuidOrNearest(
                        mc, GiantessPointSelectController.getSelectingTargetUuid());
                GiantessControllerItem.DirectedAimResult aim =
                        GiantessControllerItem.raycastDirectedTarget(mc.player, 320.0D, bound);
                Vec3 previewPos = aim.targetEntity() != null
                        ? aim.targetEntity().getPosition(partialTick)
                        : aim.targetPos();
                float scale = bound != null ? bound.getGiantessScale() : 10.0F;
                float yawDeg = GiantessPointSelectController.hasCustomAttackYaw()
                        ? GiantessPointSelectController.getCustomAttackYawDeg()
                        : (bound != null
                                ? computeApproachYaw(bound.position(), previewPos, bound.yBodyRot)
                                : mc.player.getYRot());

                if (consumer == null) {
                    poseStack.pushPose();
                    poseStack.translate(-cam.x, -cam.y, -cam.z);
                    mat4 = poseStack.last().pose();
                    consumer = buffers.getBuffer(RenderType.debugQuads());
                }

                drawAttackMarker(consumer, mat4, cam, previewPos, aim.targetEntity(),
                        scale, yawDeg, selectingAttackMode, pulse, false, partialTick);
            } else if (!GiantessPointSelectController.isSelecting()) {
                ItemStack controller = findHeldController(mc.player);
                if (!controller.isEmpty()) {
                    int quickMode = GiantessControllerItem.getQuickMode(controller);
                    if (GiantessControllerItem.isDirectedAttackQuickMode(quickMode)) {
                        GiantessDummyEntity bound = resolvePreviewGiantess(mc, controller);
                        if (bound != null) {
                            GiantessControllerItem.DirectedAimResult aim =
                                    GiantessControllerItem.raycastDirectedTarget(mc.player, PREVIEW_RAYCAST_RANGE, bound);
                            Vec3 previewPos = aim.targetEntity() != null
                                    ? aim.targetEntity().getPosition(partialTick)
                                    : aim.targetPos();
                            int attackMode = GiantessControllerItem.quickModeToDirectedAttackMode(quickMode);
                            float yawDeg = computeApproachYaw(bound.position(), previewPos, bound.yBodyRot);

                            if (consumer == null) {
                                poseStack.pushPose();
                                poseStack.translate(-cam.x, -cam.y, -cam.z);
                                mat4 = poseStack.last().pose();
                                consumer = buffers.getBuffer(RenderType.debugQuads());
                            }

                            drawAttackMarker(consumer, mat4, cam, previewPos, aim.targetEntity(),
                                    bound.getGiantessScale(), yawDeg, attackMode, pulse, false, partialTick);
                        }
                    }
                }
            }
        }

        if (consumer != null) {
            poseStack.popPose();
            buffers.endBatch(RenderType.debugQuads());
        }
    }

    // ==================== 3D 轮廓与锁定框绘制 ====================

    private static void drawAttackMarker(
            VertexConsumer consumer,
            Matrix4f mat4,
            Vec3 cam,
            Vec3 targetPos,
            @Nullable Entity trackedEntity,
            float scale,
            float yawDeg,
            int attackMode,
            float pulse,
            boolean activeBeam,
            float partialTick
    ) {
        float r;
        float g;
        float b;
        float hiR;
        float hiG;
        float hiB;
        switch (attackMode) {
            case GiantessDirectedAttackController.MODE_STOMP_MULTI -> {
                r = 1.00F;
                g = 0.48F;
                b = 0.14F;
                hiR = 1.00F;
                hiG = 0.86F;
                hiB = 0.45F;
            }
            case GiantessDirectedAttackController.MODE_PALM_SLAM -> {
                r = 0.92F;
                g = 0.30F;
                b = 1.00F;
                hiR = 1.00F;
                hiG = 0.82F;
                hiB = 1.00F;
            }
            default -> {
                r = 1.00F;
                g = 0.24F;
                b = 0.30F;
                hiR = 1.00F;
                hiG = 0.78F;
                hiB = 0.78F;
            }
        }

        float alphaBase = activeBeam ? 0.90F : 0.62F;
        double camDist = cam.distanceTo(targetPos);
        double thickScale = Mth.clamp(camDist / 22.0D, 1.0D, 3.4D);
        double yLift = 0.08D + Math.min(0.45D, camDist * 0.004D);
        double ringY = targetPos.y + yLift;
        double strokeW = (activeBeam ? 0.22D : 0.15D) * thickScale;

        if (attackMode == GiantessDirectedAttackController.MODE_PALM_SLAM) {
            double slamR = Mth.clamp(scale * 0.22D, 1.35D, 26.0D) * (activeBeam ? pulse : (0.96D + 0.04D * pulse));
            drawHorizontalRing(consumer, mat4, targetPos.x, ringY, targetPos.z,
                    slamR, strokeW, 36, r, g, b, alphaBase);
            drawHorizontalRing(consumer, mat4, targetPos.x, ringY + 0.03D, targetPos.z,
                    slamR * 0.48D, strokeW * 0.68D, 24, hiR, hiG, hiB, alphaBase * 0.92F);
            drawCrosshair(consumer, mat4, targetPos.x, ringY + 0.04D, targetPos.z,
                    Math.min(slamR * 0.75D, 4.5D), strokeW * 0.42D, hiR, hiG, hiB, alphaBase);
            drawDirectionArrow(consumer, mat4, targetPos.x, ringY + 0.05D, targetPos.z,
                    slamR * 1.15D, Math.max(0.45D, slamR * 0.28D), yawDeg, strokeW * 0.78D, hiR, hiG, hiB, alphaBase);
        } else {
            // 按真实脚掌比例绘制带足弓收腰的旋转脚印轮廓预览
            double halfW = Mth.clamp(scale * 0.115D, 0.40D, 36.0D);
            double halfL = Mth.clamp(scale * 0.210D, 0.72D, 68.0D);
            drawFootprintOutline(consumer, mat4, targetPos.x, ringY, targetPos.z,
                    halfW, halfL, yawDeg, strokeW, r, g, b, alphaBase);
            if (attackMode == GiantessDirectedAttackController.MODE_STOMP_MULTI) {
                double outerR = Math.hypot(halfW, halfL) * (0.96D + 0.08D * pulse);
                drawHorizontalRing(consumer, mat4, targetPos.x, ringY + 0.02D, targetPos.z,
                        outerR, strokeW * 0.62D, 36, hiR, hiG, hiB, alphaBase * 0.72F);
            }
            drawCrosshair(consumer, mat4, targetPos.x, ringY + 0.04D, targetPos.z,
                    Math.min(halfW * 0.85D, 2.8D), strokeW * 0.40D, hiR, hiG, hiB, alphaBase);
            drawDirectionArrow(consumer, mat4, targetPos.x, ringY + 0.05D, targetPos.z,
                    halfL * 1.12D, Math.max(0.38D, halfW * 0.52D), yawDeg, strokeW * 0.75D, hiR, hiG, hiB, alphaBase);
        }

        // 活跃指令或实体锁定时绘制醒目垂直红光柱
        if (activeBeam || trackedEntity != null) {
            double pillarH = (activeBeam ? 4.4D : 2.6D) * Mth.clamp(scale * 0.10D, 1.0D, 4.0D);
            drawVerticalPillar(consumer, mat4, targetPos.x, ringY, ringY + pillarH, targetPos.z,
                    (activeBeam ? 0.12D : 0.08D) * thickScale, r, g, b, activeBeam ? 0.82F : 0.58F);
        }

        // 锁定到存活生物时，围绕其包围盒底部与顶部绘制高亮靶框
        if (trackedEntity != null && trackedEntity.isAlive()) {
            Vec3 lerped = trackedEntity.getPosition(partialTick);
            AABB bb = trackedEntity.getBoundingBox().move(
                    lerped.x - trackedEntity.getX(),
                    lerped.y - trackedEntity.getY(),
                    lerped.z - trackedEntity.getZ()
            );
            double lockR = Math.max(0.65D, Math.max(bb.getXsize(), bb.getZsize()) * 0.68D) * pulse;
            drawHorizontalRing(consumer, mat4, lerped.x, bb.minY + 0.08D, lerped.z,
                    lockR, 0.10D * thickScale, 20, hiR, hiG, hiB, 0.92F);
            drawHorizontalRing(consumer, mat4, lerped.x, bb.maxY + 0.18D, lerped.z,
                    lockR * 0.72D, 0.08D * thickScale, 20, r, g, b, 0.85F);
        }
    }

    /**
     * 沿圆角足底参数曲线绘制带足弓收腰与旋转朝向的 3D 预览脚印外框。
     */
    private static void drawFootprintOutline(
            VertexConsumer consumer,
            Matrix4f mat4,
            double cx,
            double cy,
            double cz,
            double halfW,
            double halfL,
            float yawDeg,
            double thickness,
            float r,
            float g,
            float b,
            float a
    ) {
        float yawRad = yawDeg * Mth.DEG_TO_RAD;
        double fwdX = -Mth.sin(yawRad);
        double fwdZ = Mth.cos(yawRad);
        double leftX = Mth.cos(yawRad);
        double leftZ = Mth.sin(yawRad);

        int segments = 40;
        double halfThick = thickness * 0.5D;
        double[] ptsX = new double[segments];
        double[] ptsZ = new double[segments];
        double[] normX = new double[segments];
        double[] normZ = new double[segments];

        for (int i = 0; i < segments; i++) {
            double theta = (Mth.TWO_PI * i) / segments;
            double cosT = Math.cos(theta);
            double sinT = Math.sin(theta);
            // 前掌（sinT > 0）更圆润略宽，脚跟（sinT < 0）略窄，足弓中段柔和内收
            double widthProfile = (sinT >= 0.0D ? 0.96D : 0.74D)
                    * (1.0D - 0.18D * Math.exp(-sinT * sinT * 6.0D));
            double u = cosT * halfW * widthProfile;
            double v = sinT * halfL;

            ptsX[i] = cx + u * leftX + v * fwdX;
            ptsZ[i] = cz + u * leftZ + v * fwdZ;

            double radialX = ptsX[i] - cx;
            double radialZ = ptsZ[i] - cz;
            double len = Math.hypot(radialX, radialZ);
            if (len > 1.0E-4D) {
                normX[i] = radialX / len;
                normZ[i] = radialZ / len;
            } else {
                normX[i] = leftX;
                normZ[i] = leftZ;
            }
        }

        float y = (float) cy;
        for (int i = 0; i < segments; i++) {
            int next = (i + 1) % segments;
            double ix0 = ptsX[i] - normX[i] * halfThick;
            double iz0 = ptsZ[i] - normZ[i] * halfThick;
            double ox0 = ptsX[i] + normX[i] * halfThick;
            double oz0 = ptsZ[i] + normZ[i] * halfThick;

            double ix1 = ptsX[next] - normX[next] * halfThick;
            double iz1 = ptsZ[next] - normZ[next] * halfThick;
            double ox1 = ptsX[next] + normX[next] * halfThick;
            double oz1 = ptsZ[next] + normZ[next] * halfThick;

            consumer.vertex(mat4, (float) ix0, y, (float) iz0).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) ox0, y, (float) oz0).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) ox1, y, (float) oz1).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) ix1, y, (float) iz1).color(r, g, b, a).endVertex();
        }
    }

    /**
     * 在脚印/掌拍预览轮廓正前方绘制简洁 V 形方向箭头，直观展示滚轮旋转后的朝向。
     */
    private static void drawDirectionArrow(
            VertexConsumer consumer,
            Matrix4f mat4,
            double cx,
            double cy,
            double cz,
            double forwardOffset,
            double arrowSize,
            float yawDeg,
            double thickness,
            float r,
            float g,
            float b,
            float a
    ) {
        float yawRad = yawDeg * Mth.DEG_TO_RAD;
        double fwdX = -Mth.sin(yawRad);
        double fwdZ = Mth.cos(yawRad);
        double leftX = Mth.cos(yawRad);
        double leftZ = Mth.sin(yawRad);

        double tipX = cx + fwdX * (forwardOffset + arrowSize * 0.85D);
        double tipZ = cz + fwdZ * (forwardOffset + arrowSize * 0.85D);
        double baseCenterX = cx + fwdX * forwardOffset;
        double baseCenterZ = cz + fwdZ * forwardOffset;
        double leftWingX = baseCenterX + leftX * arrowSize;
        double leftWingZ = baseCenterZ + leftZ * arrowSize;
        double rightWingX = baseCenterX - leftX * arrowSize;
        double rightWingZ = baseCenterZ - leftZ * arrowSize;

        drawFlatSegment(consumer, mat4, leftWingX, leftWingZ, tipX, tipZ, cy, thickness, r, g, b, a);
        drawFlatSegment(consumer, mat4, rightWingX, rightWingZ, tipX, tipZ, cy, thickness, r, g, b, a);
    }

    private static void drawFlatSegment(
            VertexConsumer consumer,
            Matrix4f mat4,
            double x0,
            double z0,
            double x1,
            double z1,
            double y,
            double thickness,
            float r,
            float g,
            float b,
            float a
    ) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        if (len < 1.0E-4D) {
            return;
        }
        double nx = (-dz / len) * (thickness * 0.5D);
        double nz = (dx / len) * (thickness * 0.5D);
        float yf = (float) y;
        consumer.vertex(mat4, (float) (x0 - nx), yf, (float) (z0 - nz)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (x1 - nx), yf, (float) (z1 - nz)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (x1 + nx), yf, (float) (z1 + nz)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (x0 + nx), yf, (float) (z0 + nz)).color(r, g, b, a).endVertex();
    }

    private static void drawHorizontalRing(
            VertexConsumer consumer,
            Matrix4f mat4,
            double cx,
            double cy,
            double cz,
            double radius,
            double thickness,
            int segments,
            float r,
            float g,
            float b,
            float a
    ) {
        double innerR = Math.max(0.05D, radius - thickness * 0.5D);
        double outerR = radius + thickness * 0.5D;
        float y = (float) cy;
        for (int i = 0; i < segments; i++) {
            double ang0 = (Mth.TWO_PI * i) / segments;
            double ang1 = (Mth.TWO_PI * (i + 1)) / segments;
            float cos0 = (float) Math.cos(ang0);
            float sin0 = (float) Math.sin(ang0);
            float cos1 = (float) Math.cos(ang1);
            float sin1 = (float) Math.sin(ang1);

            consumer.vertex(mat4, (float) (cx + cos0 * innerR), y, (float) (cz + sin0 * innerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos0 * outerR), y, (float) (cz + sin0 * outerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos1 * outerR), y, (float) (cz + sin1 * outerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos1 * innerR), y, (float) (cz + sin1 * innerR))
                    .color(r, g, b, a).endVertex();
        }
    }

    private static void drawCrosshair(
            VertexConsumer consumer,
            Matrix4f mat4,
            double cx,
            double cy,
            double cz,
            double halfLen,
            double halfW,
            float r,
            float g,
            float b,
            float a
    ) {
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

    private static void drawVerticalPillar(
            VertexConsumer consumer,
            Matrix4f mat4,
            double cx,
            double yBottom,
            double yTop,
            double cz,
            double halfW,
            float r,
            float g,
            float b,
            float a
    ) {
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

    // ==================== 辅助查询 ====================

    private static float computeApproachYaw(Vec3 from, Vec3 to, float fallbackYaw) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        if (dx * dx + dz * dz < 0.04D) {
            return fallbackYaw;
        }
        return (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
    }

    private static ItemStack findHeldController(Player player) {
        if (player.getMainHandItem().getItem() instanceof GiantessControllerItem) {
            return player.getMainHandItem();
        }
        if (player.getOffhandItem().getItem() instanceof GiantessControllerItem) {
            return player.getOffhandItem();
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    private static GiantessDummyEntity resolvePreviewGiantess(Minecraft mc, ItemStack controller) {
        return resolveGiantessByUuidOrNearest(mc, GiantessControllerItem.getSelectedUuid(controller));
    }

    @Nullable
    private static GiantessDummyEntity resolveGiantessByUuidOrNearest(Minecraft mc, @Nullable UUID boundUuid) {
        if (mc.level == null || mc.player == null) {
            return null;
        }
        GiantessDummyEntity nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            if (boundUuid != null && boundUuid.equals(giantess.getUUID())) {
                return giantess;
            }
            double dSq = giantess.distanceToSqr(mc.player);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                nearest = giantess;
            }
        }
        return nearest;
    }
}
