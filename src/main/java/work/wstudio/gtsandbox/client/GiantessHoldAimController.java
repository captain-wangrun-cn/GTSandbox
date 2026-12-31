package work.wstudio.gtsandbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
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
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.gui.GiantessRadialMenuScreen;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard.KeyHintRow;
import work.wstudio.gtsandbox.client.gui.SilverKeyIcons;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.GiantessPhysicsEvents;

import java.util.ArrayList;
import java.util.List;

/**
 * 玩家被巨娘捧持 / 待抛瞄准时的客户端交互控制器：
 * <ul>
 *     <li><b>双手捧持态（{@code GRAB_HOLDING}）</b>：双击右键呼出白色极简互动轮盘（可直接选择「放到」地面/身体或「丢到」），
 *         Shift 随时轻盈跳下；</li>
 *     <li><b>右手待抛瞄准态（{@code GRAB_THROW_AIM}）</b>：自动进入方向式抛投瞄准模式——
 *         准星控制抛掷方向，滚轮调节抛掷力度（50%~200%），渲染 3D 立体有体积的纯白抛物线光束与极简白色落点标记；
 *         左键确认抛出，右键 / Esc 取消并轻柔放下。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessHoldAimController {

    private static final long DOUBLE_CLICK_WINDOW_MS = 520L;   // 双击右键呼出轮盘时间窗
    private static final long DOUBLE_SHIFT_WINDOW_MS = 450L;   // 双击 Shift 轻盈跳下时间窗
    private static final float MIN_POWER_MULTIPLIER = 0.50F;     // 最小抛掷力度 50%
    private static final float MAX_POWER_MULTIPLIER = 2.00F;     // 最大抛掷力度 200%
    private static final float POWER_STEP = 0.05F;               // 滚轮单格调节步长
    private static final int MAX_TRAJECTORY_STEPS = 420;         // 抛物线最大模拟 tick 数（覆盖 100x~500x 满力跨山超远抛射）
    private static final int ACCENT_WHITE = 0xFFFFFFFF;          // 极简纯白 HUD 强调色
    private static final Vec3 UP_AXIS = new Vec3(0.0D, 1.0D, 0.0D);

    private static boolean aimMode = false;
    private static boolean requireLeftRelease = false;
    private static float throwPowerMultiplier = 1.00F;
    private static long lastRightClickMs = 0L;
    private static boolean awaitingUseRelease = false;
    private static boolean prevShiftDown = false;
    private static long lastShiftTapMs = 0L;

    private GiantessHoldAimController() {
    }

    /**
     * 是否正处于方向式抛投瞄准模式（保留公共静态方法供近距沟通与手掌半透明渲染调用）。
     */
    public static boolean isInAimMode() {
        return aimMode;
    }

    private static void resetState() {
        aimMode = false;
        requireLeftRelease = false;
        throwPowerMultiplier = 1.00F;
        lastRightClickMs = 0L;
        lastShiftTapMs = 0L;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        resetState();
        awaitingUseRelease = false;
        prevShiftDown = false;
        GiantessPhysicsEvents.clearAllClientStates();
    }

    @SubscribeEvent
    public static void onMouseButton(InputEvent.MouseButton.Post event) {
        if (event.getAction() != GLFW.GLFW_RELEASE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.keyUse.matchesMouse(event.getButton())) {
            awaitingUseRelease = false;
        }
    }

    @SubscribeEvent
    public static void onKeyInput(InputEvent.Key event) {
        if (event.getAction() != GLFW.GLFW_RELEASE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.keyUse.matches(event.getKey(), event.getScanCode())) {
            awaitingUseRelease = false;
        }
    }

    @Nullable
    private static GiantessDummyEntity findGrabbingGiantess(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return null;
        }
        Player player = mc.player;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess && giantess.isAlive()
                    && giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    && giantess.getGrabbedEntity() == player) {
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

    private static boolean isHoldingController(Player player) {
        return !findHeldController(player).isEmpty();
    }

    @SubscribeEvent
    public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null) {
            return;
        }
        // 「放到」选点模式激活时让位给 GiantessPointSelectController 处理左/右键
        if (GiantessPointSelectController.isSelecting()) {
            return;
        }

        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        if (grabber == null) {
            return;
        }
        int grabState = grabber.getGrabState();

        // 1. 右手待抛瞄准态：左键确认抛出，右键取消放下
        if (grabState == GiantessDummyEntity.GRAB_THROW_AIM && aimMode) {
            if (event.isAttack()) {
                event.setCanceled(true);
                event.setSwingHand(false);
                if (requireLeftRelease) {
                    return;
                }
                Vec3 lookDir = mc.player.getLookAngle();
                ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SThrowDirectionPacket(
                        grabber.getId(),
                        false,
                        lookDir.x,
                        lookDir.y,
                        lookDir.z,
                        throwPowerMultiplier
                ));
                mc.player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.72F, 1.15F);
                resetState();
                return;
            }
            if (event.isUseItem()) {
                event.setCanceled(true);
                event.setSwingHand(false);
                cancelThrowAimOnServer(mc, grabber);
                return;
            }
            return;
        }

        // 2. 抓起/捧持态：未手持控制器时，双击右键呼出白色极简互动轮盘（严格要求两次独立按压，防止长按误触发）
        if (grabState == GiantessDummyEntity.GRAB_HOLDING
                && event.isUseItem()
                && event.getHand() == InteractionHand.MAIN_HAND
                && !isHoldingController(mc.player)) {
            if (awaitingUseRelease) {
                return;
            }
            awaitingUseRelease = true;
            long now = System.currentTimeMillis();
            if (now - lastRightClickMs <= DOUBLE_CLICK_WINDOW_MS) {
                lastRightClickMs = 0L;
                event.setCanceled(true);
                event.setSwingHand(false);
                mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.65F, 1.30F);
                mc.setScreen(new GiantessRadialMenuScreen(grabber.getUUID()));
            } else {
                lastRightClickMs = now;
            }
        }
    }

    /**
     * 方向抛投瞄准模式下按 Esc 优先取消瞄准并轻柔放下，不弹出暂停菜单。
     */
    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (!aimMode || !(event.getScreen() instanceof PauseScreen)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        event.setCanceled(true);
        if (grabber != null && grabber.getGrabState() == GiantessDummyEntity.GRAB_THROW_AIM) {
            cancelThrowAimOnServer(mc, grabber);
        } else {
            resetState();
        }
    }

    /**
     * 方向抛投瞄准模式下通过鼠标滚轮微调抛掷力度（50% ~ 200%）。
     */
    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        if (!aimMode) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) {
            return;
        }
        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        if (grabber == null || grabber.getGrabState() != GiantessDummyEntity.GRAB_THROW_AIM) {
            resetState();
            return;
        }
        double delta = event.getScrollDelta();
        if (Math.abs(delta) > 1.0E-4D) {
            event.setCanceled(true);
            float next = throwPowerMultiplier + (delta > 0.0D ? POWER_STEP : -POWER_STEP);
            throwPowerMultiplier = Mth.clamp(Math.round(next * 20.0F) / 20.0F,
                    MIN_POWER_MULTIPLIER, MAX_POWER_MULTIPLIER);
            float pitch = Mth.lerp(
                    (throwPowerMultiplier - MIN_POWER_MULTIPLIER) / (MAX_POWER_MULTIPLIER - MIN_POWER_MULTIPLIER),
                    0.82F, 1.48F
            );
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.45F, pitch);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }
        if (awaitingUseRelease && !mc.options.keyUse.isDown()) {
            awaitingUseRelease = false;
        }
        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        // 双击 Shift 轻盈跳下（覆盖双手捧持、单手抓起与待抛瞄准态）
        boolean shiftDown = mc.options.keyShift.isDown();
        if (grabber != null
                && (grabber.getGrabState() == GiantessDummyEntity.GRAB_HOLDING
                || grabber.getGrabState() == GiantessDummyEntity.GRAB_THROW_AIM)
                && mc.screen == null) {
            if (shiftDown && !prevShiftDown) {
                long now = System.currentTimeMillis();
                if (now - lastShiftTapMs <= DOUBLE_SHIFT_WINDOW_MS) {
                    lastShiftTapMs = 0L;
                    ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SRadialCommandPacket(
                            grabber.getUUID(), ModNetwork.ACTION_HOP_DOWN, 0.0F));
                    mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.55F, 0.92F);
                } else {
                    lastShiftTapMs = now;
                }
            }
            prevShiftDown = shiftDown;
        } else {
            prevShiftDown = shiftDown;
            lastShiftTapMs = 0L;
        }

        boolean shouldAim = grabber != null
                && grabber.getGrabState() == GiantessDummyEntity.GRAB_THROW_AIM
                && mc.screen == null
                && !GiantessPointSelectController.isSelecting();

        if (shouldAim) {
            if (!aimMode) {
                aimMode = true;
                throwPowerMultiplier = 1.00F;
                requireLeftRelease = mc.options.keyAttack.isDown();
                mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.65F, 1.25F);
            } else if (requireLeftRelease && !mc.options.keyAttack.isDown()) {
                requireLeftRelease = false;
            }
        } else if (aimMode) {
            resetState();
        }
    }

    private static void cancelThrowAimOnServer(Minecraft mc, GiantessDummyEntity grabber) {
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SThrowDirectionPacket(
                grabber.getId(), true, 0.0D, 0.0D, 0.0D, 1.0F
        ));
        if (mc.player != null) {
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.60F, 0.78F);
        }
        resetState();
    }

    /**
     * 方向抛投瞄准模式下隐藏原版准星，保持中央抛物线光束视野纯净。
     */
    @SubscribeEvent
    public static void onRenderCrosshair(RenderGuiOverlayEvent.Pre event) {
        if (event.getOverlay() != VanillaGuiOverlay.CROSSHAIR.type() || !aimMode) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.screen == null) {
            event.setCanceled(true);
        }
    }

    /**
     * 捧持 / 待抛瞄准 / 互动过程右侧按键提示 HUD 卡片。
     */
    @SubscribeEvent
    public static void onRenderKeyHintOverlay(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null || mc.options.hideGui) {
            return;
        }
        // 「放到」选点激活时交由 GiantessPointSelectController 渲染选点提示
        if (GiantessPointSelectController.isSelecting()) {
            return;
        }
        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        if (grabber == null) {
            return;
        }

        int grabState = grabber.getGrabState();
        List<KeyHintRow> rows = new ArrayList<>();
        String title;

        Component attackKey = SilverKeyIcons.keyCapForMapping(mc.options.keyAttack);
        Component useKey = SilverKeyIcons.keyCapForMapping(mc.options.keyUse);
        Component shiftKey = SilverKeyIcons.keyCapForMapping(mc.options.keyShift);

        if (grabState == GiantessDummyEntity.GRAB_THROW_AIM && aimMode) {
            title = I18n.get("gtsandbox.hud.hold.throw_title");
            rows.add(new KeyHintRow(
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.power", ChatFormatting.WHITE),
                    SilverKeyIcons.text(String.format("%.0f%%", throwPowerMultiplier * 100.0F), ChatFormatting.WHITE)));
            rows.add(new KeyHintRow(
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.crosshair", ChatFormatting.GRAY),
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.aim_dir", ChatFormatting.WHITE)));
            rows.add(new KeyHintRow(
                    SilverKeyIcons.mouseScroll(),
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.adjust_power", ChatFormatting.WHITE)));
            rows.add(new KeyHintRow(
                    attackKey,
                    SilverKeyIcons.translatable(
                            requireLeftRelease
                                    ? "gtsandbox.hud.hold.release_then_throw"
                                    : "gtsandbox.hud.hold.confirm_throw",
                            ChatFormatting.WHITE)));
            rows.add(new KeyHintRow(
                    SilverKeyIcons.pair(useKey, SilverKeyIcons.icon(SilverKeyIcons.KEY_ESC, ChatFormatting.WHITE)),
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.cancel_put_down", ChatFormatting.GRAY)));
            rows.add(new KeyHintRow(
                    SilverKeyIcons.doubleTap(shiftKey),
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.jump_down", ChatFormatting.WHITE)));
        } else if (grabState == GiantessDummyEntity.GRAB_HOLDING) {
            boolean singleHand = grabber.isGrabSingleHand();
            title = I18n.get(singleHand
                    ? "gtsandbox.hud.hold.holding_single_title"
                    : "gtsandbox.hud.hold.holding_title");
            if (!singleHand && grabber.isHoldingPlayerFreeWalkPlatform(mc.player)) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.translatable("gtsandbox.hud.hold.palm_walk_label", ChatFormatting.GRAY),
                        SilverKeyIcons.translatable("gtsandbox.hud.hold.palm_walk", ChatFormatting.WHITE)));
            }
            if (!isHoldingController(mc.player)) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.doubleTap(useKey),
                        SilverKeyIcons.translatable("gtsandbox.hud.hold.open_radial", ChatFormatting.WHITE)));
            }
            rows.add(new KeyHintRow(
                    SilverKeyIcons.doubleTap(shiftKey),
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.jump_down", ChatFormatting.WHITE)));
            ItemStack heldController = findHeldController(mc.player);
            if (!heldController.isEmpty()) {
                GiantessControllerItem controllerItem = (GiantessControllerItem) heldController.getItem();
                int quickMode = GiantessControllerItem.getQuickMode(heldController);
                if (controllerItem.isQuickModeAllowed(quickMode)) {
                    String actionName = I18n.get(
                            GiantessControllerItem.getCompactQuickModeTranslationKey(quickMode));
                    rows.add(new KeyHintRow(
                            SilverKeyIcons.combo(shiftKey, useKey),
                            SilverKeyIcons.text(actionName, ChatFormatting.WHITE)));
                }
            }
        } else {
            title = switch (grabState) {
                case GiantessDummyEntity.GRAB_REACHING -> I18n.get("gtsandbox.hud.hold.state_reaching");
                case GiantessDummyEntity.GRAB_WALK_AND_PLACE -> I18n.get("gtsandbox.hud.hold.state_walk_place");
                case GiantessDummyEntity.GRAB_PLACING -> I18n.get("gtsandbox.hud.hold.state_placing");
                case GiantessDummyEntity.GRAB_PLACING_SHOULDER -> I18n.get("gtsandbox.hud.hold.state_placing_part");
                case GiantessDummyEntity.GRAB_WINDUP_THROW -> I18n.get("gtsandbox.hud.hold.state_windup");
                default -> I18n.get("gtsandbox.hud.hold.state_interacting");
            };
            rows.add(new KeyHintRow(
                    SilverKeyIcons.translatable("gtsandbox.hud.hold.tip_label", ChatFormatting.GRAY),
                    SilverKeyIcons.translatable(
                            grabState == GiantessDummyEntity.GRAB_WINDUP_THROW
                                    ? "gtsandbox.hud.hold.tip_launch"
                                    : "gtsandbox.hud.hold.tip_wait",
                            ChatFormatting.WHITE)));
        }

        KeyHintHudCard.render(
                event.getGuiGraphics(),
                event.getWindow().getGuiScaledWidth(),
                event.getWindow().getGuiScaledHeight(),
                title,
                ACCENT_WHITE,
                rows,
                false,
                0.0F
        );
    }

    /**
     * 渲染方向式抛投的 3D 立体有体积纯白抛物线光束与极简白色落点标记。
     */
    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES || !aimMode) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || GiantessPointSelectController.isSelecting()) {
            return;
        }
        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        if (grabber == null || grabber.getGrabState() != GiantessDummyEntity.GRAB_THROW_AIM) {
            return;
        }

        float partialTick = event.getPartialTick();
        Vec3 cam = event.getCamera().getPosition();
        Vec3 lookDir = mc.player.getViewVector(partialTick);
        Vec3 launchVel = GiantessDummyEntity.computeDirectionalThrowVelocity(
                lookDir, grabber.getGiantessScale(), throwPowerMultiplier);
        GiantessPhysicsEvents.BallisticProfile profile = GiantessPhysicsEvents.computeBallisticProfile(
                grabber.getGiantessScale(), throwPowerMultiplier);
        Vec3 launchDir = launchVel.lengthSqr() > 1.0E-5D ? launchVel.normalize() : lookDir;

        // 起点与服务端实际出手位置 100% 同源，前几段淡入避免遮挡第一人称视野
        Vec3 holdBase = grabber.getRightPalmHoldAnchorWorld();
        if (holdBase.lengthSqr() <= 0.01D) {
            holdBase = mc.player.getPosition(partialTick);
        }
        Vec3 launchStart = holdBase.add(GiantessDummyEntity.computeThrowLaunchOffset(
                launchDir, grabber.getGiantessScale()));

        // 与实飞 100% 共用 BallisticProfile 前向模拟，并按 stride 抽样保持长距离高帧率顺滑渲染
        List<Vec3> rawPoints = new ArrayList<>(MAX_TRAJECTORY_STEPS + 1);
        rawPoints.add(launchStart);
        Vec3 simPos = launchStart;
        Vec3 simVel = launchVel;
        boolean hitBlock = false;
        Vec3 landingPos = null;
        Vec3 landingNormal = UP_AXIS;

        for (int step = 0; step < MAX_TRAJECTORY_STEPS; step++) {
            Vec3 nextPos = simPos.add(simVel);
            simVel = profile.stepVelocity(simVel, step);

            if (step >= 2) {
                BlockHitResult arcHit = mc.level.clip(new ClipContext(
                        simPos, nextPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
                if (arcHit.getType() == HitResult.Type.BLOCK) {
                    Vec3 hitLoc = arcHit.getLocation();
                    rawPoints.add(hitLoc);
                    landingNormal = Vec3.atLowerCornerOf(arcHit.getDirection().getNormal());
                    landingPos = hitLoc.add(landingNormal.scale(0.04D));
                    hitBlock = true;
                    break;
                }
            }
            rawPoints.add(nextPos);
            simPos = nextPos;
        }

        if (rawPoints.size() < 2) {
            return;
        }
        List<Vec3> arcPoints = downsampleArcPoints(rawPoints);

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = buffers.getBuffer(RenderType.debugQuads());

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat4 = poseStack.last().pose();

        // 1. 绘制 3D 四棱柱体积白色抛物线（内芯纯白高光 + 外层柔白体积光晕）
        drawVolumetricWhiteTube(consumer, mat4, cam, arcPoints);

        // 2. 若弹道命中地面/方块/山背面，绘制与「放到」完全一致的极简纯白圆环 + 中心细小纯白垂直光柱
        if (hitBlock && landingPos != null) {
            GiantessPointSelectController.drawMinimalWhiteMarker(consumer, mat4, cam, landingPos, landingNormal);
        }

        poseStack.popPose();
        buffers.endBatch(RenderType.debugQuads());
    }

    /**
     * 长距离弹道每 2~3 步抽样一次（始终保留起点与落点），兼顾平滑圆润弧线与渲染性能。
     */
    private static List<Vec3> downsampleArcPoints(List<Vec3> rawPoints) {
        int size = rawPoints.size();
        if (size <= 140) {
            return rawPoints;
        }
        int stride = size > 280 ? 3 : 2;
        List<Vec3> sampled = new ArrayList<>((size / stride) + 2);
        sampled.add(rawPoints.get(0));
        for (int i = stride; i < size - 1; i += stride) {
            sampled.add(rawPoints.get(i));
        }
        sampled.add(rawPoints.get(size - 1));
        return sampled;
    }

    /**
     * 使用平行输运正交标架沿弹道点列构建真正有体积感的双层 3D 四棱柱白色光束。
     */
    private static void drawVolumetricWhiteTube(VertexConsumer consumer, Matrix4f mat4,
                                                Vec3 cam, List<Vec3> points) {
        int count = points.size();
        if (count < 2) {
            return;
        }

        Vec3[] tangents = new Vec3[count];
        for (int i = 0; i < count; i++) {
            Vec3 t;
            if (i == 0) {
                t = points.get(1).subtract(points.get(0));
            } else if (i == count - 1) {
                t = points.get(i).subtract(points.get(i - 1));
            } else {
                t = points.get(i + 1).subtract(points.get(i - 1));
            }
            tangents[i] = t.lengthSqr() > 1.0E-8D ? t.normalize() : UP_AXIS;
        }

        Vec3[] normals = new Vec3[count];
        Vec3[] binormals = new Vec3[count];
        double[] coreRadii = new double[count];
        float[] coreAlphas = new float[count];
        float[] glowAlphas = new float[count];

        Vec3 firstT = tangents[0];
        Vec3 ref = Math.abs(firstT.y) < 0.90D ? UP_AXIS : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 prevNormal = firstT.cross(ref).normalize();
        normals[0] = prevNormal;
        binormals[0] = firstT.cross(prevNormal).normalize();
        coreRadii[0] = Mth.clamp(cam.distanceTo(points.get(0)) / 38.0D, 0.065D, 0.24D);
        coreAlphas[0] = 0.14F;
        glowAlphas[0] = 0.04F;

        for (int i = 1; i < count; i++) {
            Vec3 pt = points.get(i);
            Vec3 curT = tangents[i];

            // 平行输运法向，防止抛物线最高点处截面发生突然拧转或压扁
            Vec3 curNormal = prevNormal.subtract(curT.scale(prevNormal.dot(curT)));
            if (curNormal.lengthSqr() < 1.0E-6D) {
                Vec3 fallbackRef = Math.abs(curT.y) < 0.90D ? UP_AXIS : new Vec3(1.0D, 0.0D, 0.0D);
                curNormal = curT.cross(fallbackRef);
            }
            curNormal = curNormal.normalize();
            normals[i] = curNormal;
            binormals[i] = curT.cross(curNormal).normalize();
            prevNormal = curNormal;

            double dist = cam.distanceTo(pt);
            coreRadii[i] = Mth.clamp(dist / 38.0D, 0.065D, 0.26D);

            float fadeIn = Mth.clamp(i / 4.0F, 0.16F, 1.0F);
            float fadeOut = Mth.clamp(1.0F - (float) i / (count + 18.0F), 0.42F, 1.0F);
            coreAlphas[i] = 0.90F * fadeIn * fadeOut;
            glowAlphas[i] = 0.24F * fadeIn * fadeOut;
        }

        // 先绘制内芯纯白高光四棱管，再叠加外层柔白体积光晕（避免 debugQuads 深度写入遮挡内芯）
        Vec3[] prevCoreRing = buildPrismRing(points.get(0), normals[0], binormals[0], coreRadii[0]);
        for (int i = 1; i < count; i++) {
            Vec3[] curCoreRing = buildPrismRing(points.get(i), normals[i], binormals[i], coreRadii[i]);
            emitPrismSegment(consumer, mat4, prevCoreRing, curCoreRing, coreAlphas[i - 1], coreAlphas[i]);
            prevCoreRing = curCoreRing;
        }

        Vec3[] prevGlowRing = buildPrismRing(points.get(0), normals[0], binormals[0], coreRadii[0] * 2.15D);
        for (int i = 1; i < count; i++) {
            Vec3[] curGlowRing = buildPrismRing(points.get(i), normals[i], binormals[i], coreRadii[i] * 2.15D);
            emitPrismSegment(consumer, mat4, prevGlowRing, curGlowRing, glowAlphas[i - 1], glowAlphas[i]);
            prevGlowRing = curGlowRing;
        }
    }

    private static Vec3[] buildPrismRing(Vec3 center, Vec3 normal, Vec3 binormal, double radius) {
        Vec3 n = normal.scale(radius);
        Vec3 b = binormal.scale(radius);
        return new Vec3[]{
                center.add(n).add(b),
                center.subtract(n).add(b),
                center.subtract(n).subtract(b),
                center.add(n).subtract(b)
        };
    }

    private static void emitPrismSegment(VertexConsumer consumer, Matrix4f mat4,
                                         Vec3[] ring0, Vec3[] ring1,
                                         float alpha0, float alpha1) {
        for (int side = 0; side < 4; side++) {
            int next = (side + 1) & 3;
            Vec3 p0 = ring0[side];
            Vec3 p1 = ring0[next];
            Vec3 p2 = ring1[next];
            Vec3 p3 = ring1[side];

            consumer.vertex(mat4, (float) p0.x, (float) p0.y, (float) p0.z).color(1.0F, 1.0F, 1.0F, alpha0).endVertex();
            consumer.vertex(mat4, (float) p1.x, (float) p1.y, (float) p1.z).color(1.0F, 1.0F, 1.0F, alpha0).endVertex();
            consumer.vertex(mat4, (float) p2.x, (float) p2.y, (float) p2.z).color(1.0F, 1.0F, 1.0F, alpha1).endVertex();
            consumer.vertex(mat4, (float) p3.x, (float) p3.y, (float) p3.z).color(1.0F, 1.0F, 1.0F, alpha1).endVertex();
        }
    }
}
