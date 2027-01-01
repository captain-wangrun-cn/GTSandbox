package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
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

import work.wstudio.gtsandbox.Config;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.ClientPacketHandler;
import work.wstudio.gtsandbox.entity.FootstepSafetyAvoidance;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.GiantessPhysicsEvents;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.GiantessRegistrySavedData;
import work.wstudio.gtsandbox.world.GiantessStompFeedback;
import work.wstudio.gtsandbox.world.StompDamageRules;
import work.wstudio.gtsandbox.world.StoryStateSavedData;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * GTSandbox 双端网络通信频道（严格隔离客户端类引用，服务于控制终端实体管理与快捷行为执行）。
 */
public final class ModNetwork {

    private static final String PROTOCOL_VERSION = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(

            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "main"),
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
    public static final int ACTION_TOGGLE_THROW_FALL_DAMAGE = 19;
    public static final int ACTION_TOGGLE_STOMP_DAMAGE = 20;
    public static final int ACTION_TOGGLE_STOMP_OWNER = 21;
    public static final int ACTION_TOGGLE_STOMP_FRIENDLY = 22;
    public static final int ACTION_TOGGLE_STOMP_NEUTRAL = 23;
    public static final int ACTION_TOGGLE_STOMP_HOSTILE = 24;
    public static final int ACTION_TOGGLE_STOMP_OTHER_PLAYERS = 25;
    public static final int ACTION_CLAIM_OWNER = 26;
    public static final int ACTION_SET_STOMP_DAMAGE_MULTIPLIER = 27;
    public static final int ACTION_TOGGLE_VISION = 28;
    public static final int ACTION_SET_AVOIDANCE_MODE = 29;
    public static final int ACTION_SET_DESTRUCTION_LEVEL = 30;
    public static final int ACTION_TOGGLE_PROTECT_BUILDINGS = 31;
    public static final int ACTION_TOGGLE_FULL_BODY_DESTRUCTION = 32;
    public static final int ACTION_STOMP_LOOK = 33;
    public static final int ACTION_CRUSH_LOOK = 34;
    public static final int ACTION_PALM_SLAM_LOOK = 35;
    public static final int ACTION_TOGGLE_DIRECTED_FOLLOW_GLOBAL = 36;
    public static final int ACTION_PREPARE_THROW = 37;
    public static final int ACTION_PICKUP = 38;
    public static final int ACTION_HOP_DOWN = 39;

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

        CHANNEL.registerMessage(nextPacketId++,
                C2SGrabAimConfirmPacket.class,
                C2SGrabAimConfirmPacket::encode,
                C2SGrabAimConfirmPacket::decode,
                C2SGrabAimConfirmPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                C2SBodyClimbStatePacket.class,
                C2SBodyClimbStatePacket::encode,
                C2SBodyClimbStatePacket::decode,
                C2SBodyClimbStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                S2CBodyClimbStatePacket.class,
                S2CBodyClimbStatePacket::encode,
                S2CBodyClimbStatePacket::decode,
                S2CBodyClimbStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(nextPacketId++,
                S2CThrowLaunchPacket.class,
                S2CThrowLaunchPacket::encode,
                S2CThrowLaunchPacket::decode,
                S2CThrowLaunchPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(nextPacketId++,
                S2CArmPlaceGracePacket.class,
                S2CArmPlaceGracePacket::encode,
                S2CArmPlaceGracePacket::decode,
                S2CArmPlaceGracePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(nextPacketId++,
                C2SGiantessSetModelPacket.class,
                C2SGiantessSetModelPacket::encode,
                C2SGiantessSetModelPacket::decode,
                C2SGiantessSetModelPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                C2SSyncModelRigPacket.class,
                C2SSyncModelRigPacket::encode,
                C2SSyncModelRigPacket::decode,
                C2SSyncModelRigPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                C2SPointCommandPacket.class,
                C2SPointCommandPacket::encode,
                C2SPointCommandPacket::decode,
                C2SPointCommandPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                C2SRadialCommandPacket.class,
                C2SRadialCommandPacket::encode,
                C2SRadialCommandPacket::decode,
                C2SRadialCommandPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                C2SPlaceCommandPacket.class,
                C2SPlaceCommandPacket::encode,
                C2SPlaceCommandPacket::decode,
                C2SPlaceCommandPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(nextPacketId++,
                C2SThrowDirectionPacket.class,
                C2SThrowDirectionPacket::encode,
                C2SThrowDirectionPacket::decode,
                C2SThrowDirectionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        nextPacketId = AddonNetworkPackets.registerAll(CHANNEL, nextPacketId);
        nextPacketId = PoseStudioPackets.registerAll(CHANNEL, nextPacketId);
        nextPacketId = AcousticSoundPackets.registerAll(CHANNEL, nextPacketId);
        nextPacketId = EntitySquashPackets.registerAll(CHANNEL, nextPacketId);
    }

    public static void sendThrowLaunchTo(ServerPlayer player, int giantessEntityId,
                                         Vec3 launchPos, Vec3 launchVel,
                                         GiantessPhysicsEvents.BallisticProfile profile) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new S2CThrowLaunchPacket(
                        giantessEntityId,
                        launchPos.x, launchPos.y, launchPos.z,
                        launchVel.x, launchVel.y, launchVel.z,
                        profile.ballisticTicks(),
                        profile.horizDrag(),
                        profile.effectiveGravity(),
                        profile.vertDrag()
                ));
    }

    public static void sendArmPlaceGraceTo(ServerPlayer player, int giantessEntityId,
                                           int durationTicks, boolean fullBody) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new S2CArmPlaceGracePacket(giantessEntityId, durationTicks, fullBody));
    }

    /**
     * 服务端：汇总当前维度所有已加载的巨大娘实体并推送给客户端控制面板。
     */
    public static void sendGiantessListTo(ServerPlayer player, boolean openGui) {
        ServerLevel level = player.serverLevel();
        ItemStack controller = findHeldController(player);
        boolean survivalMode = isSurvivalController(controller);

        GiantessRegistrySavedData registry = GiantessRegistrySavedData.get(level);
        boolean storyLocked = StoryStateSavedData.isStoryLocked(level);
        Set<UUID> loadedIds = new HashSet<>();
        List<GiantessSummary> summaries = new ArrayList<>();

        for (Entity entity : level.getAllEntities()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            registry.record(giantess);
            loadedIds.add(giantess.getUUID());
            // 生存契约控制器仅展示自己已认领的伙伴，不泄露他人或无主实体列表
            if (survivalMode && !giantess.isOwner(player)) {
                continue;
            }
            String label = giantess.hasCustomName() && giantess.getCustomName() != null
                    ? giantess.getCustomName().getString()
                    : ("巨人 #" + (summaries.size() + 1));
            summaries.add(new GiantessSummary(
                    giantess.getUUID(),
                    label,
                    giantess.getGiantessScale(),
                    giantess.getFootstepSoundScale(),
                    giantess.getModelPreset(),
                    giantess.getPaceMode(),
                    giantess.getPosture(),
                    giantess.isOneShotRushActive(),
                    giantess.getX(), giantess.getY(), giantess.getZ(),
                    Math.sqrt(giantess.distanceToSqr(player)),
                    giantess.isFollowingPlayer(),
                    giantess.hasGotoTarget(),
                    giantess.getGrabState(),
                    giantess.getClimbState(),
                    giantess.getDirectedAttackMode(),
                    giantess.hasOwner(),
                    giantess.isOwner(player),
                    true,
                    giantess.isStoryProtagonist(),
                    storyLocked && giantess.isStoryProtagonist() && !Config.allowDebugDeleteStoryProtagonist,
                    giantess.isIncapacitated()
            ));
        }

        // 合并位于已卸载区块的持久化记录，防止玩家走远后终端误显示“没有巨人”
        for (GiantessRegistrySavedData.Entry entry : registry.getEntries()) {
            if (loadedIds.contains(entry.uuid())) {
                continue;
            }
            if (survivalMode && !entry.isOwner(player.getUUID())) {
                continue;
            }
            double dist = Math.sqrt(
                    (entry.x() - player.getX()) * (entry.x() - player.getX())
                            + (entry.y() - player.getY()) * (entry.y() - player.getY())
                            + (entry.z() - player.getZ()) * (entry.z() - player.getZ())
            );
            summaries.add(new GiantessSummary(
                    entry.uuid(),
                    entry.resolveDisplayName(summaries.size() + 1),
                    entry.scale(),
                    entry.soundScale(),
                    entry.modelPreset(),
                    entry.paceMode(),
                    entry.posture(),
                    entry.rushing(),
                    entry.x(), entry.y(), entry.z(),
                    dist,
                    entry.following(),
                    entry.hasGoto(),
                    GiantessDummyEntity.GRAB_IDLE,
                    GiantessDummyEntity.CLIMB_NONE,
                    GiantessDirectedAttackController.MODE_NONE,
                    entry.ownerUuid() != null,
                    entry.isOwner(player.getUUID()),
                    false,
                    entry.storyProtagonist(),
                    storyLocked && entry.storyProtagonist() && !Config.allowDebugDeleteStoryProtagonist,
                    false
            ));
        }

        summaries.sort(Comparator.comparingDouble(GiantessSummary::distance));

        UUID selected = controller.isEmpty() ? null : GiantessControllerItem.getSelectedUuid(controller);
        int quickMode = controller.isEmpty() ? GiantessControllerItem.MODE_GOTO : GiantessControllerItem.getQuickMode(controller);
        if (survivalMode && quickMode == GiantessControllerItem.MODE_TP_LOOK) {
            quickMode = GiantessControllerItem.MODE_GOTO;
            GiantessControllerItem.setQuickMode(controller, quickMode);
        }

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
            if (!controller.isEmpty()) {
                if (selected != null) {
                    GiantessControllerItem.setSelected(controller, selected, summaries.get(0).label());
                } else if (survivalMode) {
                    GiantessControllerItem.clearSelected(controller);
                }
            }
        }

        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new S2CGiantessListPacket(summaries, selected, quickMode, openGui,
                        GiantessDummyEntity.enableThrowFallDamage,
                        StompDamageRules.snapshot(),
                        GiantessVisionSystem.enabled,
                        FootstepSafetyAvoidance.globalMode.getId(),
                        GiantessDestructionEngine.destructionLevel.getLevel(),
                        GiantessDestructionEngine.enableFullBodyDestruction,
                        GiantessDestructionEngine.directedStompFollowGlobal,
                        GiantessStompFeedback.protectBuildings,
                        survivalMode));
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

    /**
     * 判断手持控制器是否为受限生存契约控制器。
     */
    public static boolean isSurvivalController(ItemStack stack) {
        return stack.getItem() instanceof GiantessControllerItem controller && controller.isSurvivalMode();
    }

    /**
     * 判断指定动作 ID 是否允许通过生存契约控制器触发。
     */
    private static boolean isActionAllowedInSurvival(int actionId) {
        return switch (actionId) {
            case ACTION_SELECT_BIND,
                    ACTION_SET_QUICK_MODE,
                    ACTION_SET_SOUND,
                    ACTION_GOTO_LOOK,
                    ACTION_TOGGLE_FOLLOW,
                    ACTION_STOP,
                    ACTION_GRAB,
                    ACTION_RELEASE,
                    ACTION_THROW,
                    ACTION_PREPARE_THROW,
                    ACTION_PICKUP,
                    ACTION_CLIMB,
                    ACTION_SET_PACE,
                    ACTION_RUSH_LOOK,
                    ACTION_SET_POSTURE,
                    ACTION_PLACE_SHOULDER,
                    ACTION_STOMP_LOOK,
                    ACTION_CRUSH_LOOK,
                    ACTION_PALM_SLAM_LOOK -> true;
            default -> false;
        };
    }

    private static Component getControllerTagComponent(boolean survivalMode) {
        return Component.translatable(survivalMode ? "gtsandbox.tag.survival" : "gtsandbox.tag.creative");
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
            boolean openGui,
            boolean throwFallDamage,
            StompDamageRules.Snapshot stompRules,
            boolean visionEnabled,
            int avoidanceModeId,
            int destructionLevelId,
            boolean fullBodyDestruction,
            boolean directedStompFollowGlobal,
            boolean protectBuildings,
            boolean survivalMode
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
            buf.writeBoolean(msg.throwFallDamage);
            msg.stompRules.write(buf);
            buf.writeBoolean(msg.visionEnabled);
            buf.writeVarInt(msg.avoidanceModeId);
            buf.writeVarInt(msg.destructionLevelId);
            buf.writeBoolean(msg.fullBodyDestruction);
            buf.writeBoolean(msg.directedStompFollowGlobal);
            buf.writeBoolean(msg.protectBuildings);
            buf.writeBoolean(msg.survivalMode);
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
            boolean fallDamage = buf.readBoolean();
            StompDamageRules.Snapshot stomp = StompDamageRules.Snapshot.read(buf);
            boolean vision = buf.readBoolean();
            int avoidId = buf.readVarInt();
            int destrId = buf.readVarInt();
            boolean fullBody = buf.readBoolean();
            boolean directedFollowGlobal = buf.readBoolean();
            boolean protect = buf.readBoolean();
            boolean survival = buf.readBoolean();
            return new S2CGiantessListPacket(list, sel, mode, open, fallDamage, stomp,
                    vision, avoidId, destrId, fullBody, directedFollowGlobal, protect, survival);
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
                boolean survivalMode = isSurvivalController(controller);
                Component tag = getControllerTagComponent(survivalMode);

                // 服务端权威鉴权：生存契约控制器禁止一切调试、传送、缩放、改模、删除与全服规则修改
                if (survivalMode && !isActionAllowedInSurvival(msg.actionId)) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.action.survival_forbidden", tag), true);
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }

                if (msg.actionId == ACTION_SET_QUICK_MODE) {
                    int mode = Math.round(msg.floatValue);
                    if (!controller.isEmpty()) {
                        if (survivalMode && mode == GiantessControllerItem.MODE_TP_LOOK) {
                            player.displayClientMessage(
                                    Component.translatable("gtsandbox.message.action.survival_no_tp", tag), true);
                        } else {
                            GiantessControllerItem.setQuickMode(controller, mode);
                        }
                    } else {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.action.hold_controller", tag), true);
                    }
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }

                if (msg.actionId == ACTION_TOGGLE_THROW_FALL_DAMAGE) {
                    if (!player.hasPermissions(2)) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.action.op_required", tag), true);
                        if (msg.refreshGui) {
                            sendGiantessListTo(player, false);
                        }
                        return;
                    }
                    boolean nextState = !GiantessDummyEntity.enableThrowFallDamage;
                    Config.setThrowFallDamage(nextState);
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }

                if (handleStompRuleAction(player, tag, msg.actionId, msg.floatValue, msg.refreshGui)) {
                    return;
                }

                if (handleSandboxRuleAction(player, tag, msg.actionId, msg.floatValue, msg.refreshGui)) {
                    return;
                }

                GiantessDummyEntity target = resolveTargetGiantess(level, msg.targetUuid);
                if (target == null) {
                    if (handleUnloadedGiantessAction(player, level, controller, survivalMode, tag, msg)) {
                        return;
                    }
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.action.not_found", tag), true);
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }

                String label = target.hasCustomName() && target.getCustomName() != null
                        ? target.getCustomName().getString()
                        : String.format("巨人(%.0fx)", target.getGiantessScale());

                // 生存契约控制器二次归属校验：仅允许操作已认领伙伴（选中绑定时允许认领无主实体）
                if (survivalMode) {
                    boolean canBindUnowned = msg.actionId == ACTION_SELECT_BIND && !target.hasOwner();
                    if (!target.isOwner(player) && !canBindUnowned) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.action.not_contracted_target", tag, label),
                                true);
                        if (msg.refreshGui) {
                            sendGiantessListTo(player, false);
                        }
                        return;
                    }
                }

                switch (msg.actionId) {
                    case ACTION_SELECT_BIND -> {
                        target.assignOwnerIfAbsent(player);
                        if (!controller.isEmpty()) {
                            GiantessControllerItem.setSelected(controller, target.getUUID(), label);
                        }
                    }
                    case ACTION_CLAIM_OWNER -> {
                        if (target.hasOwner() && !target.isOwner(player) && !player.hasPermissions(2)) {
                            player.displayClientMessage(
                                    Component.translatable("gtsandbox.message.action.owned_by_other"), true);
                        } else {
                            target.setOwnerUuid(player.getUUID());
                        }
                    }
                    case ACTION_SET_SCALE -> {
                        target.setGiantessScale(msg.floatValue);
                        if (!controller.isEmpty()) {
                            String updated = target.hasCustomName() && target.getCustomName() != null
                                    ? target.getCustomName().getString()
                                    : String.format("巨人(%.0fx)", target.getGiantessScale());
                            GiantessControllerItem.setSelected(controller, target.getUUID(), updated);
                        }
                    }
                    case ACTION_SET_SOUND -> {
                        target.setFootstepSoundScale(msg.floatValue);
                    }
                    case ACTION_GOTO_LOOK -> {
                        HitResult hit = player.pick(600.0D, 0.0F, false);
                        Vec3 dest = hit.getLocation();
                        target.setCommandGotoTarget(dest);
                    }
                    case ACTION_TOGGLE_FOLLOW -> {
                        target.toggleFollowPlayer(player);
                    }
                    case ACTION_STOP -> {
                        target.stopMovement();
                    }
                    case ACTION_GRAB -> {
                        target.startGrabbing(player);
                    }
                    case ACTION_PICKUP -> {
                        target.startPickingUp(player);
                    }
                    case ACTION_RELEASE -> {
                        target.startPlacingDown();
                    }
                    case ACTION_THROW -> {
                        target.releaseImmediately(true);
                    }
                    case ACTION_PREPARE_THROW -> {
                        target.startPrepareThrow(player);
                    }
                    case ACTION_CLIMB -> {
                        boolean ok = target.tryStartMantleClimb(target.yBodyRot);
                        if (!ok) {
                            player.displayClientMessage(
                                    Component.translatable("gtsandbox.message.action.climb_no_ledge"), true);
                        }
                    }
                    case ACTION_TP_TO_PLAYER -> {
                        Vec3 look = Vec3.directionFromRotation(0.0F, player.getYRot());
                        double offset = Math.max(8.0D, target.getGiantessScale() * 0.75D);
                        double tx = player.getX() + look.x * offset;
                        double tz = player.getZ() + look.z * offset;
                        target.teleportSafelyTo(tx, player.getY(), tz);
                    }
                    case ACTION_TP_PLAYER_TO_HER -> {
                        Vec3 front = Vec3.directionFromRotation(0.0F, target.yBodyRot);
                        double dist = Math.max(8.0D, target.getGiantessScale() * 1.35D);
                        double px = target.getX() + front.x * dist;
                        double py = target.getY() + target.getGiantessScale() * 0.85D;
                        double pz = target.getZ() + front.z * dist;
                        player.teleportTo(level, px, py, pz, player.getYRot(), player.getXRot());
                    }
                    case ACTION_DELETE -> {
                        if (StoryStateSavedData.isStoryLocked(level)
                                && target.isStoryProtagonist()
                                && !Config.allowDebugDeleteStoryProtagonist) {
                            player.displayClientMessage(
                                    Component.translatable("gtsandbox.gui.control.delete.story_blocked"), true);
                            break;
                        }
                        target.releaseImmediately(false);
                        target.discard();
                        if (!controller.isEmpty() && target.getUUID().equals(GiantessControllerItem.getSelectedUuid(controller))) {
                            GiantessControllerItem.clearSelected(controller);
                        }
                    }
                    case ACTION_SET_MODEL -> {
                        String preset = GiantessDummyEntity.getModelPresetByIndex(Math.round(msg.floatValue));
                        target.setModelPreset(preset);
                    }
                    case ACTION_SET_PACE -> {
                        int pace = Math.round(msg.floatValue);
                        target.setPaceMode(pace);
                    }
                    case ACTION_RUSH_LOOK -> {
                        HitResult hit = player.pick(800.0D, 0.0F, false);
                        Vec3 dest = hit.getLocation();
                        target.setCommandRushTarget(dest);
                    }
                    case ACTION_SET_POSTURE -> {
                        int posture = Math.round(msg.floatValue);
                        target.setPosture(posture);
                    }
                    case ACTION_PLACE_SHOULDER -> {
                        target.startPlacingOnShoulder(player);
                    }
                    case ACTION_STOMP_LOOK -> {
                        GiantessControllerItem.issueDirectedAttackFromLook(
                                player, target, label, GiantessDirectedAttackController.MODE_STOMP_SINGLE, 320.0D);
                    }
                    case ACTION_CRUSH_LOOK -> {
                        GiantessControllerItem.issueDirectedAttackFromLook(
                                player, target, label, GiantessDirectedAttackController.MODE_STOMP_MULTI, 320.0D);
                    }
                    case ACTION_PALM_SLAM_LOOK -> {
                        GiantessControllerItem.issueDirectedAttackFromLook(
                                player, target, label, GiantessDirectedAttackController.MODE_PALM_SLAM, 320.0D);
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

        /**
         * 处理位于已卸载区块的远距巨大娘操作（来自 {@link GiantessRegistrySavedData}）：
         * - 创造终端支持远程「传送到GTS」「临时加载源区块并将GTS传送到面前」「删除记录」「选中」；
         * - 其余需要活体实时执行的操作给出友好距离提示，避免误报“实体不存在”。
         */
        private static boolean handleUnloadedGiantessAction(
                ServerPlayer player,
                ServerLevel level,
                ItemStack controller,
                boolean survivalMode,
                Component tag,
                C2SGiantessActionPacket msg
        ) {
            GiantessRegistrySavedData registry = GiantessRegistrySavedData.get(level);
            GiantessRegistrySavedData.Entry entry = registry.getEntry(msg.targetUuid);
            if (entry == null) {
                return false;
            }
            if (survivalMode && !entry.isOwner(player.getUUID())) {
                return false;
            }

            String label = entry.resolveDisplayName(1);
            double dist = Math.sqrt(
                    (entry.x() - player.getX()) * (entry.x() - player.getX())
                            + (entry.y() - player.getY()) * (entry.y() - player.getY())
                            + (entry.z() - player.getZ()) * (entry.z() - player.getZ())
            );

            switch (msg.actionId) {
                case ACTION_SELECT_BIND -> {
                    if (!controller.isEmpty()) {
                        GiantessControllerItem.setSelected(controller, entry.uuid(), label);
                    }
                }
                case ACTION_TP_PLAYER_TO_HER -> {
                    Vec3 front = Vec3.directionFromRotation(0.0F, entry.bodyYawDeg());
                    double offset = Math.max(8.0D, entry.scale() * 1.35D);
                    double px = entry.x() + front.x * offset;
                    double py = entry.y() + entry.scale() * 0.85D;
                    double pz = entry.z() + front.z * offset;
                    player.teleportTo(level, px, py, pz, player.getYRot(), player.getXRot());
                }
                case ACTION_TP_TO_PLAYER -> {
                    GiantessDummyEntity loaded = GiantessRegistrySavedData.forceLoadAndResolve(level, entry);
                    if (loaded == null) {
                        registry.remove(entry.uuid());
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.action.stale_removed", tag, label), true);
                    } else {
                        Vec3 look = Vec3.directionFromRotation(0.0F, player.getYRot());
                        double offset = Math.max(8.0D, loaded.getGiantessScale() * 0.75D);
                        loaded.teleportSafelyTo(
                                player.getX() + look.x * offset,
                                player.getY(),
                                player.getZ() + look.z * offset);
                        registry.record(loaded);
                    }
                }
                case ACTION_DELETE -> {
                    boolean storyLocked = StoryStateSavedData.isStoryLocked(level);
                    if (storyLocked && entry.storyProtagonist() && !Config.allowDebugDeleteStoryProtagonist) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.gui.control.delete.story_blocked"), true);
                        break;
                    }
                    GiantessDummyEntity loaded = GiantessRegistrySavedData.forceLoadAndResolve(level, entry);
                    if (loaded != null) {
                        if (storyLocked && loaded.isStoryProtagonist() && !Config.allowDebugDeleteStoryProtagonist) {
                            player.displayClientMessage(
                                    Component.translatable("gtsandbox.gui.control.delete.story_blocked"), true);
                            break;
                        }
                        loaded.releaseImmediately(false);
                        loaded.discard();
                    }
                    registry.remove(entry.uuid());
                    if (!controller.isEmpty() && entry.uuid().equals(GiantessControllerItem.getSelectedUuid(controller))) {
                        GiantessControllerItem.clearSelected(controller);
                    }
                }
                default -> {
                    String distStr = String.format(java.util.Locale.ROOT, "%.0f", dist);
                    player.displayClientMessage(Component.translatable(
                            survivalMode
                                    ? "gtsandbox.message.action.unloaded_survival"
                                    : "gtsandbox.message.action.unloaded_creative",
                            tag, label, distStr), true);
                }
            }
            if (msg.refreshGui) {
                sendGiantessListTo(player, false);
            }
            return true;
        }

        private static boolean handleStompRuleAction(ServerPlayer player, Component tag, int actionId,
                                                     float floatValue, boolean refreshGui) {
            boolean isStompRule = actionId == ACTION_TOGGLE_STOMP_DAMAGE
                    || actionId == ACTION_SET_STOMP_DAMAGE_MULTIPLIER
                    || actionId == ACTION_TOGGLE_STOMP_OWNER
                    || actionId == ACTION_TOGGLE_STOMP_FRIENDLY
                    || actionId == ACTION_TOGGLE_STOMP_NEUTRAL
                    || actionId == ACTION_TOGGLE_STOMP_HOSTILE
                    || actionId == ACTION_TOGGLE_STOMP_OTHER_PLAYERS;
            if (!isStompRule) {
                return false;
            }
            if (!player.hasPermissions(2)) {
                player.displayClientMessage(
                        Component.translatable("gtsandbox.message.action.op_required", tag), true);
                if (refreshGui) {
                    sendGiantessListTo(player, false);
                }
                return true;
            }
            if (actionId == ACTION_TOGGLE_STOMP_DAMAGE) {
                Config.setStompDamageEnabled(!StompDamageRules.enableStompDamage);
            } else if (actionId == ACTION_SET_STOMP_DAMAGE_MULTIPLIER) {
                Config.setStompDamageMultiplier(floatValue);
            } else {
                StompDamageRules.Category category = switch (actionId) {
                    case ACTION_TOGGLE_STOMP_OWNER -> StompDamageRules.Category.OWNER;
                    case ACTION_TOGGLE_STOMP_FRIENDLY -> StompDamageRules.Category.FRIENDLY;
                    case ACTION_TOGGLE_STOMP_NEUTRAL -> StompDamageRules.Category.NEUTRAL;
                    case ACTION_TOGGLE_STOMP_HOSTILE -> StompDamageRules.Category.HOSTILE;
                    case ACTION_TOGGLE_STOMP_OTHER_PLAYERS -> StompDamageRules.Category.OTHER_PLAYER;
                    default -> null;
                };
                if (category == null) {
                    return false;
                }
                Config.setStompDamageCategory(category, !StompDamageRules.isCategoryEnabled(category));
            }
            if (refreshGui) {
                sendGiantessListTo(player, false);
            }
            return true;
        }

        private static boolean handleSandboxRuleAction(ServerPlayer player, Component tag, int actionId,
                                                       float floatValue, boolean refreshGui) {
            boolean isSandboxRule = actionId == ACTION_TOGGLE_VISION
                    || actionId == ACTION_SET_AVOIDANCE_MODE
                    || actionId == ACTION_SET_DESTRUCTION_LEVEL
                    || actionId == ACTION_TOGGLE_PROTECT_BUILDINGS
                    || actionId == ACTION_TOGGLE_FULL_BODY_DESTRUCTION
                    || actionId == ACTION_TOGGLE_DIRECTED_FOLLOW_GLOBAL;
            if (!isSandboxRule) {
                return false;
            }
            if (!player.hasPermissions(2)) {
                player.displayClientMessage(
                        Component.translatable("gtsandbox.message.action.op_required", tag), true);
                if (refreshGui) {
                    sendGiantessListTo(player, false);
                }
                return true;
            }
            if (actionId == ACTION_TOGGLE_VISION) {
                Config.setVisionSystemEnabled(!GiantessVisionSystem.enabled);
            } else if (actionId == ACTION_SET_AVOIDANCE_MODE) {
                FootstepSafetyAvoidance.AvoidanceMode next =
                        FootstepSafetyAvoidance.AvoidanceMode.byId(Math.round(floatValue));
                Config.setFootstepAvoidanceMode(next);
            } else if (actionId == ACTION_SET_DESTRUCTION_LEVEL) {
                GiantessDestructionEngine.DestructionLevel next =
                        GiantessDestructionEngine.DestructionLevel.byLevel(Math.round(floatValue));
                Config.setDestructionLevel(next);
            } else if (actionId == ACTION_TOGGLE_PROTECT_BUILDINGS) {
                Config.setProtectBuildings(!GiantessStompFeedback.protectBuildings);
            } else if (actionId == ACTION_TOGGLE_FULL_BODY_DESTRUCTION) {
                Config.setFullBodyDestructionEnabled(!GiantessDestructionEngine.enableFullBodyDestruction);
            } else if (actionId == ACTION_TOGGLE_DIRECTED_FOLLOW_GLOBAL) {
                Config.setDirectedStompFollowGlobal(!GiantessDestructionEngine.directedStompFollowGlobal);
            } else {
                return false;
            }
            if (refreshGui) {
                sendGiantessListTo(player, false);
            }
            return true;
        }
    }

    /**
     * 客户端确认【放到目标地点】或【蓄力丢向目标地点】后发往服务端执行。
     */
    public record C2SGrabAimConfirmPacket(
            int giantessEntityId,
            boolean isThrow,
            double targetX,
            double targetY,
            double targetZ
    ) {
        public static void encode(C2SGrabAimConfirmPacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.giantessEntityId);
            buf.writeBoolean(msg.isThrow);
            buf.writeDouble(msg.targetX);
            buf.writeDouble(msg.targetY);
            buf.writeDouble(msg.targetZ);
        }

        public static C2SGrabAimConfirmPacket decode(FriendlyByteBuf buf) {
            return new C2SGrabAimConfirmPacket(
                    buf.readVarInt(),
                    buf.readBoolean(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readDouble()
            );
        }

        public static void handle(C2SGrabAimConfirmPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null) {
                    return;
                }
                Entity ent = player.serverLevel().getEntity(msg.giantessEntityId);
                if (!(ent instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                    return;
                }
                if (giantess.getGrabbedEntity() != player || giantess.getGrabState() != GiantessDummyEntity.GRAB_HOLDING) {
                    return;
                }
                Vec3 dest = new Vec3(msg.targetX, msg.targetY, msg.targetZ);
                if (msg.isThrow) {
                    giantess.startWindupThrowTo(dest);
                } else {
                    giantess.startWalkAndPlaceAt(dest);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 玩家在巨娘身上攀爬及顶沿翻越时同步给服务端：
     * - 攀爬中清零摔伤、重置滞空防踢计数并广播给周围玩家呈现第三人称攀爬动画；
     * - 抵达边缘自动翻越站上顶面时，携带合法翻越落点让服务端同步落位并 {@code resetPosition()}，
     *   彻底根治客户端翻上去后被服务端 {@code moved wrongly!} 拦截拉回地面的问题！
     */
    public record C2SBodyClimbStatePacket(
            boolean climbing,
            float phase,
            float surfaceYawDeg,
            float surfacePitchDeg,
            float moveIntensity,
            float lateralRatio,
            boolean hasMantlePos,
            double mantleX,
            double mantleY,
            double mantleZ
    ) {
        public C2SBodyClimbStatePacket(
                boolean climbing,
                float phase,
                float surfaceYawDeg,
                float surfacePitchDeg,
                float moveIntensity,
                float lateralRatio
        ) {
            this(climbing, phase, surfaceYawDeg, surfacePitchDeg, moveIntensity, lateralRatio,
                    false, 0.0D, 0.0D, 0.0D);
        }

        public static void encode(C2SBodyClimbStatePacket msg, FriendlyByteBuf buf) {
            buf.writeBoolean(msg.climbing);
            buf.writeFloat(msg.phase);
            buf.writeFloat(msg.surfaceYawDeg);
            buf.writeFloat(msg.surfacePitchDeg);
            buf.writeFloat(msg.moveIntensity);
            buf.writeFloat(msg.lateralRatio);
            buf.writeBoolean(msg.hasMantlePos);
            if (msg.hasMantlePos) {
                buf.writeDouble(msg.mantleX);
                buf.writeDouble(msg.mantleY);
                buf.writeDouble(msg.mantleZ);
            }
        }

        public static C2SBodyClimbStatePacket decode(FriendlyByteBuf buf) {
            boolean climbing = buf.readBoolean();
            float phase = buf.readFloat();
            float yaw = buf.readFloat();
            float pitch = buf.readFloat();
            float moveIntensity = buf.readFloat();
            float lateralRatio = buf.readFloat();
            boolean hasMantle = buf.readBoolean();
            double mx = 0.0D;
            double my = 0.0D;
            double mz = 0.0D;
            if (hasMantle) {
                mx = buf.readDouble();
                my = buf.readDouble();
                mz = buf.readDouble();
            }
            return new C2SBodyClimbStatePacket(
                    climbing, phase, yaw, pitch, moveIntensity, lateralRatio, hasMantle, mx, my, mz);
        }

        public static void handle(C2SBodyClimbStatePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null) {
                    return;
                }
                boolean wasClimbing = BodyClimbStateRegistry.isClimbing(player);
                BodyClimbStateRegistry.setServerClimbing(player.getUUID(), msg.climbing);
                if (msg.climbing) {
                    player.fallDistance = 0.0F;
                    player.connection.resetPosition();
                } else if (msg.hasMantlePos && wasClimbing) {
                    // 服务端合法性校验：仅接受攀爬结束瞬间 3.2 格以内的无世界方块穿模翻越落点
                    double dx = msg.mantleX - player.getX();
                    double dy = msg.mantleY - player.getY();
                    double dz = msg.mantleZ - player.getZ();
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (Double.isFinite(distSq) && distSq <= 10.24D && dy >= -1.0D && dy <= 2.6D) {
                        if (player.level().noCollision(player, player.getBoundingBox().move(dx, dy, dz))) {
                            player.setPos(msg.mantleX, msg.mantleY, msg.mantleZ);
                            player.setOnGround(true);
                            player.fallDistance = 0.0F;
                            player.connection.resetPosition();
                        }
                    }
                }
                CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> player),
                        new S2CBodyClimbStatePacket(
                                player.getUUID(),
                                msg.climbing,
                                msg.phase,
                                msg.surfaceYawDeg,
                                msg.surfacePitchDeg,
                                msg.moveIntensity,
                                msg.lateralRatio));
            });
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 服务端广播其他玩家的巨娘身体攀爬视觉状态给客户端（用于第三人称与联机攀爬动作同步）。
     */
    public record S2CBodyClimbStatePacket(
            UUID playerUuid,
            boolean climbing,
            float phase,
            float surfaceYawDeg,
            float surfacePitchDeg,
            float moveIntensity,
            float lateralRatio
    ) {
        public static void encode(S2CBodyClimbStatePacket msg, FriendlyByteBuf buf) {
            buf.writeUUID(msg.playerUuid);
            buf.writeBoolean(msg.climbing);
            buf.writeFloat(msg.phase);
            buf.writeFloat(msg.surfaceYawDeg);
            buf.writeFloat(msg.surfacePitchDeg);
            buf.writeFloat(msg.moveIntensity);
            buf.writeFloat(msg.lateralRatio);
        }

        public static S2CBodyClimbStatePacket decode(FriendlyByteBuf buf) {
            return new S2CBodyClimbStatePacket(
                    buf.readUUID(),
                    buf.readBoolean(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat());
        }

        public static void handle(S2CBodyClimbStatePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> BodyClimbStateRegistry.setClientState(
                            msg.playerUuid,
                            msg.climbing,
                            msg.phase,
                            msg.surfaceYawDeg,
                            msg.surfacePitchDeg,
                            msg.moveIntensity,
                            msg.lateralRatio)));
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 巨娘蓄力抛飞玩家时由服务端直推客户端权威发射包：
     * 立刻赋予完整抛射初速度、自适应高空弹道阻力/重力曲线与自身 OBB 碰撞豁免期，
     * 彻底解决单机/联机客户端滞后把玩家初速度清零或弹道失配的问题！
     */
    public record S2CThrowLaunchPacket(
            int giantessEntityId,
            double x, double y, double z,
            double vx, double vy, double vz,
            int ballisticTicks,
            double horizDrag,
            double effectiveGravity,
            double vertDrag
    ) {
        public static void encode(S2CThrowLaunchPacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.giantessEntityId);
            buf.writeDouble(msg.x);
            buf.writeDouble(msg.y);
            buf.writeDouble(msg.z);
            buf.writeDouble(msg.vx);
            buf.writeDouble(msg.vy);
            buf.writeDouble(msg.vz);
            buf.writeVarInt(msg.ballisticTicks);
            buf.writeDouble(msg.horizDrag);
            buf.writeDouble(msg.effectiveGravity);
            buf.writeDouble(msg.vertDrag);
        }

        public static S2CThrowLaunchPacket decode(FriendlyByteBuf buf) {
            return new S2CThrowLaunchPacket(
                    buf.readVarInt(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readVarInt(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble()
            );
        }

        public static void handle(S2CThrowLaunchPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientPacketHandler.handleThrowLaunch(msg)));
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 巨娘放到世界地面/松手撤掌时同步 OBB 撤离豁免期至客户端，
     * 防止 100x~500x 巨掌或起身时的头/躯干/腿 OBB 在客户端碰撞解算中把玩家顶上高空摔死。
     */
    public record S2CArmPlaceGracePacket(
            int giantessEntityId,
            int durationTicks,
            boolean fullBody
    ) {
        public static void encode(S2CArmPlaceGracePacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.giantessEntityId);
            buf.writeVarInt(msg.durationTicks);
            buf.writeBoolean(msg.fullBody);
        }

        public static S2CArmPlaceGracePacket decode(FriendlyByteBuf buf) {
            return new S2CArmPlaceGracePacket(
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readBoolean()
            );
        }

        public static void handle(S2CArmPlaceGracePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientPacketHandler.handleArmPlaceGrace(msg)));
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 客户端在控制终端切换任意内置或外置模型 ID 时发往服务端持久化并广播同步（同时携带实测 OBB 解剖比例）。
     */
    public record C2SGiantessSetModelPacket(
            @Nullable UUID targetUuid,
            String modelId,
            @Nullable GiantessRigProportions rigProportions,
            boolean refreshGui
    ) {
        public static void encode(C2SGiantessSetModelPacket msg, FriendlyByteBuf buf) {
            buf.writeBoolean(msg.targetUuid != null);
            if (msg.targetUuid != null) {
                buf.writeUUID(msg.targetUuid);
            }
            buf.writeUtf(msg.modelId == null ? GiantessDummyEntity.DEFAULT_MODEL_PRESET : msg.modelId, 128);
            buf.writeBoolean(msg.rigProportions != null);
            if (msg.rigProportions != null) {
                msg.rigProportions.write(buf);
            }
            buf.writeBoolean(msg.refreshGui);
        }

        public static C2SGiantessSetModelPacket decode(FriendlyByteBuf buf) {
            UUID uuid = buf.readBoolean() ? buf.readUUID() : null;
            String id = buf.readUtf(128);
            GiantessRigProportions rig = buf.readBoolean() ? GiantessRigProportions.read(buf) : null;
            boolean refresh = buf.readBoolean();
            return new C2SGiantessSetModelPacket(uuid, id, rig, refresh);
        }

        public static void handle(C2SGiantessSetModelPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null) {
                    return;
                }
                if (isSurvivalController(findHeldController(player))) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.model.survival_forbidden"), true);
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }
                GiantessDummyEntity target = resolveTargetGiantess(player.serverLevel(), msg.targetUuid);
                if (target == null) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.model.not_found"), true);
                    if (msg.refreshGui) {
                        sendGiantessListTo(player, false);
                    }
                    return;
                }
                String normalized = GiantessDummyEntity.normalizeModelPreset(msg.modelId);
                target.setModelPreset(normalized);
                if (msg.rigProportions != null) {
                    target.setRigProportions(msg.rigProportions);
                }
                if (msg.refreshGui) {
                    sendGiantessListTo(player, false);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 客户端在渲染旧存档实体、执行 /gtsandbox model set 或热重载外置模型包后，
     * 自动将该外置模型实测的 12 块 OBB 解剖比例补同步至服务端（服务端做合法范围钳制并广播给所有客户端）。
     */
    public record C2SSyncModelRigPacket(
            UUID targetUuid,
            String modelId,
            GiantessRigProportions rigProportions
    ) {
        public static void encode(C2SSyncModelRigPacket msg, FriendlyByteBuf buf) {
            buf.writeUUID(msg.targetUuid);
            buf.writeUtf(msg.modelId, 128);
            msg.rigProportions.write(buf);
        }

        public static C2SSyncModelRigPacket decode(FriendlyByteBuf buf) {
            UUID uuid = buf.readUUID();
            String id = buf.readUtf(128);
            GiantessRigProportions rig = GiantessRigProportions.read(buf);
            return new C2SSyncModelRigPacket(uuid, id, rig);
        }

        public static void handle(C2SSyncModelRigPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null) {
                    return;
                }
                GiantessDummyEntity target = resolveTargetGiantess(player.serverLevel(), msg.targetUuid);
                if (target == null) {
                    return;
                }
                String normalized = GiantessDummyEntity.normalizeModelPreset(msg.modelId);
                if (normalized.equals(target.getModelPreset())) {
                    target.setRigProportions(msg.rigProportions);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 客户端在主面板点击「走到 / 奔袭 / 重踏 / 连踩 / 掌拍」并选定世界坐标或生物后发往服务端执行。
     */
    public record C2SPointCommandPacket(
            UUID targetUuid,
            int mode,
            double x,
            double y,
            double z,
            int targetEntityId,
            boolean hasCustomYaw,
            float customYawDeg
    ) {
        public static final int MODE_GOTO = 0;
        public static final int MODE_RUSH = 1;
        public static final int MODE_STOMP = 2;
        public static final int MODE_CRUSH = 3;
        public static final int MODE_PALM_SLAM = 4;

        public static void encode(C2SPointCommandPacket msg, FriendlyByteBuf buf) {
            buf.writeUUID(msg.targetUuid);
            buf.writeVarInt(msg.mode);
            buf.writeDouble(msg.x);
            buf.writeDouble(msg.y);
            buf.writeDouble(msg.z);
            buf.writeVarInt(msg.targetEntityId);
            buf.writeBoolean(msg.hasCustomYaw);
            buf.writeFloat(msg.customYawDeg);
        }

        public static C2SPointCommandPacket decode(FriendlyByteBuf buf) {
            return new C2SPointCommandPacket(
                    buf.readUUID(),
                    buf.readVarInt(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readVarInt(),
                    buf.readBoolean(),
                    buf.readFloat()
            );
        }

        public static void handle(C2SPointCommandPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null
                        || !Double.isFinite(msg.x)
                        || !Double.isFinite(msg.y)
                        || !Double.isFinite(msg.z)) {
                    return;
                }
                ServerLevel level = player.serverLevel();
                ItemStack controller = findHeldController(player);
                boolean survivalMode = isSurvivalController(controller);
                Component tag = controller.isEmpty()
                        ? Component.translatable("gtsandbox.tag.comm")
                        : getControllerTagComponent(survivalMode);

                GiantessDummyEntity target = resolveTargetGiantess(level, msg.targetUuid);
                if (target == null) {
                    GiantessRegistrySavedData.Entry entry = GiantessRegistrySavedData.get(level).getEntry(msg.targetUuid);
                    boolean canSeeEntry = entry != null && (controller.isEmpty()
                            ? (entry.ownerUuid() == null || entry.isOwner(player.getUUID()))
                            : (!survivalMode || entry.isOwner(player.getUUID())));
                    if (canSeeEntry) {
                        double dist = Math.sqrt(
                                (entry.x() - player.getX()) * (entry.x() - player.getX())
                                        + (entry.y() - player.getY()) * (entry.y() - player.getY())
                                        + (entry.z() - player.getZ()) * (entry.z() - player.getZ())
                        );
                        String label = entry.resolveDisplayName(1);
                        String distStr = String.format(java.util.Locale.ROOT, "%.0f", dist);
                        player.displayClientMessage(Component.translatable(
                                survivalMode
                                        ? "gtsandbox.message.action.unloaded_survival"
                                        : "gtsandbox.message.action.unloaded_creative",
                                tag, label, distStr), true);
                    } else {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.action.not_found", tag), true);
                    }
                    return;
                }

                if (survivalMode && !target.isOwner(player)) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.action.not_contracted", tag), true);
                    return;
                }
                if (controller.isEmpty()) {
                    if (target.hasOwner() && !target.isOwner(player) && !player.hasPermissions(2)) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.owned_by_other"), true);
                        return;
                    }
                    target.assignOwnerIfAbsent(player);
                }

                Vec3 dest = new Vec3(msg.x, msg.y, msg.z);
                switch (msg.mode) {
                    case MODE_GOTO -> target.setCommandGotoTarget(dest);
                    case MODE_RUSH -> target.setCommandRushTarget(dest);
                    case MODE_STOMP, MODE_CRUSH, MODE_PALM_SLAM -> {
                        int attackMode = switch (msg.mode) {
                            case MODE_CRUSH -> GiantessDirectedAttackController.MODE_STOMP_MULTI;
                            case MODE_PALM_SLAM -> GiantessDirectedAttackController.MODE_PALM_SLAM;
                            default -> GiantessDirectedAttackController.MODE_STOMP_SINGLE;
                        };
                        Entity tracked = resolveValidAttackEntity(level, msg.targetEntityId, player, target);
                        Vec3 attackPos = tracked != null ? tracked.position() : dest;
                        boolean useCustomYaw = msg.hasCustomYaw && Float.isFinite(msg.customYawDeg);
                        float yawDeg = useCustomYaw ? Mth.wrapDegrees(msg.customYawDeg) : 0.0F;
                        target.startDirectedAttack(attackMode, attackPos, tracked, useCustomYaw, yawDeg);
                    }
                    default -> {
                    }
                }
            });
            ctx.setPacketHandled(true);
        }

        @Nullable
        private static Entity resolveValidAttackEntity(
                ServerLevel level,
                int entityId,
                ServerPlayer player,
                GiantessDummyEntity giantess
        ) {
            if (entityId < 0) {
                return null;
            }
            Entity entity = level.getEntity(entityId);
            if (entity instanceof LivingEntity living
                    && living.isAlive()
                    && !living.isSpectator()
                    && living != player
                    && living != giantess
                    && !(living instanceof GiantessDummyEntity)) {
                return living;
            }
            return null;
        }
    }

    /**
     * 客户端通过「双击右键近距沟通轮盘」发往服务端的受限安全动作包：
     * 仅放行近距陪伴类白名单动作，并校验 OBB 表面距离与实体归属权限。
     */
    public record C2SRadialCommandPacket(
            UUID targetUuid,
            int actionId,
            float floatValue
    ) {
        private static final double MIN_ALLOWED_RANGE = 18.0D;
        private static final double MAX_ALLOWED_RANGE = 260.0D;
        private static final double RANGE_SCALE_FACTOR = 1.65D;

        public static void encode(C2SRadialCommandPacket msg, FriendlyByteBuf buf) {
            buf.writeUUID(msg.targetUuid);
            buf.writeVarInt(msg.actionId);
            buf.writeFloat(msg.floatValue);
        }

        public static C2SRadialCommandPacket decode(FriendlyByteBuf buf) {
            return new C2SRadialCommandPacket(
                    buf.readUUID(),
                    buf.readVarInt(),
                    buf.readFloat()
            );
        }

        private static boolean isAllowedAction(int actionId) {
            return switch (actionId) {
                case ACTION_GRAB,
                        ACTION_PLACE_SHOULDER,
                        ACTION_RELEASE,
                        ACTION_THROW,
                        ACTION_PREPARE_THROW,
                        ACTION_PICKUP,
                        ACTION_HOP_DOWN,
                        ACTION_TOGGLE_FOLLOW,
                        ACTION_STOP,
                        ACTION_CLIMB,
                        ACTION_SET_PACE,
                        ACTION_SET_POSTURE,
                        ACTION_SET_SOUND,
                        ACTION_CLAIM_OWNER -> true;
                default -> false;
            };
        }

        public static void handle(C2SRadialCommandPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null || !Float.isFinite(msg.floatValue) || !isAllowedAction(msg.actionId)) {
                    return;
                }
                ServerLevel level = player.serverLevel();
                GiantessDummyEntity target = resolveTargetGiantess(level, msg.targetUuid);
                if (target == null) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.comm.not_found"), true);
                    return;
                }

                if (msg.actionId == ACTION_HOP_DOWN) {
                    if (target.getGrabbedEntity() == player) {
                        target.hopDownFromGrab();
                    }
                    return;
                }

                // 1. 按 3D OBB 表面距离校验玩家是否仍在容许近距沟通范围内
                double maxDist = Math.min(
                        MAX_ALLOWED_RANGE,
                        Math.max(MIN_ALLOWED_RANGE, target.getGiantessScale() * RANGE_SCALE_FACTOR)
                );
                double distSq = GiantessObbCollisionManager.distanceToGiantessObbsSqr(
                        target, player.getEyePosition());
                if (distSq > maxDist * maxDist) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.comm.too_far"), true);
                    return;
                }

                // 2. 校验契约归属（无主自动建立，已绑定其他主人时仅 OP 可干预）
                if (target.hasOwner() && !target.isOwner(player) && !player.hasPermissions(2)) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.comm.owned_by_other"), true);
                    return;
                }

                String label = target.hasCustomName() && target.getCustomName() != null
                        ? target.getCustomName().getString()
                        : String.format("巨人(%.0fx)", target.getGiantessScale());

                if (msg.actionId == ACTION_CLAIM_OWNER) {
                    if (target.isOwner(player)) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.already_claimed", label), true);
                    } else {
                        target.setOwnerUuid(player.getUUID());
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.claimed", label), true);
                    }
                    return;
                }

                target.assignOwnerIfAbsent(player);

                // 3. 分发受限白名单动作并反馈简洁状态
                switch (msg.actionId) {
                    case ACTION_GRAB -> {
                        target.startGrabbing(player);
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.grab", label), true);
                    }
                    case ACTION_PICKUP -> {
                        target.startPickingUp(player);
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.pickup", label), true);
                    }
                    case ACTION_PLACE_SHOULDER -> {
                        target.startPlacingOnShoulder(player);
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.shoulder", label), true);
                    }
                    case ACTION_RELEASE -> {
                        target.startPlacingDown();
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.release", label), true);
                    }
                    case ACTION_THROW -> {
                        target.releaseImmediately(true);
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.throw", label), true);
                    }
                    case ACTION_PREPARE_THROW -> {
                        target.startPrepareThrow(player);
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.prepare_throw", label), true);
                    }
                    case ACTION_TOGGLE_FOLLOW -> {
                        boolean following = target.toggleFollowPlayer(player);
                        player.displayClientMessage(Component.translatable(
                                following
                                        ? "gtsandbox.message.comm.follow_on"
                                        : "gtsandbox.message.comm.follow_off",
                                label), true);
                    }
                    case ACTION_STOP -> {
                        target.stopMovement();
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.stop", label), true);
                    }
                    case ACTION_CLIMB -> {
                        boolean ok = target.tryStartMantleClimb(target.yBodyRot);
                        player.displayClientMessage(
                                ok
                                        ? Component.translatable("gtsandbox.message.comm.climb_ok", label)
                                        : Component.translatable("gtsandbox.message.comm.climb_no_ledge"),
                                true);
                    }
                    case ACTION_SET_PACE -> {
                        int pace = Math.round(msg.floatValue);
                        if (pace != GiantessDummyEntity.PACE_WALK && pace != GiantessDummyEntity.PACE_JOG) {
                            pace = GiantessDummyEntity.PACE_WALK;
                        }
                        target.setPaceMode(pace);
                        player.displayClientMessage(Component.translatable(
                                "gtsandbox.message.comm.pace_set",
                                Component.translatable(GiantessDummyEntity.getPaceModeTranslationKey(pace))), true);
                    }
                    case ACTION_SET_POSTURE -> {
                        int posture = Mth.clamp(
                                Math.round(msg.floatValue),
                                GiantessDummyEntity.POSTURE_STANDING,
                                GiantessDummyEntity.POSTURE_CURL_SLEEP);
                        target.setPosture(posture);
                        player.displayClientMessage(Component.translatable(
                                "gtsandbox.message.comm.posture_set",
                                Component.translatable(
                                        work.wstudio.gtsandbox.entity.GiantessPostureController
                                                .getTranslationKey(posture))), true);
                    }
                    case ACTION_SET_SOUND -> {
                        float sound = Mth.clamp(
                                msg.floatValue,
                                GiantessDummyEntity.MIN_FOOTSTEP_SOUND_SCALE,
                                GiantessDummyEntity.MAX_FOOTSTEP_SOUND_SCALE);
                        target.setFootstepSoundScale(sound);
                        player.displayClientMessage(Component.translatable(
                                "gtsandbox.message.comm.sound_set",
                                String.format(java.util.Locale.ROOT, "%.0f", sound * 100.0F)), true);
                    }
                    default -> {
                    }
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 解耦交互「放到」包：支持直接选定世界坐标，或选中巨大娘自身身体 OBB 部位表面。
     */
    public record C2SPlaceCommandPacket(
            UUID targetUuid,
            double x,
            double y,
            double z,
            boolean isBodyPart,
            String partId,
            double localX,
            double localY,
            double localZ
    ) {
        public static void encode(C2SPlaceCommandPacket msg, FriendlyByteBuf buf) {
            buf.writeUUID(msg.targetUuid);
            buf.writeDouble(msg.x);
            buf.writeDouble(msg.y);
            buf.writeDouble(msg.z);
            buf.writeBoolean(msg.isBodyPart);
            if (msg.isBodyPart) {
                buf.writeUtf(msg.partId == null ? "" : msg.partId, 64);
                buf.writeDouble(msg.localX);
                buf.writeDouble(msg.localY);
                buf.writeDouble(msg.localZ);
            }
        }

        public static C2SPlaceCommandPacket decode(FriendlyByteBuf buf) {
            UUID uuid = buf.readUUID();
            double x = buf.readDouble();
            double y = buf.readDouble();
            double z = buf.readDouble();
            boolean isBody = buf.readBoolean();
            String partId = "";
            double lx = 0.0D;
            double ly = 0.0D;
            double lz = 0.0D;
            if (isBody) {
                partId = buf.readUtf(64);
                lx = buf.readDouble();
                ly = buf.readDouble();
                lz = buf.readDouble();
            }
            return new C2SPlaceCommandPacket(uuid, x, y, z, isBody, partId, lx, ly, lz);
        }

        public static void handle(C2SPlaceCommandPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null
                        || !Double.isFinite(msg.x)
                        || !Double.isFinite(msg.y)
                        || !Double.isFinite(msg.z)
                        || !Double.isFinite(msg.localX)
                        || !Double.isFinite(msg.localY)
                        || !Double.isFinite(msg.localZ)) {
                    return;
                }
                ServerLevel level = player.serverLevel();
                ItemStack controller = findHeldController(player);
                boolean survivalMode = isSurvivalController(controller);

                GiantessDummyEntity target = resolveTargetGiantess(level, msg.targetUuid);
                if (target == null) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.place.not_found"), true);
                    return;
                }

                if (survivalMode && !target.isOwner(player)) {
                    player.displayClientMessage(
                            Component.translatable("gtsandbox.message.place.not_contracted"), true);
                    return;
                }
                if (controller.isEmpty()) {
                    if (target.hasOwner() && !target.isOwner(player) && !player.hasPermissions(2)) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.comm.owned_by_other"), true);
                        return;
                    }
                    target.assignOwnerIfAbsent(player);
                }

                boolean alreadyHolding = target.getGrabbedEntity() == player
                        && target.getGrabState() != GiantessDummyEntity.GRAB_IDLE;
                if (!alreadyHolding) {
                    double maxRange = Math.min(260.0D, Math.max(18.0D, target.getGiantessScale() * 1.65D));
                    double distSq = GiantessObbCollisionManager.distanceToGiantessObbsSqr(
                            target, player.getEyePosition());
                    if (distSq > maxRange * maxRange) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.place.too_far"), true);
                        return;
                    }
                }

                if (msg.isBodyPart && !msg.partId.isBlank()) {
                    target.startPlaceOnBodyPart(player, msg.partId, new Vec3(msg.localX, msg.localY, msg.localZ));
                } else {
                    Vec3 dest = new Vec3(msg.x, msg.y, msg.z);
                    double maxDestDist = Math.max(220.0D, target.getGiantessScale() * 12.0D);
                    if (dest.distanceToSqr(target.position()) > maxDestDist * maxDestDist
                            && dest.distanceToSqr(player.position()) > maxDestDist * maxDestDist) {
                        player.displayClientMessage(
                                Component.translatable("gtsandbox.message.place.dest_too_far"), true);
                        return;
                    }
                    target.startPlaceAtWorld(player, dest);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    /**
     * 解耦交互「丢到」方向式抛投确认/取消包（GRAB_THROW_AIM 状态下生效）。
     */
    public record C2SThrowDirectionPacket(
            int giantessEntityId,
            boolean cancel,
            double dirX,
            double dirY,
            double dirZ,
            float powerMultiplier
    ) {
        public static void encode(C2SThrowDirectionPacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.giantessEntityId);
            buf.writeBoolean(msg.cancel);
            buf.writeDouble(msg.dirX);
            buf.writeDouble(msg.dirY);
            buf.writeDouble(msg.dirZ);
            buf.writeFloat(msg.powerMultiplier);
        }

        public static C2SThrowDirectionPacket decode(FriendlyByteBuf buf) {
            return new C2SThrowDirectionPacket(
                    buf.readVarInt(),
                    buf.readBoolean(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readFloat()
            );
        }

        public static void handle(C2SThrowDirectionPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null
                        || !Double.isFinite(msg.dirX)
                        || !Double.isFinite(msg.dirY)
                        || !Double.isFinite(msg.dirZ)
                        || !Float.isFinite(msg.powerMultiplier)) {
                    return;
                }
                Entity ent = player.serverLevel().getEntity(msg.giantessEntityId);
                if (!(ent instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                    return;
                }
                if (giantess.getGrabbedEntity() != player
                        || giantess.getGrabState() != GiantessDummyEntity.GRAB_THROW_AIM) {
                    return;
                }
                if (msg.cancel) {
                    giantess.cancelThrowAim();
                } else {
                    giantess.confirmDirectionalThrow(
                            new Vec3(msg.dirX, msg.dirY, msg.dirZ),
                            Mth.clamp(msg.powerMultiplier, 0.50F, 2.00F)
                    );
                }
            });
            ctx.setPacketHandled(true);
        }
    }
}
