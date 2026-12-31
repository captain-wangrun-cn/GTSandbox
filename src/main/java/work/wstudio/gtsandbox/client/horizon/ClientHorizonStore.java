package work.wstudio.gtsandbox.client.horizon;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.S2CHorizonGiantsPacket;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端超远距地平线巨像状态仓库：
 * 维护按 UUID 索引的 5Hz 服务端快照，并基于高精度 System.nanoTime() 在 200ms 周期内做
 * [0, 1.15] 连续内插/轻外推，使 144Hz+ 高刷帧率下远景巨像的行走依然丝滑无顿挫。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientHorizonStore {

    public static final long SNAPSHOT_INTERVAL_NS = 200_000_000L; // 200ms (5Hz)
    public static final float MAX_INTERP_T = 1.15F;
    private static final double TELEPORT_SNAP_DIST_SQ = 64.0D * 64.0D;
    /** 实时实体卸载后，保留其最后一帧真实位姿用于向 5Hz 快照做无跳变平滑交接的窗口（320ms） */
    public static final long LIVE_HANDOVER_BLEND_NS = 320_000_000L;
    private static final long LIVE_HANDOVER_EXPIRE_NS = 1_200_000_000L;

    private static final Map<UUID, TrackedHorizonGiant> TRACKED = new ConcurrentHashMap<>();
    private static final Map<UUID, LiveHandover> LIVE_HANDOVERS = new ConcurrentHashMap<>();
    @Nullable
    private static volatile ResourceKey<Level> activeDimension = null;

    /**
     * 实时已加载实体最近一帧精确外观快照，用于在跨越区块/追踪边界卸载瞬间实现 C0 零跳变 LOD 交接。
     */
    public record LiveHandover(
            Vec3 pos,
            float bodyYawDeg,
            float scale,
            String modelPreset,
            GiantessLodPose pose,
            int packedLight,
            long timestampNs
    ) {
    }

    private ClientHorizonStore() {
    }

    public static final class TrackedHorizonGiant {
        private final UUID uuid;
        private Vec3 prevPos;
        private Vec3 currPos;
        private float prevYaw;
        private float currYaw;
        private float prevLegSwing;
        private float currLegSwing;
        private float prevArmSwing;
        private float currArmSwing;
        private float prevScale;
        private float scale;
        private String modelPreset;
        private float prevTorsoPitchDeg;
        private float torsoPitchDeg;
        private int postureId;
        private long lastUpdateGameTimeNs;

        private TrackedHorizonGiant(S2CHorizonGiantsPacket.HorizonGiantSnapshot snap, long nowNs) {
            this.uuid = snap.uuid();
            Vec3 pos = new Vec3(snap.x(), snap.y(), snap.z());
            this.prevPos = pos;
            this.currPos = pos;
            this.prevYaw = snap.bodyYawDeg();
            this.currYaw = snap.bodyYawDeg();
            this.prevLegSwing = snap.legSwingRad();
            this.currLegSwing = snap.legSwingRad();
            this.prevArmSwing = snap.armSwingRad();
            this.currArmSwing = snap.armSwingRad();
            this.prevScale = snap.scale();
            this.scale = snap.scale();
            this.modelPreset = snap.modelPreset();
            this.prevTorsoPitchDeg = snap.torsoPitchDeg();
            this.torsoPitchDeg = snap.torsoPitchDeg();
            this.postureId = snap.postureId();
            this.lastUpdateGameTimeNs = nowNs;
        }

        private void updateFrom(S2CHorizonGiantsPacket.HorizonGiantSnapshot snap, long nowNs) {
            Vec3 newPos = new Vec3(snap.x(), snap.y(), snap.z());
            if (newPos.distanceToSqr(this.currPos) > TELEPORT_SNAP_DIST_SQ) {
                // 瞬移时直接对齐，防止巨像在天际线拉出长距离残影
                this.prevPos = newPos;
                this.currPos = newPos;
                this.prevYaw = snap.bodyYawDeg();
                this.currYaw = snap.bodyYawDeg();
                this.prevLegSwing = snap.legSwingRad();
                this.currLegSwing = snap.legSwingRad();
                this.prevArmSwing = snap.armSwingRad();
                this.currArmSwing = snap.armSwingRad();
                this.prevScale = snap.scale();
                this.scale = snap.scale();
                this.prevTorsoPitchDeg = snap.torsoPitchDeg();
                this.torsoPitchDeg = snap.torsoPitchDeg();
            } else {
                // 捕获当前渲染时刻的连续插值点作为新起点，确保网络抖动下也保持 C0 连续无跳变
                float tPos = Mth.clamp(computeRawAlpha(nowNs), 0.0F, 1.0F);
                this.prevPos = lerpPosUnclamped(this.prevPos, this.currPos, tPos);
                this.prevYaw = lerpAngleUnclamped(this.prevYaw, this.currYaw, tPos);
                this.prevLegSwing = Mth.lerp(tPos, this.prevLegSwing, this.currLegSwing);
                this.prevArmSwing = Mth.lerp(tPos, this.prevArmSwing, this.currArmSwing);
                this.prevScale = Mth.lerp(tPos, this.prevScale, this.scale);
                this.prevTorsoPitchDeg = Mth.lerp(tPos, this.prevTorsoPitchDeg, this.torsoPitchDeg);

                this.currPos = newPos;
                this.currYaw = snap.bodyYawDeg();
                this.currLegSwing = snap.legSwingRad();
                this.currArmSwing = snap.armSwingRad();
                this.scale = snap.scale();
                this.torsoPitchDeg = snap.torsoPitchDeg();
            }

            this.modelPreset = snap.modelPreset();
            this.postureId = snap.postureId();
            this.lastUpdateGameTimeNs = nowNs;
        }

        private float computeRawAlpha(long nowNs) {
            long elapsed = nowNs - this.lastUpdateGameTimeNs;
            if (elapsed <= 0L) {
                return 0.0F;
            }
            return (float) (elapsed / (double) SNAPSHOT_INTERVAL_NS);
        }

        public float getInterpAlpha(long nowNs) {
            return Mth.clamp(computeRawAlpha(nowNs), 0.0F, MAX_INTERP_T);
        }

        public UUID getUuid() {
            return this.uuid;
        }

        public Vec3 getPrevPos() {
            return this.prevPos;
        }

        public Vec3 getCurrPos() {
            return this.currPos;
        }

        public Vec3 getInterpolatedPos(long nowNs) {
            float t = getInterpAlpha(nowNs);
            return lerpPosUnclamped(this.prevPos, this.currPos, t);
        }

        public float getInterpolatedYawDeg(long nowNs) {
            float t = getInterpAlpha(nowNs);
            return lerpAngleUnclamped(this.prevYaw, this.currYaw, t);
        }

        public float getInterpolatedLegSwingRad(long nowNs) {
            float t = getInterpAlpha(nowNs);
            return this.prevLegSwing + (this.currLegSwing - this.prevLegSwing) * t;
        }

        public float getInterpolatedArmSwingRad(long nowNs) {
            float t = getInterpAlpha(nowNs);
            return this.prevArmSwing + (this.currArmSwing - this.prevArmSwing) * t;
        }

        public float getInterpolatedScale(long nowNs) {
            float t = Mth.clamp(computeRawAlpha(nowNs), 0.0F, 1.0F);
            return Mth.lerp(t, this.prevScale, this.scale);
        }

        public float getInterpolatedTorsoPitchDeg(long nowNs) {
            float t = Mth.clamp(computeRawAlpha(nowNs), 0.0F, 1.0F);
            return Mth.lerp(t, this.prevTorsoPitchDeg, this.torsoPitchDeg);
        }

        public float getScale() {
            return this.scale;
        }

        public String getModelPreset() {
            return this.modelPreset;
        }

        public float getTorsoPitchDeg() {
            return this.torsoPitchDeg;
        }

        public int getPostureId() {
            return this.postureId;
        }

        public long getLastUpdateGameTimeNs() {
            return this.lastUpdateGameTimeNs;
        }

        private static Vec3 lerpPosUnclamped(Vec3 a, Vec3 b, float t) {
            double dt = t;
            return new Vec3(
                    a.x + (b.x - a.x) * dt,
                    a.y + (b.y - a.y) * dt,
                    a.z + (b.z - a.z) * dt
            );
        }

        private static float lerpAngleUnclamped(float fromDeg, float toDeg, float t) {
            float delta = Mth.wrapDegrees(toDeg - fromDeg);
            return Mth.wrapDegrees(fromDeg + delta * t);
        }
    }

    /**
     * 应用服务端 5Hz 维度全量快照，平滑更新现存条目并剔除已移除/死亡的巨像。
     */
    public static void applyServerSnapshot(List<S2CHorizonGiantsPacket.HorizonGiantSnapshot> snapshots) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            activeDimension = mc.level.dimension();
        }
        if (snapshots == null || snapshots.isEmpty()) {
            TRACKED.clear();
            return;
        }

        long nowNs = System.nanoTime();
        Set<UUID> seen = new HashSet<>(snapshots.size() * 2);
        for (S2CHorizonGiantsPacket.HorizonGiantSnapshot snap : snapshots) {
            UUID id = snap.uuid();
            seen.add(id);
            TrackedHorizonGiant existing = TRACKED.get(id);
            if (existing == null) {
                TRACKED.put(id, new TrackedHorizonGiant(snap, nowNs));
            } else {
                existing.updateFrom(snap, nowNs);
            }
        }

        TRACKED.keySet().retainAll(seen);
    }

    /**
     * 记录已加载巨大娘的当前帧精确位姿与光照，用于区块卸载瞬间平滑交接给远景 LOD，消除位置与动作瞬跳。
     */
    public static void recordLiveEntityHandover(
            GiantessDummyEntity entity,
            float partialTick,
            int packedLight
    ) {
        if (entity == null || entity.isClientPreviewDummy() || !entity.isAlive()) {
            return;
        }
        Vec3 pos = entity.getPosition(partialTick);
        float yaw = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        GiantessLodPose pose = GiantessLodPose.fromLiveEntity(entity, partialTick);
        LIVE_HANDOVERS.put(entity.getUUID(), new LiveHandover(
                pos,
                yaw,
                entity.getGiantessScale(),
                entity.getModelPreset(),
                pose,
                packedLight,
                System.nanoTime()
        ));
    }

    /**
     * 读取指定实体最近缓存的实时交接快照（超时则自动清理并返回 {@code null}）。
     */
    @Nullable
    public static LiveHandover getRecentLiveHandover(UUID uuid, long nowNs) {
        LiveHandover handover = LIVE_HANDOVERS.get(uuid);
        if (handover == null) {
            return null;
        }
        long ageNs = nowNs - handover.timestampNs();
        if (ageNs < 0L || ageNs > LIVE_HANDOVER_EXPIRE_NS) {
            LIVE_HANDOVERS.remove(uuid, handover);
            return null;
        }
        return handover;
    }

    /**
     * 切换维度时自动清空上一维度的旧快照，避免跨维度残影。
     */
    public static void ensureDimension(@Nullable ResourceKey<Level> dimension) {
        if (dimension == null) {
            if (!TRACKED.isEmpty()) {
                TRACKED.clear();
            }
            if (!LIVE_HANDOVERS.isEmpty()) {
                LIVE_HANDOVERS.clear();
            }
            activeDimension = null;
            return;
        }
        if (activeDimension != null && !activeDimension.equals(dimension)) {
            TRACKED.clear();
            LIVE_HANDOVERS.clear();
        }
        activeDimension = dimension;
    }

    public static Collection<TrackedHorizonGiant> getTrackedGiants() {
        return TRACKED.values();
    }

    public static boolean isEmpty() {
        return TRACKED.isEmpty();
    }

    public static int size() {
        return TRACKED.size();
    }

    public static void clear() {
        TRACKED.clear();
        LIVE_HANDOVERS.clear();
        activeDimension = null;
    }

    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }
}
