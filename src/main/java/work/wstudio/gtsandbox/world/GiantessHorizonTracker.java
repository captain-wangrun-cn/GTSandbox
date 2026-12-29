package work.wstudio.gtsandbox.world;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.network.S2CHorizonGiantsPacket;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端超远距地平线巨像追踪广播器：
 * 每 4 tick（5Hz）向有玩家的维度广播本维度全部存活巨大娘的紧凑位置/朝向/步态剪影快照，
 * 让 150～2400+ 格之外超出区块与实体追踪距离的玩家仍能在天际线看见巨像身影。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class GiantessHorizonTracker {

    private static final long BROADCAST_INTERVAL_MASK = 3L; // 每 4 tick = 5Hz
    private static final Map<ResourceKey<Level>, Boolean> PREV_HAD_GIANTS = new ConcurrentHashMap<>();

    private GiantessHorizonTracker() {
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (!(event.level instanceof ServerLevel serverLevel)) {
            return;
        }
        if ((serverLevel.getGameTime() & BROADCAST_INTERVAL_MASK) != 0L) {
            return;
        }
        if (serverLevel.players().isEmpty()) {
            return;
        }

        List<S2CHorizonGiantsPacket.HorizonGiantSnapshot> snapshots = new ArrayList<>();
        Set<UUID> loadedIds = new HashSet<>();
        GiantessRegistrySavedData registry = GiantessRegistrySavedData.get(serverLevel);

        for (Entity entity : serverLevel.getAllEntities()) {
            if (entity instanceof GiantessDummyEntity g && g.isAlive()) {
                loadedIds.add(g.getUUID());
                float legSwingRad = (g.getLeftLegUpperRotX() - g.getRightLegUpperRotX()) * 0.5F * Mth.DEG_TO_RAD;
                float armSwingRad = (g.getLeftArmIkUpperRotX() - g.getRightArmIkUpperRotX()) * 0.5F * Mth.DEG_TO_RAD;
                snapshots.add(new S2CHorizonGiantsPacket.HorizonGiantSnapshot(
                        g.getUUID(),
                        g.getX(),
                        g.getY(),
                        g.getZ(),
                        g.yBodyRot,
                        g.getGiantessScale(),
                        g.getModelPreset(),
                        legSwingRad,
                        armSwingRad,
                        g.getTorsoPitchDeg(),
                        g.getPosture()
                ));
            }
        }

        // 合并位于已卸载区块但仍登记在花名册的远距泰坦快照，确保 100x~500x 超远地平线剪影不断流
        for (GiantessRegistrySavedData.Entry entry : registry.getEntries()) {
            if (loadedIds.contains(entry.uuid())) {
                continue;
            }
            snapshots.add(new S2CHorizonGiantsPacket.HorizonGiantSnapshot(
                    entry.uuid(),
                    entry.x(),
                    entry.y(),
                    entry.z(),
                    entry.bodyYawDeg(),
                    entry.scale(),
                    entry.modelPreset(),
                    0.0F,
                    0.0F,
                    0.0F,
                    entry.posture()
            ));
        }

        ResourceKey<Level> dimensionKey = serverLevel.dimension();
        boolean hasGiants = !snapshots.isEmpty();
        boolean hadGiantsPreviously = Boolean.TRUE.equals(PREV_HAD_GIANTS.get(dimensionKey));

        // 仅当上一轮与本轮均为 0 个巨大娘时跳过；当最后一个巨大娘消失时仍发送一次空包以清空客户端残影
        if (!hasGiants && !hadGiantsPreviously) {
            return;
        }
        PREV_HAD_GIANTS.put(dimensionKey, hasGiants);

        S2CHorizonGiantsPacket packet = new S2CHorizonGiantsPacket(snapshots);
        ModNetwork.CHANNEL.send(PacketDistributor.DIMENSION.with(serverLevel::dimension), packet);
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            PREV_HAD_GIANTS.remove(serverLevel.dimension());
        }
    }
}
