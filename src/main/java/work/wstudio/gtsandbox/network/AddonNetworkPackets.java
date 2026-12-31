package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.simple.SimpleChannel;

import work.wstudio.gtsandbox.addon.AddonSyncManager;
import work.wstudio.gtsandbox.api.AddonManifestEntry;
import work.wstudio.gtsandbox.client.addon.ClientAddonSyncState;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 扩展包双端权威校验网络包集合（双端安全）。
 */
public final class AddonNetworkPackets {

    private static final int MAX_LIST_SIZE = 128;
    private static final int MAX_ID_LEN = 64;

    private AddonNetworkPackets() {
    }

    /**
     * 将扩展包校验网络包注册到统一 {@link SimpleChannel}。
     */
    public static int registerAll(SimpleChannel channel, int startId) {
        int id = startId;
        channel.registerMessage(id++,
                S2CAddonManifestPacket.class,
                S2CAddonManifestPacket::encode,
                S2CAddonManifestPacket::decode,
                S2CAddonManifestPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        channel.registerMessage(id++,
                C2SAddonManifestAckPacket.class,
                C2SAddonManifestAckPacket::encode,
                C2SAddonManifestAckPacket::decode,
                C2SAddonManifestAckPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        return id;
    }

    public record S2CAddonManifestPacket(List<AddonManifestEntry> entries) {
        public static void encode(S2CAddonManifestPacket msg, FriendlyByteBuf buf) {
            int count = Math.min(msg.entries.size(), MAX_LIST_SIZE);
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                msg.entries.get(i).write(buf);
            }
        }

        public static S2CAddonManifestPacket decode(FriendlyByteBuf buf) {
            int count = Math.min(buf.readVarInt(), MAX_LIST_SIZE);
            List<AddonManifestEntry> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                list.add(AddonManifestEntry.read(buf));
            }
            return new S2CAddonManifestPacket(list);
        }

        public static void handle(S2CAddonManifestPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAddonSyncState.getInstance().handleServerManifest(msg.entries)));
            ctx.setPacketHandled(true);
        }
    }

    public record C2SAddonManifestAckPacket(
            List<String> missingIds,
            List<String> versionMismatchIds,
            List<String> clientOnlyIds
    ) {
        public static void encode(C2SAddonManifestAckPacket msg, FriendlyByteBuf buf) {
            writeStringList(buf, msg.missingIds);
            writeStringList(buf, msg.versionMismatchIds);
            writeStringList(buf, msg.clientOnlyIds);
        }

        public static C2SAddonManifestAckPacket decode(FriendlyByteBuf buf) {
            return new C2SAddonManifestAckPacket(
                    readStringList(buf),
                    readStringList(buf),
                    readStringList(buf)
            );
        }

        public static void handle(C2SAddonManifestAckPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player != null) {
                    AddonSyncManager.handleClientAck(
                            player, msg.missingIds, msg.versionMismatchIds, msg.clientOnlyIds);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    private static void writeStringList(FriendlyByteBuf buf, List<String> list) {
        int count = Math.min(list.size(), MAX_LIST_SIZE);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            buf.writeUtf(list.get(i) == null ? "" : list.get(i), MAX_ID_LEN);
        }
    }

    private static List<String> readStringList(FriendlyByteBuf buf) {
        int count = Math.min(buf.readVarInt(), MAX_LIST_SIZE);
        List<String> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(buf.readUtf(MAX_ID_LEN));
        }
        return list;
    }
}
