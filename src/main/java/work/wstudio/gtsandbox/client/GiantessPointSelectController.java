package work.wstudio.gtsandbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard.KeyHintRow;
import work.wstudio.gtsandbox.client.gui.SilverKeyIcons;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessMacroLocomotion;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 控制终端客户端选点与快捷操作 HUD 控制器：
 * <ul>
 *     <li>在主面板点击「走到 / 奔袭 / 重踏 / 连踩 / 掌拍」后关闭面板，进入实时 3D 落点预览选点模式：
 *         左键确认目标地点（踩踏/袭击支持锁定生物），右键或 Esc 取消选点；</li>
 *     <li>手持控制终端且绑定有快捷动作时，在屏幕右侧仅展示按键与快捷操作名称（不提示右键打开面板）。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessPointSelectController {

    /** 主面板选点指令类型 */
    public enum SelectMode {
        GOTO(ModNetwork.C2SPointCommandPacket.MODE_GOTO, GiantessDirectedAttackController.MODE_NONE),
        RUSH(ModNetwork.C2SPointCommandPacket.MODE_RUSH, GiantessDirectedAttackController.MODE_NONE),
        STOMP(ModNetwork.C2SPointCommandPacket.MODE_STOMP, GiantessDirectedAttackController.MODE_STOMP_SINGLE),
        CRUSH(ModNetwork.C2SPointCommandPacket.MODE_CRUSH, GiantessDirectedAttackController.MODE_STOMP_MULTI),
        PALM_SLAM(ModNetwork.C2SPointCommandPacket.MODE_PALM_SLAM, GiantessDirectedAttackController.MODE_PALM_SLAM),
        PLACE(-1, GiantessDirectedAttackController.MODE_NONE);

        private final int packetMode;
        private final int directedAttackMode;

        SelectMode(int packetMode, int directedAttackMode) {
            this.packetMode = packetMode;
            this.directedAttackMode = directedAttackMode;
        }

        public int getPacketMode() {
            return this.packetMode;
        }

        public int getDirectedAttackMode() {
            return this.directedAttackMode;
        }

        public boolean isDirectedAttack() {
            return this.directedAttackMode != GiantessDirectedAttackController.MODE_NONE;
        }
    }

    private static final double GOTO_MAX_RANGE = 600.0D;
    private static final double RUSH_MAX_RANGE = 800.0D;
    private static final double ATTACK_MAX_RANGE = 320.0D;
    private static final double PLACE_BASE_RANGE = 110.0D;
    private static final double PLACE_MAX_RANGE = 260.0D;
    private static final double SKY_FALLBACK_DIST = 80.0D;
    private static final float ROTATE_STEP_DEG = 15.0F;
    private static final float ROTATE_FINE_STEP_DEG = 5.0F;
    private static final Vec3 UP_AXIS = new Vec3(0.0D, 1.0D, 0.0D);

    private static boolean selecting = false;
    @Nullable
    private static UUID targetUuid = null;
    private static SelectMode selectMode = SelectMode.GOTO;
    private static boolean requireLeftRelease = false;
    private static boolean hasCustomYaw = false;
    private static float customYawDeg = 0.0F;
    @Nullable
    private static Vec3 previewTarget = null;
    @Nullable
    private static Entity previewTargetEntity = null;
    private static boolean previewIsBodyPart = false;
    @Nullable
    private static String previewBodyPartId = null;
    @Nullable
    private static Vec3 previewBodyLocalOffset = null;
    private static Vec3 previewSurfaceNormal = UP_AXIS;

    private GiantessPointSelectController() {
    }

    public static boolean isSelecting() {
        return selecting;
    }

    @Nullable
    public static UUID getSelectingTargetUuid() {
        return selecting ? targetUuid : null;
    }

    public static int getSelectingDirectedAttackMode() {
        return selecting ? selectMode.getDirectedAttackMode() : GiantessDirectedAttackController.MODE_NONE;
    }

    public static boolean hasCustomAttackYaw() {
        return selecting && selectMode.isDirectedAttack() && hasCustomYaw;
    }

    public static float getCustomAttackYawDeg() {
        return customYawDeg;
    }

    /**
     * 进入选点模式（由主面板点击「走到 / 奔袭 / 重踏 / 连踩 / 掌拍」触发）。
     */
    public static void startSelection(UUID giantessUuid, SelectMode mode) {
        selecting = true;
        targetUuid = giantessUuid;
        selectMode = mode;
        requireLeftRelease = true;
        hasCustomYaw = false;
        customYawDeg = 0.0F;
        previewTarget = null;
        previewTargetEntity = null;
        previewIsBodyPart = false;
        previewBodyPartId = null;
        previewBodyLocalOffset = null;
        previewSurfaceNormal = UP_AXIS;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            float pitch = (mode == SelectMode.GOTO || mode == SelectMode.PLACE) ? 1.05F : 1.25F;
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.7F, pitch);
        }
    }

    public static void cancelSelection() {
        selecting = false;
        targetUuid = null;
        selectMode = SelectMode.GOTO;
        requireLeftRelease = false;
        hasCustomYaw = false;
        customYawDeg = 0.0F;
        previewTarget = null;
        previewTargetEntity = null;
        previewIsBodyPart = false;
        previewBodyPartId = null;
        previewBodyLocalOffset = null;
        previewSurfaceNormal = UP_AXIS;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        cancelSelection();
    }

    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (!selecting || !(event.getScreen() instanceof PauseScreen)) {
            return;
        }
        event.setCanceled(true);
        cancelSelection();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.6F, 0.75F);
        }
    }

    @SubscribeEvent
    public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        if (!selecting) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null) {
            return;
        }

        if (event.isAttack()) {
            event.setCanceled(true);
            event.setSwingHand(false);
            if (requireLeftRelease) {
                return;
            }
            if (previewTarget == null) {
                sampleSelectionTarget(mc);
            }
            if (previewTarget != null && targetUuid != null) {
                if (selectMode == SelectMode.PLACE) {
                    String partId = previewIsBodyPart && previewBodyPartId != null ? previewBodyPartId : "";
                    Vec3 localOff = previewIsBodyPart && previewBodyLocalOffset != null
                            ? previewBodyLocalOffset : Vec3.ZERO;
                    ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SPlaceCommandPacket(
                            targetUuid,
                            previewTarget.x,
                            previewTarget.y,
                            previewTarget.z,
                            previewIsBodyPart,
                            partId,
                            localOff.x,
                            localOff.y,
                            localOff.z
                    ));
                    mc.player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.65F, 1.08F);
                    cancelSelection();
                    return;
                }
                int entityId = (selectMode.isDirectedAttack() && previewTargetEntity != null && previewTargetEntity.isAlive())
                        ? previewTargetEntity.getId()
                        : -1;
                ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SPointCommandPacket(
                        targetUuid,
                        selectMode.getPacketMode(),
                        previewTarget.x,
                        previewTarget.y,
                        previewTarget.z,
                        entityId,
                        selectMode.isDirectedAttack() && hasCustomYaw,
                        customYawDeg
                ));
                mc.player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.65F,
                        selectMode == SelectMode.GOTO ? 1.0F : 1.2F);
                cancelSelection();
            }
            return;
        }

        if (event.isUseItem()) {
            event.setCanceled(true);
            event.setSwingHand(false);
            cancelSelection();
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.6F, 0.75F);
        }
    }

    /**
     * 定点踩踏/连踩/掌拍选点期间，使用鼠标滚轮旋转预览与实际落脚/掌拍方向（Shift 精细微调）。
     */
    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        if (!selecting) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null) {
            return;
        }
        double scrollDelta = event.getScrollDelta();
        if (Math.abs(scrollDelta) < 1.0E-4D) {
            return;
        }
        // 被抓起/捧持时在「放下选点」中滚动滚轮，可直接切换为「抛出瞄准」
        if (selectMode == SelectMode.PLACE && isPlayerBeingGrabbed(mc) && targetUuid != null) {
            event.setCanceled(true);
            UUID switchUuid = targetUuid;
            cancelSelection();
            ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SRadialCommandPacket(
                    switchUuid, ModNetwork.ACTION_PREPARE_THROW, 0.0F));
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.60F, 1.30F);
            return;
        }
        if (!selectMode.isDirectedAttack()) {
            return;
        }
        event.setCanceled(true);
        if (!hasCustomYaw) {
            GiantessDummyEntity bound = findClientGiantess(mc, targetUuid);
            Vec3 targetPos = previewTarget != null ? previewTarget : mc.player.position();
            customYawDeg = computeApproachYaw(bound, targetPos, mc.player.getYRot());
            hasCustomYaw = true;
        }
        float stepDeg = Screen.hasShiftDown() ? ROTATE_FINE_STEP_DEG : ROTATE_STEP_DEG;
        float deltaDeg = (scrollDelta > 0.0D ? 1.0F : -1.0F) * stepDeg;
        customYawDeg = Mth.wrapDegrees(customYawDeg + deltaDeg);
        mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.25F,
                scrollDelta > 0.0D ? 1.45F : 1.25F);
    }

    private static float computeApproachYaw(@Nullable GiantessDummyEntity giantess, Vec3 targetPos, float fallbackYaw) {
        if (giantess == null) {
            return fallbackYaw;
        }
        double dx = targetPos.x - giantess.getX();
        double dz = targetPos.z - giantess.getZ();
        if (dx * dx + dz * dz < 0.04D) {
            return giantess.yBodyRot;
        }
        return (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !selecting) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.screen != null) {
            cancelSelection();
            return;
        }
        if (requireLeftRelease && !mc.options.keyAttack.isDown()) {
            requireLeftRelease = false;
        }
        sampleSelectionTarget(mc);
    }

    private static void sampleSelectionTarget(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            previewTarget = null;
            previewTargetEntity = null;
            previewIsBodyPart = false;
            previewBodyPartId = null;
            previewBodyLocalOffset = null;
            previewSurfaceNormal = UP_AXIS;
            return;
        }
        if (selectMode == SelectMode.PLACE) {
            samplePlaceTarget(mc);
            return;
        }
        previewIsBodyPart = false;
        previewBodyPartId = null;
        previewBodyLocalOffset = null;
        previewSurfaceNormal = UP_AXIS;
        if (selectMode.isDirectedAttack()) {
            GiantessDummyEntity bound = findClientGiantess(mc, targetUuid);
            GiantessControllerItem.DirectedAimResult aim =
                    GiantessControllerItem.raycastDirectedTarget(mc.player, ATTACK_MAX_RANGE, bound);
            previewTargetEntity = aim.targetEntity();
            previewTarget = aim.targetEntity() != null ? aim.targetEntity().position() : aim.targetPos();
            return;
        }

        previewTargetEntity = null;
        double maxRange = selectMode == SelectMode.RUSH ? RUSH_MAX_RANGE : GOTO_MAX_RANGE;
        HitResult hit = mc.player.pick(maxRange, 1.0F, false);
        if (hit.getType() == HitResult.Type.BLOCK) {
            previewTarget = hit.getLocation();
            return;
        }
        Vec3 eye = mc.player.getEyePosition(1.0F);
        Vec3 airPt = eye.add(mc.player.getLookAngle().scale(SKY_FALLBACK_DIST));
        double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                mc.level, airPt.x, airPt.z, mc.player.getY(), 10.0F);
        previewTarget = new Vec3(airPt.x, groundY, airPt.z);
    }

    /**
     * 采样「放到」目标：同时检测世界方块与目标巨大娘自身 3D OBB 身体部位表面。
     */
    private static void samplePlaceTarget(Minecraft mc) {
        previewTargetEntity = null;
        previewIsBodyPart = false;
        previewBodyPartId = null;
        previewBodyLocalOffset = null;
        previewSurfaceNormal = UP_AXIS;

        GiantessDummyEntity bound = findClientGiantess(mc, targetUuid);
        float scale = bound != null ? bound.getGiantessScale() : 10.0F;
        double maxRange = Math.min(PLACE_MAX_RANGE, PLACE_BASE_RANGE + scale * 2.5D);
        Vec3 eye = mc.player.getEyePosition(1.0F);
        Vec3 look = mc.player.getLookAngle();
        Vec3 end = eye.add(look.scale(maxRange));

        // 1. 先求取世界实心方块最近命中
        double bestDistSq = maxRange * maxRange;
        Vec3 bestPos = null;
        Vec3 bestNormal = UP_AXIS;
        BlockHitResult blockHit = mc.level.clip(new ClipContext(
                eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        if (blockHit.getType() == HitResult.Type.BLOCK) {
            bestDistSq = eye.distanceToSqr(blockHit.getLocation());
            bestNormal = Vec3.atLowerCornerOf(blockHit.getDirection().getNormal());
            bestPos = blockHit.getLocation().add(bestNormal.scale(0.04D));
        }

        // 2. 检测是否指向该巨大娘自身的身体 OBB（复用 GiantessObbCollisionManager 射线检测）
        if (bound != null && bound.getObbRig().isInitialized()) {
            boolean holdingPlayer = bound.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    && bound.getGrabbedEntity() == mc.player;
            AABB rayBox = new AABB(eye, end).inflate(2.0D);
            boolean hitCandidate = GiantessObbCollisionManager.findClosestGiantessRayHit(
                    mc.level, mc.player, eye, end, rayBox,
                    entity -> entity == bound, 0.06D, false, bestDistSq) != null;

            GiantessObbCollisionManager.ObbRayHit obbHit = null;
            if (hitCandidate) {
                obbHit = findPlaceableBodyObbHit(bound, eye, end, bestDistSq, holdingPlayer, scale);
            }
            if (obbHit != null) {
                Vec3 normal = estimateObbHitNormal(obbHit.box(), obbHit.hitPos());
                previewIsBodyPart = true;
                previewBodyPartId = obbHit.box().partId;
                previewBodyLocalOffset = obbHit.box().worldToLocal(obbHit.hitPos());
                previewSurfaceNormal = normal;
                previewTarget = obbHit.hitPos().add(normal.scale(0.05D));
                return;
            }
        }

        if (bestPos != null) {
            previewTarget = bestPos;
            previewSurfaceNormal = bestNormal;
            return;
        }

        // 3. 未命中任何方块或身体时回退到前方地面
        double fallbackDist = Mth.clamp(24.0D + scale * 1.1D, 24.0D, 85.0D);
        Vec3 airPt = eye.add(look.scale(fallbackDist));
        double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                mc.level, airPt.x, airPt.z, mc.player.getY(), scale);
        previewTarget = new Vec3(airPt.x, groundY + 0.04D, airPt.z);
        previewSurfaceNormal = UP_AXIS;
    }

    @Nullable
    private static GiantessObbCollisionManager.ObbRayHit findPlaceableBodyObbHit(
            GiantessDummyEntity giantess,
            Vec3 start,
            Vec3 end,
            double maxDistSq,
            boolean skipCloseHoldingHands,
            float scale
    ) {
        double closeHandSkipDistSq = Math.pow(Math.max(1.8D, scale * 0.22D), 2.0D);
        Vec3 bestHit = null;
        OrientedBox bestBox = null;
        double bestDistSq = maxDistSq;

        for (OrientedBox box : giantess.getObbRig().getCurrentBoxes()) {
            Vec3 hit = box.clipRay(start, end, 0.06D);
            if (hit == null) {
                continue;
            }
            double distSq = start.distanceToSqr(hit);
            if (skipCloseHoldingHands && distSq <= closeHandSkipDistSq && isHoldingHandBox(box)) {
                continue;
            }
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestHit = hit;
                bestBox = box;
            }
        }
        return bestHit != null ? new GiantessObbCollisionManager.ObbRayHit(bestHit, bestBox, bestDistSq) : null;
    }

    private static boolean isHoldingHandBox(OrientedBox box) {
        return box.region == OrientedBox.BodyRegion.ARM
                || box.partId.equals("arm_l_low")
                || box.partId.equals("arm_r_low")
                || box.partId.equals(GiantessObbRig.CUPPED_PALM_PLATFORM_ID);
    }

    private static Vec3 estimateObbHitNormal(OrientedBox box, Vec3 hitPos) {
        Vec3 local = box.worldToLocal(hitPos);
        double dx = Math.abs(Math.abs(local.x) - box.hx);
        double dy = Math.abs(Math.abs(local.y) - box.hy);
        double dz = Math.abs(Math.abs(local.z) - box.hz);
        if (dx <= dy && dx <= dz) {
            return box.axisX.scale(local.x >= 0.0D ? 1.0D : -1.0D).normalize();
        }
        if (dy <= dz) {
            return box.axisY.scale(local.y >= 0.0D ? 1.0D : -1.0D).normalize();
        }
        return box.axisZ.scale(local.z >= 0.0D ? 1.0D : -1.0D).normalize();
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES
                || !selecting
                || selectMode.isDirectedAttack()
                || previewTarget == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }

        Vec3 cam = event.getCamera().getPosition();
        float time = mc.player.tickCount + event.getPartialTick();
        float pulse = 0.90F + 0.10F * Mth.sin(time * 0.24F);
        Vec3 target = currentTargetOrPreview();

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = buffers.getBuffer(RenderType.debugQuads());

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat4 = poseStack.last().pose();

        if (selectMode == SelectMode.PLACE) {
            // 「放到」极简纯白标记：纯白圆环 + 圆环正中心细小垂直纯白光柱
            drawMinimalWhiteMarker(consumer, mat4, cam, target, previewSurfaceNormal);
            poseStack.popPose();
            buffers.endBatch(RenderType.debugQuads());
            return;
        }

        boolean rushMode = selectMode == SelectMode.RUSH;
        float r = rushMode ? 1.00F : 0.22F;
        float g = rushMode ? 0.62F : 0.82F;
        float b = rushMode ? 0.14F : 1.00F;
        float hiR = rushMode ? 1.00F : 0.80F;
        float hiG = rushMode ? 0.92F : 0.98F;
        float hiB = rushMode ? 0.68F : 1.00F;

        double camDist = cam.distanceTo(target);
        double radiusScale = Mth.clamp(camDist / 28.0D, 1.0D, 2.8D);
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

        poseStack.popPose();
        buffers.endBatch(RenderType.debugQuads());
    }

    private static Vec3 currentTargetOrPreview() {
        return previewTarget != null ? previewTarget : Vec3.ZERO;
    }

    /**
     * 统一极简纯白落点标记（供「放到」与「丢到」落点共同复用）：
     * 纯白圆环 + 圆环正中心一根细小纯白垂直光柱（贴合身体侧壁时沿表面法线法向立起）。
     */
    public static void drawMinimalWhiteMarker(VertexConsumer consumer, Matrix4f mat4,
                                              Vec3 cam, Vec3 pos, @Nullable Vec3 surfaceNormal) {
        Vec3 normal = (surfaceNormal != null && surfaceNormal.lengthSqr() > 1.0E-5D)
                ? surfaceNormal.normalize() : UP_AXIS;
        double camDist = cam.distanceTo(pos);
        double radiusScale = Mth.clamp(camDist / 28.0D, 0.90D, 2.50D);
        double thickScale = Mth.clamp(camDist / 22.0D, 0.85D, 3.00D);
        double lift = 0.04D + Math.min(0.22D, camDist * 0.0025D);
        Vec3 center = pos.add(normal.scale(lift));

        double ringRadius = 0.95D * radiusScale;
        double ringThickness = 0.085D * thickScale;
        double pillarHeight = 2.45D * Math.max(1.0D, radiusScale * 0.95D);
        double pillarHalfWidth = 0.042D * thickScale;

        // 构建圆环所在平面正交基 (tangent, bitangent)
        Vec3 ref = Math.abs(normal.y) < 0.92D ? UP_AXIS : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 tangent = normal.cross(ref).normalize();
        Vec3 bitangent = normal.cross(tangent).normalize();

        double innerR = Math.max(0.05D, ringRadius - ringThickness * 0.5D);
        double outerR = ringRadius + ringThickness * 0.5D;
        int segments = 48;
        for (int i = 0; i < segments; i++) {
            double ang0 = (Mth.TWO_PI * i) / segments;
            double ang1 = (Mth.TWO_PI * (i + 1)) / segments;
            double c0 = Math.cos(ang0);
            double s0 = Math.sin(ang0);
            double c1 = Math.cos(ang1);
            double s1 = Math.sin(ang1);

            Vec3 d0 = tangent.scale(c0).add(bitangent.scale(s0));
            Vec3 d1 = tangent.scale(c1).add(bitangent.scale(s1));

            Vec3 p0 = center.add(d0.scale(innerR));
            Vec3 p1 = center.add(d0.scale(outerR));
            Vec3 p2 = center.add(d1.scale(outerR));
            Vec3 p3 = center.add(d1.scale(innerR));

            consumer.vertex(mat4, (float) p0.x, (float) p0.y, (float) p0.z).color(1.0F, 1.0F, 1.0F, 0.92F).endVertex();
            consumer.vertex(mat4, (float) p1.x, (float) p1.y, (float) p1.z).color(1.0F, 1.0F, 1.0F, 0.92F).endVertex();
            consumer.vertex(mat4, (float) p2.x, (float) p2.y, (float) p2.z).color(1.0F, 1.0F, 1.0F, 0.92F).endVertex();
            consumer.vertex(mat4, (float) p3.x, (float) p3.y, (float) p3.z).color(1.0F, 1.0F, 1.0F, 0.92F).endVertex();
        }

        // 中心细小纯白垂直光柱（十字双面，底部纯白高亮，顶部柔隐）
        Vec3 top = center.add(normal.scale(pillarHeight));
        emitPillarBlade(consumer, mat4, center, top, tangent.scale(pillarHalfWidth));
        emitPillarBlade(consumer, mat4, center, top, bitangent.scale(pillarHalfWidth));
    }

    private static void emitPillarBlade(VertexConsumer consumer, Matrix4f mat4,
                                        Vec3 base, Vec3 top, Vec3 sideOffset) {
        Vec3 b0 = base.subtract(sideOffset);
        Vec3 b1 = base.add(sideOffset);
        Vec3 t1 = top.add(sideOffset);
        Vec3 t0 = top.subtract(sideOffset);

        consumer.vertex(mat4, (float) b0.x, (float) b0.y, (float) b0.z).color(1.0F, 1.0F, 1.0F, 0.92F).endVertex();
        consumer.vertex(mat4, (float) b1.x, (float) b1.y, (float) b1.z).color(1.0F, 1.0F, 1.0F, 0.92F).endVertex();
        consumer.vertex(mat4, (float) t1.x, (float) t1.y, (float) t1.z).color(1.0F, 1.0F, 1.0F, 0.0F).endVertex();
        consumer.vertex(mat4, (float) t0.x, (float) t0.y, (float) t0.z).color(1.0F, 1.0F, 1.0F, 0.0F).endVertex();
    }

    /**
     * 在右侧绘制选点提示或手持控制板快捷操作提示（与掌心/攀爬 HUD 互斥，不提示右键打开面板）。
     */
    @SubscribeEvent
    public static void onRenderHudOverlay(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null || mc.options.hideGui) {
            return;
        }
        if (GiantessHoldAimController.isInAimMode()) {
            return;
        }
        // 已被捧持期间，只要处于选点模式（放到/走到/奔袭/重踏/连踩/掌拍）就展示对应提示卡，其余时间让位给双手捧持 HUD
        if (isPlayerBeingGrabbed(mc) && !selecting) {
            return;
        }

        Component attackKey = SilverKeyIcons.keyCapForMapping(mc.options.keyAttack);
        Component useKey = SilverKeyIcons.keyCapForMapping(mc.options.keyUse);
        Component shiftKey = SilverKeyIcons.keyCapForMapping(mc.options.keyShift);

        int screenW = event.getWindow().getGuiScaledWidth();
        int screenH = event.getWindow().getGuiScaledHeight();

        // 1. 正在为「放到 / 走到 / 奔袭 / 重踏 / 连踩 / 掌拍」选择地点或目标
        if (selecting) {
            String title;
            int accent;
            String confirmText;
            switch (selectMode) {
                case PLACE -> {
                    title = I18n.get("gtsandbox.hud.select.place_title");
                    accent = 0xFFFFFFFF;
                    confirmText = I18n.get("gtsandbox.hud.select.place_confirm");
                }
                case RUSH -> {
                    title = I18n.get("gtsandbox.hud.select.rush_title");
                    accent = 0xFFFFAA33;
                    confirmText = I18n.get("gtsandbox.hud.select.rush_confirm");
                }
                case STOMP -> {
                    title = I18n.get("gtsandbox.hud.select.stomp_title");
                    accent = 0xFFFF4252;
                    confirmText = I18n.get("gtsandbox.hud.select.stomp_confirm");
                }
                case CRUSH -> {
                    title = I18n.get("gtsandbox.hud.select.crush_title");
                    accent = 0xFFFF7B24;
                    confirmText = I18n.get("gtsandbox.hud.select.crush_confirm");
                }
                case PALM_SLAM -> {
                    title = I18n.get("gtsandbox.hud.select.palm_title");
                    accent = 0xFFE84DFF;
                    confirmText = I18n.get("gtsandbox.hud.select.palm_confirm");
                }
                default -> {
                    title = I18n.get("gtsandbox.hud.select.goto_title");
                    accent = 0xFF38D4FF;
                    confirmText = I18n.get("gtsandbox.hud.select.goto_confirm");
                }
            }

            List<KeyHintRow> rows = new ArrayList<>();
            if (selectMode == SelectMode.PLACE && previewIsBodyPart) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.translatable("gtsandbox.hud.select.target", ChatFormatting.WHITE),
                        SilverKeyIcons.translatable("gtsandbox.hud.select.body_part", ChatFormatting.WHITE)));
            } else if (selectMode.isDirectedAttack() && previewTargetEntity != null && previewTargetEntity.isAlive()) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.translatable("gtsandbox.hud.select.locked", ChatFormatting.RED),
                        SilverKeyIcons.text(previewTargetEntity.getDisplayName().getString(), ChatFormatting.WHITE)));
            }
            rows.add(new KeyHintRow(
                    attackKey,
                    SilverKeyIcons.text(confirmText, ChatFormatting.WHITE)));
            if (selectMode.isDirectedAttack()) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.mouseScroll(),
                        SilverKeyIcons.translatable("gtsandbox.hud.select.rotate", ChatFormatting.WHITE)));
            } else if (selectMode == SelectMode.PLACE && isPlayerBeingGrabbed(mc)) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.mouseScroll(),
                        SilverKeyIcons.translatable("gtsandbox.hud.select.switch_throw", ChatFormatting.WHITE)));
            }
            rows.add(new KeyHintRow(
                    SilverKeyIcons.pair(useKey, SilverKeyIcons.icon(SilverKeyIcons.KEY_ESC, ChatFormatting.WHITE)),
                    SilverKeyIcons.translatable("gtsandbox.hud.select.cancel", ChatFormatting.GRAY)));
            KeyHintHudCard.render(event.getGuiGraphics(), screenW, screenH, title, accent, rows, false, 0.0F);
            return;
        }

        // 2. 正在攀爬或贴近可攀爬表面时让位给攀爬提示卡
        if (BodyClimbStateRegistry.isClimbing(mc.player) || GiantessBodyClimbManager.isShowingHud()) {
            return;
        }

        // 3. 手持控制板且存在快捷操作时，仅展示按键与快捷操作（不提示右键打开面板）
        ItemStack controller = findHeldController(mc.player);
        if (controller.isEmpty()) {
            return;
        }
        GiantessControllerItem item = (GiantessControllerItem) controller.getItem();
        int quickMode = GiantessControllerItem.getQuickMode(controller);
        if (!item.isQuickModeAllowed(quickMode)) {
            return;
        }

        String actionName = getCompactQuickActionName(quickMode);
        int accent = getQuickModeAccentColor(quickMode);
        List<KeyHintRow> rows = List.of(
                new KeyHintRow(
                        SilverKeyIcons.combo(shiftKey, useKey),
                        SilverKeyIcons.text(actionName, ChatFormatting.WHITE))
        );
        KeyHintHudCard.render(event.getGuiGraphics(), screenW, screenH,
                I18n.get("gtsandbox.hud.quick.title"), accent, rows, false, 0.0F);
    }

    private static String getCompactQuickActionName(int mode) {
        return I18n.get(GiantessControllerItem.getCompactQuickModeTranslationKey(mode));
    }

    private static int getQuickModeAccentColor(int mode) {
        return switch (Math.floorMod(mode, GiantessControllerItem.MODE_COUNT)) {
            case GiantessControllerItem.MODE_RUSH -> 0xFFFFAA33;
            case GiantessControllerItem.MODE_FOLLOW -> 0xFF45E6A8;
            case GiantessControllerItem.MODE_GRAB, GiantessControllerItem.MODE_SHOULDER -> 0xFFD08CFF;
            case GiantessControllerItem.MODE_CLIMB -> 0xFFFFC14D;
            case GiantessControllerItem.MODE_STOMP -> 0xFFFF4252;
            case GiantessControllerItem.MODE_CRUSH -> 0xFFFF7B24;
            case GiantessControllerItem.MODE_PALM_SLAM -> 0xFFE84DFF;
            default -> 0xFF38D4FF;
        };
    }

    @Nullable
    private static GiantessDummyEntity findClientGiantess(Minecraft mc, @Nullable UUID uuid) {
        if (mc.level == null || uuid == null) {
            return null;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess && giantess.isAlive()
                    && uuid.equals(giantess.getUUID())) {
                return giantess;
            }
        }
        return null;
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

    private static boolean isPlayerBeingGrabbed(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return false;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess && giantess.isAlive()
                    && giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    && giantess.getGrabbedEntity() == mc.player) {
                return true;
            }
        }
        return false;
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
