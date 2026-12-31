package work.wstudio.gtsandbox.addon;

import com.mojang.logging.LogUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.Config;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.AddonManifestEntry;
import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.network.AddonNetworkPackets;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端扩展包权威校验与分块自动同步管理器（仅服务端运行，双端安全）。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class AddonSyncManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 单块载荷大小（24KB，远低于 Forge 单包上限，避免网络踢出）。 */
    public static final int CHUNK_SIZE_BYTES = 24 * 1024;
    /** 每个 tick 每位玩家最多发送的数据块数（约 1.9 MB/s）。 */
    private static final int MAX_CHUNKS_PER_TICK = 4;

    private static final class ActiveTransfer {
        final ServerPlayer player;
        final AddonManifestEntry entry;
        final InputStream inputStream;
        final int totalChunks;
        int nextChunkIndex = 0;

        ActiveTransfer(ServerPlayer player, AddonManifestEntry entry, InputStream inputStream, int totalChunks) {
            this.player = player;
            this.entry = entry;
            this.inputStream = inputStream;
            this.totalChunks = totalChunks;
        }

        void closeQuietly() {
            try {
                this.inputStream.close();
            } catch (IOException ex) {
                // 关闭已中断的分块流时忽略次要 IO 异常
                LOGGER.debug("[GTSandbox][AddonSync] 关闭传输流时忽略异常: {}", this.entry.addonId(), ex);
            }
        }
    }

    private static final Map<UUID, Deque<String>> PENDING_REQUESTS = new ConcurrentHashMap<>();
    private static final Map<UUID, ActiveTransfer> ACTIVE_TRANSFERS = new ConcurrentHashMap<>();

    private AddonSyncManager() {
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        sendManifestTo(player);
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        UUID uuid = player.getUUID();
        PENDING_REQUESTS.remove(uuid);
        ActiveTransfer transfer = ACTIVE_TRANSFERS.remove(uuid);
        if (transfer != null) {
            transfer.closeQuietly();
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (ACTIVE_TRANSFERS.isEmpty() && PENDING_REQUESTS.isEmpty()) {
            return;
        }

        for (Map.Entry<UUID, Deque<String>> reqEntry : PENDING_REQUESTS.entrySet()) {
            UUID playerUuid = reqEntry.getKey();
            if (ACTIVE_TRANSFERS.containsKey(playerUuid)) {
                continue;
            }
            String nextAddonId = reqEntry.getValue().pollFirst();
            if (nextAddonId == null) {
                PENDING_REQUESTS.remove(playerUuid);
                continue;
            }
            ServerPlayer player = event.getServer().getPlayerList().getPlayer(playerUuid);
            if (player == null) {
                PENDING_REQUESTS.remove(playerUuid);
                continue;
            }
            startTransfer(player, nextAddonId);
        }

        for (Map.Entry<UUID, ActiveTransfer> entry : ACTIVE_TRANSFERS.entrySet()) {
            UUID playerUuid = entry.getKey();
            ActiveTransfer transfer = entry.getValue();
            if (transfer.player.hasDisconnected()) {
                ACTIVE_TRANSFERS.remove(playerUuid);
                transfer.closeQuietly();
                continue;
            }
            pumpTransfer(playerUuid, transfer);
        }
    }

    /**
     * 向指定玩家发送服务端权威扩展包清单。
     */
    public static void sendManifestTo(ServerPlayer player) {
        List<AddonManifestEntry> snapshot = GtsandboxAddonRegistry.getInstance().buildManifestSnapshot();
        boolean allowDownload = Config.isAllowAddonDownload();
        ModNetwork.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new AddonNetworkPackets.S2CAddonManifestPacket(snapshot, allowDownload)
        );
    }

    /**
     * 处理客户端 `/gtaddons sync` 发起的扩展包同步下载请求。
     */
    public static void enqueueDownloadRequests(ServerPlayer player, List<String> requestedAddonIds) {
        if (!Config.isAllowAddonDownload()) {
            player.sendSystemMessage(Component.translatable("gtsandbox.command.addon.download_disabled"));
            return;
        }
        if (requestedAddonIds == null || requestedAddonIds.isEmpty()) {
            return;
        }
        Deque<String> queue = PENDING_REQUESTS.computeIfAbsent(player.getUUID(), ignored -> new ArrayDeque<>());
        for (String rawId : requestedAddonIds) {
            if (rawId == null || rawId.isBlank()) {
                continue;
            }
            String id = GtsandboxAddonRegistry.normalizeId(rawId);
            if (!queue.contains(id)) {
                queue.addLast(id);
            }
        }
    }

    /**
     * 记录客户端校验回报结果，并在严格模式下按配置提示或断开。
     */
    public static void handleClientAck(
            ServerPlayer player,
            List<String> missingIds,
            List<String> versionMismatchIds,
            List<String> clientOnlyIds
    ) {
        if (missingIds.isEmpty() && versionMismatchIds.isEmpty() && clientOnlyIds.isEmpty()) {
            return;
        }
        LOGGER.info("[GTSandbox][AddonSync] 玩家 {} 扩展包校验差异: 缺失={}, 版本不符={}, 仅客户端={}",
                player.getScoreboardName(), missingIds, versionMismatchIds, clientOnlyIds);
        if (Config.isStrictAddonMismatchKick() && (!missingIds.isEmpty() || !versionMismatchIds.isEmpty())) {
            player.connection.disconnect(Component.translatable(
                    "gtsandbox.addon.kick_mismatch",
                    String.join(", ", missingIds),
                    String.join(", ", versionMismatchIds)
            ));
        }
    }

    private static void startTransfer(ServerPlayer player, String addonId) {
        GtsandboxAddonRegistry.LocalAddonRecord record = GtsandboxAddonRegistry.getInstance().getLocalAddon(addonId);
        if (record == null) {
            sendFinish(player, addonId, false, "服务端未注册该扩展包");
            return;
        }
        AddonManifestEntry entry = record.toManifestEntry();
        Path jarPath = record.jarPath();
        if (jarPath == null || !entry.isDownloadable() || !Files.isRegularFile(jarPath)) {
            sendFinish(player, addonId, false, "服务端该扩展包不是可分发的 JAR 文件");
            return;
        }

        long maxBytes = Config.getMaxAddonDownloadSizeMb() * 1024L * 1024L;
        if (entry.fileSizeBytes() > maxBytes) {
            sendFinish(player, addonId, false,
                    "文件大小超过服务端上限（" + Config.getMaxAddonDownloadSizeMb() + " MB）");
            return;
        }

        try {
            InputStream in = Files.newInputStream(jarPath);
            int totalChunks = (int) ((entry.fileSizeBytes() + CHUNK_SIZE_BYTES - 1L) / CHUNK_SIZE_BYTES);
            ActiveTransfer transfer = new ActiveTransfer(player, entry, in, Math.max(1, totalChunks));
            ACTIVE_TRANSFERS.put(player.getUUID(), transfer);

            ModNetwork.CHANNEL.send(
                    PacketDistributor.PLAYER.with(() -> player),
                    new AddonNetworkPackets.S2CAddonDownloadStartPacket(entry, transfer.totalChunks)
            );
            LOGGER.info("[GTSandbox][AddonSync] 开始向 {} 同步扩展包 {} ({} bytes, {} 块)",
                    player.getScoreboardName(), addonId, entry.fileSizeBytes(), transfer.totalChunks);
        } catch (IOException ex) {
            LOGGER.warn("[GTSandbox][AddonSync] 打开扩展包文件失败: {}", addonId, ex);
            sendFinish(player, addonId, false, "服务端读取文件失败");
        }
    }

    private static void pumpTransfer(UUID playerUuid, ActiveTransfer transfer) {
        byte[] buffer = new byte[CHUNK_SIZE_BYTES];
        for (int i = 0; i < MAX_CHUNKS_PER_TICK; i++) {
            try {
                int read = transfer.inputStream.read(buffer);
                if (read == -1) {
                    ACTIVE_TRANSFERS.remove(playerUuid);
                    transfer.closeQuietly();
                    sendFinish(transfer.player, transfer.entry.addonId(), true, "");
                    return;
                }
                byte[] payload = (read == buffer.length) ? buffer.clone() : Arrays.copyOf(buffer, read);
                ModNetwork.CHANNEL.send(
                        PacketDistributor.PLAYER.with(() -> transfer.player),
                        new AddonNetworkPackets.S2CAddonDownloadChunkPacket(
                                transfer.entry.addonId(),
                                transfer.nextChunkIndex++,
                                payload
                        )
                );
            } catch (IOException ex) {
                LOGGER.warn("[GTSandbox][AddonSync] 读取分块失败: {}", transfer.entry.addonId(), ex);
                ACTIVE_TRANSFERS.remove(playerUuid);
                transfer.closeQuietly();
                sendFinish(transfer.player, transfer.entry.addonId(), false, "读取扩展包数据中断");
                return;
            }
        }
    }

    private static void sendFinish(ServerPlayer player, String addonId, boolean success, String message) {
        ModNetwork.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new AddonNetworkPackets.S2CAddonDownloadFinishPacket(addonId, success, message)
        );
    }
}
