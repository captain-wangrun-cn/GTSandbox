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
 * 扩展包双端权威校验与指令分块下载同步网络包集合（双端安全）。
 */
public final class AddonNetworkPackets {

    private static final int MAX_LIST_SIZE = 128;
    private static final int MAX_ID_LEN = 64;
    private static final int MAX_ERROR_LEN = 192;
    private static final int MAX_CHUNK_BYTES = 32 * 1024;

    private AddonNetworkPackets() {
    }

    /**
     * 将扩展包相关网络包注册到统一 {@link SimpleChannel}。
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

        channel.registerMessage(id++,
                C2SRequestAddonSyncPacket.class,
                C2SRequestAddonSyncPacket::encode,
                C2SRequestAddonSyncPacket::decode,
                C2SRequestAddonSyncPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        channel.registerMessage(id++,
                S2CAddonDownloadStartPacket.class,
                S2CAddonDownloadStartPacket::encode,
                S2CAddonDownloadStartPacket::decode,
                S2CAddonDownloadStartPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        channel.registerMessage(id++,
                S2CAddonDownloadChunkPacket.class,
                S2CAddonDownloadChunkPacket::encode,
                S2CAddonDownloadChunkPacket::decode,
                S2CAddonDownloadChunkPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        channel.registerMessage(id++,
                S2CAddonDownloadFinishPacket.class,
                S2CAddonDownloadFinishPacket::encode,
                S2CAddonDownloadFinishPacket::decode,
                S2CAddonDownloadFinishPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        return id;
    }

    public record S2CAddonManifestPacket(List<AddonManifestEntry> entries, boolean allowDownload) {
        public static void encode(S2CAddonManifestPacket msg, FriendlyByteBuf buf) {
            int count = Math.min(msg.entries.size(), MAX_LIST_SIZE);
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                msg.entries.get(i).write(buf);
            }
            buf.writeBoolean(msg.allowDownload);
        }

        public static S2CAddonManifestPacket decode(FriendlyByteBuf buf) {
            int count = Math.min(buf.readVarInt(), MAX_LIST_SIZE);
            List<AddonManifestEntry> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                list.add(AddonManifestEntry.read(buf));
            }
            boolean allowDownload = buf.readBoolean();
            return new S2CAddonManifestPacket(list, allowDownload);
        }

        public static void handle(S2CAddonManifestPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAddonSyncState.getInstance().handleServerManifest(
                            msg.entries, msg.allowDownload)));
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

    public record C2SRequestAddonSyncPacket(List<String> addonIds) {
        public static void encode(C2SRequestAddonSyncPacket msg, FriendlyByteBuf buf) {
            writeStringList(buf, msg.addonIds);
        }

        public static C2SRequestAddonSyncPacket decode(FriendlyByteBuf buf) {
            return new C2SRequestAddonSyncPacket(readStringList(buf));
        }

        public static void handle(C2SRequestAddonSyncPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                ServerPlayer player = ctx.getSender();
                if (player != null) {
                    AddonSyncManager.enqueueDownloadRequests(player, msg.addonIds);
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    public record S2CAddonDownloadStartPacket(AddonManifestEntry entry, int totalChunks) {
        public static void encode(S2CAddonDownloadStartPacket msg, FriendlyByteBuf buf) {
            msg.entry.write(buf);
            buf.writeVarInt(Math.max(1, msg.totalChunks));
        }

        public static S2CAddonDownloadStartPacket decode(FriendlyByteBuf buf) {
            return new S2CAddonDownloadStartPacket(AddonManifestEntry.read(buf), Math.max(1, buf.readVarInt()));
        }

        public static void handle(S2CAddonDownloadStartPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAddonSyncState.getInstance().handleDownloadStart(
                            msg.entry, msg.totalChunks)));
            ctx.setPacketHandled(true);
        }
    }

    public record S2CAddonDownloadChunkPacket(String addonId, int chunkIndex, byte[] data) {
        public static void encode(S2CAddonDownloadChunkPacket msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.addonId, MAX_ID_LEN);
            buf.writeVarInt(msg.chunkIndex);
            buf.writeByteArray(msg.data);
        }

        public static S2CAddonDownloadChunkPacket decode(FriendlyByteBuf buf) {
            String addonId = buf.readUtf(MAX_ID_LEN);
            int chunkIndex = buf.readVarInt();
            byte[] data = buf.readByteArray(MAX_CHUNK_BYTES);
            return new S2CAddonDownloadChunkPacket(addonId, chunkIndex, data);
        }

        public static void handle(S2CAddonDownloadChunkPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAddonSyncState.getInstance().handleDownloadChunk(
                            msg.addonId, msg.chunkIndex, msg.data)));
            ctx.setPacketHandled(true);
        }
    }

    public record S2CAddonDownloadFinishPacket(String addonId, boolean success, String errorMessage) {
        public static void encode(S2CAddonDownloadFinishPacket msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.addonId, MAX_ID_LEN);
            buf.writeBoolean(msg.success);
            buf.writeUtf(msg.errorMessage == null ? "" : msg.errorMessage, MAX_ERROR_LEN);
        }

        public static S2CAddonDownloadFinishPacket decode(FriendlyByteBuf buf) {
            return new S2CAddonDownloadFinishPacket(
                    buf.readUtf(MAX_ID_LEN),
                    buf.readBoolean(),
                    buf.readUtf(MAX_ERROR_LEN)
            );
        }

        public static void handle(S2CAddonDownloadFinishPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAddonSyncState.getInstance().handleDownloadFinish(
                            msg.addonId, msg.success, msg.errorMessage)));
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
