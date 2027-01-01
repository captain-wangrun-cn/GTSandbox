package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import work.wstudio.gtsandbox.client.fx.ClientSquashRenderHandler;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * 生物压扁视觉状态同步网络包（严格遵守双端隔离，仅经 {@link DistExecutor#unsafeRunWhenOn} 触达客户端）。
 */
public final class EntitySquashPackets {

    private static SimpleChannel channel;

    private EntitySquashPackets() {
    }

    /**
     * 在 {@link ModNetwork#register()} 中注册压扁同步包。
     */
    public static int registerAll(SimpleChannel targetChannel, int nextPacketId) {
        channel = targetChannel;
        targetChannel.registerMessage(nextPacketId++,
                S2CEntitySquashPacket.class,
                S2CEntitySquashPacket::encode,
                S2CEntitySquashPacket::decode,
                S2CEntitySquashPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        return nextPacketId;
    }

    /**
     * 向追踪该生物的所有客户端（包含玩家自身）广播压扁状态。
     */
    public static void broadcastSquash(
            ServerLevel level,
            LivingEntity target,
            float squashRatio,
            int durationTicks,
            boolean lethal
    ) {
        if (channel == null || level == null || target == null) {
            return;
        }
        S2CEntitySquashPacket packet = new S2CEntitySquashPacket(
                target.getId(), squashRatio, durationTicks, lethal
        );
        channel.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> target), packet);
    }

    /** S2C：同步单个生物的压扁强度、持续时长与是否致死。 */
    public record S2CEntitySquashPacket(
            int entityId,
            float squashRatio,
            int durationTicks,
            boolean lethal
    ) {
        public static void encode(S2CEntitySquashPacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.entityId);
            buf.writeFloat(msg.squashRatio);
            buf.writeVarInt(msg.durationTicks);
            buf.writeBoolean(msg.lethal);
        }

        public static S2CEntitySquashPacket decode(FriendlyByteBuf buf) {
            return new S2CEntitySquashPacket(
                    buf.readVarInt(),
                    buf.readFloat(),
                    buf.readVarInt(),
                    buf.readBoolean()
            );
        }

        public static void handle(S2CEntitySquashPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                    ClientSquashRenderHandler.onSquashSync(
                            msg.entityId, msg.squashRatio, msg.durationTicks, msg.lethal
                    )));
            ctx.setPacketHandled(true);
        }
    }
}
