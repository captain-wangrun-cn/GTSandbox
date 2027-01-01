package work.wstudio.gtsandbox.physics;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.ColossalTerrainSampler;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.world.StompDamageRules;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 真·3D 旋转 OBB 刚体物理碰撞与防抖落自由行走携带总控中心：
 * <ol>
 *   <li>{@link #collideWithGiantessObbs(Entity, AABB, Vec3)}：由 {@code EntityObbCollisionMixin}
 *       在原版 {@code Entity.collide(Vec3)} 返回前调用，执行子步 15 轴 SAT 滑动与自动上斜坡解算，
 *       使任何玩家/生物都能在旋转的巨娘头顶、肩台、平举手臂、坐姿大腿与趴姿后背上丝滑自由行走、绝不穿模；</li>
 *   <li>{@link #carryStandingEntities(GiantessDummyEntity)}：每 tick 严格为每个站在巨娘身上的实体
 *       选定唯一主承托 OBB，按 {@code prevObb -> currObb} 的完整 3D 旋转+平移局部坐标映射执行精确刚体携带
 *       （客户端驱动本地玩家、服务端驱动非玩家并清零坠落伤害，彻底根治站着被抖下去或 21 部件叠推弹飞！）；</li>
 *   <li>同步回报全身触觉占用（{@code OccupancyInfo}）：精准感知玩家当前是否踩在头顶/肩上，
 *       用于头顶有人时自动稳住头部不乱抬头掀人！</li>
 * </ol>
 */
public final class GiantessObbCollisionManager {

    private record ThrowGrace(int giantessEntityId, long expireMs) {
    }

    private record ArmPlaceGrace(int giantessEntityId, long expireMs, boolean fullBody) {
    }

    private record StandingState(int giantessEntityId, long lastStandMs) {
    }

    private record ActiveScaleRecord(float maxScale, long expireMs) {
    }

    /** 记录各维度当前活跃巨大娘最大体型（供 500x 破云泰坦动态扩展 OBB 粗筛半径，无超巨实体时保持低开销） */
    private static final Map<ResourceKey<Level>, ActiveScaleRecord> CLIENT_MAX_SCALE = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, ActiveScaleRecord> SERVER_MAX_SCALE = new ConcurrentHashMap<>();
    private static final long ACTIVE_SCALE_TTL_MS = 2000L;

    /** 按端侧与维度维护当前活跃巨大娘的弱引用索引，彻底取代 500x 下跨数千区块列的 getEntitiesOfClass 扫描 */
    private static final Map<ResourceKey<Level>, ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>>> CLIENT_ACTIVE_GIANTESSES =
            new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>>> SERVER_ACTIVE_GIANTESSES =
            new ConcurrentHashMap<>();

    /** 记录各实体上次稳稳站立在某巨大娘身上的时刻与实体ID（滞回判定：已站在身上享宽容防抖，路过/下坠绝不吃半空缓降！） */
    private static final Map<UUID, StandingState> CLIENT_STANDING = new ConcurrentHashMap<>();
    private static final Map<UUID, StandingState> SERVER_STANDING = new ConcurrentHashMap<>();
    /** 抛飞出手的短暂自身 OBB 碰撞豁免期，确保甩出的玩家绝不撞到巨娘自己的前臂/手掌被当场截停！ */
    private static final Map<UUID, ThrowGrace> CLIENT_THROW_GRACE = new ConcurrentHashMap<>();
    private static final Map<UUID, ThrowGrace> SERVER_THROW_GRACE = new ConcurrentHashMap<>();
    /** 放到世界地面/松手撤掌时的短暂手臂 OBB 撤离豁免期，杜绝 100x 巨掌把刚放下的玩家顶上 20 格高空摔死！ */
    private static final Map<UUID, ArmPlaceGrace> CLIENT_ARM_PLACE_GRACE = new ConcurrentHashMap<>();
    private static final Map<UUID, ArmPlaceGrace> SERVER_ARM_PLACE_GRACE = new ConcurrentHashMap<>();

    private GiantessObbCollisionManager() {
    }

    /**
     * 每 tick 由活跃巨大娘登记自身引用与当前体型，使碰撞、寻路避障与射线查询均以 O(巨大娘数量) 完成，
     * 避免 500x 存在时全图实体每 tick 执行跨数千区块列的 {@code getEntitiesOfClass} 扫描。
     */
    public static void registerActiveGiantess(@Nullable GiantessDummyEntity giantess) {
        if (giantess == null || giantess.isRemoved() || !giantess.isAlive()) {
            return;
        }
        Level level = giantess.level();
        if (level == null) {
            return;
        }
        recordActiveGiantessScale(level, giantess.getGiantessScale());
        Map<ResourceKey<Level>, ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>>> byDim =
                level.isClientSide ? CLIENT_ACTIVE_GIANTESSES : SERVER_ACTIVE_GIANTESSES;
        ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>> activeMap =
                byDim.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        WeakReference<GiantessDummyEntity> existing = activeMap.get(giantess.getId());
        if (existing == null || existing.get() != giantess) {
            activeMap.put(giantess.getId(), new WeakReference<>(giantess));
        }
    }

    /**
     * 实体移除或卸载区块时及时注销活跃索引。
     */
    public static void unregisterActiveGiantess(@Nullable GiantessDummyEntity giantess) {
        if (giantess == null) {
            return;
        }
        Level level = giantess.level();
        if (level == null) {
            return;
        }
        Map<ResourceKey<Level>, ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>>> byDim =
                level.isClientSide ? CLIENT_ACTIVE_GIANTESSES : SERVER_ACTIVE_GIANTESSES;
        ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>> activeMap = byDim.get(level.dimension());
        if (activeMap == null) {
            return;
        }
        WeakReference<GiantessDummyEntity> existing = activeMap.get(giantess.getId());
        if (existing != null && (existing.get() == null || existing.get() == giantess)) {
            activeMap.remove(giantess.getId(), existing);
        }
    }

    /**
     * 以 O(活跃巨大娘数量) 检索与 {@code area} 相交的活跃巨大娘，自动惰性清理失效弱引用。
     */
    private static List<GiantessDummyEntity> collectActiveGiantessesIntersecting(
            Level level,
            AABB area,
            double broadPhasePad,
            @Nullable Predicate<GiantessDummyEntity> filter
    ) {
        Map<ResourceKey<Level>, ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>>> byDim =
                level.isClientSide ? CLIENT_ACTIVE_GIANTESSES : SERVER_ACTIVE_GIANTESSES;
        ConcurrentHashMap<Integer, WeakReference<GiantessDummyEntity>> activeMap = byDim.get(level.dimension());
        if (activeMap == null || activeMap.isEmpty()) {
            return Collections.emptyList();
        }

        List<GiantessDummyEntity> matched = null;
        for (Map.Entry<Integer, WeakReference<GiantessDummyEntity>> entry : activeMap.entrySet()) {
            WeakReference<GiantessDummyEntity> ref = entry.getValue();
            GiantessDummyEntity g = ref.get();
            if (g == null || g.isRemoved() || !g.isAlive() || g.level() != level) {
                activeMap.remove(entry.getKey(), ref);
                continue;
            }
            if (!g.getObbRig().isInitialized()) {
                continue;
            }
            AABB broad = broadPhasePad > 0.0D
                    ? g.getObbRig().getTotalBroadPhase().inflate(broadPhasePad)
                    : g.getObbRig().getTotalBroadPhase();
            if (!broad.intersects(area)) {
                continue;
            }
            if (filter != null && !filter.test(g)) {
                continue;
            }
            if (matched == null) {
                matched = new ArrayList<>(2);
            }
            matched.add(g);
        }
        return matched != null ? matched : Collections.emptyList();
    }

    /**
     * 每 tick 由活跃巨大娘上报当前体型，用于动态调整该维度的 OBB 宽相粗筛半径（支持 1.5x ~ 500x）。
     */
    public static void recordActiveGiantessScale(@Nullable Level level, float scale) {
        if (level == null || scale <= 0.0F) {
            return;
        }
        Map<ResourceKey<Level>, ActiveScaleRecord> map = level.isClientSide ? CLIENT_MAX_SCALE : SERVER_MAX_SCALE;
        long now = System.currentTimeMillis();
        map.compute(level.dimension(), (dim, prev) -> {
            if (prev == null || now > prev.expireMs() || scale >= prev.maxScale()) {
                return new ActiveScaleRecord(scale, now + ACTIVE_SCALE_TTL_MS);
            }
            return prev;
        });
    }

    /**
     * 计算该维度当前 OBB 粗筛扩张半径：无巨娘或常规体型保持 {@code minInflate}，存在 100x~500x 时自动放大覆盖全身。
     */
    public static double getBroadPhaseInflate(@Nullable Level level, double minInflate) {
        if (level == null) {
            return minInflate;
        }
        Map<ResourceKey<Level>, ActiveScaleRecord> map = level.isClientSide ? CLIENT_MAX_SCALE : SERVER_MAX_SCALE;
        ActiveScaleRecord rec = map.get(level.dimension());
        if (rec == null) {
            return minInflate;
        }
        if (System.currentTimeMillis() > rec.expireMs()) {
            map.remove(level.dimension(), rec);
            return minInflate;
        }
        return Math.max(minInflate, ColossalTerrainSampler.getObbSearchRadius(rec.maxScale()));
    }

    public static void grantThrowGrace(Entity entity, int giantessEntityId, long durationMs) {
        if (entity == null) {
            return;
        }
        ThrowGrace grace = new ThrowGrace(giantessEntityId, System.currentTimeMillis() + durationMs);
        if (entity.level().isClientSide) {
            CLIENT_THROW_GRACE.put(entity.getUUID(), grace);
            CLIENT_STANDING.remove(entity.getUUID());
        } else {
            SERVER_THROW_GRACE.put(entity.getUUID(), grace);
            SERVER_STANDING.remove(entity.getUUID());
        }
    }

    public static boolean isInThrowGrace(Entity entity, int giantessEntityId) {
        if (entity == null) {
            return false;
        }
        Map<UUID, ThrowGrace> map = entity.level().isClientSide ? CLIENT_THROW_GRACE : SERVER_THROW_GRACE;
        ThrowGrace grace = map.get(entity.getUUID());
        if (grace == null) {
            return false;
        }
        if (System.currentTimeMillis() > grace.expireMs()) {
            map.remove(entity.getUUID());
            return false;
        }
        return grace.giantessEntityId() == giantessEntityId;
    }

    public static boolean isInAnyThrowGrace(Entity entity) {
        if (entity == null) {
            return false;
        }
        Map<UUID, ThrowGrace> map = entity.level().isClientSide ? CLIENT_THROW_GRACE : SERVER_THROW_GRACE;
        ThrowGrace grace = map.get(entity.getUUID());
        if (grace == null) {
            return false;
        }
        if (System.currentTimeMillis() > grace.expireMs()) {
            map.remove(entity.getUUID());
            return false;
        }
        return true;
    }

    /**
     * 授予短暂手臂/手掌 OBB 撤离豁免期（仅跳过该巨娘的臂/掌/双掌托台碰撞，保留躯干/头/肩/腿实体碰撞）。
     */
    public static void grantArmPlaceGrace(Entity entity, int giantessEntityId, long durationMs) {
        grantArmPlaceGrace(entity, giantessEntityId, durationMs, false);
    }

    /**
     * 授予针对指定巨娘的撤离碰撞豁免期：
     * - {@code fullBody = false}：仅跳过臂/掌/双掌托台（如主动 Shift 从掌心跳下）；
     * - {@code fullBody = true}：临时跳过该巨娘全身全部 OBB（用于放到世界地面后起身撤离，绝不顶飞/扫飞玩家，不影响世界地形）。
     */
    public static void grantArmPlaceGrace(Entity entity, int giantessEntityId, long durationMs, boolean fullBody) {
        if (entity == null || durationMs <= 0L) {
            return;
        }
        ArmPlaceGrace grace = new ArmPlaceGrace(giantessEntityId, System.currentTimeMillis() + durationMs, fullBody);
        if (entity.level().isClientSide) {
            CLIENT_ARM_PLACE_GRACE.put(entity.getUUID(), grace);
            CLIENT_STANDING.remove(entity.getUUID());
        } else {
            SERVER_ARM_PLACE_GRACE.put(entity.getUUID(), grace);
            SERVER_STANDING.remove(entity.getUUID());
        }
    }

    public static boolean isInArmPlaceGrace(Entity entity, int giantessEntityId) {
        if (entity == null) {
            return false;
        }
        Map<UUID, ArmPlaceGrace> map = entity.level().isClientSide ? CLIENT_ARM_PLACE_GRACE : SERVER_ARM_PLACE_GRACE;
        ArmPlaceGrace grace = map.get(entity.getUUID());
        if (grace == null) {
            return false;
        }
        if (System.currentTimeMillis() > grace.expireMs()) {
            map.remove(entity.getUUID());
            return false;
        }
        return grace.giantessEntityId() == giantessEntityId;
    }

    public static boolean isInFullBodyPlaceGrace(Entity entity, int giantessEntityId) {
        if (entity == null) {
            return false;
        }
        Map<UUID, ArmPlaceGrace> map = entity.level().isClientSide ? CLIENT_ARM_PLACE_GRACE : SERVER_ARM_PLACE_GRACE;
        ArmPlaceGrace grace = map.get(entity.getUUID());
        if (grace == null) {
            return false;
        }
        if (System.currentTimeMillis() > grace.expireMs()) {
            map.remove(entity.getUUID());
            return false;
        }
        return grace.giantessEntityId() == giantessEntityId && grace.fullBody();
    }

    /**
     * 判断指定 OBB 在手臂撤离豁免期间是否应跳过碰撞推离（兼容内置与外置烘焙模型）。
     */
    public static boolean isArmWithdrawalExemptPart(GiantessObbRig rig, OrientedBox obb) {
        return obb.region == OrientedBox.BodyRegion.ARM
                || obb.partId.startsWith("arm_l_")
                || obb.partId.startsWith("arm_r_")
                || GiantessObbRig.CUPPED_PALM_PLATFORM_ID.equals(obb.partId)
                || rig.isLowerArmBox(obb);
    }

    public record OccupancyInfo(
            boolean playerOnHead,
            boolean playerOnShoulder,
            boolean playerOnBody
    ) {
        public static final OccupancyInfo EMPTY = new OccupancyInfo(false, false, false);
    }

    public record ObbRayHit(
            Vec3 hitPos,
            OrientedBox box,
            double distSqr
    ) {
    }

    /**
     * OBB 碰撞解算结果：除修正后的位移向量外，还携带斜向 OBB 水平滑动时的切向保留速度，
     * 供 {@code EntityObbCollisionMixin} 避免原版 {@code Entity.move} 因 X/Z 同时变化而把水平速度误清零。
     */
    public record ObbCollideResult(
            Vec3 movement,
            @Nullable Vec3 horizontalSlideVelocity
    ) {
    }

    /**
     * 核心实体碰撞钩子（兼容旧调用方）：仅返回经 OBB 修正后的位移向量。
     */
    public static Vec3 collideWithGiantessObbs(Entity entity, AABB startBox, Vec3 resolvedMove) {
        return collideWithGiantessObbsDetailed(entity, startBox, resolvedMove).movement();
    }

    /**
     * 核心实体碰撞钩子：在原版方块/实体碰撞得出 {@code resolvedMove} 后，
     * 再对附近全部巨大娘的真·3D 旋转 OBB 执行连续子步 SAT 碰撞、斜坡攀行与斜向切面滑动解算。
     */
    public static ObbCollideResult collideWithGiantessObbsDetailed(Entity entity, AABB startBox, Vec3 resolvedMove) {
        if (entity == null || entity.noPhysics
                || entity instanceof GiantessDummyEntity
                || (entity instanceof Player p && BodyClimbStateRegistry.isClimbCollisionExempt(p))) {
            return new ObbCollideResult(resolvedMove, null);
        }
        Level level = entity.level();
        if (level == null) {
            return new ObbCollideResult(resolvedMove, null);
        }

        // 直接检索本维度活跃巨大娘 OBB 外包盒（O(活跃数量) 零区块扫描，500x 下全图实体碰撞依然近似零开销）
        AABB movedBox = startBox.move(resolvedMove);
        AABB queryArea = startBox.minmax(movedBox).inflate(0.5D);
        List<GiantessDummyEntity> giantesses = collectActiveGiantessesIntersecting(level, queryArea, 1.2D, null);
        if (giantesses.isEmpty()) {
            return new ObbCollideResult(resolvedMove, null);
        }

        double moveLen = resolvedMove.length();
        int subSteps = Mth.clamp((int) Math.ceil(moveLen / 0.28D), 1, 6);
        Vec3 stepVec = resolvedMove.scale(1.0D / subSteps);
        double maxStepUp = Math.max(0.60D, entity.maxUpStep() + 0.12D);
        boolean isFlying = entity instanceof Player p && p.getAbilities().flying;
        // 使用整 tick 垂直位移与离地状态判断是否处于下坠（避免离边第 1 tick 的 -0.0784 漏判导致反复踩停缓降！）
        boolean fallingDown = !entity.onGround() && resolvedMove.y < -0.06D;
        boolean fallingFast = resolvedMove.y < -0.10D || fallingDown;
        double topQueryPadMul = fallingDown ? 0.0D : 1.0D;
        double horizMoveSq = resolvedMove.x * resolvedMove.x + resolvedMove.z * resolvedMove.z;
        boolean supportedBelow = entity.onGround()
                || !level.noCollision(entity, startBox.move(0.0D, -0.08D, 0.0D));

        AABB curBox = startBox;
        boolean anyCollision = false;
        boolean modifiedX = false;
        boolean modifiedY = false;
        boolean modifiedZ = false;
        boolean touchedStandableSurface = false;
        double wallNormalSumX = 0.0D;
        double wallNormalSumZ = 0.0D;
        boolean hitHorizontalWall = false;

        for (int s = 0; s < subSteps; s++) {
            curBox = curBox.move(stepVec);

            // 每个子步最多 4 次投影消穿透，稳健收敛在多块相邻 OBB 交界（如肩膀+头侧+上臂交角）
            for (int iter = 0; iter < 4; iter++) {
                boolean anyHit = false;
                double cx = (curBox.minX + curBox.maxX) * 0.5D;
                double cz = (curBox.minZ + curBox.maxZ) * 0.5D;
                double halfR = Math.max(curBox.getXsize(), curBox.getZsize()) * 0.45D;

                for (GiantessDummyEntity g : giantesses) {
                    if (isInThrowGrace(entity, g.getId()) || isInFullBodyPlaceGrace(entity, g.getId())) {
                        continue;
                    }
                    boolean onHoldingPlatform = g.isHoldingPlayerFreeWalkPlatform(entity);
                    if (g.getGrabbedEntity() == entity && !onHoldingPlatform) {
                        continue;
                    }
                    boolean armGrace = isInArmPlaceGrace(entity, g.getId());
                    GiantessObbRig rig = g.getObbRig();
                    if (!rig.getTotalBroadPhase().intersects(curBox)) {
                        continue;
                    }
                    for (OrientedBox obb : rig.getCurrentBoxes()) {
                        // 撤手防顶飞豁免：跳过巨娘自身臂/掌/双掌托台
                        if (armGrace && isArmWithdrawalExemptPart(rig, obb)) {
                            continue;
                        }
                        // 双掌自由走动平台段：跳过左右前臂接缝子盒，统一由无缝闭合的 cupped_palm_platform 承托
                        if (onHoldingPlatform && rig.isLowerArmBox(obb)) {
                            continue;
                        }
                        // 若实体在本次移动前就与该 OBB 存在贴边/轻微穿透（如呼吸微晃或旋转部件/脚掌扫入），
                        // 且本帧移动方向明确朝外或朝上挣脱，或站在地面被压在脚底/底面正下方尝试水平走开时，立即放行逃逸！
                        OrientedBox.SatContact startPen = obb.intersectAABB(startBox);
                        if (startPen != null && startPen.depth() > 1.0E-4D) {
                            boolean escapingUp = startPen.depth() > 0.02D
                                    && (obb.region == OrientedBox.BodyRegion.HEAD
                                    || obb.region == OrientedBox.BodyRegion.SHOULDER)
                                    && resolvedMove.y > 0.02D;
                            double outDot = resolvedMove.x * startPen.normal().x
                                    + resolvedMove.y * startPen.normal().y
                                    + resolvedMove.z * startPen.normal().z;
                            double horizOutDot = resolvedMove.x * startPen.normal().x
                                    + resolvedMove.z * startPen.normal().z;
                            boolean escapingOut = outDot > 1.0E-4D
                                    || (!startPen.standable() && horizOutDot > 1.0E-4D);
                            // 脚底/底面正下方（法线几乎垂直向下）贴地时，只要玩家横向移动就放行脱困，绝不死锁压进地面
                            boolean escapingUnderside = supportedBelow
                                    && startPen.normal().y < -0.5D
                                    && resolvedMove.y <= 0.01D
                                    && horizMoveSq > 1.0E-6D;
                            if (escapingUp || escapingOut || escapingUnderside) {
                                continue;
                            }
                        }

                        OrientedBox.SatContact contact = obb.intersectAABB(curBox);
                        if (contact == null || contact.depth() <= 1.0E-5D) {
                            continue;
                        }
                        anyHit = true;
                        anyCollision = true;

                        // 斜面/低台阶平滑走上去逻辑（仅在非飞行、非明显下坠且上方无方块遮挡时启用，避免路过/下落蹭到斜侧面触发“缓降”粘滞）
                        if (contact.standable()) {
                            touchedStandableSurface = true;
                            double topY = obb.queryTopSurfaceY(cx, cz, curBox.minY, curBox.maxY, halfR * topQueryPadMul);
                            double stepUpDy = !Double.isNaN(topY) ? (topY - curBox.minY) + 1.0E-4D : Double.NaN;
                            if (!isFlying && !fallingFast && !Double.isNaN(topY) && topY >= curBox.minY
                                    && (topY - curBox.minY) <= maxStepUp + 0.35D
                                    && level.noCollision(entity, curBox.move(0.0D, stepUpDy, 0.0D))) {
                                curBox = curBox.move(0.0D, stepUpDy, 0.0D);
                                modifiedY = true;
                            } else {
                                Vec3 push = contact.normal().scale(contact.depth() + 1.0E-4D);
                                if (push.y < 0.0D && supportedBelow
                                        && !level.noCollision(entity, curBox.move(push))) {
                                    // 贴地时若向下压会嵌进地形，放弃垂直下压以防上下卡死
                                    push = new Vec3(push.x, 0.0D, push.z);
                                }
                                if (push.lengthSqr() > 1.0E-12D) {
                                    curBox = curBox.move(push);
                                    if (Math.abs(push.x) > 1.0E-9D) {
                                        modifiedX = true;
                                    }
                                    if (Math.abs(push.y) > 1.0E-9D) {
                                        modifiedY = true;
                                    }
                                    if (Math.abs(push.z) > 1.0E-9D) {
                                        modifiedZ = true;
                                    }
                                }
                            }
                        } else {
                            // 仅在玩家有明确水平移动、未处于下落/飞行状态且上方无方块遮挡时，才温和自动踏上低矮棱边
                            double topY = obb.queryTopSurfaceY(cx, cz, curBox.minY, curBox.maxY, halfR * topQueryPadMul);
                            double stepUpDy = !Double.isNaN(topY) ? (topY - curBox.minY) + 1.0E-4D : Double.NaN;
                            if (!isFlying && !fallingFast && horizMoveSq > 1.0E-5D
                                    && resolvedMove.y <= 0.08D
                                    && !Double.isNaN(topY) && topY > curBox.minY && (topY - curBox.minY) <= maxStepUp
                                    && level.noCollision(entity, curBox.move(0.0D, stepUpDy, 0.0D))) {
                                touchedStandableSurface = true;
                                curBox = curBox.move(0.0D, stepUpDy, 0.0D);
                                modifiedY = true;
                            } else if ((contact.normal().y > 0.0D && resolvedMove.y <= 0.02D)
                                    || (contact.normal().y < 0.0D && supportedBelow)) {
                                // 1) 下坠或平走擦碰非站立陡斜壁（0 < normal.y <= 0.52）时改用纯水平推离：
                                //    既防下坠伪 +Y 缓降，也防平地擦碰靴面被微顶离地导致切入空中低加速度（卡顿难移）！
                                // 2) 站在地面上蹭到臀部/裙摆/鞋底/手臂下沿（normal.y < 0）时改用纯水平推离，
                                //    绝不把玩家往下硬压进地面方块导致上下卡死！
                                double horizLen = Math.hypot(contact.normal().x, contact.normal().z);
                                if (horizLen > 0.12D) {
                                    double pushDist = Math.min(contact.depth() / horizLen, contact.depth() * 2.5D) + 1.0E-4D;
                                    double hnx = contact.normal().x / horizLen;
                                    double hnz = contact.normal().z / horizLen;
                                    Vec3 push = resolveBlockSafeHorizontalPush(level, entity, curBox, hnx * pushDist, hnz * pushDist);
                                    if (push != null) {
                                        curBox = curBox.move(push);
                                        wallNormalSumX += hnx;
                                        wallNormalSumZ += hnz;
                                        hitHorizontalWall = true;
                                        if (Math.abs(push.x) > 1.0E-9D) {
                                            modifiedX = true;
                                        }
                                        if (Math.abs(push.z) > 1.0E-9D) {
                                            modifiedZ = true;
                                        }
                                    }
                                } else if (!supportedBelow || contact.normal().y >= 0.0D) {
                                    Vec3 push = contact.normal().scale(contact.depth() + 1.0E-4D);
                                    curBox = curBox.move(push);
                                    if (Math.abs(push.x) > 1.0E-9D) {
                                        modifiedX = true;
                                    }
                                    if (Math.abs(push.y) > 1.0E-9D) {
                                        modifiedY = true;
                                    }
                                    if (Math.abs(push.z) > 1.0E-9D) {
                                        modifiedZ = true;
                                    }
                                } else if (level.noCollision(entity, curBox.move(contact.normal().scale(contact.depth() + 1.0E-4D)))) {
                                    Vec3 push = contact.normal().scale(contact.depth() + 1.0E-4D);
                                    curBox = curBox.move(push);
                                    if (Math.abs(push.x) > 1.0E-9D) {
                                        modifiedX = true;
                                    }
                                    if (Math.abs(push.y) > 1.0E-9D) {
                                        modifiedY = true;
                                    }
                                    if (Math.abs(push.z) > 1.0E-9D) {
                                        modifiedZ = true;
                                    }
                                }
                            } else {
                                Vec3 push = contact.normal().scale(contact.depth() + 1.0E-4D);
                                if (level.noCollision(entity, curBox.move(push))) {
                                    curBox = curBox.move(push);
                                    double horizLen = Math.hypot(contact.normal().x, contact.normal().z);
                                    if (horizLen > 0.12D) {
                                        wallNormalSumX += contact.normal().x / horizLen;
                                        wallNormalSumZ += contact.normal().z / horizLen;
                                        hitHorizontalWall = true;
                                    }
                                    if (Math.abs(push.x) > 1.0E-9D) {
                                        modifiedX = true;
                                    }
                                    if (Math.abs(push.y) > 1.0E-9D) {
                                        modifiedY = true;
                                    }
                                    if (Math.abs(push.z) > 1.0E-9D) {
                                        modifiedZ = true;
                                    }
                                } else {
                                    double horizLen = Math.hypot(contact.normal().x, contact.normal().z);
                                    if (horizLen > 0.12D) {
                                        Vec3 safeH = resolveBlockSafeHorizontalPush(level, entity, curBox, push.x, push.z);
                                        if (safeH != null) {
                                            curBox = curBox.move(safeH);
                                            wallNormalSumX += contact.normal().x / horizLen;
                                            wallNormalSumZ += contact.normal().z / horizLen;
                                            hitHorizontalWall = true;
                                            if (Math.abs(safeH.x) > 1.0E-9D) {
                                                modifiedX = true;
                                            }
                                            if (Math.abs(safeH.z) > 1.0E-9D) {
                                                modifiedZ = true;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (!anyHit) {
                    break;
                }
            }
        }

        // 零碰撞时严格原样返回原引用：杜绝浮点加减误差导致原版 Entity.move 精确 != 比较误判 verticalCollision/onGround（半空缓降！），
        // 同时确保不对原版及其他模组的飞行/鞘翅/跳跃/摔伤物理产生任何副作用！
        if (!anyCollision) {
            return new ObbCollideResult(resolvedMove, null);
        }

        // 仅在真正被修改的轴上返回新分量，未修改的轴位级原样保留（例如擦撞垂直侧壁时绝不改变 Y 位移！）
        double finalDx = modifiedX ? (curBox.minX - startBox.minX) : resolvedMove.x;
        double finalDy = modifiedY ? (curBox.minY - startBox.minY) : resolvedMove.y;
        double finalDz = modifiedZ ? (curBox.minZ - startBox.minZ) : resolvedMove.z;
        if (touchedStandableSurface && modifiedY && resolvedMove.y < 0.0D && finalDy >= resolvedMove.y + 1.0E-4D) {
            entity.fallDistance = 0.0F;
        }
        // 服务端生物水平撞上巨大娘 OBB 时，节流触发重新寻路/放弃卡死路径，避免一直顶着脚掌踏步
        if (!level.isClientSide && !touchedStandableSurface && (modifiedX || modifiedZ)
                && entity instanceof Mob mob && !(mob instanceof GiantessDummyEntity)) {
            onMobHorizontalObbBlock(mob, giantesses);
        }

        // 计算斜向旋转 OBB 侧壁碰撞后的切向保留速度：
        // 原版 Entity.move 看到 X 与 Z 同时变化时会误判为撞进 90° 墙角并将水平速度彻底清零，
        // 这里仅消去入墙法向分量、完整保留切向滑动分量，彻底解决贴近旋转碰撞箱转视角/走开时粘死的问题！
        Vec3 slideVel = null;
        if (hitHorizontalWall && (modifiedX || modifiedZ)) {
            double nLen = Math.hypot(wallNormalSumX, wallNormalSumZ);
            if (nLen > 1.0E-4D) {
                double nx = wallNormalSumX / nLen;
                double nz = wallNormalSumZ / nLen;
                Vec3 vel = entity.getDeltaMovement();
                double intoDot = vel.x * nx + vel.z * nz;
                if (intoDot < 0.0D) {
                    double svx = vel.x - intoDot * nx;
                    double svz = vel.z - intoDot * nz;
                    slideVel = new Vec3(svx, vel.y, svz);
                } else {
                    slideVel = vel;
                }
            }
        }
        return new ObbCollideResult(new Vec3(finalDx, finalDy, finalDz), slideVel);
    }

    /**
     * 为生物寻路器（{@code WalkNodeEvaluator}）一次性收集寻路范围附近的巨大娘旋转 OBB。
     * 无附近巨大娘时直接返回空集合，保持零额外开销。
     */
    public static List<OrientedBox> collectNearbyObstacleObbs(Mob mob, double range) {
        if (mob == null || mob instanceof GiantessDummyEntity || mob.noPhysics) {
            return Collections.emptyList();
        }
        Level level = mob.level();
        if (level == null) {
            return Collections.emptyList();
        }
        AABB searchArea = mob.getBoundingBox().inflate(range, Math.max(8.0D, range * 0.4D), range);
        List<GiantessDummyEntity> giantesses = collectActiveGiantessesIntersecting(
                level,
                searchArea,
                0.0D,
                g -> g.getGrabbedEntity() != mob && !isInThrowGrace(mob, g.getId())
        );
        if (giantesses.isEmpty()) {
            return Collections.emptyList();
        }
        List<OrientedBox> result = new ArrayList<>();
        for (GiantessDummyEntity g : giantesses) {
            for (OrientedBox obb : g.getObbRig().getCurrentBoxes()) {
                if (obb.broadPhase.intersects(searchArea)) {
                    result.add(obb);
                }
            }
        }
        return result.isEmpty() ? Collections.emptyList() : result;
    }

    /**
     * 判断给定世界 AABB 是否与任意收集到的巨大娘 OBB 相交。
     */
    public static boolean intersectsAnyObb(List<OrientedBox> obbs, AABB box) {
        for (int i = 0; i < obbs.size(); i++) {
            if (obbs.get(i).intersectAABB(box) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断单位方块网格 {@code (x, y, z)} 是否被任意巨大娘 OBB 占据（略微内缩避免边缘误封窄道）。
     */
    public static boolean isBlockBlockedByObbs(List<OrientedBox> obbs, int x, int y, int z) {
        AABB blockBox = new AABB(x + 0.02D, y + 0.02D, z + 0.02D, x + 0.98D, y + 0.98D, z + 0.98D);
        return intersectsAnyObb(obbs, blockBox);
    }

    private static void onMobHorizontalObbBlock(Mob mob, List<GiantessDummyEntity> giantesses) {
        if (!mob.getNavigation().isInProgress() || ((mob.tickCount + mob.getId()) % 10) != 0) {
            return;
        }
        Path path = mob.getNavigation().getPath();
        if (path == null || path.isDone()) {
            return;
        }

        BlockPos nextPos = path.getNextNodePos();
        BlockPos targetPos = path.getTarget();
        boolean nextBlocked = isPosBlockedByGiantesses(mob, giantesses, nextPos);
        boolean targetBlocked = isPosBlockedByGiantesses(mob, giantesses, targetPos);
        if (targetBlocked) {
            mob.getNavigation().stop();
        } else if (nextBlocked) {
            mob.getNavigation().recomputePath();
        }
    }

    private static boolean isPosBlockedByGiantesses(
            Mob mob,
            List<GiantessDummyEntity> giantesses,
            BlockPos pos
    ) {
        AABB cell = new AABB(
                pos.getX() + 0.05D, pos.getY() + 0.05D, pos.getZ() + 0.05D,
                pos.getX() + 0.95D, pos.getY() + Math.max(0.95D, mob.getBbHeight() * 0.85D), pos.getZ() + 0.95D
        );
        for (int i = 0; i < giantesses.size(); i++) {
            GiantessDummyEntity g = giantesses.get(i);
            if (g.getGrabbedEntity() == mob || isInThrowGrace(mob, g.getId())) {
                continue;
            }
            if (!g.getObbRig().getTotalBroadPhase().intersects(cell)) {
                continue;
            }
            List<OrientedBox> boxes = g.getObbRig().getCurrentBoxes();
            if (intersectsAnyObb(boxes, cell)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 每 tick 在 {@code GiantessDummyEntity.aiStep()} 重建 OBB 后调用：
     * - 为站在巨娘身上的每个实体挑选唯一主承托 OBB，按 {@code prevObb -> currObb} 做精确 3D 局部刚体携带；
     * - 客户端仅驱动本地可控玩家（避免客户端与服务端互抢玩家位置导致橡胶绳抖动）；
     * - 服务端驱动非玩家生物，并对站在身上的服务端玩家清零坠落伤害与滞空防踢计数；
     * - 返回全身触觉占用信息，供巨娘感知“头顶/肩上踩着小人”并做出自然稳头反应。
     */
    public static OccupancyInfo carryStandingEntities(GiantessDummyEntity giantess) {
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return OccupancyInfo.EMPTY;
        }
        Level level = giantess.level();
        List<OrientedBox> prevBoxes = rig.getPreviousBoxes();
        List<OrientedBox> currBoxes = rig.getCurrentBoxes();
        if (prevBoxes.size() != currBoxes.size()) {
            return OccupancyInfo.EMPTY;
        }

        Entity grabbed = giantess.getGrabbedEntity();
        float scale = giantess.getGiantessScale();
        double detectMargin = Mth.clamp(0.18D + scale * 0.005D, 0.22D, 0.40D);
        double maxCarryStepSqr = Math.max(25.0D, Math.pow(scale * 0.85D, 2.0D));

        AABB scanBox = rig.getTotalBroadPhase().inflate(1.2D, detectMargin + 0.6D, 1.2D);
        List<Entity> nearby = level.getEntities(giantess, scanBox,
                e -> e != giantess && (e != grabbed || giantess.isHoldingPlayerFreeWalkPlatform(e)) && !e.noPhysics);

        boolean playerOnHead = false;
        boolean playerOnShoulder = false;
        boolean playerOnBody = false;

        Map<UUID, StandingState> standingMap = level.isClientSide ? CLIENT_STANDING : SERVER_STANDING;
        long nowMs = System.currentTimeMillis();
        int giantessId = giantess.getId();

        for (Entity entity : nearby) {
            if (isInThrowGrace(entity, giantessId) || isInFullBodyPlaceGrace(entity, giantessId)) {
                continue;
            }
            boolean onHoldingPlatform = giantess.isHoldingPlayerFreeWalkPlatform(entity);
            boolean armGrace = isInArmPlaceGrace(entity, giantessId);
            // 创造模式飞行中或正在攀爬巨娘身体时，绝不触发地面携带/吸附（彻底消灭飞过她身旁被吸住的粘滞感！）
            if (entity instanceof Player player) {
                if (player.getAbilities().flying || player.isSpectator() || BodyClimbStateRegistry.isClimbing(player)) {
                    clearStandingIfOwned(standingMap, player.getUUID(), giantessId);
                    continue;
                }
            }

            StandingState prevStand = standingMap.get(entity.getUUID());
            boolean wasStanding = prevStand != null
                    && prevStand.giantessEntityId() == giantessId
                    && (nowMs - prevStand.lastStandMs()) <= 120L;
            // 滞回探测半径：普通部位收紧离边容差防半空磁吸；双手捧持托台按体型兜住单 tick 上下晃动幅度
            double effectiveMargin = onHoldingPlatform
                    ? Math.max(detectMargin, Mth.clamp(scale * 0.015D, 0.45D, 1.25D))
                    : (wasStanding ? detectMargin : 0.08D);

            AABB eBox = entity.getBoundingBox();
            // 1. 严格挑选唯一最贴合脚底的主承托 OBB（绝不让多个部件反复叠推同一个实体！）
            int bestIdx = -1;
            double bestAbsGap = Double.MAX_VALUE;
            double bestGap = 0.0D;

            for (int i = 0; i < prevBoxes.size(); i++) {
                OrientedBox candidate = prevBoxes.get(i);
                if (armGrace && isArmWithdrawalExemptPart(rig, candidate)) {
                    continue;
                }
                if (onHoldingPlatform && rig.isLowerArmBox(candidate)) {
                    continue;
                }
                double gap = candidate.querySupportSurfaceGap(eBox, effectiveMargin);
                if (!Double.isNaN(gap)) {
                    double absGap = Math.abs(gap);
                    OrientedBox.BodyRegion r = candidate.region;
                    boolean isPalmPlatform = GiantessObbRig.CUPPED_PALM_PLATFORM_ID.equals(candidate.partId);
                    double bias;
                    if (onHoldingPlatform && isPalmPlatform) {
                        // 双手捧持态下绝对优先由无缝托台承托，防止靠近胸口时被躯干 OBB 抢走
                        bias = -0.30D;
                    } else if (r == OrientedBox.BodyRegion.SHOULDER
                            || r == OrientedBox.BodyRegion.HEAD
                            || isPalmPlatform) {
                        bias = -0.04D;
                    } else {
                        bias = 0.0D;
                    }
                    if (absGap + bias < bestAbsGap) {
                        bestAbsGap = absGap + bias;
                        bestGap = gap;
                        bestIdx = i;
                    }
                }
            }

            if (bestIdx < 0) {
                // 已经离开本巨娘承托面：立即撤销站立滞回标记，防止跳离/走下边缘后 220ms 内再次靠近被大容差吸附！
                clearStandingIfOwned(standingMap, entity.getUUID(), giantessId);
                continue;
            }

            OrientedBox prevObb = prevBoxes.get(bestIdx);
            OrientedBox currObb = currBoxes.get(bestIdx);
            boolean carryingCuppedPalm = onHoldingPlatform
                    && GiantessObbRig.CUPPED_PALM_PLATFORM_ID.equals(prevObb.partId)
                    && GiantessObbRig.CUPPED_PALM_PLATFORM_ID.equals(currObb.partId);

            // 若玩家正在主动向上起跳，或已经离面开始下坠，立刻释放站立标记交还纯原版重力；
            // 双手捧持托台仅在主动起跳时释放，避免手掌向下微晃瞬间被误判为离边下坠
            boolean activelyJumping = entity.getDeltaMovement().y > 0.14D && bestGap > 0.04D;
            boolean leavingEdgeDown = !carryingCuppedPalm
                    && ((!entity.onGround() && bestGap > 0.14D) || entity.getDeltaMovement().y < -0.20D);
            if (activelyJumping || leavingEdgeDown) {
                clearStandingIfOwned(standingMap, entity.getUUID(), giantessId);
                continue;
            }

            // 初次接触时，如果正在明显下坠经过则不提前拦截；真正落定触面后自动登记为稳站状态
            if (!wasStanding && !carryingCuppedPalm && entity.getDeltaMovement().y < -0.18D) {
                continue;
            }

            // 标记该实体当前稳稳站在本巨娘身上（下一 tick 启用宽容防抖跟踪）
            standingMap.put(entity.getUUID(), new StandingState(giantessId, nowMs));

            if (entity instanceof Player) {
                playerOnBody = true;
                if (currObb.region == OrientedBox.BodyRegion.HEAD) {
                    playerOnHead = true;
                } else if (currObb.region == OrientedBox.BodyRegion.SHOULDER) {
                    playerOnShoulder = true;
                }
            }

            // 区分真实运动 vs 静止微呼吸（按体型缩放呼吸阈值，避免 20x~50x 原地呼吸被误判为大幅移动）；
            // 双手捧持托台严禁跳过缓慢晃动，否则 idle 呼吸的持续小幅位移会把玩家慢慢晃出掌心！
            double centerMoveSq = prevObb.center.distanceToSqr(currObb.center);
            double rotMoveSq = prevObb.axisY.distanceToSqr(currObb.axisY) + prevObb.axisZ.distanceToSqr(currObb.axisZ);
            double breathCenterTolSq = Math.pow(0.012D + scale * 0.0014D, 2.0D);
            boolean obbReallyMoving = carryingCuppedPalm
                    || centerMoveSq > breathCenterTolSq
                    || rotMoveSq > 2.5E-4D;

            // 静止状态：交给原版重力与 OBB 碰撞自然承托，不再强行覆盖坐标或清零速度，零粘滞！
            if (!obbReallyMoving) {
                if (!level.isClientSide && entity instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.fallDistance = 0.0F;
                    sp.connection.resetPosition();
                }
                continue;
            }

            // 2. 动态移动/旋转部件：计算精确 3D 局部空间刚体携带位移（自动包含平移 + 绕转身/低头/挥手的完整 3D 公转！）
            Vec3 oldPos = entity.position();
            Vec3 localPos = prevObb.worldToLocal(oldPos);
            Vec3 targetWorld = currObb.localToWorld(localPos);
            Vec3 delta = targetWorld.subtract(oldPos);

            if (delta.lengthSqr() > maxCarryStepSqr) {
                continue;
            }

            // 柔和贴面吸附：双手捧持水平托台直接锁紧真实顶面，消除 hy 呼吸变化导致的累积上下漂移；
            // 若玩家正处于掌心上方 >0.65 格处起跳/回落中，则放行自然重力落回掌面，不在半空截停
            if (carryingCuppedPalm) {
                double palmTopY = currObb.center.y + currObb.hy;
                double expectedY = oldPos.y + delta.y;
                double snapDiff = palmTopY - expectedY;
                if (snapDiff < -0.65D) {
                    clearStandingIfOwned(standingMap, entity.getUUID(), giantessId);
                    continue;
                }
                if (snapDiff <= 0.65D) {
                    delta = new Vec3(delta.x, delta.y + snapDiff + 1.0E-3D, delta.z);
                }
            } else {
                double halfR = Math.max(eBox.getXsize(), eBox.getZsize()) * 0.40D;
                double newTopY = currObb.queryTopSurfaceY(
                        oldPos.x + delta.x, oldPos.z + delta.z,
                        oldPos.y + delta.y - 0.8D, oldPos.y + delta.y + eBox.getYsize() + 0.4D, halfR);
                if (!Double.isNaN(newTopY)) {
                    double expectedY = oldPos.y + delta.y;
                    double snapDiff = newTopY - expectedY;
                    if (snapDiff >= -0.18D && snapDiff <= 0.25D) {
                        delta = new Vec3(delta.x, delta.y + snapDiff + 1.0E-3D, delta.z);
                    }
                }
            }

            // 3. 按 Minecraft 双端权威精准分发，彻底根治服务端/客户端互相抢位置拉扯抖动！
            if (entity instanceof Player player) {
                if (level.isClientSide) {
                    if (player.isLocalPlayer()) {
                        applyCarrierDelta(player, delta);
                    }
                } else {
                    player.fallDistance = 0.0F;
                    player.setOnGround(true);
                    if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                        sp.connection.resetPosition();
                    }
                }
            } else if (!level.isClientSide) {
                applyCarrierDelta(entity, delta);
            }
        }

        // 4. 双端一致防穿透弹出保护（旋转头部/挥臂扫入实体时直接无递归安全弹出，彻底杜绝卡进头部与服务端 moved wrongly 死循环！）
        for (Entity entity : nearby) {
            if (isInThrowGrace(entity, giantess.getId()) || isInFullBodyPlaceGrace(entity, giantess.getId())) {
                continue;
            }
            boolean onHoldingPlatform = giantess.isHoldingPlayerFreeWalkPlatform(entity);
            boolean armGrace = isInArmPlaceGrace(entity, giantess.getId());
            if (entity instanceof Player p) {
                if (p.getAbilities().flying || p.isSpectator() || BodyClimbStateRegistry.isClimbing(p)) {
                    continue;
                }
                if (level.isClientSide && !p.isLocalPlayer()) {
                    continue;
                }
            }
            AABB eBox = entity.getBoundingBox();
            boolean ejectedAny = false;
            boolean landedOnTop = false;
            for (OrientedBox obb : currBoxes) {
                if (armGrace && isArmWithdrawalExemptPart(rig, obb)) {
                    continue;
                }
                if (onHoldingPlatform && rig.isLowerArmBox(obb)) {
                    continue;
                }
                OrientedBox.SatContact contact = obb.intersectAABB(eBox);
                if (contact == null || contact.depth() <= 0.05D) {
                    continue;
                }

                double cx = (eBox.minX + eBox.maxX) * 0.5D;
                double cz = (eBox.minZ + eBox.maxZ) * 0.5D;
                double halfR = Math.max(eBox.getXsize(), eBox.getZsize()) * 0.45D;

                // 若被头部或肩部 OBB 旋转扫入，且玩家脚底不在头底下方（上半部区域），优先直接托回顶面站稳，绝不往下压进头颅！
                boolean preferTopEject = (obb.region == OrientedBox.BodyRegion.HEAD
                        || obb.region == OrientedBox.BodyRegion.SHOULDER)
                        && eBox.minY >= obb.broadPhase.minY + (obb.broadPhase.maxY - obb.broadPhase.minY) * 0.25D;

                Vec3 push = null;
                if (preferTopEject || (contact.standable() && entity.getDeltaMovement().y > -0.18D)) {
                    double topY = obb.queryTopSurfaceY(
                            cx, cz, obb.broadPhase.minY - 0.5D, obb.broadPhase.maxY + 0.5D, halfR);
                    if (!Double.isNaN(topY) && topY >= eBox.minY - 0.1D && (topY - eBox.minY) <= 4.5D) {
                        push = new Vec3(0.0D, (topY - eBox.minY) + 0.06D, 0.0D);
                        landedOnTop = true;
                        if (entity instanceof Player) {
                            playerOnBody = true;
                            if (obb.region == OrientedBox.BodyRegion.HEAD) {
                                playerOnHead = true;
                            } else if (obb.region == OrientedBox.BodyRegion.SHOULDER) {
                                playerOnShoulder = true;
                            }
                        }
                    }
                }

                if (push == null) {
                    double vy = entity.getDeltaMovement().y;
                    if (!contact.standable() && contact.normal().y > 0.0D && vy < 0.0D) {
                        double horizLen = Math.hypot(contact.normal().x, contact.normal().z);
                        if (horizLen > 1.0E-4D) {
                            double pushDist = (contact.depth() / horizLen) + 0.02D;
                            push = new Vec3(
                                    (contact.normal().x / horizLen) * pushDist,
                                    0.0D,
                                    (contact.normal().z / horizLen) * pushDist);
                        }
                    }
                    if (push == null) {
                        push = contact.normal().scale(contact.depth() + 0.02D);
                    }
                }

                Vec3 appliedPush = findSafeEjectionPush(level, entity, eBox, obb, contact, push);
                if (appliedPush != null) {
                    // 服务端脚掌从上方压向贴地生物/玩家时，在弹出逃逸前先触发实时踩踏/压扁结算，避免 OBB 提前滑开导致踩不伤
                    if (!level.isClientSide
                            && level instanceof net.minecraft.server.level.ServerLevel serverLevel
                            && obb.region == OrientedBox.BodyRegion.FOOT
                            && entity instanceof net.minecraft.world.entity.LivingEntity living
                            && (push.y < 0.0D || contact.normal().y < -0.25D)
                            && entity.onGround()) {
                        StompDamageRules.applyUnderfootObbCrush(serverLevel, giantess, living, obb, contact.depth());
                        if (!living.isAlive()) {
                            break;
                        }
                    }
                    entity.setPos(
                            entity.getX() + appliedPush.x,
                            entity.getY() + appliedPush.y,
                            entity.getZ() + appliedPush.z);
                    eBox = entity.getBoundingBox();
                    ejectedAny = true;
                }
            }

            if (ejectedAny) {
                if (landedOnTop) {
                    entity.fallDistance = 0.0F;
                    entity.setOnGround(true);
                    Vec3 vel = entity.getDeltaMovement();
                    if (vel.y < 0.0D) {
                        entity.setDeltaMovement(vel.x, 0.0D, vel.z);
                    }
                }
                if (!level.isClientSide && entity instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.connection.resetPosition();
                }
            }
        }

        return new OccupancyInfo(playerOnHead, playerOnShoulder, playerOnBody);
    }

    /**
     * 在水平推离可能撞入相邻地形方块时，优先保留无碰撞的分轴滑动位移，防止把玩家挤进方块内卡死。
     */
    @Nullable
    private static Vec3 resolveBlockSafeHorizontalPush(
            Level level, Entity entity, AABB curBox, double dx, double dz) {
        Vec3 full = new Vec3(dx, 0.0D, dz);
        if (level.noCollision(entity, curBox.move(full))) {
            return full;
        }
        if (Math.abs(dx) > 1.0E-9D && level.noCollision(entity, curBox.move(dx, 0.0D, 0.0D))) {
            return new Vec3(dx, 0.0D, 0.0D);
        }
        if (Math.abs(dz) > 1.0E-9D && level.noCollision(entity, curBox.move(0.0D, 0.0D, dz))) {
            return new Vec3(0.0D, 0.0D, dz);
        }
        return null;
    }

    /**
     * 计算防穿透弹出的安全位移：
     * 优先尝试原法线推离；当实体被压在鞋底/臀部正下方或主方向被地形台阶挡死时，
     * 自动改用沿法线水平分量或背离 OBB 中心的安全水平滑出方向（含 ±90° 侧向回退），彻底消除被脚踩进地面的死锁。
     */
    @Nullable
    private static Vec3 findSafeEjectionPush(
            Level level, Entity entity, AABB eBox, OrientedBox obb,
            OrientedBox.SatContact contact, Vec3 primaryPush) {
        if (level.noCollision(entity, eBox.move(primaryPush))) {
            return primaryPush;
        }
        boolean pressingDown = primaryPush.y < 0.0D || contact.normal().y < -0.05D;
        if (!pressingDown) {
            return null;
        }
        double horizLen = Math.hypot(contact.normal().x, contact.normal().z);
        if (horizLen > 0.12D) {
            double hDist = Math.min(contact.depth() / horizLen, contact.depth() * 2.5D) + 0.04D;
            Vec3 safeNormal = resolveBlockSafeHorizontalPush(
                    level, entity, eBox,
                    (contact.normal().x / horizLen) * hDist,
                    (contact.normal().z / horizLen) * hDist);
            if (safeNormal != null) {
                return safeNormal;
            }
        }
        // 实体几乎位于脚底正中心或法线水平方向被方块挡死时，按背离 OBB 中心方向温和滑出
        double cx = (eBox.minX + eBox.maxX) * 0.5D;
        double cz = (eBox.minZ + eBox.maxZ) * 0.5D;
        double ox = cx - obb.center.x;
        double oz = cz - obb.center.z;
        double oLen = Math.hypot(ox, oz);
        double dirX;
        double dirZ;
        if (oLen > 1.0E-4D) {
            dirX = ox / oLen;
            dirZ = oz / oLen;
        } else {
            dirX = obb.axisZ.x;
            dirZ = obb.axisZ.z;
            double zLen = Math.hypot(dirX, dirZ);
            if (zLen > 1.0E-4D) {
                dirX /= zLen;
                dirZ /= zLen;
            } else {
                dirX = 1.0D;
                dirZ = 0.0D;
            }
        }
        double escapeDist = Mth.clamp(contact.depth() + 0.06D, 0.12D, 0.65D);
        double[][] candidates = {
                {dirX, dirZ},
                {-dirZ, dirX},
                {dirZ, -dirX},
                {-dirX, -dirZ}
        };
        for (double[] dir : candidates) {
            Vec3 candidate = resolveBlockSafeHorizontalPush(
                    level, entity, eBox, dir[0] * escapeDist, dir[1] * escapeDist);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private static void clearStandingIfOwned(Map<UUID, StandingState> standingMap, UUID entityUuid, int giantessId) {
        StandingState prev = standingMap.get(entityUuid);
        if (prev != null && prev.giantessEntityId() == giantessId) {
            standingMap.remove(entityUuid);
        }
    }

    private static void applyCarrierDelta(Entity entity, Vec3 delta) {
        if (delta.lengthSqr() > 1.0E-9D) {
            entity.setPos(entity.getX() + delta.x, entity.getY() + delta.y, entity.getZ() + delta.z);
        }
        entity.fallDistance = 0.0F;
        entity.setOnGround(true);
        Vec3 vel = entity.getDeltaMovement();
        if (vel.y < 0.0D) {
            entity.setDeltaMovement(vel.x, 0.0D, vel.z);
        }
    }

    /**
     * 对单个巨大娘的 12 块真·3D 旋转 OBB 执行射线求交，返回距离 {@code start} 最近的命中点。
     */
    @Nullable
    public static ObbRayHit clipGiantessObbs(GiantessDummyEntity giantess, Vec3 start, Vec3 end, double inflate) {
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return null;
        }
        AABB broad = rig.getTotalBroadPhase().inflate(Math.max(0.0D, inflate) + 0.15D);
        if (!broad.contains(start) && broad.clip(start, end).isEmpty()) {
            return null;
        }

        Vec3 bestHit = null;
        OrientedBox bestBox = null;
        double bestDistSq = Double.MAX_VALUE;
        for (OrientedBox obb : rig.getCurrentBoxes()) {
            Vec3 hit = obb.clipRay(start, end, inflate);
            if (hit != null) {
                double d2 = start.distanceToSqr(hit);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    bestHit = hit;
                    bestBox = obb;
                }
            }
        }
        return bestHit != null ? new ObbRayHit(bestHit, bestBox, bestDistSq) : null;
    }

    /**
     * 全局真·3D 旋转 OBB 射线命中查询：
     * 供 {@code ProjectileUtilObbMixin} 统一接管箭矢、投掷物、准星瞄准、近战挥击与右键交互，
     * 彻底取代过时的 21 个轴对齐子部件方盒与突兀中轴白柱！
     *
     * @param useEntityPickRadius true 表示玩家准星交互（叠加 entity.getPickRadius()），false 表示投射物固定 margin
     * @param maxDistSqr          允许的最大命中距离平方（若原版已命中更近的其他普通实体则自动传入其距离）
     */
    @Nullable
    public static EntityHitResult findClosestGiantessRayHit(
            Level level,
            @Nullable Entity shooter,
            Vec3 start,
            Vec3 end,
            AABB searchBox,
            Predicate<Entity> filter,
            double inflate,
            boolean useEntityPickRadius,
            double maxDistSqr) {
        if (level == null || maxDistSqr < 0.0D) {
            return null;
        }

        // 直接遍历本维度活跃巨大娘外包盒（O(活跃数量) 零区块扫描，完整覆盖 100x~500x 躺卧/伸臂肢体）
        AABB rayArea = searchBox.minmax(new AABB(start, end));
        double broadPad = Math.max(0.0D, inflate) + 2.0D;
        List<GiantessDummyEntity> giantesses = collectActiveGiantessesIntersecting(
                level,
                rayArea,
                broadPad,
                g -> g != shooter && filter.test(g)
        );
        if (giantesses.isEmpty()) {
            return null;
        }

        GiantessDummyEntity bestEntity = null;
        Vec3 bestHitPos = null;
        double bestDistSq = maxDistSqr;

        for (GiantessDummyEntity giantess : giantesses) {
            double pad = useEntityPickRadius ? (inflate + giantess.getPickRadius()) : inflate;
            ObbRayHit hit = clipGiantessObbs(giantess, start, end, pad);
            if (hit != null && hit.distSqr() < bestDistSq) {
                bestDistSq = hit.distSqr();
                bestEntity = giantess;
                bestHitPos = hit.hitPos();
            }
        }

        return bestEntity != null ? new EntityHitResult(bestEntity, bestHitPos) : null;
    }

    /**
     * 返回世界坐标点 {@code point} 到巨大娘全身 12 块旋转 OBB 的最短距离平方（用于服务端交互距离校验）。
     */
    public static double distanceToGiantessObbsSqr(GiantessDummyEntity giantess, Vec3 point) {
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return giantess.getBoundingBox().distanceToSqr(point);
        }
        double minDistSq = Double.MAX_VALUE;
        for (OrientedBox obb : rig.getCurrentBoxes()) {
            double d2 = obb.distanceToSqr(point);
            if (d2 < minDistSq) {
                minDistSq = d2;
                if (minDistSq <= 1.0E-6D) {
                    return 0.0D;
                }
            }
        }
        return minDistSq;
    }

    /**
     * 校验玩家视线是否够得着巨大娘任意一块 3D 旋转 OBB 表面（替代原版对中轴细柱主 AABB 的距离校验）。
     */
    public static boolean canPlayerReachGiantess(Player player, GiantessDummyEntity giantess, double extraPadding) {
        double baseReach = player.getAttributeValue(net.minecraftforge.common.ForgeMod.ENTITY_REACH.get());
        double maxReach = baseReach + extraPadding + giantess.getPickRadius() + 0.35D;
        return distanceToGiantessObbsSqr(giantess, player.getEyePosition()) < maxReach * maxReach;
    }

    /**
     * 供 {@code ProjectileUtilObbMixin} 使用的过滤器包装器：
     * 让原版 AABB 射线遍历跳过 {@code GiantessDummyEntity}（避免命中空心主 AABB 角落），
     * 在返回阶段再解包出原始过滤器执行精确的 12 块真·3D 旋转 OBB 射线求交！
     */
    private static final class SkipGiantessFilter implements Predicate<Entity> {
        final Predicate<Entity> original;

        SkipGiantessFilter(Predicate<Entity> original) {
            this.original = original;
        }

        @Override
        public boolean test(Entity entity) {
            if (entity instanceof GiantessDummyEntity) {
                return false;
            }
            return this.original == null || this.original.test(entity);
        }
    }

    public static Predicate<Entity> wrapFilterSkippingGiantess(Predicate<Entity> filter) {
        if (filter instanceof SkipGiantessFilter) {
            return filter;
        }
        return new SkipGiantessFilter(filter);
    }

    public static Predicate<Entity> unwrapFilter(Predicate<Entity> filter) {
        if (filter instanceof SkipGiantessFilter wrapped) {
            return wrapped.original != null ? wrapped.original : e -> true;
        }
        return filter != null ? filter : e -> true;
    }
}
