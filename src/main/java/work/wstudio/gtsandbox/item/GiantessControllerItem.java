package work.wstudio.gtsandbox.item;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.List;
import java.util.UUID;

/**
 * 巨大娘控制终端（替代手打指令的一站式道具）：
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
    public static final int MODE_COUNT = 7;

    private static final String TAG_SELECTED_UUID = "SelectedGiantessUUID";
    private static final String TAG_SELECTED_LABEL = "SelectedGiantessLabel";
    private static final String TAG_QUICK_MODE = "QuickMode";

    public GiantessControllerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer) {
            if (player.isShiftKeyDown()) {
                // Shift + 右键：对已绑定目标一键执行当前快捷动作（默认要求走过来）
                executeQuickAction(serverPlayer, stack);
            } else {
                // 普通右键：默认打开完整巨人实体管理与快捷控制面板
                ModNetwork.sendGiantessListTo(serverPlayer, true);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    private static void executeQuickAction(ServerPlayer player, ItemStack stack) {
        ServerLevel level = player.serverLevel();
        GiantessDummyEntity target = resolveOrAutoBind(level, player, stack);
        if (target == null) {
            player.displayClientMessage(Component.literal("§c[控制终端] 当前世界没有已加载的巨大娘实体（可按 Shift+右键 打开管理面板）"), true);
            return;
        }

        String label = getSelectedLabel(stack);
        if (label.isEmpty()) {
            label = formatLabel(target);
        }

        int mode = getQuickMode(stack);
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
                    player.displayClientMessage(Component.literal("§e[快捷·抓取] " + label + " 正在伸手抓你"), true);
                } else if (grabState == GiantessDummyEntity.GRAB_WINDUP_THROW) {
                    player.displayClientMessage(Component.literal("§6[快捷·抓取] " + label + " 正在蓄力抛出，请稍候"), true);
                } else {
                    target.startPlacingDown();
                    player.displayClientMessage(Component.literal("§a[快捷·放下] " + label + " 正在将你温柔放回地面"), true);
                }
            }
            case MODE_SHOULDER -> {
                target.startPlacingOnShoulder(player);
                player.displayClientMessage(Component.literal("§d[快捷·放肩] " + label + " 正在将你温柔放到肩膀上（放上后自由活动）"), true);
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
            default -> {
            }
        }
    }

    /**
     * 右键巨人任意身体部件时调用：绑定该指定巨人实体（普通右键打开面板，Shift + 右键执行快捷动作）。
     */
    public static void handleInteractWithGiantess(ServerPlayer player, ItemStack stack, GiantessDummyEntity target) {
        target.assignOwnerIfAbsent(player);
        String label = formatLabel(target);
        setSelected(stack, target.getUUID(), label);
        if (player.isShiftKeyDown()) {
            executeQuickAction(player, stack);
        } else {
            ModNetwork.sendGiantessListTo(player, true);
            player.displayClientMessage(Component.literal("§b[控制终端] 已锁定指定目标：" + label), true);
        }
    }

    @Nullable
    private static GiantessDummyEntity resolveOrAutoBind(ServerLevel level, ServerPlayer player, ItemStack stack) {
        // 1. 优先复用已绑定的目标实体
        UUID savedUuid = getSelectedUuid(stack);
        GiantessDummyEntity bound = ModNetwork.resolveTargetGiantess(level, savedUuid);
        if (bound != null) {
            return bound;
        }

        // 2. 未绑定或原目标已删除：自动锁定最近的存活巨大娘
        GiantessDummyEntity nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity entity : level.getAllEntities()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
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
