package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 巨娘真实视觉与短期空间认知系统（双端可用几何 + 服务端权威感知状态机）：
 * <ul>
 *   <li>视锥严格锚定在真实旋转后的 {@code head} OBB 双眼世界坐标与朝向（必须转头/低头才能看见）；</li>
 *   <li>双层矩形梯台视野：中央专注锥（水平 ±26° / 垂直 ±22°）与余光扇台（水平 ±64° / 垂直 ±44°）；</li>
 *   <li>分帧多点视线遮挡（LOS）校验，单次最多检验按优先级排序的前 24 个候选实体，支持 1.5x ~ 500x；</li>
 *   <li>维护 5 秒短期空间记忆（100 ticks）与 10 秒彻底遗忘（200 ticks），以及认知事件队列；</li>
 *   <li>主动视觉 LookAt 与好奇扫描建议器，取代无条件全图雷达锁头。</li>
 * </ul>
 */
public final class GiantessVisionSystem {

    /** 视觉系统总开关（关闭时调用方可平滑回退旧雷达 LookAt 模式） */
    public static volatile boolean enabled = true;

    /** 中央专注锥半角（度）：全角水平 52°、垂直 44° */
    public static final double FOCAL_HALF_HORIZ_DEG = 26.0D;
    public static final double FOCAL_HALF_VERT_DEG = 22.0D;

    /** 余光扇台半角（度）：全角水平 128°、垂直 88° */
    public static final double PERIPHERAL_HALF_HORIZ_DEG = 64.0D;
    public static final double PERIPHERAL_HALF_VERT_DEG = 44.0D;

    /** 常规/高速分帧扫描周期（ticks） */
    public static final int NORMAL_SCAN_INTERVAL_TICKS = 4;
    public static final int FAST_SCAN_INTERVAL_TICKS = 3;

    /** 单次扫描最多执行地形射线遮挡（LOS）校验的候选实体上限 */
    public static final int MAX_LOS_CHECKS_PER_SCAN = 24;

    /** 非玩家实体空间查询半径封顶，防止 500x 巨型 AABB 遍历卡顿 TPS */
    private static final double MAX_ENTITY_QUERY_RADIUS = 140.0D;
    private static final double MIN_ENTITY_QUERY_RADIUS = 48.0D;

    /** 短期空间记忆有效期（5 秒）与彻底遗忘阈值（10 秒） */
    public static final int MEMORY_RETAIN_TICKS = 100;
    public static final int MEMORY_FORGET_TICKS = 200;

    /** 主人丢失触发阈值（7 秒真实失联才判定丢失）、重新发现冷却（8 秒）与张望搜索持续时间 */
    private static final int OWNER_LOST_TRIGGER_TICKS = 140;
    private static final int OWNER_SPOTTED_COOLDOWN_TICKS = 160;
    private static final int OWNER_LOST_SEARCH_DURATION_TICKS = 120;

    /** 认知事件节流与队列上限 */
    private static final int NEW_ENTITY_EVENT_COOLDOWN_TICKS = 30;
    private static final int UNDERFOOT_EVENT_COOLDOWN_TICKS = 40;
    private static final int POI_EVENT_COOLDOWN_TICKS = 100;
    private static final int MAX_PENDING_EVENTS = 6;

    /** 显著兴趣方块（POI）低成本采样参数 */
    public static final int POI_SCAN_INTERVAL_TICKS = 15;
    private static final int POI_GLANCE_WINDOW_TICKS = 45;
    private static final int POI_HORIZONTAL_SAMPLES = 5;
    private static final int POI_VERTICAL_SAMPLES = 3;
    private static final double POI_DEDUP_DIST_SQ = 25.0D;

    /** 预计算视野半角正切值 */
    private static final double TAN_FOCAL_HORIZ = Math.tan(Math.toRadians(FOCAL_HALF_HORIZ_DEG));
    private static final double TAN_FOCAL_VERT = Math.tan(Math.toRadians(FOCAL_HALF_VERT_DEG));
    private static final double TAN_PERIPHERAL_HORIZ = Math.tan(Math.toRadians(PERIPHERAL_HALF_HORIZ_DEG));
    private static final double TAN_PERIPHERAL_VERT = Math.tan(Math.toRadians(PERIPHERAL_HALF_VERT_DEG));

    /** 实体视线采样命中容差平方（避免贴地目标被自身立足方块边缘误挡） */
    private static final double LOS_TARGET_TOLERANCE_SQ = 0.35D;

    /**
     * 视野分区枚举。
     */
    public enum VisionZone {
        NONE,
        PERIPHERAL,
        FOCAL
    }

    /**
     * 视觉认知事件枚举（供 AI 反应、表情与音效系统消费）。
     */
    public enum VisionEvent {
        OWNER_SPOTTED,
        OWNER_LOST,
        NEW_ENTITY_SPOTTED,
        UNDERFOOT_ALERT,
        POI_SPOTTED
    }

    /**
     * 主动注视建议原因枚举。
     */
    public enum LookTargetReason {
        UNDERFOOT,
        OWNER,
        NEARBY_CURIOSITY,
        NEW_ENTITY,
        PERIPHERAL_CHECK,
        LOST_OWNER_SEARCH,
        POI,
        HORIZON_SCAN
    }

    /**
     * 主动视觉 LookAt 与好奇扫描建议结果。
     */
    public record VisionLookTarget(
            Vec3 worldPos,
            LookTargetReason reason,
            @Nullable UUID entityUuid,
            float priority,
            float turnSpeedMul
    ) {
    }

    /**
     * 视觉目标与短期记忆只读快照记录。
     */
    public record SeenEntityRecord(
            UUID entityUuid,
            int entityId,
            String entityName,
            Vec3 lastKnownPos,
            Vec3 lastVelocity,
            double distance,
            VisionZone zone,
            int priority,
            boolean owner,
            boolean player,
            boolean underfootDanger,
            boolean visible,
            int firstSeenTick,
            int lastSeenTick,
            int ticksSinceSeen
    ) {
        /**
         * 当前可见或仍在 5 秒短期空间记忆有效期内时返回 {@code true}。
         */
        public boolean isShortTermMemoryActive() {
            return this.visible || this.ticksSinceSeen <= MEMORY_RETAIN_TICKS;
        }
    }

    /**
     * 双层矩形截顶梯台视锥几何体（双端可用）。
     * 顶点统一顺序：{@code 0=左上(-right, +up), 1=右上(+right, +up), 2=右下(+right, -up), 3=左下(-right, -up)}。
     */
    public record FrustumGeometry(
            Vec3 eyePos,
            Vec3 forward,
            Vec3 up,
            Vec3 right,
            double nearDist,
            double farDist,
            Vec3[] nearCorners,
            Vec3[] farPeripheralCorners,
            Vec3[] nearFocalCorners,
            Vec3[] farFocalCorners
    ) {
        /**
         * 精确判定世界点位于中央专注锥、余光扇台还是视锥之外（与调试线框几何 100% 一致）。
         */
        public VisionZone classifyPoint(Vec3 worldPos) {
            Vec3 delta = worldPos.subtract(this.eyePos);
            double depth = delta.dot(this.forward);
            if (depth < this.nearDist || depth > this.farDist) {
                return VisionZone.NONE;
            }
            double xAbs = Math.abs(delta.dot(this.right));
            double yAbs = Math.abs(delta.dot(this.up));
            if (xAbs <= depth * TAN_FOCAL_HORIZ && yAbs <= depth * TAN_FOCAL_VERT) {
                return VisionZone.FOCAL;
            }
            if (xAbs <= depth * TAN_PERIPHERAL_HORIZ && yAbs <= depth * TAN_PERIPHERAL_VERT) {
                return VisionZone.PERIPHERAL;
            }
            return VisionZone.NONE;
        }

        /**
         * 返回远裁面光轴中心点。
         */
        public Vec3 getFocalEndPoint() {
            return this.eyePos.add(this.forward.scale(this.farDist));
        }
    }

    private static final class MemoryEntry {
        final UUID entityUuid;
        int entityId;
        String entityName;
        Vec3 lastKnownPos;
        Vec3 lastVelocity;
        double distance;
        VisionZone zone;
        int priority;
        boolean owner;
        boolean player;
        boolean underfootDanger;
        boolean visible;
        int firstSeenTick;
        int lastSeenTick;

        MemoryEntry(UUID entityUuid, int entityId, String entityName, Vec3 pos, int currentTick) {
            this.entityUuid = entityUuid;
            this.entityId = entityId;
            this.entityName = entityName;
            this.lastKnownPos = pos;
            this.lastVelocity = Vec3.ZERO;
            this.zone = VisionZone.NONE;
            this.firstSeenTick = currentTick;
            this.lastSeenTick = currentTick;
        }

        SeenEntityRecord toRecord(int currentTick) {
            int ticksSinceSeen = this.visible ? 0 : Math.max(0, currentTick - this.lastSeenTick);
            return new SeenEntityRecord(
                    this.entityUuid,
                    this.entityId,
                    this.entityName,
                    this.lastKnownPos,
                    this.lastVelocity,
                    this.distance,
                    this.zone,
                    this.priority,
                    this.owner,
                    this.player,
                    this.underfootDanger,
                    this.visible,
                    this.firstSeenTick,
                    this.lastSeenTick,
                    ticksSinceSeen
            );
        }
    }

    private record CandidateEntity(
            LivingEntity entity,
            VisionZone zone,
            double distance,
            boolean owner,
            boolean player,
            boolean underfootDanger,
            boolean moving,
            int priority,
            Vec3 primaryAimPos
    ) {
    }

    private record HeadPoseBasis(Vec3 eyePos, Vec3 forward, Vec3 up, Vec3 right) {
    }

    private record PoiHit(BlockPos blockPos, String kind, int score, double distSq) {
    }

    private final Map<UUID, MemoryEntry> memoryMap = new HashMap<>();
    private final Deque<VisionEvent> pendingEvents = new ArrayDeque<>(MAX_PENDING_EVENTS);
    private List<SeenEntityRecord> visibleSnapshot = Collections.emptyList();
    private List<SeenEntityRecord> rememberedSnapshot = Collections.emptyList();

    private int ticksSinceLastScan = NORMAL_SCAN_INTERVAL_TICKS;
    private int ticksSincePoiScan = POI_SCAN_INTERVAL_TICKS;
    private Vec3 lastScanPos = Vec3.ZERO;
    private Vec3 lastScanForward = new Vec3(0.0D, 0.0D, 1.0D);
    private boolean hasScanBaseline = false;

    @Nullable
    private UUID trackedOwnerUuid = null;
    private boolean ownerEverSeen = false;
    private boolean ownerVisible = false;
    private boolean ownerLostFired = false;
    private int ownerTicksSinceSeen = 0;
    @Nullable
    private Vec3 ownerLastKnownPos = null;
    private int ownerLostSearchTicks = 0;
    private int ownerSearchPhase = 0;

    private int newEntityEventCooldown = 0;
    private int underfootEventCooldown = 0;
    private int poiEventCooldown = 0;

    @Nullable
    private BlockPos lastPoiBlockPos = null;
    @Nullable
    private Vec3 lastPoiPos = null;
    @Nullable
    private String lastPoiKind = null;
    private int lastPoiSeenTick = -1000;
    private int poiGlanceCooldown = 0;

    private float horizonTargetYawOffset = 0.0F;
    private float horizonTargetPitchDeg = 4.0F;
    private int horizonHoldTicks = 0;

    @Nullable
    private VisionLookTarget suggestedLookTarget = null;

    /**
     * 计算指定体型下的近裁面距离。
     */
    public static double computeNearPlane(float scale) {
        return Math.max(0.35D, scale * 0.12D);
    }

    /**
     * 计算指定体型下的远裁面距离（自适应 1.5x ~ 500x）。
     */
    public static double computeFarPlane(float scale) {
        double nearDist = computeNearPlane(scale);
        return Math.max(nearDist + 4.0D, Mth.clamp(24.0D + scale * 3.2D, 28.0D, 420.0D));
    }

    /**
     * 计算巨娘当前真实双层视锥几何体（服务端/客户端通用）。
     */
    public static FrustumGeometry computeFrustumGeometry(GiantessDummyEntity giantess) {
        return computeFrustumGeometry(giantess, 1.0F);
    }

    /**
     * 按 {@code partialTick} 平滑内插计算巨娘双层视锥几何体（供客户端调试线框零抖动绘制）。
     */
    public static FrustumGeometry computeFrustumGeometry(GiantessDummyEntity giantess, float partialTick) {
        float scale = giantess.getGiantessScale();
        double nearDist = computeNearPlane(scale);
        double farDist = computeFarPlane(scale);
        HeadPoseBasis basis = resolveHeadPoseBasis(giantess, Mth.clamp(partialTick, 0.0F, 1.0F));

        Vec3[] nearCorners = buildPlaneCorners(
                basis.eyePos, basis.forward, basis.right, basis.up,
                nearDist, TAN_PERIPHERAL_HORIZ, TAN_PERIPHERAL_VERT
        );
        Vec3[] farPeripheralCorners = buildPlaneCorners(
                basis.eyePos, basis.forward, basis.right, basis.up,
                farDist, TAN_PERIPHERAL_HORIZ, TAN_PERIPHERAL_VERT
        );
        Vec3[] nearFocalCorners = buildPlaneCorners(
                basis.eyePos, basis.forward, basis.right, basis.up,
                nearDist, TAN_FOCAL_HORIZ, TAN_FOCAL_VERT
        );
        Vec3[] farFocalCorners = buildPlaneCorners(
                basis.eyePos, basis.forward, basis.right, basis.up,
                farDist, TAN_FOCAL_HORIZ, TAN_FOCAL_VERT
        );
        return new FrustumGeometry(
                basis.eyePos,
                basis.forward,
                basis.up,
                basis.right,
                nearDist,
                farDist,
                nearCorners,
                farPeripheralCorners,
                nearFocalCorners,
                farFocalCorners
        );
    }

    /**
     * 服务端每 tick 驱动视觉扫描、短期记忆衰减、认知事件触发与主动 LookAt 建议更新。
     */
    public void tick(GiantessDummyEntity giantess) {
        if (giantess.level().isClientSide) {
            return;
        }
        if (!enabled) {
            if (!this.memoryMap.isEmpty() || !this.pendingEvents.isEmpty() || this.suggestedLookTarget != null) {
                this.reset();
            }
            return;
        }

        int currentTick = giantess.tickCount;
        this.syncTrackedOwner(giantess.getOwnerUuid());
        this.decrementCooldowns();

        // 1. 闭眼、蜷缩睡觉或无力倒地时暂停视野感知，仅保留既有短期记忆自然老化
        boolean eyesClosed = giantess.areEyesClosed()
                || giantess.isIncapacitated()
                || giantess.getPosture() == GiantessDummyEntity.POSTURE_CURL_SLEEP;
        if (eyesClosed) {
            this.handleEyesClosed(currentTick);
            return;
        }

        FrustumGeometry frustum = computeFrustumGeometry(giantess, 1.0F);
        this.ticksSinceLastScan++;
        this.ticksSincePoiScan++;
        if (this.ownerEverSeen && !this.ownerVisible) {
            this.ownerTicksSinceSeen++;
        }

        // 2. 判断是否需要执行分帧实体与 LOS 扫描（高速移动或剧烈转头时缩短至 3 tick）
        int requiredInterval = this.shouldUseFastScan(giantess, frustum)
                ? FAST_SCAN_INTERVAL_TICKS
                : NORMAL_SCAN_INTERVAL_TICKS;
        if (this.ticksSinceLastScan >= requiredInterval) {
            this.ticksSinceLastScan = 0;
            this.lastScanPos = giantess.position();
            this.lastScanForward = frustum.forward();
            this.hasScanBaseline = true;
            this.performEntityVisionScan(giantess, frustum, currentTick);
        } else {
            this.pruneExpiredMemories(currentTick);
        }

        // 3. 检测主人丢失事件（真正离开视野且不在紧贴脚边近距感知圈内，超过阈值后才进入疑惑张望）
        this.updateOwnerLostState(giantess);

        // 4. 低成本每 15 tick 采样视野内显著兴趣方块（蛋糕/篝火/村庄钟/发光方块）
        if (this.ticksSincePoiScan >= POI_SCAN_INTERVAL_TICKS) {
            this.ticksSincePoiScan = 0;
            this.scanPoiBlocks(giantess, frustum, currentTick);
        }

        // 5. 更新主动注视与好奇扫描建议
        this.suggestedLookTarget = this.computeSuggestedLookTarget(giantess, frustum, currentTick);
    }

    /**
     * 判断指定实体当前帧是否处于真实可见列表中。
     */
    public boolean canCurrentlySee(@Nullable Entity entity) {
        if (!enabled || entity == null) {
            return false;
        }
        MemoryEntry entry = this.memoryMap.get(entity.getUUID());
        return entry != null && entry.visible;
    }

    /**
     * 判断巨娘是否仍感知到指定实体（当前可见，或仍在 5 秒短期空间记忆有效期内）。
     */
    public boolean isAwareOf(@Nullable Entity entity) {
        if (!enabled || entity == null) {
            return false;
        }
        for (SeenEntityRecord record : this.rememberedSnapshot) {
            if (record.entityUuid().equals(entity.getUUID())) {
                return record.isShortTermMemoryActive();
            }
        }
        return false;
    }

    /**
     * 主人当前是否处于真实视野内。
     */
    public boolean isOwnerVisible() {
        return enabled && this.ownerVisible;
    }

    /**
     * 主人是否刚从视野中丢失并仍处于疑惑寻找记忆期内。
     */
    public boolean isOwnerRecentlyLost() {
        return enabled
                && this.ownerEverSeen
                && !this.ownerVisible
                && this.ownerTicksSinceSeen >= OWNER_LOST_TRIGGER_TICKS
                && this.ownerTicksSinceSeen <= MEMORY_FORGET_TICKS;
    }

    /**
     * 返回当前可见实体只读快照（按优先级降序、距离升序排列）。
     */
    public List<SeenEntityRecord> getVisibleEntities() {
        return this.visibleSnapshot;
    }

    /**
     * 返回当前保留记忆中的全部实体只读快照（含当前可见与 10 秒内未遗忘的记忆）。
     */
    public List<SeenEntityRecord> getRememberedEntities() {
        return this.rememberedSnapshot;
    }

    /**
     * 返回当前建议的主动注视目标；闭眼、睡觉或头部保护抑制时返回 {@code null}。
     */
    @Nullable
    public VisionLookTarget getSuggestedLookTarget() {
        return enabled ? this.suggestedLookTarget : null;
    }

    /**
     * 消费并返回最新一条待处理认知事件；队列为空时返回 {@code null}。
     */
    @Nullable
    public VisionEvent consumeLatestEvent() {
        return this.pendingEvents.pollLast();
    }

    /**
     * 返回主人最后被看见的世界坐标（若尚未见过主人则返回 {@code null}）。
     */
    @Nullable
    public Vec3 getOwnerLastKnownPos() {
        return this.ownerLastKnownPos;
    }

    /**
     * 返回最近一次在视野中发现的兴趣方块世界中心坐标。
     */
    @Nullable
    public Vec3 getLastPoiPos() {
        return this.lastPoiPos;
    }

    /**
     * 返回最近一次发现的兴趣方块中文类别名称。
     */
    @Nullable
    public String getLastPoiKind() {
        return this.lastPoiKind;
    }

    /**
     * 清空全部视觉缓存、短期记忆与事件队列。
     */
    public void reset() {
        this.memoryMap.clear();
        this.pendingEvents.clear();
        this.visibleSnapshot = Collections.emptyList();
        this.rememberedSnapshot = Collections.emptyList();
        this.ticksSinceLastScan = NORMAL_SCAN_INTERVAL_TICKS;
        this.ticksSincePoiScan = POI_SCAN_INTERVAL_TICKS;
        this.hasScanBaseline = false;
        this.trackedOwnerUuid = null;
        this.ownerEverSeen = false;
        this.ownerVisible = false;
        this.ownerLostFired = false;
        this.ownerTicksSinceSeen = 0;
        this.ownerLastKnownPos = null;
        this.ownerLostSearchTicks = 0;
        this.ownerSearchPhase = 0;
        this.newEntityEventCooldown = 0;
        this.underfootEventCooldown = 0;
        this.poiEventCooldown = 0;
        this.lastPoiBlockPos = null;
        this.lastPoiPos = null;
        this.lastPoiKind = null;
        this.lastPoiSeenTick = -1000;
        this.poiGlanceCooldown = 0;
        this.horizonHoldTicks = 0;
        this.suggestedLookTarget = null;
    }

    private void syncTrackedOwner(@Nullable UUID currentOwner) {
        if ((this.trackedOwnerUuid == null && currentOwner == null)
                || (this.trackedOwnerUuid != null && this.trackedOwnerUuid.equals(currentOwner))) {
            return;
        }
        this.trackedOwnerUuid = currentOwner;
        this.ownerEverSeen = false;
        this.ownerVisible = false;
        this.ownerLostFired = false;
        this.ownerTicksSinceSeen = 0;
        this.ownerLastKnownPos = null;
        this.ownerLostSearchTicks = 0;
    }

    private void decrementCooldowns() {
        if (this.newEntityEventCooldown > 0) {
            this.newEntityEventCooldown--;
        }
        if (this.underfootEventCooldown > 0) {
            this.underfootEventCooldown--;
        }
        if (this.poiEventCooldown > 0) {
            this.poiEventCooldown--;
        }
        if (this.poiGlanceCooldown > 0) {
            this.poiGlanceCooldown--;
        }
        if (this.ownerLostSearchTicks > 0) {
            this.ownerLostSearchTicks--;
            this.ownerSearchPhase++;
        }
    }

    private void handleEyesClosed(int currentTick) {
        boolean anyChanged = false;
        for (MemoryEntry entry : this.memoryMap.values()) {
            if (entry.visible) {
                entry.visible = false;
                anyChanged = true;
            }
        }
        this.ownerVisible = false;
        this.suggestedLookTarget = null;
        if (anyChanged) {
            this.rebuildSnapshots(currentTick);
        } else {
            this.pruneExpiredMemories(currentTick);
        }
    }

    private boolean shouldUseFastScan(GiantessDummyEntity giantess, FrustumGeometry frustum) {
        if (!this.hasScanBaseline) {
            return true;
        }
        double moveThreshold = Math.max(0.8D, giantess.getGiantessScale() * 0.08D);
        if (giantess.position().distanceToSqr(this.lastScanPos) >= moveThreshold * moveThreshold) {
            return true;
        }
        return frustum.forward().dot(this.lastScanForward) < 0.96D;
    }

    private void performEntityVisionScan(GiantessDummyEntity giantess, FrustumGeometry frustum, int currentTick) {
        Level level = giantess.level();
        float scale = giantess.getGiantessScale();
        Entity grabbed = giantess.getGrabbedEntity();

        // 先将全部记忆标为本轮待确认
        for (MemoryEntry entry : this.memoryMap.values()) {
            entry.visible = false;
        }

        // 1. 收集视锥候选实体（玩家直查全远裁面；非玩家限定查询半径封顶防 500x 卡顿）
        List<CandidateEntity> candidates = new ArrayList<>(32);
        Set<Integer> visitedIds = new HashSet<>();

        double farSq = frustum.farDist() * frustum.farDist();
        for (Player player : level.players()) {
            if (!isTrackableLiving(player, giantess, grabbed)) {
                continue;
            }
            double distSq = player.position().distanceToSqr(frustum.eyePos());
            if (distSq > farSq + 16.0D) {
                continue;
            }
            visitedIds.add(player.getId());
            this.tryAddCandidate(giantess, frustum, player, candidates);
        }

        double entityRadius = Math.min(
                frustum.farDist(),
                Mth.clamp(scale * 2.2D, MIN_ENTITY_QUERY_RADIUS, MAX_ENTITY_QUERY_RADIUS)
        );
        AABB queryBox = buildClampedFrustumAabb(giantess, frustum, entityRadius);
        List<LivingEntity> nearbyEntities = level.getEntitiesOfClass(
                LivingEntity.class,
                queryBox,
                entity -> !visitedIds.contains(entity.getId()) && isTrackableLiving(entity, giantess, grabbed)
        );
        for (LivingEntity entity : nearbyEntities) {
            if (entity.position().distanceToSqr(frustum.eyePos()) > entityRadius * entityRadius + 16.0D) {
                continue;
            }
            this.tryAddCandidate(giantess, frustum, entity, candidates);
        }

        // 2. 按优先级降序、距离升序排序，仅对前 24 个执行地形射线遮挡校验
        candidates.sort(Comparator.comparingInt(CandidateEntity::priority).reversed()
                .thenComparingDouble(CandidateEntity::distance));
        int losBudget = Math.min(MAX_LOS_CHECKS_PER_SCAN, candidates.size());

        boolean wasOwnerVisible = this.ownerVisible;
        int prevOwnerTicksSinceSeen = this.ownerTicksSinceSeen;
        boolean foundOwner = false;
        boolean foundNewNotable = false;
        boolean foundUnderfoot = false;

        for (int i = 0; i < losBudget; i++) {
            CandidateEntity candidate = candidates.get(i);
            LivingEntity entity = candidate.entity();
            if (!hasLineOfSight(level, giantess, frustum.eyePos(), entity)) {
                continue;
            }

            UUID uuid = entity.getUUID();
            boolean isBrandNew = !this.memoryMap.containsKey(uuid);
            MemoryEntry entry = this.memoryMap.computeIfAbsent(
                    uuid,
                    id -> new MemoryEntry(id, entity.getId(), entity.getName().getString(),
                            candidate.primaryAimPos(), currentTick)
            );
            Vec3 prevPos = entry.lastKnownPos;
            entry.entityId = entity.getId();
            entry.entityName = entity.getName().getString();
            entry.lastKnownPos = candidate.primaryAimPos();
            entry.lastVelocity = entity.getDeltaMovement().horizontalDistanceSqr() > 1.0E-5D
                    ? entity.getDeltaMovement()
                    : candidate.primaryAimPos().subtract(prevPos);
            entry.distance = candidate.distance();
            entry.zone = candidate.zone();
            entry.priority = candidate.priority();
            entry.owner = candidate.owner();
            entry.player = candidate.player();
            entry.underfootDanger = candidate.underfootDanger();
            entry.visible = true;
            entry.lastSeenTick = currentTick;

            if (candidate.owner()) {
                foundOwner = true;
                this.ownerLastKnownPos = candidate.primaryAimPos();
            } else if (isBrandNew && candidate.priority() >= 200) {
                foundNewNotable = true;
            }
            if (candidate.underfootDanger()) {
                foundUnderfoot = true;
            }
        }

        if (foundNewNotable && this.newEntityEventCooldown <= 0) {
            this.pushEvent(VisionEvent.NEW_ENTITY_SPOTTED);
            this.newEntityEventCooldown = NEW_ENTITY_EVENT_COOLDOWN_TICKS;
        }
        if (foundOwner && !wasOwnerVisible && (!this.ownerEverSeen || prevOwnerTicksSinceSeen >= OWNER_SPOTTED_COOLDOWN_TICKS)) {
            this.pushEvent(VisionEvent.OWNER_SPOTTED);
        }
        if (foundUnderfoot && this.underfootEventCooldown <= 0) {
            this.pushEvent(VisionEvent.UNDERFOOT_ALERT);
            this.underfootEventCooldown = UNDERFOOT_EVENT_COOLDOWN_TICKS;
        }

        // 3. 更新主人可见状态（先压低优先级事件再压高优先级，保证 consumeLatestEvent 优先弹出脚下告警与主人事件）
        if (foundOwner) {
            this.ownerEverSeen = true;
            this.ownerVisible = true;
            this.ownerLostFired = false;
            this.ownerTicksSinceSeen = 0;
            this.ownerLostSearchTicks = 0;
        } else {
            this.ownerVisible = false;
        }

        // 4. 清理超 10 秒记忆并重建不可变快照
        this.pruneExpiredMemoriesInternal(currentTick);
        this.rebuildSnapshots(currentTick);
    }

    private void tryAddCandidate(GiantessDummyEntity giantess, FrustumGeometry frustum,
                                 LivingEntity entity, List<CandidateEntity> out) {
        Vec3 eyeSample = entity.getEyePosition();
        Vec3 torsoSample = entity.position().add(0.0D, entity.getBbHeight() * 0.5D, 0.0D);
        Vec3 footSample = entity.position().add(0.0D, Math.min(0.25D, entity.getBbHeight() * 0.2D), 0.0D);

        VisionZone zone = combineBestZone(
                frustum.classifyPoint(eyeSample),
                frustum.classifyPoint(torsoSample),
                frustum.classifyPoint(footSample)
        );
        if (zone == VisionZone.NONE) {
            return;
        }

        double distance = frustum.eyePos().distanceTo(torsoSample);
        boolean owner = giantess.isOwner(entity);
        boolean player = entity instanceof Player;
        boolean underfootDanger = isUnderfootDanger(giantess, entity);
        boolean moving = this.isEntityMoving(entity, torsoSample);
        int priority = computeEntityPriority(entity, distance, zone, owner, player, underfootDanger, moving);
        Vec3 aimPos = player ? eyeSample : torsoSample;
        out.add(new CandidateEntity(entity, zone, distance, owner, player, underfootDanger, moving, priority, aimPos));
    }

    private boolean isEntityMoving(LivingEntity entity, Vec3 currentPos) {
        if (entity.getDeltaMovement().horizontalDistanceSqr() > 0.0018D) {
            return true;
        }
        MemoryEntry prev = this.memoryMap.get(entity.getUUID());
        return prev != null && prev.lastKnownPos.distanceToSqr(currentPos) > 0.04D;
    }

    private void updateOwnerLostState(GiantessDummyEntity giantess) {
        if (!this.ownerEverSeen || this.ownerVisible || this.ownerLostFired) {
            return;
        }
        // 玩家紧贴在巨娘脚边或身旁（只是短暂绕到裙摆/小腿背面）时，仍可凭近身动静感知存在，绝不误报“主人丢了”
        if (this.trackedOwnerUuid != null) {
            Player owner = giantess.level().getPlayerByUUID(this.trackedOwnerUuid);
            if (owner != null && owner.isAlive() && !owner.isSpectator()) {
                double closePresenceDist = Math.max(4.5D, giantess.getGiantessScale() * 1.15D);
                double dx = owner.getX() - giantess.getX();
                double dz = owner.getZ() - giantess.getZ();
                if (dx * dx + dz * dz <= closePresenceDist * closePresenceDist) {
                    this.ownerTicksSinceSeen = Math.min(this.ownerTicksSinceSeen, OWNER_LOST_TRIGGER_TICKS / 2);
                    return;
                }
            }
        }
        if (this.ownerTicksSinceSeen >= OWNER_LOST_TRIGGER_TICKS) {
            this.ownerLostFired = true;
            this.ownerLostSearchTicks = OWNER_LOST_SEARCH_DURATION_TICKS;
            this.ownerSearchPhase = 0;
            this.pushEvent(VisionEvent.OWNER_LOST);
        }
    }

    private void scanPoiBlocks(GiantessDummyEntity giantess, FrustumGeometry frustum, int currentTick) {
        Level level = giantess.level();
        double maxDist = Math.min(frustum.farDist(), Math.max(24.0D, giantess.getGiantessScale() * 2.5D));
        double maxWorldY = level.getMaxBuildHeight();
        Vec3 eyePos = frustum.eyePos();
        if (!ColossalTerrainSampler.isChunkLoadedAt(level, eyePos.x, eyePos.z)) {
            return;
        }
        PoiHit best = null;

        // 固定 5×3 = 15 条低成本射线扇扫视锥，严格裁剪到已加载区块边界内，杜绝远距 clip 触发同步生区块
        for (int row = 0; row < POI_VERTICAL_SAMPLES; row++) {
            double vNorm = (row / (double) (POI_VERTICAL_SAMPLES - 1)) * 2.0D - 1.0D;
            double vFactor = vNorm * 0.72D * TAN_PERIPHERAL_VERT;
            for (int col = 0; col < POI_HORIZONTAL_SAMPLES; col++) {
                double hNorm = (col / (double) (POI_HORIZONTAL_SAMPLES - 1)) * 2.0D - 1.0D;
                double hFactor = hNorm * 0.72D * TAN_PERIPHERAL_HORIZ;
                Vec3 dir = frustum.forward()
                        .add(frustum.right().scale(hFactor))
                        .add(frustum.up().scale(vFactor))
                        .normalize();
                Vec3 rawEnd = eyePos.add(dir.scale(maxDist));
                // 500x 巨娘眼高远高于世界建筑上限：整条射线均在建筑顶之上时必然全空，直接跳过
                if (eyePos.y > maxWorldY && rawEnd.y > maxWorldY) {
                    continue;
                }
                Vec3 clippedEnd = truncateRayToLoadedChunks(level, eyePos, rawEnd);
                if (clippedEnd == null) {
                    continue;
                }
                BlockHitResult hit = level.clip(new ClipContext(
                        eyePos, clippedEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, giantess));
                if (hit.getType() != HitResult.Type.BLOCK) {
                    continue;
                }
                BlockPos pos = hit.getBlockPos();
                if (!ColossalTerrainSampler.isBlockChunkLoaded(level, pos.getX(), pos.getZ())) {
                    continue;
                }
                BlockState state = level.getBlockState(pos);
                int score = getPoiBlockScore(state);
                if (score <= 0) {
                    continue;
                }
                double distSq = pos.distToCenterSqr(eyePos);
                if (best == null || score > best.score || (score == best.score && distSq < best.distSq)) {
                    best = new PoiHit(pos, getPoiBlockKind(state), score, distSq);
                }
            }
        }

        if (best == null) {
            return;
        }
        boolean isNewLocation = this.lastPoiBlockPos == null
                || this.lastPoiBlockPos.distSqr(best.blockPos) > POI_DEDUP_DIST_SQ;
        this.lastPoiBlockPos = best.blockPos;
        this.lastPoiPos = Vec3.atCenterOf(best.blockPos);
        this.lastPoiKind = best.kind;
        this.lastPoiSeenTick = currentTick;

        if (isNewLocation && this.poiEventCooldown <= 0) {
            this.pushEvent(VisionEvent.POI_SPOTTED);
            this.poiEventCooldown = POI_EVENT_COOLDOWN_TICKS;
            this.poiGlanceCooldown = 0;
        }
    }

    @Nullable
    private VisionLookTarget computeSuggestedLookTarget(GiantessDummyEntity giantess,
                                                        FrustumGeometry frustum,
                                                        int currentTick) {
        if (giantess.isHeadLookSuppressed()) {
            return null;
        }

        // 1. 最高优先级：中央或余光视野内已看见脚下危险区生物 -> 立即低头注视脚下
        SeenEntityRecord underfootTarget = findBestVisible(rec -> rec.underfootDanger());
        if (underfootTarget != null) {
            return new VisionLookTarget(
                    stabilizeUnderfootGazePos(giantess, underfootTarget.lastKnownPos()),
                    LookTargetReason.UNDERFOOT,
                    underfootTarget.entityUuid(),
                    1.0F,
                    1.45F
            );
        }

        // 2. 看见主人 -> 温柔低头注视主人
        SeenEntityRecord ownerTarget = findBestVisible(SeenEntityRecord::owner);
        if (ownerTarget != null) {
            return new VisionLookTarget(
                    stabilizeUnderfootGazePos(giantess, ownerTarget.lastKnownPos()),
                    LookTargetReason.OWNER,
                    ownerTarget.entityUuid(),
                    0.92F,
                    1.30F
            );
        }

        // 2.5 看见任意在视野（含余光）内的玩家 -> 即使尚未认领也会自然转头低头注视玩家
        SeenEntityRecord visiblePlayer = findBestVisible(SeenEntityRecord::player);
        if (visiblePlayer != null) {
            return new VisionLookTarget(
                    stabilizeUnderfootGazePos(giantess, visiblePlayer.lastKnownPos()),
                    LookTargetReason.OWNER,
                    visiblePlayer.entityUuid(),
                    0.88F,
                    1.25F
            );
        }

        // 2.8 近身听觉/存在感好奇：巨娘眼高远高于玩家，平视时脚前 1.8*scale 内的玩家会落在视锥下方盲区；
        // 感知到身前/脚边有玩家站立、走动或跳跃时，主动低头循声看过去，再由真实视锥接管持续注视
        Player nearbyPlayer = findNearbyCuriosityPlayer(giantess);
        if (nearbyPlayer != null) {
            return new VisionLookTarget(
                    stabilizeUnderfootGazePos(giantess, nearbyPlayer.getEyePosition()),
                    LookTargetReason.NEARBY_CURIOSITY,
                    nearbyPlayer.getUUID(),
                    0.84F,
                    1.20F
            );
        }

        // 3. 余光发现移动或高显著目标 -> 好奇转头确认
        SeenEntityRecord peripheralTarget = findBestVisible(rec ->
                rec.zone() == VisionZone.PERIPHERAL
                        && rec.priority() >= 200
                        && (currentTick - rec.firstSeenTick) <= 45);
        if (peripheralTarget != null) {
            return new VisionLookTarget(
                    peripheralTarget.lastKnownPos(),
                    LookTargetReason.PERIPHERAL_CHECK,
                    peripheralTarget.entityUuid(),
                    0.82F,
                    1.15F
            );
        }

        // 4. 刚丢失主人 -> 围绕最后出现方向缓慢左右张望寻找
        if (this.isOwnerRecentlyLost() && this.ownerLostSearchTicks > 0 && this.ownerLastKnownPos != null) {
            Vec3 searchPos = this.computeLostOwnerSearchGaze(giantess, frustum, this.ownerLastKnownPos);
            return new VisionLookTarget(searchPos, LookTargetReason.LOST_OWNER_SEARCH, this.trackedOwnerUuid, 0.78F, 0.72F);
        }

        // 5. 中央专注锥内的新奇显著生物 -> 短暂专注观察
        SeenEntityRecord focalTarget = findBestVisible(rec ->
                rec.zone() == VisionZone.FOCAL
                        && (rec.player() || (rec.priority() >= 200 && (currentTick - rec.firstSeenTick) <= 60)));
        if (focalTarget != null) {
            return new VisionLookTarget(
                    focalTarget.lastKnownPos(),
                    LookTargetReason.NEW_ENTITY,
                    focalTarget.entityUuid(),
                    0.72F,
                    0.95F
            );
        }

        // 6. 视野空旷时看一眼刚发现的兴趣方块（蛋糕/篝火/村庄钟/发光方块）
        if (this.lastPoiPos != null && this.poiGlanceCooldown <= 0) {
            int poiAge = currentTick - this.lastPoiSeenTick;
            if (poiAge >= 0 && poiAge <= POI_GLANCE_WINDOW_TICKS) {
                return new VisionLookTarget(this.lastPoiPos, LookTargetReason.POI, null, 0.45F, 0.65F);
            }
            if (poiAge > POI_GLANCE_WINDOW_TICKS) {
                this.poiGlanceCooldown = 120;
            }
        }

        // 7. 视野空旷 -> 生动自然地低头打量脚下与周围地面，偶尔抬头望远
        Vec3 horizonPos = this.computeHorizonScanGaze(giantess, frustum);
        return new VisionLookTarget(horizonPos, LookTargetReason.HORIZON_SCAN, null, 0.20F, 0.65F);
    }

    /**
     * 感知脚边或身前近距范围内的玩家（解决高大体型平视时脚下玩家落在视锥下盲区而从不低头的问题）。
     */
    @Nullable
    private static Player findNearbyCuriosityPlayer(GiantessDummyEntity giantess) {
        Level level = giantess.level();
        Entity grabbed = giantess.getGrabbedEntity();
        float scale = giantess.getGiantessScale();
        double frontRadius = Math.max(8.5D, scale * 1.95D);
        double rearAudibleRadius = Math.max(5.5D, scale * 1.25D);
        double maxVerticalDiff = Math.max(6.0D, scale * 1.45D);

        Player best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        float bodyYaw = giantess.yBodyRot;
        for (Player player : level.players()) {
            if (!isTrackableLiving(player, giantess, grabbed)) {
                continue;
            }
            double dy = Math.abs(player.getY() - giantess.getY());
            if (dy > maxVerticalDiff) {
                continue;
            }
            double dx = player.getX() - giantess.getX();
            double dz = player.getZ() - giantess.getZ();
            double horizDist = Math.hypot(dx, dz);
            if (horizDist > frontRadius) {
                continue;
            }

            float yawToPlayer = horizDist > 1.0E-3D
                    ? (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F
                    : bodyYaw;
            float relYaw = Math.abs(Mth.wrapDegrees(yawToPlayer - bodyYaw));
            boolean inFrontOrSide = relYaw <= 125.0F;
            boolean activeBehind = horizDist <= rearAudibleRadius
                    && (player.getDeltaMovement().horizontalDistanceSqr() > 0.002D
                    || !player.onGround()
                    || player.isShiftKeyDown()
                    || giantess.isOwner(player));
            if (!inFrontOrSide && !activeBehind) {
                continue;
            }

            double score = (giantess.isOwner(player) ? 100.0D : 20.0D) - horizDist;
            if (score > bestScore) {
                bestScore = score;
                best = player;
            }
        }
        return best;
    }

    /**
     * 当玩家紧贴在巨娘脚下正中心极近距离时，将水平注视方向柔化到身体前方安全扇区内，
     * 既保持温柔低头直视脚边，又避免跨过脚心瞬间因 atan2 跳变导致剧烈甩头。
     */
    private static Vec3 stabilizeUnderfootGazePos(GiantessDummyEntity giantess, Vec3 rawPos) {
        double dx = rawPos.x - giantess.getX();
        double dz = rawPos.z - giantess.getZ();
        double horizDist = Math.hypot(dx, dz);
        double minStableHoriz = Math.max(1.2D, giantess.getGiantessScale() * 0.24D);
        if (horizDist >= minStableHoriz) {
            return rawPos;
        }
        float rad = giantess.yBodyRot * Mth.DEG_TO_RAD;
        double fwdX = -Mth.sin(rad);
        double fwdZ = Mth.cos(rad);
        double blend = Mth.clamp(horizDist / minStableHoriz, 0.0D, 1.0D);
        double dirX = fwdX * (1.0D - blend * 0.65D) + (horizDist > 1.0E-4D ? (dx / horizDist) * blend * 0.65D : 0.0D);
        double dirZ = fwdZ * (1.0D - blend * 0.65D) + (horizDist > 1.0E-4D ? (dz / horizDist) * blend * 0.65D : 0.0D);
        double len = Math.hypot(dirX, dirZ);
        if (len > 1.0E-4D) {
            dirX /= len;
            dirZ /= len;
        } else {
            dirX = fwdX;
            dirZ = fwdZ;
        }
        return new Vec3(
                giantess.getX() + dirX * minStableHoriz,
                rawPos.y,
                giantess.getZ() + dirZ * minStableHoriz
        );
    }

    @Nullable
    private SeenEntityRecord findBestVisible(Predicate<SeenEntityRecord> predicate) {
        SeenEntityRecord best = null;
        for (SeenEntityRecord rec : this.visibleSnapshot) {
            if (!predicate.test(rec)) {
                continue;
            }
            if (best == null) {
                best = rec;
                continue;
            }
            boolean recFocal = rec.zone() == VisionZone.FOCAL;
            boolean bestFocal = best.zone() == VisionZone.FOCAL;
            if (recFocal != bestFocal) {
                if (recFocal) {
                    best = rec;
                }
                continue;
            }
            if (rec.priority() > best.priority()
                    || (rec.priority() == best.priority() && rec.distance() < best.distance())) {
                best = rec;
            }
        }
        return best;
    }

    private Vec3 computeLostOwnerSearchGaze(GiantessDummyEntity giantess, FrustumGeometry frustum, Vec3 lastPos) {
        Vec3 toLast = lastPos.subtract(frustum.eyePos());
        double horizDist = Math.hypot(toLast.x, toLast.z);
        double gazeDist = Mth.clamp(horizDist, Math.max(8.0D, giantess.getGiantessScale()), frustum.farDist() * 0.6D);

        float baseYaw = horizDist > 1.0E-3D
                ? (float) (Mth.atan2(toLast.z, toLast.x) * Mth.RAD_TO_DEG) - 90.0F
                : giantess.yBodyRot;
        float basePitch = horizDist > 1.0E-3D
                ? (float) Mth.clamp(-Math.toDegrees(Math.atan2(toLast.y, horizDist)), -25.0D, 48.0D)
                : 6.0F;

        float sweepYaw = (float) (Math.sin(this.ownerSearchPhase * 0.085D) * 34.0D);
        float sweepPitch = (float) (Math.sin(this.ownerSearchPhase * 0.14D) * 7.5D);
        Vec3 dir = Vec3.directionFromRotation(Mth.clamp(basePitch + sweepPitch, -30.0F, 55.0F), baseYaw + sweepYaw);
        return frustum.eyePos().add(dir.scale(gazeDist));
    }

    private Vec3 computeHorizonScanGaze(GiantessDummyEntity giantess, FrustumGeometry frustum) {
        if (this.horizonHoldTicks <= 0) {
            this.horizonTargetYawOffset = (giantess.getRandom().nextFloat() * 2.0F - 1.0F) * 52.0F;
            // 巨娘天然习惯俯视身下与身前的小世界：35% 好奇看脚前地面，45% 轻扫中距地面，仅 20% 偶尔抬头远眺
            float roll = giantess.getRandom().nextFloat();
            if (roll < 0.35F) {
                this.horizonTargetPitchDeg = 34.0F + giantess.getRandom().nextFloat() * 24.0F;
            } else if (roll < 0.80F) {
                this.horizonTargetPitchDeg = 12.0F + giantess.getRandom().nextFloat() * 22.0F;
            } else {
                this.horizonTargetPitchDeg = -6.0F + giantess.getRandom().nextFloat() * 16.0F;
            }
            this.horizonHoldTicks = 36 + giantess.getRandom().nextInt(44);
        } else {
            this.horizonHoldTicks--;
        }
        float yaw = giantess.yBodyRot + this.horizonTargetYawOffset;
        Vec3 dir = Vec3.directionFromRotation(this.horizonTargetPitchDeg, yaw);
        double gazeDist = Math.max(10.0D, giantess.getGiantessScale() * 1.4D);
        return frustum.eyePos().add(dir.scale(gazeDist));
    }

    private void pruneExpiredMemories(int currentTick) {
        if (this.pruneExpiredMemoriesInternal(currentTick)) {
            this.rebuildSnapshots(currentTick);
        }
    }

    private boolean pruneExpiredMemoriesInternal(int currentTick) {
        boolean removed = false;
        Iterator<Map.Entry<UUID, MemoryEntry>> it = this.memoryMap.entrySet().iterator();
        while (it.hasNext()) {
            MemoryEntry entry = it.next().getValue();
            if (!entry.visible && (currentTick - entry.lastSeenTick) > MEMORY_FORGET_TICKS) {
                it.remove();
                removed = true;
            }
        }
        return removed;
    }

    private void rebuildSnapshots(int currentTick) {
        if (this.memoryMap.isEmpty()) {
            this.visibleSnapshot = Collections.emptyList();
            this.rememberedSnapshot = Collections.emptyList();
            return;
        }
        List<SeenEntityRecord> visible = new ArrayList<>();
        List<SeenEntityRecord> remembered = new ArrayList<>(this.memoryMap.size());
        for (MemoryEntry entry : this.memoryMap.values()) {
            SeenEntityRecord record = entry.toRecord(currentTick);
            remembered.add(record);
            if (record.visible()) {
                visible.add(record);
            }
        }
        Comparator<SeenEntityRecord> order = Comparator
                .comparingInt(SeenEntityRecord::priority).reversed()
                .thenComparingInt(SeenEntityRecord::ticksSinceSeen)
                .thenComparingDouble(SeenEntityRecord::distance);
        visible.sort(order);
        remembered.sort(order);
        this.visibleSnapshot = Collections.unmodifiableList(visible);
        this.rememberedSnapshot = Collections.unmodifiableList(remembered);
    }

    private void pushEvent(VisionEvent event) {
        // 避免同类型事件在队列中重复堆积
        this.pendingEvents.remove(event);
        while (this.pendingEvents.size() >= MAX_PENDING_EVENTS) {
            this.pendingEvents.pollFirst();
        }
        this.pendingEvents.addLast(event);
    }

    private static HeadPoseBasis resolveHeadPoseBasis(GiantessDummyEntity giantess, float partialTick) {
        GiantessObbRig rig = giantess.getObbRig();
        if (rig.isInitialized()) {
            List<OrientedBox> currBoxes = rig.getCurrentBoxes();
            List<OrientedBox> prevBoxes = rig.getPreviousBoxes();
            int headIdx = findHeadBoxIndex(currBoxes);
            if (headIdx >= 0) {
                OrientedBox curr = currBoxes.get(headIdx);
                OrientedBox prev = curr;
                if (prevBoxes.size() == currBoxes.size() && prevBoxes.get(headIdx).partId.equals(curr.partId)) {
                    prev = prevBoxes.get(headIdx);
                }

                Vec3 headCenter = prev.center.lerp(curr.center, partialTick);
                Vec3 rawForward = prev.axisZ.scale(-1.0D).lerp(curr.axisZ.scale(-1.0D), partialTick);
                Vec3 rawUp = prev.axisY.lerp(curr.axisY, partialTick);
                HeadPoseBasis ortho = orthonormalize(rawForward, rawUp, curr.axisZ.scale(-1.0D));

                // 锚定在真实旋转后头部 OBB 前表面略偏上的双眼中心
                Vec3 eyePos = headCenter
                        .add(ortho.forward.scale(curr.hz * 0.96D))
                        .add(ortho.up.scale(curr.hy * 0.10D));
                return new HeadPoseBasis(eyePos, ortho.forward, ortho.up, ortho.right);
            }
        }

        // 回退路径：OBB 尚未初始化时按 eyePosition + yHeadRot / xRot 构造正交视锥基座
        Vec3 fallbackForward = Vec3.directionFromRotation(giantess.getXRot(), giantess.yHeadRot);
        HeadPoseBasis ortho = orthonormalize(fallbackForward, new Vec3(0.0D, 1.0D, 0.0D), new Vec3(0.0D, 0.0D, 1.0D));
        return new HeadPoseBasis(giantess.getEyePosition(), ortho.forward, ortho.up, ortho.right);
    }

    private static int findHeadBoxIndex(List<OrientedBox> boxes) {
        int bestIdx = -1;
        double bestVolume = -1.0D;
        for (int i = 0; i < boxes.size(); i++) {
            OrientedBox box = boxes.get(i);
            if ("head".equals(box.partId)) {
                return i;
            }
            if (box.region == OrientedBox.BodyRegion.HEAD) {
                double volume = box.hx * box.hy * box.hz;
                if (volume > bestVolume) {
                    bestVolume = volume;
                    bestIdx = i;
                }
            }
        }
        return bestIdx;
    }

    private static HeadPoseBasis orthonormalize(Vec3 forwardInput, Vec3 upHintInput, Vec3 defaultForward) {
        Vec3 forward = forwardInput.lengthSqr() > 1.0E-8D ? forwardInput.normalize() : defaultForward.normalize();
        Vec3 upHint = upHintInput.lengthSqr() > 1.0E-8D ? upHintInput.normalize() : new Vec3(0.0D, 1.0D, 0.0D);
        Vec3 right = forward.cross(upHint);
        if (right.lengthSqr() < 1.0E-8D) {
            Vec3 altUp = Math.abs(forward.y) < 0.99D
                    ? new Vec3(0.0D, 1.0D, 0.0D)
                    : new Vec3(1.0D, 0.0D, 0.0D);
            right = forward.cross(altUp);
        }
        right = right.normalize();
        Vec3 up = right.cross(forward).normalize();
        return new HeadPoseBasis(Vec3.ZERO, forward, up, right);
    }

    private static Vec3[] buildPlaneCorners(Vec3 eyePos, Vec3 forward, Vec3 right, Vec3 up,
                                            double depth, double tanHoriz, double tanVert) {
        Vec3 center = eyePos.add(forward.scale(depth));
        Vec3 halfW = right.scale(depth * tanHoriz);
        Vec3 halfH = up.scale(depth * tanVert);
        return new Vec3[]{
                center.subtract(halfW).add(halfH),      // 0: 左上
                center.add(halfW).add(halfH),           // 1: 右上
                center.add(halfW).subtract(halfH),      // 2: 右下
                center.subtract(halfW).subtract(halfH)  // 3: 左下
        };
    }

    private static AABB buildClampedFrustumAabb(GiantessDummyEntity giantess, FrustumGeometry frustum, double maxRadius) {
        Vec3 eye = frustum.eyePos();
        double minX = eye.x;
        double minY = eye.y;
        double minZ = eye.z;
        double maxX = eye.x;
        double maxY = eye.y;
        double maxZ = eye.z;

        double clampedDepth = Math.min(frustum.farDist(), maxRadius);
        Vec3[] clippedFar = buildPlaneCorners(
                eye, frustum.forward(), frustum.right(), frustum.up(),
                clampedDepth, TAN_PERIPHERAL_HORIZ, TAN_PERIPHERAL_VERT
        );
        for (Vec3 corner : frustum.nearCorners()) {
            minX = Math.min(minX, corner.x);
            minY = Math.min(minY, corner.y);
            minZ = Math.min(minZ, corner.z);
            maxX = Math.max(maxX, corner.x);
            maxY = Math.max(maxY, corner.y);
            maxZ = Math.max(maxZ, corner.z);
        }
        for (Vec3 corner : clippedFar) {
            minX = Math.min(minX, corner.x);
            minY = Math.min(minY, corner.y);
            minZ = Math.min(minZ, corner.z);
            maxX = Math.max(maxX, corner.x);
            maxY = Math.max(maxY, corner.y);
            maxZ = Math.max(maxZ, corner.z);
        }

        // 确保脚下危险区近距实体始终位于查询包络内
        double footPad = Math.max(3.5D, giantess.getGiantessScale() * 0.65D);
        minX = Math.min(minX, giantess.getX() - footPad);
        maxX = Math.max(maxX, giantess.getX() + footPad);
        minY = Math.min(minY, giantess.getY() - 2.0D);
        maxY = Math.max(maxY, giantess.getY() + Math.max(4.0D, giantess.getGiantessScale() * 0.50D));
        minZ = Math.min(minZ, giantess.getZ() - footPad);
        maxZ = Math.max(maxZ, giantess.getZ() + footPad);

        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean isTrackableLiving(LivingEntity entity, GiantessDummyEntity giantess, @Nullable Entity grabbed) {
        return entity != giantess
                && entity != grabbed
                && entity.isAlive()
                && !entity.isSpectator()
                && !entity.isInvisible();
    }

    private static VisionZone combineBestZone(VisionZone a, VisionZone b, VisionZone c) {
        if (a == VisionZone.FOCAL || b == VisionZone.FOCAL || c == VisionZone.FOCAL) {
            return VisionZone.FOCAL;
        }
        if (a == VisionZone.PERIPHERAL || b == VisionZone.PERIPHERAL || c == VisionZone.PERIPHERAL) {
            return VisionZone.PERIPHERAL;
        }
        return VisionZone.NONE;
    }

    private static boolean isUnderfootDanger(GiantessDummyEntity giantess, LivingEntity target) {
        float scale = giantess.getGiantessScale();
        double minY = giantess.getY() - 2.0D;
        double maxY = giantess.getY() + Math.max(3.5D, scale * 0.45D);
        if (target.getY() < minY || target.getY() > maxY) {
            return false;
        }
        double radius = Math.max(2.6D, scale * 0.58D);
        double dx = target.getX() - giantess.getX();
        double dz = target.getZ() - giantess.getZ();
        if (dx * dx + dz * dz <= radius * radius) {
            return true;
        }

        // 若双腿/脚掌 OBB 已初始化，额外判定实体是否靠近任一迈出的实际脚掌区域
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return false;
        }
        double footPad = Math.max(1.5D, scale * 0.16D);
        for (OrientedBox box : rig.getCurrentBoxes()) {
            if (box.region != OrientedBox.BodyRegion.FOOT) {
                continue;
            }
            if (box.broadPhase.inflate(footPad, 1.2D, footPad).contains(target.position())) {
                return true;
            }
        }
        return false;
    }

    private static int computeEntityPriority(LivingEntity entity, double distance, VisionZone zone,
                                             boolean owner, boolean player, boolean underfootDanger, boolean moving) {
        int score = 100;
        if (owner) {
            score = 1000;
        } else if (player) {
            score = 700;
        }
        if (underfootDanger) {
            score += 500;
        } else if (isVillagerOrPet(entity)) {
            score = Math.max(score, 350);
        }
        if (moving) {
            score += 180;
        }
        if (zone == VisionZone.FOCAL) {
            score += 60;
        }
        score += (int) Mth.clamp(50.0D - distance * 0.5D, 0.0D, 50.0D);
        return score;
    }

    private static boolean isVillagerOrPet(LivingEntity entity) {
        if (entity instanceof AbstractVillager || entity instanceof IronGolem) {
            return true;
        }
        if (entity instanceof TamableAnimal tamable && tamable.isTame()) {
            return true;
        }
        return entity instanceof AbstractHorse horse && horse.isTamed();
    }

    private static boolean hasLineOfSight(Level level, GiantessDummyEntity giantess, Vec3 eyePos, LivingEntity target) {
        Vec3 eyeSample = target.getEyePosition();
        if (isPointUnobstructed(level, giantess, eyePos, eyeSample)) {
            return true;
        }
        Vec3 torsoSample = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
        return isPointUnobstructed(level, giantess, eyePos, torsoSample);
    }

    private static boolean isPointUnobstructed(Level level, GiantessDummyEntity giantess, Vec3 eyePos, Vec3 targetPos) {
        if (!isRayWithinLoadedChunks(level, eyePos, targetPos)) {
            return false;
        }
        BlockHitResult hit = level.clip(new ClipContext(
                eyePos, targetPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, giantess));
        if (hit.getType() == HitResult.Type.MISS) {
            return true;
        }
        return hit.getLocation().distanceToSqr(targetPos) <= LOS_TARGET_TOLERANCE_SQ;
    }

    /**
     * 沿射线水平步进校验全部途经区块是否已加载（步长 8 格），用于 LOS 放行前拦截未加载区块。
     */
    private static boolean isRayWithinLoadedChunks(Level level, Vec3 start, Vec3 end) {
        if (!ColossalTerrainSampler.isChunkLoadedAt(level, start.x, start.z)
                || !ColossalTerrainSampler.isChunkLoadedAt(level, end.x, end.z)) {
            return false;
        }
        double horizDist = Math.hypot(end.x - start.x, end.z - start.z);
        int steps = Mth.ceil(horizDist / 8.0D);
        for (int i = 1; i < steps; i++) {
            double t = (double) i / steps;
            double sx = Mth.lerp(t, start.x, end.x);
            double sz = Mth.lerp(t, start.z, end.z);
            if (!ColossalTerrainSampler.isChunkLoadedAt(level, sx, sz)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 将射线终点裁剪到连续已加载区块内（步长 8 格）；起点未加载或可前进距离过短时返回 {@code null}。
     */
    @Nullable
    private static Vec3 truncateRayToLoadedChunks(Level level, Vec3 start, Vec3 end) {
        if (!ColossalTerrainSampler.isChunkLoadedAt(level, start.x, start.z)) {
            return null;
        }
        double horizDist = Math.hypot(end.x - start.x, end.z - start.z);
        if (horizDist <= 4.0D) {
            return ColossalTerrainSampler.isChunkLoadedAt(level, end.x, end.z) ? end : null;
        }
        int steps = Mth.ceil(horizDist / 8.0D);
        double lastLoadedT = 0.0D;
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            double sx = Mth.lerp(t, start.x, end.x);
            double sz = Mth.lerp(t, start.z, end.z);
            if (!ColossalTerrainSampler.isChunkLoadedAt(level, sx, sz)) {
                break;
            }
            lastLoadedT = t;
        }
        if (lastLoadedT <= 1.0E-4D) {
            return null;
        }
        if (lastLoadedT >= 0.9999D) {
            return end;
        }
        return start.lerp(end, lastLoadedT);
    }

    private static int getPoiBlockScore(BlockState state) {
        if (state.is(Blocks.CAKE)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.BELL)
                || state.is(Blocks.BEACON)) {
            return 3;
        }
        if (state.is(Blocks.GLOWSTONE)
                || state.is(Blocks.SEA_LANTERN)
                || state.is(Blocks.SHROOMLIGHT)
                || state.is(Blocks.JACK_O_LANTERN)
                || state.is(Blocks.LANTERN)
                || state.is(Blocks.SOUL_LANTERN)
                || state.is(Blocks.END_ROD)) {
            return 1;
        }
        if (state.is(Blocks.REDSTONE_LAMP) && state.getLightEmission() >= 12) {
            return 1;
        }
        return 0;
    }

    private static String getPoiBlockKind(BlockState state) {
        if (state.is(Blocks.CAKE)) {
            return "蛋糕";
        }
        if (state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)) {
            return "篝火";
        }
        if (state.is(Blocks.BELL)) {
            return "村庄钟";
        }
        if (state.is(Blocks.BEACON)) {
            return "信标";
        }
        return "发光方块";
    }
}
