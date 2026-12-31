package work.wstudio.gtsandbox.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.gui.GiantessRadialMenuScreen;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard.KeyHintRow;
import work.wstudio.gtsandbox.client.gui.SilverKeyIcons;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;

import java.util.List;
import java.util.UUID;

/**
 * 近距离沟通双击右键控制器（客户端）：
 * <ul>
 *     <li>未手持控制终端、未处于选点模式、未被握在掌心时，在近距范围内对着存活巨大娘双击右键，
 *         打开白色极简多级沟通轮盘 {@link GiantessRadialMenuScreen}；</li>
 *     <li>仅监听主手触发分支，避免原版双手机制将单次右键误判为双击；</li>
 *     <li>当准星指向近距可沟通巨大娘且无其他 HUD 提示卡占屏时，在右侧展示极简提示卡片。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessCloseCommController {

    private static final long DOUBLE_CLICK_WINDOW_MS = 520L;  // 双击右键判定时间窗
    private static final double MIN_RAY_RANGE = 10.0D;        // 视线检测最小距离
    private static final double MAX_RAY_RANGE = 180.0D;       // 视线检测距离上限
    private static final double RAY_SCALE_FACTOR = 1.25D;     // 视线距离随体型缩放系数
    private static final double RAY_INFLATE = 0.25D;          // 射线求交适度宽容度
    private static final double MIN_CLOSE_RANGE = 5.5D;       // 近身回退检测最小距离
    private static final double MAX_CLOSE_RANGE = 48.0D;      // 近身回退检测距离上限
    private static final double CLOSE_SCALE_FACTOR = 0.45D;   // 近身距离随体型缩放系数
    private static final int HUD_ACCENT_WHITE = 0xFFE8EEF5;   // 极简柔和纯白强调色

    private static long lastRightClickMs = 0L;
    private static boolean awaitingUseRelease = false;
    @Nullable
    private static UUID lastRightClickTargetUuid = null;

    private GiantessCloseCommController() {
    }

    private static void resetDoubleClickState() {
        lastRightClickMs = 0L;
        lastRightClickTargetUuid = null;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        resetDoubleClickState();
        awaitingUseRelease = false;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (awaitingUseRelease && !mc.options.keyUse.isDown()) {
            awaitingUseRelease = false;
        }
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

    @SubscribeEvent
    public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isUseItem() || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        // 拦截长按右键时原版每 4 tick 重复触发的 isUseItem，严格要求两次真实按下并松开
        if (awaitingUseRelease) {
            return;
        }
        awaitingUseRelease = true;
        Minecraft mc = Minecraft.getInstance();
        if (!canTriggerCloseComm(mc)) {
            resetDoubleClickState();
            return;
        }

        GiantessDummyEntity target = findNearbyCommTarget(mc);
        if (target == null) {
            resetDoubleClickState();
            return;
        }

        long now = System.currentTimeMillis();
        UUID targetUuid = target.getUUID();
        boolean isDoubleClick = (now - lastRightClickMs) <= DOUBLE_CLICK_WINDOW_MS
                && targetUuid.equals(lastRightClickTargetUuid);

        if (!isDoubleClick) {
            // 首次右键仅记录时间戳与目标，不拦截原版吃东西/放置方块等单次交互
            lastRightClickMs = now;
            lastRightClickTargetUuid = targetUuid;
            return;
        }

        resetDoubleClickState();
        event.setCanceled(true);
        event.setSwingHand(false);

        if (mc.player != null && target.hasOwner() && !target.isOwner(mc.player)) {
            mc.player.displayClientMessage(
                    Component.translatable("gtsandbox.message.comm.other_owner_menu"), true);
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.55F, 0.78F);
            return;
        }

        if (mc.player != null) {
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.65F, 1.32F);
        }
        mc.setScreen(new GiantessRadialMenuScreen(targetUuid));
    }

    /**
     * 准星正对近距可沟通巨大娘且无其他 HUD 提示卡显示时，展示极简双击右键提示。
     */
    @SubscribeEvent
    public static void onRenderHudOverlay(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!canTriggerCloseComm(mc) || mc.options.hideGui || mc.player == null) {
            return;
        }
        if (GiantessHoldAimController.isInAimMode()
                || isPlayerGrabbedByAnyGiantess(mc)
                || BodyClimbStateRegistry.isClimbing(mc.player)
                || GiantessBodyClimbManager.isShowingHud()) {
            return;
        }

        GiantessDummyEntity target = findRayCommTarget(mc);
        if (target == null) {
            return;
        }
        if (target.hasOwner() && !target.isOwner(mc.player)) {
            return;
        }

        Component useKey = SilverKeyIcons.keyCapForMapping(mc.options.keyUse);
        List<KeyHintRow> rows = List.of(
                new KeyHintRow(
                        SilverKeyIcons.doubleTap(useKey),
                        SilverKeyIcons.translatable("gtsandbox.hud.comm.open", ChatFormatting.WHITE)
                )
        );
        KeyHintHudCard.render(
                event.getGuiGraphics(),
                event.getWindow().getGuiScaledWidth(),
                event.getWindow().getGuiScaledHeight(),
                I18n.get("gtsandbox.hud.comm.title"),
                HUD_ACCENT_WHITE,
                rows,
                false,
                0.0F
        );
    }

    private static boolean canTriggerCloseComm(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.screen != null) {
            return false;
        }
        if (isHoldingController(mc.player)) {
            return false;
        }
        if (GiantessPointSelectController.isSelecting()) {
            return false;
        }
        return !isPlayerGrabbedByAnyGiantess(mc);
    }

    private static boolean isHoldingController(Player player) {
        return player.getMainHandItem().getItem() instanceof GiantessControllerItem
                || player.getOffhandItem().getItem() instanceof GiantessControllerItem;
    }

    private static boolean isPlayerGrabbedByAnyGiantess(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return false;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess
                    && giantess.isAlive()
                    && giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    && giantess.getGrabbedEntity() == mc.player) {
                return true;
            }
        }
        return false;
    }

    /**
     * 优先通过视线 OBB 射线查找近距沟通目标，未命中时回退至近身 OBB 表面距离检测。
     */
    @Nullable
    private static GiantessDummyEntity findNearbyCommTarget(Minecraft mc) {
        GiantessDummyEntity rayTarget = findRayCommTarget(mc);
        if (rayTarget != null) {
            return rayTarget;
        }
        return findProximityCommTarget(mc);
    }

    @Nullable
    private static GiantessDummyEntity findRayCommTarget(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return null;
        }
        Vec3 eye = mc.player.getEyePosition(1.0F);
        Vec3 look = mc.player.getLookAngle();
        Vec3 end = eye.add(look.scale(MAX_RAY_RANGE));

        double maxDistSq = MAX_RAY_RANGE * MAX_RAY_RANGE;
        BlockHitResult blockHit = mc.level.clip(new ClipContext(
                eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        if (blockHit.getType() == HitResult.Type.BLOCK) {
            maxDistSq = eye.distanceToSqr(blockHit.getLocation());
            end = blockHit.getLocation();
        }

        AABB searchBox = new AABB(eye, end).inflate(2.0D);
        EntityHitResult hit = GiantessObbCollisionManager.findClosestGiantessRayHit(
                mc.level,
                mc.player,
                eye,
                end,
                searchBox,
                entity -> entity instanceof GiantessDummyEntity giantess && giantess.isAlive(),
                RAY_INFLATE,
                true,
                maxDistSq
        );
        if (hit == null || !(hit.getEntity() instanceof GiantessDummyEntity giantess)) {
            return null;
        }

        double allowedRange = Math.min(
                MAX_RAY_RANGE,
                Math.max(MIN_RAY_RANGE, giantess.getGiantessScale() * RAY_SCALE_FACTOR)
        );
        if (eye.distanceToSqr(hit.getLocation()) <= allowedRange * allowedRange) {
            return giantess;
        }
        return null;
    }

    @Nullable
    private static GiantessDummyEntity findProximityCommTarget(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return null;
        }
        Vec3 eye = mc.player.getEyePosition(1.0F);
        GiantessDummyEntity best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            double closeRange = Math.min(
                    MAX_CLOSE_RANGE,
                    Math.max(MIN_CLOSE_RANGE, giantess.getGiantessScale() * CLOSE_SCALE_FACTOR)
            );
            double distSq = GiantessObbCollisionManager.distanceToGiantessObbsSqr(giantess, eye);
            if (distSq <= closeRange * closeRange && distSq < bestDistSq) {
                bestDistSq = distSq;
                best = giantess;
            }
        }
        return best;
    }
}
