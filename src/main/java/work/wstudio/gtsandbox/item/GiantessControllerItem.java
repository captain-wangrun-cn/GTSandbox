package work.wstudio.gtsandbox.item;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.List;
import java.util.UUID;

/**
 * 巨大娘创造控制终端（上帝视角调试道具，生存限定版见 {@link SurvivalControllerItem}）：
 * - 普通右键空气/方块：直接打开完整的【巨人实体管理与快捷行为面板】；
 * - 普通右键巨人身体任意部位：立刻锁定该指定巨人实体并打开控制面板；
 * - 潜行(Shift) + 右键：对已绑定的巨人一键执行当前快捷动作（默认“指哪走哪 Goto”，要求她走过来！）。
 */
public class GiantessControllerItem extends Item {

    public static final int MODE_GOTO = 0;
    public static final int MODE_RUSH = 1;
    public static final int MODE_FOLLOW = 2;
    public static final int MODE_GRAB = 3;
    public static final int MODE_SHOULDER = 4;
    public static final int MODE_CLIMB = 5;
    public static final int MODE_TP_LOOK = 6;
    public static final int MODE_STOMP = 7;
    public static final int MODE_CRUSH = 8;
    public static final int MODE_PALM_SLAM = 9;
    public static final int MODE_COUNT = 10;

    /**
     * 准星射线命中结果（优先锁定存活生物实体，未命中生物时回退方块/地面坐标）。
     */
    public record DirectedAimResult(Vec3 targetPos, @Nullable Entity targetEntity) {
    }

    private static final String TAG_SELECTED_UUID = "SelectedGiantessUUID";
    private static final String TAG_SELECTED_LABEL = "SelectedGiantessLabel";
    private static final String TAG_QUICK_MODE = "QuickMode";

    public GiantessControllerItem(Properties properties) {
        super(properties);
    }

    /**
     * 是否为生存契约控制器（受归属与功能边界限制）。
     */
    public boolean isSurvivalMode() {
        return false;
    }

    /**
     * 判断指定 Shift+右键快捷动作在当前控制器档位下是否允许。
     */
    public boolean isQuickModeAllowed(int mode) {
        return true;
    }

    /**
     * 返回用于聊天/操作栏提示的控制器简称前缀。
     */
    public String getDisplayTag() {
        return "[创造终端]";
    }

    /**
     * 静态辅助：在允许的快捷模式集合内循环切换。
     */
    public static int cycleAllowedQuickMode(int currentMode, int delta, boolean survivalMode) {
        int step = delta >= 0 ? 1 : -1;
        int mode = Math.floorMod(currentMode, MODE_COUNT);
        for (int i = 0; i < MODE_COUNT; i++) {
            mode = Math.floorMod(mode + step, MODE_COUNT);
            if (!survivalMode || mode != MODE_TP_LOOK) {
                return mode;
            }
        }
        return MODE_GOTO;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer) {
            if (player.isShiftKeyDown()) {
                // Shift + 右键：对已绑定目标一键执行当前快捷动作（默认要求走过来）
                executeQuickAction(serverPlayer, stack);
            } else {
                // 普通右键：默认打开控制面板
                ModNetwork.sendGiantessListTo(serverPlayer, true);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    private void executeQuickAction(ServerPlayer player, ItemStack stack) {
        ServerLevel level = player.serverLevel();
        String tag = this.getDisplayTag();
        GiantessDummyEntity target = this.resolveOrAutoBind(level, player, stack);
        if (target == null) {
            String emptyMsg = this.isSurvivalMode()
                    ? "§c" + tag + " 当前没有已认领的巨大娘伙伴（请先右键无主巨大娘建立契约）"
                    : "§c" + tag + " 当前世界没有已加载的巨大娘实体（可按右键打开管理面板）";
            player.displayClientMessage(Component.literal(emptyMsg), true);
            return;
        }

        String label = getSelectedLabel(stack);
        if (label.isEmpty()) {
            label = formatLabel(target);
        }

        int mode = getQuickMode(stack);
        if (!this.isQuickModeAllowed(mode)) {
            player.displayClientMessage(Component.literal(
                    "§c" + tag + " 生存契约模式下不允许使用该快捷动作"), true);
            return;
        }
        switch (mode) {
            case MODE_GOTO -> {
                HitResult hit = player.pick(240.0D, 0.0F, false);
                Vec3 dest = hit.getLocation();
                target.setCommandGotoTarget(dest);
                player.displayClientMessage(Component.literal(String.format(
                        "§b[快捷·前往] %s -> (%.0f, %.0f, %.0f)", label, dest.x, dest.y, dest.z)), true);
            }
            case MODE_RUSH -> {
                HitResult hit = player.pick(320.0D, 0.0F, false);
                Vec3 dest = hit.getLocation();
                target.setCommandRushTarget(dest);
                player.displayClientMessage(Component.literal(String.format(
                        "§6[快捷·压迫大步奔袭] %s 全力奔向 (%.0f, %.0f, %.0f)", label, dest.x, dest.y, dest.z)), true);
            }
            case MODE_FOLLOW -> {
                boolean following = target.toggleFollowPlayer(player);
                player.displayClientMessage(Component.literal(following
                        ? "§a[快捷·跟随] " + label + " 已开启跟随"
                        : "§7[快捷·跟随] " + label + " 已关闭跟随"), true);
            }
            case MODE_GRAB -> {
                int grabState = target.getGrabState();
                if (grabState == GiantessDummyEntity.GRAB_IDLE) {
                    target.startGrabbing(player);
                } else if (grabState != GiantessDummyEntity.GRAB_WINDUP_THROW) {
                    target.startPlacingDown();
                }
            }
            case MODE_SHOULDER -> {
                target.startPlacingOnShoulder(player);
            }
            case MODE_CLIMB -> {
                boolean ok = target.tryStartMantleClimb(target.yBodyRot);
                player.displayClientMessage(Component.literal(ok
                        ? "§6[快捷·攀爬] " + label + " 正在双手撑地爬上高台..."
                        : "§7[快捷·攀爬] 周围未找到手臂可达的实心高地台沿"), true);
            }
            case MODE_TP_LOOK -> {
                HitResult hit = player.pick(240.0D, 0.0F, false);
                Vec3 dest = hit.getLocation();
                target.teleportSafelyTo(dest.x, dest.y, dest.z);
                player.displayClientMessage(Component.literal(String.format(
                        "§a[快捷·传送] 已将 %s 传送到 (%.0f, %.0f, %.0f)", label, dest.x, dest.y, dest.z)), true);
            }
            case MODE_STOMP -> issueDirectedAttackFromLook(
                    player, target, label, GiantessDirectedAttackController.MODE_STOMP_SINGLE, 260.0D);
            case MODE_CRUSH -> issueDirectedAttackFromLook(
                    player, target, label, GiantessDirectedAttackController.MODE_STOMP_MULTI, 260.0D);
            case MODE_PALM_SLAM -> issueDirectedAttackFromLook(
                    player, target, label, GiantessDirectedAttackController.MODE_PALM_SLAM, 260.0D);
            default -> {
            }
        }
    }

    /**
     * 统一从玩家当前视角发射「实体优先 + 方块回退」射线，向目标巨大娘下达定点重踏 / 连踩 / 掌拍指令。
     */
    public static void issueDirectedAttackFromLook(
            ServerPlayer player,
            GiantessDummyEntity giantess,
            String label,
            int attackMode,
            double maxRange
    ) {
        DirectedAimResult aim = raycastDirectedTarget(player, maxRange, giantess);
        giantess.startDirectedAttack(attackMode, aim.targetPos(), aim.targetEntity());
        String modeName = GiantessDirectedAttackController.getModeDisplayName(attackMode);
        if (aim.targetEntity() != null) {
            String targetName = aim.targetEntity().getDisplayName().getString();
            player.displayClientMessage(Component.literal(String.format(
                    "§c[%s] %s 已锁定目标 %s！", modeName, label, targetName)), true);
        } else {
            Vec3 dest = aim.targetPos();
            player.displayClientMessage(Component.literal(String.format(
                    "§c[%s] %s 目标 -> (%.0f, %.0f, %.0f)", modeName, label, dest.x, dest.y, dest.z)), true);
        }
    }

    /**
     * 双端通用准星射线检测（排除巨大娘自身）：优先锁定视角射线命中的生物实体，未命中则返回方块/地面落点。
     */
    public static DirectedAimResult raycastDirectedTarget(
            Player player,
            double maxRange,
            @Nullable GiantessDummyEntity ignoreGiantess
    ) {
        HitResult blockHit = player.pick(maxRange, 0.0F, false);
        Vec3 eye = player.getEyePosition(1.0F);
        Vec3 look = player.getLookAngle();
        double blockDistSq = blockHit.getType() != HitResult.Type.MISS
                ? eye.distanceToSqr(blockHit.getLocation())
                : maxRange * maxRange;
        double entityRange = Math.min(maxRange, Math.sqrt(blockDistSq));
        Vec3 rayEnd = eye.add(look.scale(entityRange));
        AABB searchBox = player.getBoundingBox().expandTowards(look.scale(entityRange)).inflate(1.5D);

        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                player.level(),
                player,
                eye,
                rayEnd,
                searchBox,
                e -> e instanceof LivingEntity living
                        && living.isAlive()
                        && !living.isSpectator()
                        && living != player
                        && living != ignoreGiantess
                        && !(living instanceof GiantessDummyEntity),
                0.35F
        );
        if (entityHit != null && eye.distanceToSqr(entityHit.getLocation()) <= blockDistSq + 1.0D) {
            Entity hitEntity = entityHit.getEntity();
            return new DirectedAimResult(hitEntity.position(), hitEntity);
        }
        return new DirectedAimResult(blockHit.getLocation(), null);
    }

    public static boolean isDirectedAttackQuickMode(int mode) {
        int normalized = Math.floorMod(mode, MODE_COUNT);
        return normalized == MODE_STOMP || normalized == MODE_CRUSH || normalized == MODE_PALM_SLAM;
    }

    public static int quickModeToDirectedAttackMode(int mode) {
        return switch (Math.floorMod(mode, MODE_COUNT)) {
            case MODE_STOMP -> GiantessDirectedAttackController.MODE_STOMP_SINGLE;
            case MODE_CRUSH -> GiantessDirectedAttackController.MODE_STOMP_MULTI;
            case MODE_PALM_SLAM -> GiantessDirectedAttackController.MODE_PALM_SLAM;
            default -> GiantessDirectedAttackController.MODE_NONE;
        };
    }

    /**
     * 右键巨人任意身体部件时调用：绑定该指定巨人实体（普通右键打开面板，Shift + 右键执行快捷动作）。
     * 生存契约控制器仅允许认领无主实体或交互已认领伙伴，拒绝绑定他人实体。
     */
    public static void handleInteractWithGiantess(ServerPlayer player, ItemStack stack, GiantessDummyEntity target) {
        GiantessControllerItem item = stack.getItem() instanceof GiantessControllerItem c ? c : null;
        boolean survival = item != null && item.isSurvivalMode();
        String tag = item != null ? item.getDisplayTag() : "[创造终端]";
        String label = formatLabel(target);

        if (survival && target.hasOwner() && !target.isOwner(player)) {
            player.displayClientMessage(Component.literal(
                    "§c" + tag + " " + label + " 已与其他主人建立契约，无法绑定"), true);
            return;
        }

        boolean newlyClaimed = !target.hasOwner();
        target.assignOwnerIfAbsent(player);
        setSelected(stack, target.getUUID(), label);
        if (player.isShiftKeyDown()) {
            if (item != null) {
                item.executeQuickAction(player, stack);
            }
        } else {
            ModNetwork.sendGiantessListTo(player, true);
            String tip = newlyClaimed && survival
                    ? "§d" + tag + " 已与 " + label + " 建立契约！"
                    : "§b" + tag + " 已锁定指定目标：" + label;
            player.displayClientMessage(Component.literal(tip), true);
        }
    }

    @Nullable
    private GiantessDummyEntity resolveOrAutoBind(ServerLevel level, ServerPlayer player, ItemStack stack) {
        boolean survival = this.isSurvivalMode();
        // 1. 优先复用已绑定的目标实体（生存模式下必须仍归自己所有）
        UUID savedUuid = getSelectedUuid(stack);
        GiantessDummyEntity bound = ModNetwork.resolveTargetGiantess(level, savedUuid);
        if (bound != null && (!survival || bound.isOwner(player))) {
            return bound;
        }

        // 2. 未绑定或原目标已失效：自动锁定最近的符合条件存活巨大娘
        GiantessDummyEntity nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity entity : level.getAllEntities()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            if (survival && !giantess.isOwner(player)) {
                continue;
            }
            double distSq = giantess.distanceToSqr(player);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                nearest = giantess;
            }
        }
        if (nearest != null) {
            setSelected(stack, nearest.getUUID(), formatLabel(nearest));
        } else if (survival && savedUuid != null) {
            clearSelected(stack);
        }
        return nearest;
    }

    public static String formatLabel(GiantessDummyEntity entity) {
        if (entity.hasCustomName() && entity.getCustomName() != null) {
            return entity.getCustomName().getString();
        }
        return String.format("巨人(%.0fx)", entity.getGiantessScale());
    }

    @Nullable
    public static UUID getSelectedUuid(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag != null && tag.hasUUID(TAG_SELECTED_UUID)) {
            return tag.getUUID(TAG_SELECTED_UUID);
        }
        return null;
    }

    public static String getSelectedLabel(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null ? tag.getString(TAG_SELECTED_LABEL) : "";
    }

    public static void setSelected(ItemStack stack, UUID uuid, String label) {
        CompoundTag tag = stack.getOrCreateTag();
        tag.putUUID(TAG_SELECTED_UUID, uuid);
        tag.putString(TAG_SELECTED_LABEL, label);
    }

    public static void clearSelected(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag != null) {
            tag.remove(TAG_SELECTED_UUID);
            tag.remove(TAG_SELECTED_LABEL);
        }
    }

    public static int getQuickMode(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag != null && tag.contains(TAG_QUICK_MODE)) {
            return Math.floorMod(tag.getInt(TAG_QUICK_MODE), MODE_COUNT);
        }
        return MODE_GOTO;
    }

    public static void setQuickMode(ItemStack stack, int mode) {
        stack.getOrCreateTag().putInt(TAG_QUICK_MODE, Math.floorMod(mode, MODE_COUNT));
    }

    public static String getQuickModeName(int mode) {
        return switch (Math.floorMod(mode, MODE_COUNT)) {
            case MODE_GOTO -> "指哪走哪 (Goto)";
            case MODE_RUSH -> "指哪大步奔袭 (Rush·A)";
            case MODE_FOLLOW -> "开关跟随 (Follow)";
            case MODE_GRAB -> "抓取 / 放下 (Grab)";
            case MODE_SHOULDER -> "温柔放到肩上 (Shoulder)";
            case MODE_CLIMB -> "双手攀爬 (Climb)";
            case MODE_TP_LOOK -> "传送到准星 (TP)";
            case MODE_STOMP -> "指哪踩哪 (重踏)";
            case MODE_CRUSH -> "连续踩扁 (连踩)";
            case MODE_PALM_SLAM -> "指哪拍砸 (掌拍)";
            default -> "指哪走哪 (Goto)";
        };
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        String label = getSelectedLabel(stack);
        tooltip.add(Component.literal("§7当前绑定目标：§b" + (label.isEmpty() ? "未指定（自动选最近）" : label)));
        tooltip.add(Component.literal("§7Shift + 右键快捷：§e" + getQuickModeName(getQuickMode(stack))));
        tooltip.add(Component.literal("§8• 右键空处/方块：打开实体管理与控制面板"));
        tooltip.add(Component.literal("§8• 右键巨人身体：锁定该目标并打开面板"));
        tooltip.add(Component.literal("§8• Shift + 右键：一键执行快捷动作（默认指哪走哪）"));
    }
}
