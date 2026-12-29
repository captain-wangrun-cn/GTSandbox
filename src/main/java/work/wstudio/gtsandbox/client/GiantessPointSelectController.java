package work.wstudio.gtsandbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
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
        PALM_SLAM(ModNetwork.C2SPointCommandPacket.MODE_PALM_SLAM, GiantessDirectedAttackController.MODE_PALM_SLAM);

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
    private static final double SKY_FALLBACK_DIST = 80.0D;

    private static boolean selecting = false;
    @Nullable
    private static UUID targetUuid = null;
    private static SelectMode selectMode = SelectMode.GOTO;
    private static boolean requireLeftRelease = false;
    @Nullable
    private static Vec3 previewTarget = null;
    @Nullable
    private static Entity previewTargetEntity = null;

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

    /**
     * 进入选点模式（由主面板点击「走到 / 奔袭 / 重踏 / 连踩 / 掌拍」触发）。
     */
    public static void startSelection(UUID giantessUuid, SelectMode mode) {
        selecting = true;
        targetUuid = giantessUuid;
        selectMode = mode;
        requireLeftRelease = true;
        previewTarget = null;
        previewTargetEntity = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            float pitch = mode == SelectMode.GOTO ? 1.05F : 1.25F;
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.7F, pitch);
        }
    }

    public static void cancelSelection() {
        selecting = false;
        targetUuid = null;
        selectMode = SelectMode.GOTO;
        requireLeftRelease = false;
        previewTarget = null;
        previewTargetEntity = null;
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
                int entityId = (selectMode.isDirectedAttack() && previewTargetEntity != null && previewTargetEntity.isAlive())
                        ? previewTargetEntity.getId()
                        : -1;
                ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SPointCommandPacket(
                        targetUuid,
                        selectMode.getPacketMode(),
                        previewTarget.x,
                        previewTarget.y,
                        previewTarget.z,
                        entityId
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
            return;
        }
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
        Vec3 target = previewTarget;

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

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = buffers.getBuffer(RenderType.debugQuads());

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat4 = poseStack.last().pose();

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
        if (GiantessHoldAimController.isInAimMode() || isPlayerBeingGrabbed(mc)) {
            return;
        }

        Component attackKey = SilverKeyIcons.keyCapForMapping(mc.options.keyAttack);
        Component useKey = SilverKeyIcons.keyCapForMapping(mc.options.keyUse);
        Component shiftKey = SilverKeyIcons.keyCapForMapping(mc.options.keyShift);

        int screenW = event.getWindow().getGuiScaledWidth();
        int screenH = event.getWindow().getGuiScaledHeight();

        // 1. 正在为「走到 / 奔袭 / 重踏 / 连踩 / 掌拍」选择地点或目标
        if (selecting) {
            String title;
            int accent;
            String confirmText;
            switch (selectMode) {
                case RUSH -> {
                    title = "§6● 选择地点 · 奔袭";
                    accent = 0xFFFFAA33;
                    confirmText = "确认奔袭地点";
                }
                case STOMP -> {
                    title = "§c● 选择目标 · 重踏";
                    accent = 0xFFFF4252;
                    confirmText = "确认重踏目标";
                }
                case CRUSH -> {
                    title = "§6● 选择目标 · 连踩";
                    accent = 0xFFFF7B24;
                    confirmText = "确认连踩目标";
                }
                case PALM_SLAM -> {
                    title = "§d● 选择目标 · 掌拍";
                    accent = 0xFFE84DFF;
                    confirmText = "确认掌拍目标";
                }
                default -> {
                    title = "§b● 选择地点 · 走到";
                    accent = 0xFF38D4FF;
                    confirmText = "确认前往地点";
                }
            }

            List<KeyHintRow> rows = new ArrayList<>();
            if (selectMode.isDirectedAttack() && previewTargetEntity != null && previewTargetEntity.isAlive()) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.text("锁定", ChatFormatting.RED),
                        SilverKeyIcons.text(previewTargetEntity.getDisplayName().getString(), ChatFormatting.WHITE)));
            }
            rows.add(new KeyHintRow(
                    attackKey,
                    SilverKeyIcons.text(confirmText, ChatFormatting.WHITE)));
            rows.add(new KeyHintRow(
                    SilverKeyIcons.pair(useKey, SilverKeyIcons.icon(SilverKeyIcons.KEY_ESC, ChatFormatting.WHITE)),
                    SilverKeyIcons.text("取消选择", ChatFormatting.GRAY)));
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
                "§b● 快捷操作", accent, rows, false, 0.0F);
    }

    private static String getCompactQuickActionName(int mode) {
        return switch (Math.floorMod(mode, GiantessControllerItem.MODE_COUNT)) {
            case GiantessControllerItem.MODE_GOTO -> "指哪走哪 (Goto)";
            case GiantessControllerItem.MODE_RUSH -> "大步奔袭 (Rush)";
            case GiantessControllerItem.MODE_FOLLOW -> "开关跟随";
            case GiantessControllerItem.MODE_GRAB -> "抓取 / 放下";
            case GiantessControllerItem.MODE_SHOULDER -> "放到肩上";
            case GiantessControllerItem.MODE_CLIMB -> "双手攀爬";
            case GiantessControllerItem.MODE_TP_LOOK -> "传送到准星";
            case GiantessControllerItem.MODE_STOMP -> "定点重踏";
            case GiantessControllerItem.MODE_CRUSH -> "连续踩扁";
            case GiantessControllerItem.MODE_PALM_SLAM -> "俯身掌拍";
            default -> "指哪走哪 (Goto)";
        };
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
