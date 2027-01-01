package work.wstudio.gtsandbox.network;

import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.simple.SimpleChannel;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.ActionClipCatalog;
import work.wstudio.gtsandbox.api.pose.ActionPackCodec;
import work.wstudio.gtsandbox.entity.GiantessActionPlayer;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Pose Studio 独立网络数据包通道（遵循反膨胀约束，不堆积在 {@link ModNetwork} 内）。
 * <p>
 * 所有修改姿态、冻结状态与播放控制的 C2S 请求均在服务端强制校验：
 * <b>创造模式或 OP 权限（{@code player.hasPermissions(2)}）</b>，并对 JSON 载荷执行解析与边界钳位。
 */
public final class PoseStudioPackets {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 单条动作包 JSON 最大传输长度（字符），防恶意超大包攻击。 */
    private static final int MAX_JSON_LENGTH = 65536;

    public static final int OP_PLAY_JSON = 0;
    public static final int OP_PAUSE = 1;
    public static final int OP_RESUME = 2;
    public static final int OP_STOP = 3;
    public static final int OP_SEEK = 4;
    public static final int OP_SET_FROZEN = 5;
    public static final int OP_PLAY_ID = 6;

    private PoseStudioPackets() {
    }

    /** 向主 {@link SimpleChannel} 注册全部 Pose Studio 数据包，返回递增后的下一可用 ID。 */
    public static int registerAll(SimpleChannel channel, int nextPacketId) {
        channel.registerMessage(
                nextPacketId++,
                C2SPoseStudioActionPacket.class,
                C2SPoseStudioActionPacket::encode,
                C2SPoseStudioActionPacket::decode,
                C2SPoseStudioActionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        return nextPacketId;
    }

    private static boolean hasPoseStudioPermission(ServerPlayer player) {
        return player.isCreative() || player.hasPermissions(2);
    }

    /**
     * C2S：Pose Studio 动作控制与实时预览指令包。
     */
    public record C2SPoseStudioActionPacket(
            UUID giantessUuid,
            int op,
            boolean flagA,
            boolean flagB,
            float valueA,
            String payload
    ) {
        public static void encode(C2SPoseStudioActionPacket msg, FriendlyByteBuf buf) {
            buf.writeUUID(msg.giantessUuid);
            buf.writeVarInt(msg.op);
            buf.writeBoolean(msg.flagA);
            buf.writeBoolean(msg.flagB);
            buf.writeFloat(msg.valueA);
            String safePayload = msg.payload == null ? "" : msg.payload;
            if (safePayload.length() > MAX_JSON_LENGTH) {
                safePayload = safePayload.substring(0, MAX_JSON_LENGTH);
            }
            buf.writeUtf(safePayload, MAX_JSON_LENGTH);
        }

        public static C2SPoseStudioActionPacket decode(FriendlyByteBuf buf) {
            UUID uuid = buf.readUUID();
            int op = buf.readVarInt();
            boolean flagA = buf.readBoolean();
            boolean flagB = buf.readBoolean();
            float valueA = buf.readFloat();
            String payload = buf.readUtf(MAX_JSON_LENGTH);
            return new C2SPoseStudioActionPacket(uuid, op, flagA, flagB, valueA, payload);
        }

        public static void handle(C2SPoseStudioActionPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player == null) {
                    return;
                }
                if (!hasPoseStudioPermission(player)) {
                    LOGGER.warn("[GTSandbox][PoseStudio] 拒绝无权限玩家的姿态编辑请求: {}", player.getScoreboardName());
                    return;
                }
                ServerLevel level = player.serverLevel();
                Entity entity = level.getEntity(msg.giantessUuid);
                if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                    return;
                }
                GiantessActionPlayer playerState = giantess.getActionPlayer();
                switch (msg.op) {
                    case OP_PLAY_JSON -> {
                        ActionClip clip = ActionPackCodec.fromJson(msg.payload);
                        if (clip == null) {
                            return;
                        }
                        if (msg.flagB) {
                            playerState.setPoseStudioFrozen(true);
                        }
                        playerState.playClip(clip, clip.loop(), msg.flagA);
                    }
                    case OP_PLAY_ID -> {
                        ActionClip clip = ActionClipCatalog.get(msg.payload);
                        if (clip == null) {
                            return;
                        }
                        playerState.playClip(clip, msg.flagB || clip.loop(), msg.flagA);
                    }
                    case OP_PAUSE -> playerState.setPlaying(false);
                    case OP_RESUME -> playerState.setPlaying(true);
                    case OP_STOP -> {
                        playerState.stop(msg.flagA);
                        if (msg.flagB) {
                            playerState.setPoseStudioFrozen(false);
                        }
                    }
                    case OP_SEEK -> playerState.seek(msg.valueA, msg.flagA);
                    case OP_SET_FROZEN -> playerState.setPoseStudioFrozen(msg.flagA);
                    default -> {
                        // 忽略未知操作码
                    }
                }
            });
            ctx.setPacketHandled(true);
        }
    }
}
