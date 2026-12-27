package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import org.jetbrains.annotations.Nullable;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.ClientPacketHandler;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.item.GiantessControllerItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * GTSandbox 双端网络通信频道（严格隔离客户端类引用，服务于控制终端实体管理与快捷行为执行）。
 */
public final class ModNetwork {

    private static final String PROTOCOL_VERSION = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(Gtsandbox.MODID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    public static final int ACTION_SELECT_BIND = 0;
    public static final int ACTION_SET_QUICK_MODE = 1;
    public static final int ACTION_SET_SCALE = 2;
    public static final int ACTION_SET_SOUND = 3;
    public static final int ACTION_GOTO_LOOK = 4;
    public static final int ACTION_TOGGLE_FOLLOW = 5;
    public static final int ACTION_STOP = 6;
    public static final int ACTION_GRAB = 7;
    public static final int ACTION_RELEASE = 8;
    public static final int ACTION_THROW = 9;
    public static final int ACTION_CLIMB = 10;
    public static final int ACTION_TP_TO_PLAYER = 11;
    public static final int ACTION_TP_PLAYER_TO_HER = 12;
    public static final int ACTION_DELETE = 13;
    public static final int ACTION_SET_MODEL = 14;
    public static final int ACTION_SET_PACE = 15;
    public static final int ACTION_RUSH_LOOK = 16;
    public static final int ACTION_SET_POSTURE = 17;
    public static final int ACTION_PLACE_SHOULDER = 18;

    private static int nextPacketId = 0;

    private ModNetwork() {
    }

    public static void register() {
        CHANNEL.registerMessage(nextPacketId++,
                C2SRequestGiantessListPacket.class,
                C2SRequestGiantessListPacket::encode,
                C2SRequestGiantessListPacket::decode,
                C2SRequestGiantessListPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                S2CGiantessListPacket.class,
                S2CGiantessListPacket::encode,
                S2CGiantessListPacket::decode,
                S2CGiantessListPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(nextPacketId++,
                C2SGiantessActionPacket.class,
                C2SGiantessActionPacket::encode,
                C2SGiantessActionPacket::decode,
                C2SGiantessActionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                S2CCameraShakePacket.class,
                S2CCameraShakePacket::encode,
                S2CCameraShakePacket::decode,
                S2CCameraShakePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(nextPacketId++,
                S2CHorizonGiantsPacket.class,
                S2CHorizonGiantsPacket::encode,
                S2CHorizonGiantsPacket::decode,
                S2CHorizonGiantsPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    /**
     * 服务端：汇总当前维度所有已加载的巨大娘实体并推送给客户端控制面板。
     */
    public static void sendGiantessListTo(ServerPlayer player, boolean openGui) {
        ServerLevel level = player.serverLevel();
        List<GiantessDummyEntity> found = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof GiantessDummyEntity giantess && giantess.isAlive()) {
                found.add(giantess);
            }
        }
        found.sort(Comparator.comparingDouble(g -> g.distanceToSqr(player)));

        List<GiantessSummary> summaries = new ArrayList<>(found.size());
        for (int i = 0; i < found.size(); i++) {
            GiantessDummyEntity g = found.get(i);
            String label = g.hasCustomName() && g.getCustomName() != null
                    ? g.getCustomName().getString()
                    : ("巨人 #" + (i + 1));
            summaries.add(new GiantessSummary(
                    g.getUUID(),
                    label,
                    g.getGiantessScale(),
                    g.getFootstepSoundScale(),
                    g.getModelPreset(),
                    g.getPaceMode(),
                    g.getPosture(),
                    g.isOneShotRushActive(),
                    g.getX(), g.getY(), g.getZ(),
                    Math.sqrt(g.distanceToSqr(player)),
                    g.isFollowingPlayer(),
                    g.hasGotoTarget(),
                    g.getGrabState(),
                    g.getClimbState()
            ));
        }

        ItemStack controller = findHeldController(player);
        UUID selected = controller.isEmpty() ? null : GiantessControllerItem.getSelectedUuid(controller);
        int quickMode = controller.isEmpty() ? GiantessControllerItem.MODE_GOTO : GiantessControllerItem.getQuickMode(controller);

        // 若当前未绑定或绑定实体已失效，自动高亮列表中的第一个实体
        boolean selectedStillExists = false;
        if (selected != null) {
            for (GiantessSummary s : summaries) {
                if (s.uuid().equals(selected)) {
                    selectedStillExists = true;
                    break;
                }
            }
        }
        if (!selectedStillExists) {
            selected = summaries.isEmpty() ? null : summaries.get(0).uuid();
            if (!controller.isEmpty() && selected != null) {
                GiantessControllerItem.setSelected(controller, selected, summaries.get(0).label());
            }
        }

        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new S2CGiantessListPacket(summaries, selected, quickMode, openGui));
    }

    public static ItemStack findHeldController(ServerPlayer player) {
        if (player.getMainHandItem().getItem() instanceof GiantessControllerItem) {
            return player.getMainHandItem();
        }
        if (player.getOffhandItem().getItem() instanceof GiantessControllerItem) {
            return player.getOffhandItem();
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    public static GiantessDummyEntity resolveTargetGiantess(ServerLevel level, @Nullable UUID uuid) {
        if (uuid != null) {
            Entity direct = level.getEntity(uuid);
            if (direct instanceof GiantessDummyEntity g && g.isAlive()) {
                return g;
            }
            for (Entity e : level.getAllEntities()) {
                if (e instanceof GiantessDummyEntity g && g.isAlive() && uuid.equals(g.getUUID())) {
                    return g;
                }
            }
        }
        return null;
    }

    // ==================== 数据包定义 ====================

    public record C2SRequestGiantessListPacket(boolean openGui) {
        public static void encode(C2SRequestGiantessListPacket msg, FriendlyByteBuf buf) {
            buf.writeBoolean(msg.openGui);
        }

        public static C2SRequestGiantessListPacket decode(FriendlyByteBuf buf) {
            return new C2SRequestGiantessListPacket(buf.readBoolean());
        }

        public static void handle(C2SRequestGiantessListPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player != null) {
                    sendGiantessListTo(player, msg.openGui);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    public record S2CGiantessListPacket(
            List<GiantessSummary> summaries,
            @Nullable UUID selectedUuid,
            int quickMode,
            boolean openGui
    ) {
        public static void encode(S2CGiantessListPacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.summaries.size());
            for (GiantessSummary s : msg.summaries) {
                s.write(buf);
            }
            buf.writeBoolean(msg.selectedUuid != null);
            if (msg.selectedUuid != null) {
                buf.writeUUID(msg.selectedUuid);
            }
            buf.writeVarInt(msg.quickMode);
            buf.writeBoolean(msg.openGui);
        }

        public static S2CGiantessListPacket decode(FriendlyByteBuf buf) {
            int size = buf.readVarInt();
            List<GiantessSummary> list = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                list.add(GiantessSummary.read(buf));
            }
            UUID sel = buf.readBoolean() ? buf.readUUID() : null;
            int mode = buf.readVarInt();
            boolean open = buf.readBoolean();
            return new S2CGiantessListPacket(list, sel, mode, open);
        }

        public static void handle(S2CGiantessListPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientPacketHandler.handleGiantessList(msg)));
            ctx.setPacketHandled(true);
        }
    }

    public record C2SGiantessActionPacket(
            @Nullable UUID targetUuid,
            int actionId,
            float floatValue,
            boolean refreshGui
    ) {
        public static void encode(C2SGiantessActionPacket msg, FriendlyByteBuf buf) {
            buf.writeBoolean(msg.targetUuid != null);
            if (msg.targetUuid != null) {
                buf.writeUUID(msg.targetUuid);
            }
            buf.writeVarInt(msg.actionId);
            buf.writeFloat(msg.floatValue);
            buf.writeBoolean(msg.refreshGui);
        }

        public static C2SGiantessActionPacket decode(FriendlyByteBuf buf) {
            UUID uuid = buf.readBoolean() ? buf.readUUID() : null;
            int action = buf.readVarInt();
            float val = buf.readFloat();
            boolean refresh = buf.readBoolean();
            return new C2SGiantessActionPacket(uuid, action, val, refresh);
        }

        public static void handle(C2SGiantessActionPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null) {
                    return;
                }
                ServerLevel level = player.serverLevel();
                ItemStack controller = findHeldController(player);

                if (msg.actionId == ACTION_SET_QUICK_MODE) {
                    int mode = Math.round(msg.floatValue);
                    if (!controller.isEmpty()) {
                        GiantessControllerItem.setQuickMode(controller, mode);
                        player.displayClientMessage(Component.literal(
                                "§b[控制终端] 右键快捷模式已切换为：" + GiantessControllerItem.getQuickModeName(mode)), true);
                    }
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }

                GiantessDummyEntity target = resolveTargetGiantess(level, msg.targetUuid);
                if (target == null) {
                    player.displayClientMessage(Component.literal("§c[控制终端] 指定的巨人实体不存在或已被卸载"), true);
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }

                String label = target.hasCustomName() && target.getCustomName() != null
                        ? target.getCustomName().getString()
                        : String.format("巨人(%.0fx)", target.getGiantessScale());

                switch (msg.actionId) {
                    case ACTION_SELECT_BIND -> {
                        if (!controller.isEmpty()) {
                            GiantessControllerItem.setSelected(controller, target.getUUID(), label);
                        }
                        player.displayClientMessage(Component.literal("§b[控制终端] 已锁定控制目标：" + label), true);
                    }
                    case ACTION_SET_SCALE -> {
                        target.setGiantessScale(msg.floatValue);
                        if (!controller.isEmpty()) {
                            String updated = target.hasCustomName() && target.getCustomName() != null
                                    ? target.getCustomName().getString()
                                    : String.format("巨人(%.0fx)", target.getGiantessScale());
                            GiantessControllerItem.setSelected(controller, target.getUUID(), updated);
                        }
                        player.displayClientMessage(Component.literal(String.format(
                                "§d[控制终端] 体型已设为 %.1fx（约 %d 格高）",
                                target.getGiantessScale(), Math.round(target.getGiantessScale() * 2.0F))), true);
                    }
                    case ACTION_SET_SOUND -> {
                        target.setFootstepSoundScale(msg.floatValue);
                        player.displayClientMessage(Component.literal(msg.floatValue <= 0.001F
                                ? "§7[控制终端] 已静音该实体脚步声"
                                : String.format("§a[控制终端] 脚步声倍率设为 %.1fx（传播半径约 %.0f 格）",
                                target.getFootstepSoundScale(), target.getFootstepHearingRadiusBlocks())), true);
                    }
                    case ACTION_GOTO_LOOK -> {
                        HitResult hit = player.pick(240.0D, 0.0F, false);
                        Vec3 dest = hit.getLocation();
                        target.setCommandGotoTarget(dest);
                        player.displayClientMessage(Component.literal(String.format(
                                "§b[控制终端] %s 正在大步前往 (%.0f, %.0f, %.0f)", label, dest.x, dest.y, dest.z)), true);
                    }
                    case ACTION_TOGGLE_FOLLOW -> {
                        boolean following = target.toggleFollowPlayer(player);
                        player.displayClientMessage(Component.literal(following
                                ? "§a[控制终端] " + label + " 已开启跟随"
                                : "§7[控制终端] " + label + " 已关闭跟随"), true);
                    }
                    case ACTION_STOP -> {
                        target.stopMovement();
                        player.displayClientMessage(Component.literal("§e[控制终端] " + label + " 已停止移动"), true);
                    }
                    case ACTION_GRAB -> {
                        target.startGrabbing(player);
                        player.displayClientMessage(Component.literal("§e[控制终端] " + label + " 正在伸手抓你"), true);
                    }
                    case ACTION_RELEASE -> {
                        target.startPlacingDown();
                        player.displayClientMessage(Component.literal("§a[控制终端] " + label + " 正在将你温柔放下"), true);
                    }
                    case ACTION_THROW -> {
                        target.releaseImmediately(true);
                        player.displayClientMessage(Component.literal("§b[控制终端] " + label + " 已将你抛出！"), true);
                    }
                    case ACTION_CLIMB -> {
                        boolean ok = target.tryStartMantleClimb(target.yBodyRot);
                        player.displayClientMessage(Component.literal(ok
                                ? "§6[控制终端] " + label + " 正在双手撑地爬上高台..."
                                : "§7[控制终端] 周围未找到手臂可达的实心高地台沿"), true);
                    }
                    case ACTION_TP_TO_PLAYER -> {
                        Vec3 look = Vec3.directionFromRotation(0.0F, player.getYRot());
                        double offset = Math.max(8.0D, target.getGiantessScale() * 0.75D);
                        double tx = player.getX() + look.x * offset;
                        double tz = player.getZ() + look.z * offset;
                        target.teleportSafelyTo(tx, player.getY(), tz);
                        player.displayClientMessage(Component.literal("§a[控制终端] 已将 " + label + " 传送到你前方"), true);
                    }
                    case ACTION_TP_PLAYER_TO_HER -> {
                        Vec3 front = Vec3.directionFromRotation(0.0F, target.yBodyRot);
                        double dist = Math.max(8.0D, target.getGiantessScale() * 1.35D);
                        double px = target.getX() + front.x * dist;
                        double py = target.getY() + target.getGiantessScale() * 0.85D;
                        double pz = target.getZ() + front.z * dist;
                        player.teleportTo(level, px, py, pz, player.getYRot(), player.getXRot());
                        player.displayClientMessage(Component.literal("§b[控制终端] 已将你传送至 " + label + " 前方观察位"), true);
                    }
                    case ACTION_DELETE -> {
                        target.releaseImmediately(false);
                        target.discard();
                        if (!controller.isEmpty() && target.getUUID().equals(GiantessControllerItem.getSelectedUuid(controller))) {
                            GiantessControllerItem.clearSelected(controller);
                        }
                        player.displayClientMessage(Component.literal("§c[控制终端] 已删除实体：" + label), true);
                    }
                    case ACTION_SET_MODEL -> {
                        String preset = GiantessDummyEntity.getModelPresetByIndex(Math.round(msg.floatValue));
                        target.setModelPreset(preset);
                        player.displayClientMessage(Component.literal(
                                "§d[控制终端] " + label + " 模型外观已切换为："
                                        + GiantessDummyEntity.getModelPresetDisplayName(preset)), true);
                    }
                    case ACTION_SET_PACE -> {
                        int pace = Math.round(msg.floatValue);
                        target.setPaceMode(pace);
                        player.displayClientMessage(Component.literal(
                                "§b[控制终端] " + label + " 步伐模式已切换为："
                                        + GiantessDummyEntity.getPaceModeDisplayName(target.getPaceMode())), true);
                    }
                    case ACTION_RUSH_LOOK -> {
                        HitResult hit = player.pick(320.0D, 0.0F, false);
                        Vec3 dest = hit.getLocation();
                        target.setCommandRushTarget(dest);
                        player.displayClientMessage(Component.literal(String.format(
                                "§6[控制终端] %s 正在以压迫大步(A类)全力奔袭前往 (%.0f, %.0f, %.0f)",
                                label, dest.x, dest.y, dest.z)), true);
                    }
                    case ACTION_SET_POSTURE -> {
                        int posture = Math.round(msg.floatValue);
                        target.setPosture(posture);
                        player.displayClientMessage(Component.literal(
                                "§d[控制终端] " + label + " 姿态已切换为："
                                        + GiantessDummyEntity.getPostureDisplayName(target.getPosture())), true);
                    }
                    case ACTION_PLACE_SHOULDER -> {
                        target.startPlacingOnShoulder(player);
                        player.displayClientMessage(Component.literal(
                                "§d[控制终端] " + label + " 正在将你温柔放到肩膀上（放上后可自由活动！）"), true);
                    }
                    default -> {
                    }
                }

                if (msg.refreshGui) {
                    sendGiantessListTo(player, false);
                }
            });
            ctx.setPacketHandled(true);
        }
    }
}
