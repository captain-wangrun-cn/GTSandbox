package work.wstudio.gtsandbox.world;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractGlassBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.Tags;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工业级分帧地形破坏与真实脚印引擎（纯服务端，零客户端依赖）。
 * <p>
 * 核心特性：
 * <ul>
 *   <li>5 级可热切换破坏等级 {@link DestructionLevel}（兼容旧版双布尔开关）；</li>
 *   <li>基于脚掌局部坐标 {@code (u, v)} 的圆角足底轮廓 SDF 投影（支持任意脚掌朝向与足弓收腰）；</li>
 *   <li>边缘可塑地表挤出隆起（Rim Upheaval）与随体型对数/次线性增长的真实深度剖面；</li>
 *   <li>按维度隔离的分帧预算执行队列：由脚心向脚缘如地震波浪般逐帧扩散，兼顾 5x~500x 泰坦零 TPS 崩溃；</li>
 *   <li>执行期二次复核已加载区块、不可破坏块与 {@link GiantessStompFeedback#protectBuildings} 建筑保护白名单；</li>
 *   <li>低更新标志 {@code UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE} 阻断沙砾连锁坍塌与邻接方块递归卡顿。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class GiantessDestructionEngine {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 破坏等级枚举：支持指令、控制面板与 Config 实时热更新。 */
    public enum DestructionLevel {
        OFF(0, "off", "关闭破坏", "完全不破坏任何方块（连草花也不动）"),
        SOFT(1, "soft", "植被印痕", "仅压碎草花、雪层、枯木与脆弱玻璃（默认安全档）"),
        FOOTPRINT(2, "footprint", "真实脚印", "按真实脚掌旋转轮廓在泥土/草地/沙/雪/岩石上压出带边缘隆起的深浅脚印"),
        COLLAPSE(3, "collapse", "崩塌拆迁", "树木折断、岩石粉碎；关闭建筑保护时可触发建筑崩塌与飞溅碎块"),
        CATACLYSM(4, "cataclysm", "天崩地裂", "超大体型专属：深层地貌脚印 + 脚缘放射状地震裂纹沟壑 + 山体削坡 + 远距尘烟柱");

        public static final DestructionLevel[] VALUES = values();

        private final int level;
        private final String commandKey;
        private final String displayName;
        private final String description;

        DestructionLevel(int level, String commandKey, String displayName, String description) {
            this.level = level;
            this.commandKey = commandKey;
            this.displayName = displayName;
            this.description = description;
        }

        public int getLevel() {
            return this.level;
        }

        public String getCommandKey() {
            return this.commandKey;
        }

        public String getDisplayName() {
            return this.displayName;
        }

        public String getDescription() {
            return this.description;
        }

        /** 返回破坏等级显示名的本地化键。 */
        public String getTranslationKey() {
            return "gtsandbox.destruction." + this.commandKey + ".name";
        }

        /** 返回破坏等级说明文本的本地化键。 */
        public String getDescriptionKey() {
            return "gtsandbox.destruction." + this.commandKey + ".desc";
        }

        public boolean isAtLeast(DestructionLevel other) {
            return this.level >= other.level;
        }

        /** 按整数等级安全解析（越界时自动钳制到有效档位）。 */
        public static DestructionLevel byLevel(int value) {
            int clamped = Mth.clamp(value, OFF.level, CATACLYSM.level);
            return VALUES[clamped];
        }

        /** 按指令键名或中文/数字字符串解析，未匹配时返回 null。 */
        @Nullable
        public static DestructionLevel byCommandKey(String key) {
            if (key == null || key.isBlank()) {
                return null;
            }
            String trimmed = key.trim();
            for (DestructionLevel candidate : VALUES) {
                if (candidate.commandKey.equalsIgnoreCase(trimmed)
                        || candidate.name().equalsIgnoreCase(trimmed)
                        || candidate.displayName.equals(trimmed)
                        || Integer.toString(candidate.level).equals(trimmed)) {
                    return candidate;
                }
            }
            return null;
        }
    }

    /** 队列内方块操作类型。 */
    private enum OpType {
        BREAK,
        REPLACE,
        RIM_PLACE,
        FISSURE
    }

    /** 单条待执行方块操作（不可变记录）。 */
    private record BlockOp(
            BlockPos pos,
            BlockState targetState,
            OpType opType,
            double distFromCenterSq,
            boolean spawnParticles,
            boolean spawnDebris,
            @Nullable BlockState debrisState,
            @Nullable Vec3 impulseDir,
            boolean forceOverride,
            @Nullable DestructionLevel overrideMode
    ) {
        BlockOp(
                BlockPos pos,
                BlockState targetState,
                OpType opType,
                double distFromCenterSq,
                boolean spawnParticles,
                boolean spawnDebris,
                @Nullable BlockState debrisState,
                @Nullable Vec3 impulseDir
        ) {
            this(pos, targetState, opType, distFromCenterSq, spawnParticles, spawnDebris,
                    debrisState, impulseDir, false, null);
        }

        BlockOp withDebris(BlockState state, Vec3 impulse) {
            return new BlockOp(
                    this.pos, this.targetState, this.opType, this.distFromCenterSq,
                    this.spawnParticles, true, state, impulse,
                    this.forceOverride, this.overrideMode
            );
        }

        BlockOp withForceOverride(DestructionLevel forcedMode) {
            return new BlockOp(
                    this.pos, this.targetState, this.opType, this.distFromCenterSq,
                    this.spawnParticles, this.spawnDebris, this.debrisState, this.impulseDir,
                    true, forcedMode
            );
        }
    }

    /** 脚掌水平局部坐标系（+U 为身体左侧，+V 为指向脚尖的前向，footSideSign: -1 左脚 / +1 右脚 / 0 对称）。 */
    private record SoleFrame(
            double centerX,
            double centerY,
            double centerZ,
            double axisUx,
            double axisUz,
            double axisVx,
            double axisVz,
            double halfW,
            double halfL,
            double rimWidth,
            double footSideSign
    ) {
        double projectU(double worldX, double worldZ) {
            return (worldX - this.centerX) * this.axisUx + (worldZ - this.centerZ) * this.axisUz;
        }

        double projectV(double worldX, double worldZ) {
            return (worldX - this.centerX) * this.axisVx + (worldZ - this.centerZ) * this.axisVz;
        }

        double toWorldX(double u, double v) {
            return this.centerX + u * this.axisUx + v * this.axisVx;
        }

        double toWorldZ(double u, double v) {
            return this.centerZ + u * this.axisUz + v * this.axisVz;
        }
    }

    /** 从 OBB 骨架解析出的脚掌几何参数快照。 */
    private record ResolvedSole(
            float yawDeg,
            double halfW,
            double halfL,
            double footSideSign
    ) {
    }

    /** 单个维度的分帧队列与轻量统计计数。 */
    private static final class DimensionQueue {
        final ArrayDeque<BlockOp> pending = new ArrayDeque<>();
        long droppedOpsCount = 0L;
        long lastDropWarnTick = -200L;
    }

    // ==================== 可调预算与安全硬上限常量 ====================

    public static final int MIN_BLOCKS_PER_TICK = 40;
    public static final int MAX_BLOCKS_PER_TICK = 1200;
    public static final int DEFAULT_BLOCKS_PER_TICK = 260;

    /** 单次脚印/冲击允许生成的最大操作数硬上限（足以覆盖 500x 巨足连续无孔轮廓）。 */
    public static final int MAX_OPS_PER_FOOTPRINT = 16000;
    /** 单个维度待执行队列总容量硬上限（超限自动淘汰最老操作）。 */
    public static final int MAX_QUEUED_OPS_PER_DIM = 48000;
    /** 单次踩踏允许生成的最大受控飞溅碎块实体数量。 */
    public static final int MAX_DEBRIS_PER_STOMP = 10;
    /** 单次全身 OBB 体积扫掠允许生成的最大操作数硬上限。 */
    public static final int MAX_OPS_PER_BODY_SWEEP = 640;
    /** 单次生活姿态落座/趴卧压痕允许生成的最大操作数硬上限。 */
    public static final int MAX_OPS_PER_POSTURE_SETTLE = 1400;
    /** 单次攀爬抓岩碎石刮擦允许生成的最大操作数硬上限。 */
    public static final int MAX_OPS_PER_CLIMB_GRIP = 64;

    private static final int MAX_DEBRIS_PER_TICK = 4;              // 单维度每 tick 最多生成碎块实体数
    private static final int MAX_PARTICLES_PER_TICK = 18;          // 单维度每 tick 最多派发局部碎屑粒子束
    private static final int DEBRIS_START_AGE_TICKS = 540;         // FallingBlockEntity 于 age > 600 销毁（约 3 秒）
    private static final int CATACLYSM_FISSURE_BUDGET = 680;       // 天崩地裂放射裂纹保留预算
    private static final int MAX_TREE_OPS_PER_FOOTPRINT = 280;     // 单次踩踏树木折断预算上限
    private static final int MAX_SHAVE_OPS_PER_FOOTPRINT = 520;    // 单次踩踏山体削坡预算上限
    private static final int MAX_COLLAPSE_OPS_PER_FOOTPRINT = 960; // 关闭建筑保护时建筑崩塌预算上限
    private static final int MAX_DEBRIS_PER_BODY_SWEEP = 5;        // 单次全身扫掠飞溅碎块上限
    private static final int MAX_SWEEP_PROBES_PER_BOX = 600;       // 单个 OBB 单次扫掠体素探测预算（防 500x 高空空转）
    private static final int MAX_TOTAL_SWEEP_PROBES = 2400;        // 单次全身扫掠总探测预算硬上限（兼顾 35 块烘焙 OBB）
    private static final double MAX_POSTURE_COLUMN_PROBES = 6000.0D; // 单次姿态落座列扫描上限（防 500x 躺卧 45 万列遍历）
    private static final int MIN_BEDROCK_BUFFER = 4;               // 距世界最低高度至少保留的安全层数
    private static final int FAST_SET_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final double TWO_PI = Math.PI * 2.0D;

    // ==================== 运行时热更新配置字段 ====================

    /** 当前地形破坏等级（默认安全档 SOFT）。 */
    public static volatile DestructionLevel destructionLevel = DestructionLevel.SOFT;
    /** 单维度每 tick 分帧执行方块数上限（范围 40 ~ 1200）。 */
    public static volatile int maxBlocksPerTick = DEFAULT_BLOCKS_PER_TICK;
    /** 是否在 COLLAPSE / CATACLYSM 等级生成少量受控 FallingBlockEntity 飞溅碎块。 */
    public static volatile boolean enableDebrisEntities = true;
    /** 是否启用全身 OBB 体积扫掠、姿态压痕、攀爬抓岩与高空重坠破坏扩展。 */
    public static volatile boolean enableFullBodyDestruction = true;
    /**
     * 定点踩踏/拍砸是否沿用全局破坏设置（destructionLevel 与 protectBuildings）：
     * - false（默认）：明确下令「指哪踩哪 / 连踩 / 掌拍」时自动启用强力破坏（无视日常建筑保护与低档位）；
     * - true：严格沿用全局破坏等级与建筑保护设置。
     */
    public static volatile boolean directedStompFollowGlobal = false;

    private static final Object QUEUE_LOCK = new Object();
    private static final Map<ResourceKey<Level>, DimensionQueue> DIMENSION_QUEUES = new HashMap<>();
    /** 冲击震波在坚硬方块表面留下的短暂原版裂纹反馈（带自动清理，避免残留） */
    private record ActiveCrackOverlay(ResourceKey<Level> dimension, BlockPos pos, int breakerId, long expireTick) {
    }
    private static final List<ActiveCrackOverlay> ACTIVE_CRACKS = new ArrayList<>();
    private static final int MAX_ACTIVE_CRACKS = 48;
    private static final int CRACK_LIFETIME_TICKS = 110;
    private static final int SHOCKWAVE_GLASS_BUDGET = 28;
    private static int nextCrackBreakerId = -71000;

    private GiantessDestructionEngine() {
    }

    // ==================== 公开配置与兼容同步方法 ====================

    /**
     * 设置破坏等级并同步更新旧版布尔开关（切换至 OFF 时立即清空遗留队列）。
     */
    public static void setDestructionLevel(DestructionLevel level) {
        DestructionLevel resolved = (level == null) ? DestructionLevel.SOFT : level;
        destructionLevel = resolved;
        syncToLegacyFlags();
        if (resolved == DestructionLevel.OFF) {
            clearAllQueues();
        }
    }

    /**
     * 更新分帧执行预算并钳制在 {@code [40, 1200]} 安全区间。
     */
    public static void setMaxBlocksPerTick(int limit) {
        maxBlocksPerTick = Mth.clamp(limit, MIN_BLOCKS_PER_TICK, MAX_BLOCKS_PER_TICK);
    }

    /**
     * 兼容旧版 {@link GiantessStompFeedback} 双布尔开关 -> 破坏等级映射。
     * 若开启重踏且当前已处于更高档位（COLLAPSE / CATACLYSM），保留当前高档位不被降级覆盖。
     */
    public static void syncFromLegacyFlags(boolean enableFoliageTrample, boolean enableHeavyDestruction) {
        if (!enableFoliageTrample && !enableHeavyDestruction) {
            destructionLevel = DestructionLevel.OFF;
            clearAllQueues();
            return;
        }
        if (enableHeavyDestruction) {
            if (!destructionLevel.isAtLeast(DestructionLevel.FOOTPRINT)) {
                destructionLevel = DestructionLevel.FOOTPRINT;
            }
            return;
        }
        destructionLevel = DestructionLevel.SOFT;
    }

    /**
     * 将当前 {@link #destructionLevel} 反向同步至旧版布尔开关，保持状态视图一致。
     */
    public static void syncToLegacyFlags() {
        DestructionLevel level = destructionLevel;
        GiantessStompFeedback.enableFoliageTrample = (level != DestructionLevel.OFF);
        GiantessStompFeedback.enableHeavyDestruction = level.isAtLeast(DestructionLevel.FOOTPRINT);
    }

    /**
     * 从巨大娘当前 OBB 骨架解析落脚脚掌的世界朝向、真实宽长尺寸与左右脚标识。
     * 优先匹配独立 {@code foot_l / foot_r}，其次匹配 {@code leg_l_low / leg_r_low}，无可用 OBB 时回退身体朝向与标准比例。
     */
    private static ResolvedSole resolveSoleShape(
            @Nullable GiantessDummyEntity giantess,
            Vec3 footPos,
            float clampedScale,
            float fallbackYawDeg
    ) {
        double defaultHalfW = Mth.clamp(clampedScale * 0.115F, 0.35F, 36.0F);
        double defaultHalfL = Mth.clamp(clampedScale * 0.210F, 0.65F, 68.0F);
        if (giantess == null) {
            return new ResolvedSole(fallbackYawDeg, defaultHalfW, defaultHalfL, 0.0D);
        }
        float yawFallback = giantess.yBodyRot;
        if (footPos == null) {
            return new ResolvedSole(yawFallback, defaultHalfW, defaultHalfL, 0.0D);
        }

        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return new ResolvedSole(yawFallback, defaultHalfW, defaultHalfL, 0.0D);
        }

        OrientedBox bestBox = null;
        double bestScore = Double.MAX_VALUE;
        for (OrientedBox box : rig.getCurrentBoxes()) {
            if (box.region != OrientedBox.BodyRegion.FOOT
                    && !"leg_l_low".equals(box.partId)
                    && !"leg_r_low".equals(box.partId)
                    && !"foot_l".equals(box.partId)
                    && !"foot_r".equals(box.partId)) {
                continue;
            }
            double dx = box.center.x - footPos.x;
            double dz = box.center.z - footPos.z;
            double distSq = dx * dx + dz * dz;
            // 优先匹配独立脚掌 OBB（比小腿更精确反映脚尖朝向与真实鞋底宽长）
            boolean isDedicatedFoot = box.partId.startsWith("foot_");
            double score = isDedicatedFoot ? distSq * 0.72D : distSq;
            if (score < bestScore) {
                bestScore = score;
                bestBox = box;
            }
        }

        if (bestBox == null) {
            return new ResolvedSole(yawFallback, defaultHalfW, defaultHalfL, 0.0D);
        }
        double maxMatch = Math.max(3.0D, clampedScale * 0.45D);
        if (bestScore > maxMatch * maxMatch) {
            return new ResolvedSole(yawFallback, defaultHalfW, defaultHalfL, 0.0D);
        }

        // 判断左右脚（-1 = 左脚，内侧在身体右侧 -u；+1 = 右脚，内侧在身体左侧 +u）
        double footSideSign = 0.0D;
        if (bestBox.partId.startsWith("foot_l") || bestBox.partId.startsWith("leg_l")) {
            footSideSign = -1.0D;
        } else if (bestBox.partId.startsWith("foot_r") || bestBox.partId.startsWith("leg_r")) {
            footSideSign = 1.0D;
        }

        // GiantessKinematics 约定模型局部 -Z 方向为脚尖正前方
        double fwdX = -bestBox.axisZ.x;
        double fwdZ = -bestBox.axisZ.z;
        double horizLen = Math.hypot(fwdX, fwdZ);
        float yawDeg = (horizLen > 1.0E-3D)
                ? (float) (Mth.atan2(-fwdX, fwdZ) * Mth.RAD_TO_DEG)
                : yawFallback;

        double halfW = defaultHalfW;
        double halfL = defaultHalfL;
        if (bestBox.partId.startsWith("foot_") && horizLen > 1.0E-3D) {
            double fNx = fwdX / horizLen;
            double fNz = fwdZ / horizLen;
            double lNx = fNz;
            double lNz = -fNx;
            double obbHalfW = bestBox.hx * Math.abs(bestBox.axisX.x * lNx + bestBox.axisX.z * lNz)
                    + bestBox.hy * Math.abs(bestBox.axisY.x * lNx + bestBox.axisY.z * lNz)
                    + bestBox.hz * Math.abs(bestBox.axisZ.x * lNx + bestBox.axisZ.z * lNz);
            double obbHalfL = bestBox.hx * Math.abs(bestBox.axisX.x * fNx + bestBox.axisX.z * fNz)
                    + bestBox.hy * Math.abs(bestBox.axisY.x * fNx + bestBox.axisY.z * fNz)
                    + bestBox.hz * Math.abs(bestBox.axisZ.x * fNx + bestBox.axisZ.z * fNz);
            halfW = Mth.clamp(obbHalfW, Math.max(0.35D, clampedScale * 0.065D), Math.min(36.0D, clampedScale * 0.19D));
            halfL = Mth.clamp(obbHalfL, Math.max(0.65D, clampedScale * 0.135D), Math.min(68.0D, clampedScale * 0.32D));
            // 保障最小合理的鞋底长宽比，避免方块脚/短靴显得过于圆胖
            if (halfL < halfW * 1.45D) {
                halfL = Mth.clamp(halfW * 1.55D, 0.65D, 68.0D);
            }
        }
        return new ResolvedSole(yawDeg, halfW, halfL, footSideSign);
    }

    /**
     * 从巨大娘当前 OBB 骨架解析落脚脚掌的世界朝向（角度制，与 {@code entity.yBodyRot} 同约定）。
     */
    public static float resolveFootYawDeg(@Nullable GiantessDummyEntity giantess, Vec3 footPos) {
        float scale = (giantess != null) ? Math.max(1.0F, giantess.getGiantessScale()) : 1.0F;
        float fallbackYaw = (giantess != null) ? giantess.yBodyRot : 0.0F;
        return resolveSoleShape(giantess, footPos, scale, fallbackYaw).yawDeg();
    }

    /** 查询指定维度当前待执行方块操作数。 */
    public static int getPendingOpCount(ResourceKey<Level> dimension) {
        synchronized (QUEUE_LOCK) {
            DimensionQueue queue = DIMENSION_QUEUES.get(dimension);
            return (queue == null) ? 0 : queue.pending.size();
        }
    }

    /** 查询全部维度累计待执行方块操作数。 */
    public static int getTotalPendingOpCount() {
        synchronized (QUEUE_LOCK) {
            int total = 0;
            for (DimensionQueue queue : DIMENSION_QUEUES.values()) {
                total += queue.pending.size();
            }
            return total;
        }
    }

    /** 清空指定维度待执行破坏队列。 */
    public static void clearDimensionQueue(ResourceKey<Level> dimension) {
        synchronized (QUEUE_LOCK) {
            DIMENSION_QUEUES.remove(dimension);
        }
    }

    /** 清空所有维度待执行破坏队列。 */
    public static void clearAllQueues() {
        synchronized (QUEUE_LOCK) {
            DIMENSION_QUEUES.clear();
        }
    }

    /** 返回双端安全的破坏引擎状态摘要组件（供指令展示）。 */
    public static Component formatSummaryComponent() {
        DestructionLevel level = destructionLevel;
        return Component.translatable(
                "gtsandbox.command.destroy.summary",
                Component.translatable(level.getTranslationKey()),
                String.valueOf(level.getLevel()),
                Component.translatable(enableFullBodyDestruction
                        ? "gtsandbox.common.on_green"
                        : "gtsandbox.common.off_gray"),
                Component.translatable(directedStompFollowGlobal
                        ? "gtsandbox.command.destroy.directed_global_short"
                        : "gtsandbox.command.destroy.directed_force_short"),
                String.valueOf(maxBlocksPerTick),
                Component.translatable(GiantessStompFeedback.protectBuildings
                        ? "gtsandbox.common.on_green"
                        : "gtsandbox.common.off_red"),
                Component.translatable(enableDebrisEntities
                        ? "gtsandbox.common.on_red"
                        : "gtsandbox.common.off_green"),
                String.valueOf(getTotalPendingOpCount())
        );
    }

    /** 格式化当前破坏引擎状态摘要（供指令或调试面板展示）。 */
    public static String formatSummary() {
        DestructionLevel level = destructionLevel;
        return String.format(
                "破坏等级：%s(%d) | 全身破坏：%s | 定点破坏：%s | 分帧上限：%d/tick | 建筑保护：%s | 飞溅碎块：%s | 队列：%d",
                level.getDisplayName(),
                level.getLevel(),
                enableFullBodyDestruction ? "§a开§r" : "§7关§r",
                directedStompFollowGlobal ? "§b沿用全局§r" : "§c强力拆迁§r",
                maxBlocksPerTick,
                GiantessStompFeedback.protectBuildings ? "§a开§r" : "§c关§r",
                enableDebrisEntities ? "§c开§r" : "§a关§r",
                getTotalPendingOpCount()
        );
    }

    // ==================== 1. 外部入队入口 ====================

    /**
     * 巨足踩实地面瞬间调用（自动从巨大娘 OBB 骨架提取脚掌旋转朝向）。
     */
    public static void enqueueFootprintDestruction(
            ServerLevel level,
            @Nullable GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater
    ) {
        float footYawDeg = resolveFootYawDeg(giantess, footPos);
        enqueueFootprintDestruction(level, footPos, footYawDeg, scale, isJog, isStrideRun, isWater);
    }

    /**
     * 巨足踩实地面瞬间调用：规划旋转脚掌 SDF 轮廓、边缘挤出隆起、裂纹与山体削坡并压入分帧队列。
     * 本方法绝不在落地同 tick 批量调用 {@code setBlock}，确保 5x~500x 巨足均丝滑零卡顿。
     */
    public static void enqueueFootprintDestruction(
            ServerLevel level,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater
    ) {
        StompImpactPhysics.ImpactProfile profile = StompImpactPhysics.forFootstep(
                scale, isJog, isStrideRun, 0.0D, 0.0D, isWater
        );
        enqueueFootprintDestruction(level, footPos, footYawDeg, scale, isJog, isStrideRun, isWater, profile);
    }

    /**
     * 巨足踩实地面瞬间调用（附带真实动能快照 {@link StompImpactPhysics.ImpactProfile}）。
     */
    public static void enqueueFootprintDestruction(
            ServerLevel level,
            @Nullable GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater,
            StompImpactPhysics.ImpactProfile profile
    ) {
        float clampedScale = Math.max(1.0F, scale);
        float fallbackYaw = (giantess != null) ? giantess.yBodyRot : 0.0F;
        ResolvedSole sole = resolveSoleShape(giantess, footPos, clampedScale, fallbackYaw);
        StompImpactPhysics.ImpactProfile resolved = profile != null
                ? profile
                : StompImpactPhysics.forFootstep(clampedScale, isJog, isStrideRun, 0.0D, 0.0D, isWater);
        enqueueFootprintDestructionInternal(
                level, footPos, sole, clampedScale, isJog, isStrideRun, isWater,
                destructionLevel, GiantessStompFeedback.protectBuildings, false, 0, resolved
        );
    }

    /**
     * 巨足踩实地面瞬间调用（附带明确脚掌朝向与真实动能快照）。
     */
    public static void enqueueFootprintDestruction(
            ServerLevel level,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater,
            StompImpactPhysics.ImpactProfile profile
    ) {
        float clampedScale = Math.max(1.0F, scale);
        ResolvedSole sole = new ResolvedSole(
                footYawDeg,
                Mth.clamp(clampedScale * 0.115F, 0.35F, 36.0F),
                Mth.clamp(clampedScale * 0.210F, 0.65F, 68.0F),
                0.0D
        );
        StompImpactPhysics.ImpactProfile resolved = profile != null
                ? profile
                : StompImpactPhysics.forFootstep(clampedScale, isJog, isStrideRun, 0.0D, 0.0D, isWater);
        enqueueFootprintDestructionInternal(
                level, footPos, sole, clampedScale, isJog, isStrideRun, isWater,
                destructionLevel, GiantessStompFeedback.protectBuildings, false, 0, resolved
        );
    }

    /**
     * 玩家明确下令「指哪踩哪 / 连续踩扁」脚掌重踏落地瞬间调用：
     * - 当 {@link #directedStompFollowGlobal} 为 {@code true} 时，严格沿用全局破坏等级与建筑保护；
     * - 当 {@link #directedStompFollowGlobal} 为 {@code false} 时，强制启用拆迁/天崩破坏并解除建筑保护（仍受真实动能与方块硬度约束）。
     */
    public static void enqueueDirectedFootStomp(
            ServerLevel level,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean heavyCrush,
            boolean isWater
    ) {
        enqueueDirectedFootStomp(
                level, footPos, footYawDeg, scale, heavyCrush, isWater,
                StompImpactPhysics.forDirectedStomp(scale, heavyCrush, 0.0D, 0, isWater)
        );
    }

    /**
     * 玩家明确下令「指哪踩哪 / 连续踩扁」脚掌重踏落地瞬间调用（附带真实撞击速度与连踩疲劳快照）。
     */
    public static void enqueueDirectedFootStomp(
            ServerLevel level,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean heavyCrush,
            boolean isWater,
            StompImpactPhysics.ImpactProfile profile
    ) {
        enqueueDirectedFootStomp(level, null, footPos, footYawDeg, scale, heavyCrush, isWater, profile);
    }

    /**
     * 玩家明确下令「指哪踩哪 / 连续踩扁」脚掌重踏落地瞬间调用（附带实体骨架以精确适配脚型与左右脚）。
     */
    public static void enqueueDirectedFootStomp(
            ServerLevel level,
            @Nullable GiantessDummyEntity giantess,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean heavyCrush,
            boolean isWater,
            StompImpactPhysics.ImpactProfile profile
    ) {
        if (level == null || footPos == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        ResolvedSole sole = resolveSoleShape(giantess, footPos, clampedScale, footYawDeg);
        // 保留玩家明确旋转选点输入的脚掌朝向，同时沿用模型真实宽长比与左右脚标识
        ResolvedSole orientedSole = new ResolvedSole(footYawDeg, sole.halfW(), sole.halfL(), sole.footSideSign());
        StompImpactPhysics.ImpactProfile resolved = profile != null
                ? profile
                : StompImpactPhysics.forDirectedStomp(clampedScale, heavyCrush, 0.0D, 0, isWater);
        if (directedStompFollowGlobal) {
            enqueueFootprintDestructionInternal(
                    level, footPos, orientedSole, clampedScale, true, true, isWater,
                    destructionLevel, GiantessStompFeedback.protectBuildings, false, 0, resolved
            );
            return;
        }
        DestructionLevel forcedMode = (clampedScale >= 16.0F || heavyCrush)
                ? DestructionLevel.CATACLYSM
                : DestructionLevel.COLLAPSE;
        enqueueFootprintDestructionInternal(
                level, footPos, orientedSole, clampedScale, true, true, isWater,
                forcedMode, false, true, heavyCrush ? 1 : 0, resolved
        );
    }

    /**
     * 玩家明确下令「俯身手掌拍砸」命中瞬间调用：
     * 兼顾高处墙体/树冠的 3D 球形粉碎与下方地表的冲击坑塑造，遵循 {@link #directedStompFollowGlobal} 开关。
     */
    public static void enqueueDirectedPalmSlam(
            ServerLevel level,
            Vec3 palmPos,
            float radius,
            float scale,
            boolean isWater
    ) {
        enqueueDirectedPalmSlam(
                level, palmPos, radius, scale, isWater,
                StompImpactPhysics.forPalmSlam(scale, 0.0D, 0.65F, isWater)
        );
    }

    /**
     * 玩家明确下令「俯身手掌拍砸」命中瞬间调用（附带挥拍动能快照）。
     */
    public static void enqueueDirectedPalmSlam(
            ServerLevel level,
            Vec3 palmPos,
            float radius,
            float scale,
            boolean isWater,
            StompImpactPhysics.ImpactProfile profile
    ) {
        if (level == null || palmPos == null || radius <= 0.1F) {
            return;
        }
        StompImpactPhysics.ImpactProfile resolved = profile != null
                ? profile
                : StompImpactPhysics.forPalmSlam(scale, 0.0D, 0.65F, isWater);
        boolean followGlobal = directedStompFollowGlobal;
        DestructionLevel mode = followGlobal
                ? destructionLevel
                : (scale >= 18.0F ? DestructionLevel.CATACLYSM : DestructionLevel.COLLAPSE);
        boolean protect = followGlobal && GiantessStompFeedback.protectBuildings;
        boolean forceOverride = !followGlobal;
        if (mode == DestructionLevel.OFF) {
            return;
        }
        if (isWater) {
            if (mode == DestructionLevel.CATACLYSM && scale >= 12.0F) {
                spawnCataclysmPlume(level, palmPos, scale, true);
            }
            return;
        }

        // 1. 先规划以掌心为中心的 3D 球形结构砸碎（依据真实动能与方块硬度判定击碎或压裂）
        if (mode.isAtLeast(DestructionLevel.FOOTPRINT)) {
            planDirected3DSmash(level, palmPos, radius, scale, mode, protect, forceOverride, resolved);
        }

        // 2. 同步规划贴地冲击坑与放射裂纹
        enqueueLocalizedImpactInternal(level, palmPos, radius, scale, true, mode, protect, forceOverride, 0, resolved);
    }

    private static void planDirected3DSmash(
            ServerLevel level,
            Vec3 center,
            float radius,
            float scale,
            DestructionLevel mode,
            boolean protect,
            boolean forceOverride,
            StompImpactPhysics.ImpactProfile profile
    ) {
        double clampedR = Mth.clamp(radius, 1.2F, 28.0F);
        int rCeil = Mth.ceil(clampedR);
        int cx = Mth.floor(center.x);
        int cy = Mth.floor(center.y);
        int cz = Mth.floor(center.z);
        int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
        int maxWorldY = level.getMaxBuildHeight() - 1;
        double rSq = clampedR * clampedR;

        int maxOps = Math.min(1800, MAX_OPS_PER_FOOTPRINT / 2);
        long estVoxels = (2L * rCeil + 1L) * (2L * rCeil + 1L) * (2L * rCeil + 1L);
        int step = estVoxels > 28000L ? 3 : (estVoxels > 6400L ? 2 : 1);

        List<BlockOp> planned = new ArrayList<>(Math.min(maxOps, 384));
        Set<Long> seenPos = new HashSet<>(Math.min(maxOps * 2, 768));
        List<Integer> debrisCandidates = new ArrayList<>(32);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        RandomSource rng = level.random;
        long seed = computeSpatialSeed(center.x, center.z, radius * 29.0F);
        double baseEnergy = profile.effectiveEnergyDensity(mode);

        for (int dx = -rCeil; dx <= rCeil && planned.size() < maxOps; dx += step) {
            for (int dz = -rCeil; dz <= rCeil && planned.size() < maxOps; dz += step) {
                int wx = cx + dx;
                int wz = cz + dz;
                if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                    continue;
                }
                double horizSq = dx * dx + dz * dz;
                if (horizSq > rSq) {
                    continue;
                }
                for (int dy = rCeil; dy >= -Math.min(rCeil, 4) && planned.size() < maxOps; dy -= step) {
                    int wy = cy + dy;
                    if (wy < minSafeY || wy > maxWorldY) {
                        continue;
                    }
                    double distSq = horizSq + dy * dy * 1.15D;
                    if (distSq > rSq) {
                        continue;
                    }
                    cursor.set(wx, wy, wz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir() || !state.getFluidState().isEmpty()
                            || isIndestructible(level, cursor, state)) {
                        continue;
                    }
                    if (protect && (isProtectedWithContext(level, cursor, state)
                            || hasProtectedAboveDependency(level, cursor))) {
                        continue;
                    }

                    // 依据掌心径向衰减的局部动能与方块真实硬度/抗爆性判定：击碎 → 压裂 → 无损阻挡
                    double radialFalloff = 1.0D - Math.sqrt(distSq / rSq) * 0.48D;
                    double localEnergy = baseEnergy * radialFalloff;
                    StompImpactPhysics.BlockResistance res =
                            StompImpactPhysics.evaluateBlock(level, cursor, state, profile);
                    boolean softOrLeaf = isSoftCrushable(state, protect) || state.is(BlockTags.LEAVES);
                    boolean canBreak = softOrLeaf || res.canBreak(localEnergy, profile, mode);

                    if (!canBreak) {
                        // 动能不足以击碎时，检查是否达到压裂门槛（如石砖震裂、石头碎为圆石）
                        if (res.canCrack(localEnergy, profile, mode)) {
                            BlockState cracked = StompImpactPhysics.chooseCrackedState(level, cursor, state, rng);
                            if (cracked != null && !cracked.equals(state)) {
                                tryAddOp(planned, seenPos, new BlockOp(
                                        cursor.immutable(), cracked, OpType.REPLACE,
                                        tieDist(distSq, wy), (rng.nextInt(4) == 0), false, null, null
                                ), maxOps);
                            }
                        }
                        continue;
                    }

                    BlockPos imm = cursor.immutable();
                    boolean worthy = isDebrisWorthy(state);
                    int idx = planned.size();
                    if (tryAddOp(planned, seenPos, new BlockOp(
                            imm, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                            tieDist(distSq, wy), (rng.nextInt(3) == 0),
                            false, worthy ? state : null, null
                    ), maxOps)) {
                        if (worthy) {
                            debrisCandidates.add(idx);
                        }
                    }
                }
            }
        }

        if (planned.isEmpty()) {
            return;
        }
        assignControlledDebris(planned, debrisCandidates, center, scale, mode, seed);
        if (forceOverride) {
            markForceOverride(planned, mode);
        }
        planned.sort(Comparator.comparingDouble(BlockOp::distFromCenterSq));
        pushOpsToQueue(level, planned);
    }

    private static void markForceOverride(List<BlockOp> planned, DestructionLevel forcedMode) {
        for (int i = 0; i < planned.size(); i++) {
            planned.set(i, planned.get(i).withForceOverride(forcedMode));
        }
    }

    private static void enqueueFootprintDestructionInternal(
            ServerLevel level,
            Vec3 footPos,
            ResolvedSole sole,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater,
            DestructionLevel mode,
            boolean protect,
            boolean forceOverride,
            int extraDepthBoost,
            StompImpactPhysics.ImpactProfile profile
    ) {
        if (level == null || footPos == null || mode == DestructionLevel.OFF) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);

        // 水体踩踏不挖穿水底/制造空气方洞，仅在超大体型天崩地裂档释放高空水雾柱
        if (isWater) {
            if (mode == DestructionLevel.CATACLYSM && clampedScale >= 25.0F) {
                spawnCataclysmPlume(level, footPos, clampedScale, true);
            }
            return;
        }

        // 1. 构建脚掌局部坐标系 (u, v)，并贴合模型实际脚底宽长与左右脚标识
        float footYawDeg = sole.yawDeg();
        float yawRad = footYawDeg * Mth.DEG_TO_RAD;
        double fwdX = -Mth.sin(yawRad);
        double fwdZ = Mth.cos(yawRad);
        double leftX = Mth.cos(yawRad);
        double leftZ = Mth.sin(yawRad);

        double halfW = sole.halfW();
        double halfL = sole.halfL();
        double rimWidth = mode.isAtLeast(DestructionLevel.FOOTPRINT)
                ? Mth.clamp(halfW * 0.22D, 0.85D, 4.5D)
                : 0.20D;
        SoleFrame frame = new SoleFrame(
                footPos.x, footPos.y, footPos.z,
                leftX, leftZ, fwdX, fwdZ,
                halfW, halfL, rimWidth, sole.footSideSign()
        );

        int rawMaxDepth = Math.min(10, StompImpactPhysics.computeMaxCarveDepth(profile, mode) + extraDepthBoost);
        int fissureBudget = (mode == DestructionLevel.CATACLYSM && clampedScale >= 12.0F)
                ? CATACLYSM_FISSURE_BUDGET
                : 0;
        int mainBudget = MAX_OPS_PER_FOOTPRINT - fissureBudget;

        int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
        int maxWorldY = level.getMaxBuildHeight() - 1;
        long seed = computeSpatialSeed(footPos.x, footPos.z, footYawDeg);

        // 2. 计算旋转矩形的世界轴对齐扫描包围盒
        double extW = halfW + rimWidth + 0.8D;
        double extL = halfL + rimWidth + 0.8D;
        double worldExtX = Math.abs(leftX) * extW + Math.abs(fwdX) * extL;
        double worldExtZ = Math.abs(leftZ) * extW + Math.abs(fwdZ) * extL;
        int minX = Mth.floor(footPos.x - worldExtX);
        int maxX = Mth.ceil(footPos.x + worldExtX);
        int minZ = Mth.floor(footPos.z - worldExtZ);
        int maxZ = Mth.ceil(footPos.z + worldExtZ);

        // 3. 大尺度脚印保完整无点阵：绝不使用 Bayer 丢格制造华夫饼孔，而是按面积自动收敛每列深度
        double estimatedSoleCols = Math.PI * halfW * halfL * 0.72D;
        boolean giantTerracedMode = (clampedScale > 96.0F || estimatedSoleCols > 2200.0D);
        int maxDepth = rawMaxDepth;
        if (estimatedSoleCols > 7500.0D) {
            maxDepth = Math.min(maxDepth, 1);
        } else if (estimatedSoleCols > 4200.0D) {
            maxDepth = Math.min(maxDepth, 2);
        } else if (giantTerracedMode) {
            maxDepth = Math.min(maxDepth, 3);
        }

        List<BlockOp> planned = new ArrayList<>(Math.min(MAX_OPS_PER_FOOTPRINT, 1024));
        Set<Long> seenPos = new HashSet<>(Math.min(MAX_OPS_PER_FOOTPRINT * 2, 2048));
        List<Integer> debrisCandidates = new ArrayList<>(48);
        PlanningCounters counters = new PlanningCounters();

        int footFloorY = Mth.floor(footPos.y);
        int scanUp = computeScanUpHeight(mode, clampedScale);
        int scanDown = computeScanDownDepth(mode, maxDepth);

        // 4. 遍历扫描包围盒，对 SDF 命中的每一列 100% 连续压出完整脚型轮廓与凹坑
        for (int wx = minX; wx <= maxX; wx++) {
            if (planned.size() >= mainBudget) {
                break;
            }
            for (int wz = minZ; wz <= maxZ; wz++) {
                if (planned.size() >= mainBudget) {
                    break;
                }
                double cx = wx + 0.5D;
                double cz = wz + 0.5D;
                double u = frame.projectU(cx, cz);
                double v = frame.projectV(cx, cz);
                double sdf = computeFootprintSdf(u, v, halfW, halfL, frame.footSideSign());
                if (sdf > rimWidth) {
                    continue;
                }

                if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                    continue;
                }

                double distSq = (cx - footPos.x) * (cx - footPos.x) + (cz - footPos.z) * (cz - footPos.z);
                double vNorm = v / Math.max(0.5D, halfL);
                planColumn(
                        level, wx, wz, footFloorY, scanUp, scanDown, minSafeY, maxWorldY,
                        sdf, rimWidth, halfW, vNorm, maxDepth, clampedScale, isStrideRun, mode, protect,
                        giantTerracedMode, distSq, seed, mainBudget, profile,
                        planned, seenPos, debrisCandidates, counters
                );
            }
        }

        // 5. 天崩地裂档：沿脚缘放射状撕裂地震裂纹沟壑并释放远距尘烟柱
        if (fissureBudget > 0 && planned.size() < MAX_OPS_PER_FOOTPRINT) {
            planCataclysmFissures(
                    level, frame, footFloorY, minSafeY, maxWorldY, clampedScale,
                    protect, seed, MAX_OPS_PER_FOOTPRINT, profile, planned, seenPos, debrisCandidates
            );
            spawnCataclysmPlume(level, footPos, clampedScale, false);
        }

        // 5.5 冲击波外环震碎脆弱玻璃/冰面（低开销采样，关闭建筑保护或非保护冰面时生效）
        if (mode.isAtLeast(DestructionLevel.FOOTPRINT) && clampedScale >= 6.0F) {
            planShockwaveFragileShatter(
                    level, footPos, Math.max(halfW, halfL) + rimWidth, clampedScale,
                    protect, seed, MAX_OPS_PER_FOOTPRINT, planned, seenPos
            );
        }

        if (planned.isEmpty()) {
            return;
        }

        // 6. 选取少量受控飞溅碎块并按脚心距离由近到远排序（形成地震波浪扩散效果）
        assignControlledDebris(planned, debrisCandidates, footPos, clampedScale, mode, seed);
        if (forceOverride) {
            markForceOverride(planned, mode);
        }
        planned.sort(Comparator.comparingDouble(BlockOp::distFromCenterSq));
        pushOpsToQueue(level, planned);
    }

    /**
     * 局部强力冲击破坏入口（供手掌拍地、摔倒砸地、躯干坠撞等事件复用）。
     *
     * @param level  服务端维度
     * @param center 冲击中心世界坐标
     * @param radius 影响半径（格）
     * @param scale  巨大娘当前体型倍率
     * @param heavy  是否为重型猛击（倒地/拍击等）
     */
    public static void enqueueLocalizedImpact(
            ServerLevel level,
            Vec3 center,
            float radius,
            float scale,
            boolean heavy
    ) {
        StompImpactPhysics.ImpactProfile profile = heavy
                ? StompImpactPhysics.forHeavyLanding(scale, Math.max(4.0F, scale * 0.55F), 0.0D, false)
                : StompImpactPhysics.forFootstep(scale, false, false, 0.0D, 0.0D, false);
        enqueueLocalizedImpact(level, center, radius, scale, heavy, profile);
    }

    /**
     * 局部强力冲击破坏入口（附带真实动能快照 {@link StompImpactPhysics.ImpactProfile}）。
     */
    public static void enqueueLocalizedImpact(
            ServerLevel level,
            Vec3 center,
            float radius,
            float scale,
            boolean heavy,
            StompImpactPhysics.ImpactProfile profile
    ) {
        StompImpactPhysics.ImpactProfile resolved = profile != null
                ? profile
                : StompImpactPhysics.forHeavyLanding(scale, heavy ? Math.max(4.0F, scale * 0.55F) : 2.0F, 0.0D, false);
        enqueueLocalizedImpactInternal(
                level, center, radius, scale, heavy,
                destructionLevel, GiantessStompFeedback.protectBuildings, false, 0, resolved
        );
    }

    private static void enqueueLocalizedImpactInternal(
            ServerLevel level,
            Vec3 center,
            float radius,
            float scale,
            boolean heavy,
            DestructionLevel mode,
            boolean protect,
            boolean forceOverride,
            int extraDepthBoost,
            StompImpactPhysics.ImpactProfile profile
    ) {
        if (level == null || center == null || radius <= 0.1F || mode == DestructionLevel.OFF) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        double clampedRadius = Mth.clamp(radius, 0.5F, 52.0F);
        double rimWidth = mode.isAtLeast(DestructionLevel.FOOTPRINT)
                ? Mth.clamp(clampedRadius * 0.28D, 0.90D, 5.5D)
                : 0.20D;

        int maxDepth = Math.min(12, StompImpactPhysics.computeMaxCarveDepth(profile, mode) + extraDepthBoost);

        int fissureBudget = (mode == DestructionLevel.CATACLYSM && heavy && clampedScale >= 14.0F)
                ? Math.min(480, CATACLYSM_FISSURE_BUDGET)
                : 0;
        int mainBudget = MAX_OPS_PER_FOOTPRINT - fissureBudget;
        int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
        int maxWorldY = level.getMaxBuildHeight() - 1;
        long seed = computeSpatialSeed(center.x, center.z, radius * 17.0F);

        double totalR = clampedRadius + rimWidth + 0.8D;
        int minX = Mth.floor(center.x - totalR);
        int maxX = Mth.ceil(center.x + totalR);
        int minZ = Mth.floor(center.z - totalR);
        int maxZ = Mth.ceil(center.z + totalR);

        double estArea = Math.PI * totalR * totalR;
        boolean terraced = (clampedRadius > 24.0D || estArea > 2600.0D);
        if (estArea > 7500.0D) {
            maxDepth = Math.min(maxDepth, 1);
        } else if (estArea > 4200.0D) {
            maxDepth = Math.min(maxDepth, 2);
        } else if (terraced) {
            maxDepth = Math.min(maxDepth, 3);
        }

        List<BlockOp> planned = new ArrayList<>(Math.min(MAX_OPS_PER_FOOTPRINT, 768));
        Set<Long> seenPos = new HashSet<>(Math.min(MAX_OPS_PER_FOOTPRINT * 2, 1536));
        List<Integer> debrisCandidates = new ArrayList<>(32);
        PlanningCounters counters = new PlanningCounters();

        int centerFloorY = Mth.floor(center.y);
        int scanUp = computeScanUpHeight(mode, clampedScale);
        int scanDown = computeScanDownDepth(mode, maxDepth);

        for (int wx = minX; wx <= maxX; wx++) {
            if (planned.size() >= mainBudget) {
                break;
            }
            for (int wz = minZ; wz <= maxZ; wz++) {
                if (planned.size() >= mainBudget) {
                    break;
                }
                double dx = (wx + 0.5D) - center.x;
                double dz = (wz + 0.5D) - center.z;
                double dist = Math.hypot(dx, dz);
                // 注入轻度低频噪声扰动，避免冲击坑像人工圆规切出
                double organicJitter = (coherentNoise(wx * 0.35D, wz * 0.35D, seed) - 0.5D)
                        * Math.min(2.6D, clampedRadius * 0.16D);
                double sdf = (dist + organicJitter) - clampedRadius;
                if (sdf > rimWidth) {
                    continue;
                }
                if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                    continue;
                }

                planColumn(
                        level, wx, wz, centerFloorY, scanUp, scanDown, minSafeY, maxWorldY,
                        sdf, rimWidth, clampedRadius, Double.NaN, maxDepth, clampedScale, heavy, mode, protect,
                        terraced, dx * dx + dz * dz, seed, mainBudget, profile,
                        planned, seenPos, debrisCandidates, counters
                );
            }
        }

        if (fissureBudget > 0 && planned.size() < MAX_OPS_PER_FOOTPRINT) {
            SoleFrame radialFrame = new SoleFrame(
                    center.x, center.y, center.z,
                    1.0D, 0.0D, 0.0D, 1.0D,
                    clampedRadius, clampedRadius, rimWidth, 0.0D
            );
            planCataclysmFissures(
                    level, radialFrame, centerFloorY, minSafeY, maxWorldY, clampedScale,
                    protect, seed, MAX_OPS_PER_FOOTPRINT, profile, planned, seenPos, debrisCandidates
            );
        }

        if (mode == DestructionLevel.CATACLYSM && (heavy || clampedScale >= 18.0F)) {
            spawnCataclysmPlume(level, center, clampedScale, false);
        }

        if (mode.isAtLeast(DestructionLevel.FOOTPRINT) && clampedScale >= 6.0F) {
            planShockwaveFragileShatter(
                    level, center, clampedRadius + rimWidth, clampedScale,
                    protect, seed, MAX_OPS_PER_FOOTPRINT, planned, seenPos
            );
        }

        if (planned.isEmpty()) {
            return;
        }

        assignControlledDebris(planned, debrisCandidates, center, clampedScale, mode, seed);
        if (forceOverride) {
            markForceOverride(planned, mode);
        }
        planned.sort(Comparator.comparingDouble(BlockOp::distFromCenterSq));
        pushOpsToQueue(level, planned);
    }

    /**
     * 全身 3D 旋转 OBB 连续体积扫掠破坏（行走穿林、挥臂扫树、冲刺撞坡、关保护时躯干撞墙等）：
     * <ul>
     *   <li>仅扫描相对上一 tick 存在实际位移或旋转的 OBB 部件，静止时近似零开销；</li>
     *   <li>严守脚底支撑安全平面（绝不掏空自己脚下的地基）与攀爬岩壁保护（攀爬中不挖承重岩壁）；</li>
     *   <li>严格按当前 {@link DestructionLevel} 与 {@code protectBuildings} 分级生效，复用分帧队列零卡顿。</li>
     * </ul>
     */
    public static void enqueueFullBodyObbSweep(
            ServerLevel level,
            GiantessDummyEntity giantess,
            boolean forceActive
    ) {
        DestructionLevel mode = destructionLevel;
        if (level == null || giantess == null || !enableFullBodyDestruction || mode == DestructionLevel.OFF) {
            return;
        }
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return;
        }

        List<OrientedBox> boxes = rig.getCurrentBoxes();
        if (boxes.isEmpty()) {
            return;
        }

        float scale = Math.max(1.0F, giantess.getGiantessScale());
        int posture = giantess.getPosture();
        boolean standing = (posture == GiantessDummyEntity.POSTURE_STANDING);
        boolean climbing = (giantess.getClimbState() != GiantessDummyEntity.CLIMB_NONE);
        boolean protect = GiantessStompFeedback.protectBuildings;
        int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
        int maxWorldY = level.getMaxBuildHeight() - 1;
        // 站立时严格从脚底上方开始扫掠（脚底交由脚印引擎精细塑造），非站立姿态保留底板承托防越陷越深
        int supportFloorY = standing
                ? Mth.floor(giantess.getY() + 0.55D)
                : Mth.floor(giantess.getY());

        List<BlockOp> planned = new ArrayList<>(Math.min(MAX_OPS_PER_BODY_SWEEP, 256));
        Set<Long> seenPos = new HashSet<>(Math.min(MAX_OPS_PER_BODY_SWEEP * 2, 512));
        List<Integer> debrisCandidates = new ArrayList<>(24);
        List<Vec3> debrisDirections = new ArrayList<>(24);
        PlanningCounters counters = new PlanningCounters();

        Vec3 entityCenter = giantess.position().add(0.0D, scale * 0.9D, 0.0D);
        double bodySpeed = giantess.getDeltaMovement().horizontalDistance();
        boolean entityMoving = bodySpeed >= 0.02D;
        boolean highMomentum = bodySpeed >= Math.max(0.18D, scale * 0.015D);
        int[] remainingProbeBudget = {MAX_TOTAL_SWEEP_PROBES};

        for (OrientedBox box : boxes) {
            if (planned.size() >= MAX_OPS_PER_BODY_SWEEP || remainingProbeBudget[0] <= 0) {
                break;
            }
            // 仅处理实体正在移动或该部件发生实际位移/旋转的 OBB（完全静止时近似零开销）
            OrientedBox prevBox = rig.findPrevBox(box.partId);
            double motion = computeBoxMotionMetric(box, prevBox);
            if (!forceActive && !entityMoving && motion < 0.025D) {
                continue;
            }

            Vec3 sweepDir = resolveBoxSweepDirection(box, prevBox, entityCenter);
            int boxFloorY = (standing && box.region == OrientedBox.BodyRegion.FOOT)
                    ? supportFloorY + 1
                    : supportFloorY;
            planSingleObbSweep(
                    level, box, scale, mode, protect, climbing, standing, highMomentum, motion,
                    boxFloorY, minSafeY, maxWorldY, entityCenter, sweepDir, remainingProbeBudget,
                    planned, seenPos, debrisCandidates, debrisDirections, counters
            );
        }

        if (planned.isEmpty()) {
            return;
        }

        assignDirectionalDebris(planned, debrisCandidates, debrisDirections, scale, mode, giantess.tickCount);
        planned.sort(Comparator.comparingDouble(BlockOp::distFromCenterSq));
        pushOpsToQueue(level, planned);
    }

    /**
     * 生活姿态（坐下 / 单膝俯身 / 趴下休息 / 猫咪蜷缩睡觉）稳定落座瞬间调用：
     * 基于当前贴地 OBB 投影压出贴合身体形态的真实地表压痕与草花压碎，同时保护悬崖边坐姿不被挖塌。
     */
    public static void enqueuePostureSettleDestruction(
            ServerLevel level,
            GiantessDummyEntity giantess,
            int posture,
            boolean cliffEdgeSitting
    ) {
        DestructionLevel mode = destructionLevel;
        if (level == null || giantess == null || !enableFullBodyDestruction || mode == DestructionLevel.OFF) {
            return;
        }
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return;
        }

        float scale = Math.max(1.0F, giantess.getGiantessScale());
        double entityY = giantess.getY();
        if (giantess.isInWater() && scale >= 20.0F) {
            if (mode == DestructionLevel.CATACLYSM) {
                spawnCataclysmPlume(level, giantess.position(), scale * 0.7F, true);
            }
            return;
        }

        // 筛选当前所有贴近地表的 OBB（臀部/躯干/支撑手臂/跪膝/贴地双腿）
        double groundContactCeiling = entityY + Math.max(2.0D, scale * 0.28D);
        float yawRad = giantess.yBodyRot * Mth.DEG_TO_RAD;
        double bodyFwdX = -Mth.sin(yawRad);
        double bodyFwdZ = Mth.cos(yawRad);

        List<OrientedBox> groundBoxes = new ArrayList<>();
        for (OrientedBox box : rig.getCurrentBoxes()) {
            if (box.broadPhase.minY > groundContactCeiling) {
                continue;
            }
            // 悬崖边坐姿时跳过向前悬空垂下的腿/脚 OBB，避免挖塌崖沿或对虚空做无效扫描
            if (cliffEdgeSitting && (box.region == OrientedBox.BodyRegion.LEG
                    || box.region == OrientedBox.BodyRegion.FOOT)) {
                double relFwd = (box.center.x - giantess.getX()) * bodyFwdX
                        + (box.center.z - giantess.getZ()) * bodyFwdZ;
                if (relFwd > Math.max(0.8D, scale * 0.10D)) {
                    continue;
                }
            }
            groundBoxes.add(box);
        }
        if (groundBoxes.isEmpty()) {
            return;
        }

        // 汇总贴地部件水平扫描范围
        double minBoxX = Double.POSITIVE_INFINITY;
        double maxBoxX = Double.NEGATIVE_INFINITY;
        double minBoxZ = Double.POSITIVE_INFINITY;
        double maxBoxZ = Double.NEGATIVE_INFINITY;
        for (OrientedBox box : groundBoxes) {
            minBoxX = Math.min(minBoxX, box.broadPhase.minX);
            maxBoxX = Math.max(maxBoxX, box.broadPhase.maxX);
            minBoxZ = Math.min(minBoxZ, box.broadPhase.minZ);
            maxBoxZ = Math.max(maxBoxZ, box.broadPhase.maxZ);
        }

        double rimWidth = mode.isAtLeast(DestructionLevel.FOOTPRINT)
                ? Mth.clamp(scale * 0.05D, 0.85D, 3.8D)
                : 0.20D;
        int minX = Mth.floor(minBoxX - rimWidth);
        int maxX = Mth.ceil(maxBoxX + rimWidth);
        int minZ = Mth.floor(minBoxZ - rimWidth);
        int maxZ = Mth.ceil(maxBoxZ + rimWidth);

        // 姿态落座基于静态受压动能模型（悬崖边与趴卧/蜷睡更克制），只压实松软地表而不伤硬岩
        boolean isWater = giantess.isInWater();
        StompImpactPhysics.ImpactProfile settleProfile = StompImpactPhysics.forPostureSettle(
                scale, cliffEdgeSitting, isWater
        );
        int rawDepth = StompImpactPhysics.computeMaxCarveDepth(settleProfile, mode);
        int maxDepth = cliffEdgeSitting
                ? Math.min(1, rawDepth)
                : Mth.clamp(rawDepth, 0, 4);
        if (posture == GiantessDummyEntity.POSTURE_LYING || posture == GiantessDummyEntity.POSTURE_CURL_SLEEP) {
            maxDepth = Math.min(maxDepth, 3);
        }

        boolean protect = GiantessStompFeedback.protectBuildings;
        int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
        int maxWorldY = level.getMaxBuildHeight() - 1;
        int baseFloorY = Mth.floor(entityY);
        int scanUp = Math.min(8, computeScanUpHeight(mode, scale));
        int scanDown = computeScanDownDepth(mode, maxDepth);
        long seed = computeSpatialSeed(giantess.getX(), giantess.getZ(), giantess.yBodyRot + posture * 37.0F);

        double estArea = (maxX - minX + 1.0D) * (maxZ - minZ + 1.0D);
        int colStep = Math.max(1, Mth.ceil(Math.sqrt(estArea / MAX_POSTURE_COLUMN_PROBES)));
        boolean terraced = (scale > 90.0F || estArea > MAX_OPS_PER_POSTURE_SETTLE);

        List<BlockOp> planned = new ArrayList<>(Math.min(MAX_OPS_PER_POSTURE_SETTLE, 384));
        Set<Long> seenPos = new HashSet<>(Math.min(MAX_OPS_PER_POSTURE_SETTLE * 2, 768));
        List<Integer> debrisCandidates = new ArrayList<>(24);
        PlanningCounters counters = new PlanningCounters();

        double effectiveHalfW = Mth.clamp(scale * 0.18D, 0.9D, 18.0D);
        for (int wx = minX; wx <= maxX; wx += colStep) {
            if (planned.size() >= MAX_OPS_PER_POSTURE_SETTLE) {
                break;
            }
            for (int wz = minZ; wz <= maxZ; wz += colStep) {
                if (planned.size() >= MAX_OPS_PER_POSTURE_SETTLE) {
                    break;
                }
                double cx = wx + 0.5D;
                double cz = wz + 0.5D;
                double sdf = computeMinBoxesHorizontalSdf(groundBoxes, cx, entityY + 0.45D, cz);
                if (sdf > rimWidth) {
                    continue;
                }
                if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                    continue;
                }

                double distSq = (cx - giantess.getX()) * (cx - giantess.getX())
                        + (cz - giantess.getZ()) * (cz - giantess.getZ());
                planColumn(
                        level, wx, wz, baseFloorY, scanUp, scanDown, minSafeY, maxWorldY,
                        sdf, rimWidth, effectiveHalfW, Double.NaN, maxDepth, scale, false, mode, protect,
                        terraced, distSq, seed, MAX_OPS_PER_POSTURE_SETTLE, settleProfile,
                        planned, seenPos, debrisCandidates, counters
                );
            }
        }

        if (planned.isEmpty()) {
            return;
        }

        assignControlledDebris(planned, debrisCandidates, giantess.position(), scale * 0.75F, mode, seed);
        planned.sort(Comparator.comparingDouble(BlockOp::distFromCenterSq));
        pushOpsToQueue(level, planned);
    }

    /**
     * 攀爬手掌扣住岩壁瞬间调用：清理手边藤蔓/雪层/树叶，并在 COLLAPSE+ 档位剥落少量表层碎石
     * （严格保护手掌正下方抓握承托块，确保攀爬抓点永不悬空失效）。
     */
    public static void enqueueClimbGripDestruction(ServerLevel level, Vec3 handPos, float scale) {
        DestructionLevel mode = destructionLevel;
        if (level == null || handPos == null || !enableFullBodyDestruction || mode == DestructionLevel.OFF) {
            return;
        }

        float clampedScale = Math.max(1.0F, scale);
        double radius = Mth.clamp(clampedScale * 0.08D, 0.85D, 3.6D);
        int rCeil = Mth.ceil(radius);
        int cx = Mth.floor(handPos.x);
        int cy = Mth.floor(handPos.y);
        int cz = Mth.floor(handPos.z);

        boolean protect = GiantessStompFeedback.protectBuildings;
        int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
        int maxWorldY = level.getMaxBuildHeight() - 1;
        RandomSource rng = level.random;

        List<BlockOp> planned = new ArrayList<>(MAX_OPS_PER_CLIMB_GRIP);
        Set<Long> seenPos = new HashSet<>(MAX_OPS_PER_CLIMB_GRIP * 2);
        List<Integer> debrisCandidates = new ArrayList<>(12);
        int rockChips = 0;
        int maxRockChips = (mode == DestructionLevel.CATACLYSM) ? 5 : 3;

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        StompImpactPhysics.ImpactProfile gripProfile = StompImpactPhysics.forClimbGrip(clampedScale);
        double gripEnergy = gripProfile.effectiveEnergyDensity(mode);
        double radiusSq = radius * radius;
        for (int dx = -rCeil; dx <= rCeil && planned.size() < MAX_OPS_PER_CLIMB_GRIP; dx++) {
            for (int dy = -1; dy <= rCeil && planned.size() < MAX_OPS_PER_CLIMB_GRIP; dy++) {
                int wy = cy + dy;
                if (wy < minSafeY || wy > maxWorldY) {
                    continue;
                }
                for (int dz = -rCeil; dz <= rCeil && planned.size() < MAX_OPS_PER_CLIMB_GRIP; dz++) {
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq > radiusSq) {
                        continue;
                    }
                    int wx = cx + dx;
                    int wz = cz + dz;
                    if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                        continue;
                    }
                    cursor.set(wx, wy, wz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir() || !state.getFluidState().isEmpty()
                            || isIndestructible(level, cursor, state)) {
                        continue;
                    }
                    if (protect && isProtectedWithContext(level, cursor, state)) {
                        continue;
                    }

                    // 1. SOFT+：清除手边藤蔓/积雪/野草/脆弱玻璃
                    if (isSoftCrushable(state, protect)) {
                        enqueueSoftCrush(level, cursor, state, false, protect, distSq,
                                MAX_OPS_PER_CLIMB_GRIP, seenPos, planned);
                        continue;
                    }

                    // 2. FOOTPRINT+：清除手边遮挡天然树叶
                    if (mode.isAtLeast(DestructionLevel.FOOTPRINT) && state.is(BlockTags.LEAVES)) {
                        boolean persistent = state.hasProperty(LeavesBlock.PERSISTENT)
                                && state.getValue(LeavesBlock.PERSISTENT);
                        if (!protect || !persistent) {
                            tryAddOp(planned, seenPos, new BlockOp(
                                    cursor.immutable(), Blocks.AIR.defaultBlockState(), OpType.BREAK,
                                    tieDist(distSq, wy), false, false, null, null
                            ), MAX_OPS_PER_CLIMB_GRIP);
                        }
                        continue;
                    }

                    // 3. COLLAPSE+：在手掌上方/外侧少量剥落表层脆岩/土块（受动能与硬度约束，绝不挖掉 dy <= 0 的抓握承托块！）
                    if (mode.isAtLeast(DestructionLevel.COLLAPSE) && dy >= 1 && rockChips < maxRockChips
                            && (isMalleableTerrain(state) || isNaturalRock(state))
                            && rng.nextFloat() < 0.32F) {
                        StompImpactPhysics.BlockResistance gripRes =
                                StompImpactPhysics.evaluateBlock(level, cursor, state, gripProfile);
                        if (!gripRes.canBreak(gripEnergy, gripProfile, mode)) {
                            continue;
                        }
                        BlockPos imm = cursor.immutable();
                        if (protect && hasProtectedAboveDependency(level, imm)) {
                            continue;
                        }
                        boolean worthy = isDebrisWorthy(state);
                        int idx = planned.size();
                        if (tryAddOp(planned, seenPos, new BlockOp(
                                imm, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                                tieDist(distSq, wy), true, false, worthy ? state : null, null
                        ), MAX_OPS_PER_CLIMB_GRIP)) {
                            rockChips++;
                            if (worthy) {
                                debrisCandidates.add(idx);
                            }
                        }
                    }
                }
            }
        }

        if (planned.isEmpty()) {
            return;
        }

        assignControlledDebris(planned, debrisCandidates, handPos, Math.min(clampedScale, 30.0F), mode,
                computeSpatialSeed(handPos.x, handPos.z, clampedScale));
        planned.sort(Comparator.comparingDouble(BlockOp::distFromCenterSq));
        pushOpsToQueue(level, planned);
    }

    // ==================== 1.5 全身 OBB 扫掠与贴地投影辅助方法 ====================

    private static double computeBoxMotionMetric(OrientedBox curr, @Nullable OrientedBox prev) {
        if (prev == null) {
            return 0.25D;
        }
        double centerDelta = curr.center.distanceTo(prev.center);
        double rotDelta = Math.max(0.0D, 1.0D - curr.axisY.dot(prev.axisY))
                + Math.max(0.0D, 1.0D - curr.axisZ.dot(prev.axisZ));
        double maxHalf = Math.max(curr.hx, Math.max(curr.hy, curr.hz));
        return centerDelta + rotDelta * maxHalf * 1.5D;
    }

    private static Vec3 resolveBoxSweepDirection(OrientedBox curr, @Nullable OrientedBox prev, Vec3 entityCenter) {
        if (prev != null) {
            Vec3 vel = curr.center.subtract(prev.center);
            if (vel.lengthSqr() > 1.0E-4D) {
                return vel.normalize();
            }
        }
        Vec3 outward = new Vec3(curr.center.x - entityCenter.x, 0.25D, curr.center.z - entityCenter.z);
        return outward.lengthSqr() > 1.0E-4D ? outward.normalize() : new Vec3(0.0D, 0.5D, 1.0D);
    }

    private static void planSingleObbSweep(
            ServerLevel level,
            OrientedBox box,
            float scale,
            DestructionLevel mode,
            boolean protect,
            boolean climbing,
            boolean standing,
            boolean highMomentum,
            double boxSpeed,
            int floorGuardY,
            int minSafeY,
            int maxWorldY,
            Vec3 entityCenter,
            Vec3 sweepDir,
            int[] remainingProbeBudget,
            List<BlockOp> planned,
            Set<Long> seenPos,
            List<Integer> debrisCandidates,
            List<Vec3> debrisDirections,
            PlanningCounters counters
    ) {
        AABB bp = box.broadPhase;
        int minX = Mth.floor(bp.minX);
        int maxX = Mth.ceil(bp.maxX);
        int minY = Math.max(Math.max(minSafeY, floorGuardY), Mth.floor(bp.minY));
        int maxY = Math.min(maxWorldY, Mth.ceil(bp.maxY));
        int minZ = Mth.floor(bp.minZ);
        int maxZ = Mth.ceil(bp.maxZ);
        if (minY > maxY || minX > maxX || minZ > maxZ) {
            return;
        }

        // 按 OBB 体素量自适应计算 3D 采样步长（无固定 4 格封顶），并配硬探测预算，确保 500x + 35 块烘焙 OBB 仍为 O(1)
        long spanX = (maxX - minX) + 1L;
        long spanY = (maxY - minY) + 1L;
        long spanZ = (maxZ - minZ) + 1L;
        long estVoxels = spanX * spanY * spanZ;
        int step = estVoxels <= MAX_SWEEP_PROBES_PER_BOX
                ? 1
                : Math.max(2, Mth.ceil(Math.cbrt(estVoxels / (double) MAX_SWEEP_PROBES_PER_BOX)));

        // 以 3-tick 采样周期轮换 3D 相位，避免与 3-tick 调用间隔共振导致漏扫固定网格
        long sampleCycle = level.getGameTime() / 3L;
        int phaseX = (int) Math.floorMod(sampleCycle, step);
        int phaseZ = (int) Math.floorMod(sampleCycle / step, step);
        int phaseY = (int) Math.floorMod(sampleCycle / ((long) step * step), step);
        // 按 OBB 局部区域质量与实际帧间位移线速度计算该肢体本次扫掠动能
        StompImpactPhysics.ImpactProfile boxProfile = StompImpactPhysics.forBodySweepBox(
                scale, box.region, Math.max(0.05D, boxSpeed), highMomentum
        );
        double boxEnergy = boxProfile.effectiveEnergyDensity(mode);
        RandomSource rng = level.random;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int wx = minX + phaseX; wx <= maxX; wx += step) {
            if (planned.size() >= MAX_OPS_PER_BODY_SWEEP || remainingProbeBudget[0] <= 0) {
                return;
            }
            for (int wz = minZ + phaseZ; wz <= maxZ; wz += step) {
                if (planned.size() >= MAX_OPS_PER_BODY_SWEEP || remainingProbeBudget[0] <= 0) {
                    return;
                }
                if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                    continue;
                }
                for (int wy = maxY - phaseY; wy >= minY; wy -= step) {
                    if (planned.size() >= MAX_OPS_PER_BODY_SWEEP || remainingProbeBudget[0] <= 0) {
                        return;
                    }
                    remainingProbeBudget[0]--;
                    // 精确 3D 旋转 OBB 局部坐标包含检测
                    Vec3 local = box.worldToLocal(new Vec3(wx + 0.5D, wy + 0.5D, wz + 0.5D));
                    if (Math.abs(local.x) > box.hx + 0.22D
                            || Math.abs(local.y) > box.hy + 0.22D
                            || Math.abs(local.z) > box.hz + 0.22D) {
                        continue;
                    }

                    cursor.set(wx, wy, wz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir() || !state.getFluidState().isEmpty()
                            || isIndestructible(level, cursor, state)) {
                        continue;
                    }
                    if (protect && isProtectedWithContext(level, cursor, state)) {
                        continue;
                    }

                    double distSq = (wx + 0.5D - entityCenter.x) * (wx + 0.5D - entityCenter.x)
                            + (wz + 0.5D - entityCenter.z) * (wz + 0.5D - entityCenter.z);

                    // 1. SOFT+：全身压碎草花、积雪、藤蔓、浆果丛（及关闭保护时的脆弱玻璃）
                    if (isSoftCrushable(state, protect)) {
                        enqueueSoftCrush(level, cursor, state, highMomentum, protect, distSq,
                                MAX_OPS_PER_BODY_SWEEP, seenPos, planned);
                        continue;
                    }

                    if (mode == DestructionLevel.SOFT) {
                        continue;
                    }

                    // 2. FOOTPRINT+：全身拨开天然树冠树叶（不再胸口/脑袋顶着树叶穿模）
                    if (state.is(BlockTags.LEAVES)) {
                        boolean persistent = state.hasProperty(LeavesBlock.PERSISTENT)
                                && state.getValue(LeavesBlock.PERSISTENT);
                        if ((!protect || !persistent) && counters.treeOps < MAX_TREE_OPS_PER_FOOTPRINT) {
                            if (tryAddOp(planned, seenPos, new BlockOp(
                                    cursor.immutable(), Blocks.AIR.defaultBlockState(), OpType.BREAK,
                                    tieDist(distSq, wy), (rng.nextInt(6) == 0), false, null, null
                            ), MAX_OPS_PER_BODY_SWEEP)) {
                                counters.treeOps++;
                            }
                        }
                        continue;
                    }

                    // 攀爬中禁止破坏承重岩壁/原木结构，仅清植被与树叶
                    if (climbing) {
                        continue;
                    }

                    // 非站立贴地姿态在底板高度上仅压实草皮/泥土，绝不掏空身下支撑面
                    if (!standing && wy == floorGuardY) {
                        BlockState compacted = chooseCompactedSurface(level, cursor, state, mode, rng);
                        if (compacted != null && !compacted.equals(state)) {
                            tryAddOp(planned, seenPos, new BlockOp(
                                    cursor.immutable(), compacted, OpType.REPLACE,
                                    tieDist(distSq, wy), false, false, null, null
                            ), MAX_OPS_PER_BODY_SWEEP);
                        }
                        continue;
                    }

                    if (!mode.isAtLeast(DestructionLevel.COLLAPSE)) {
                        continue;
                    }

                    // 3. COLLAPSE+：全身撞断天然树干
                    if (state.is(BlockTags.LOGS) && (!protect || isLikelyNaturalTreeLog(level, cursor, state))) {
                        int beforeSize = planned.size();
                        snapTreeColumn(level, cursor, scale, protect, distSq, MAX_OPS_PER_BODY_SWEEP,
                                planned, seenPos, debrisCandidates, counters);
                        while (debrisDirections.size() < debrisCandidates.size()) {
                            debrisDirections.add(sweepDir);
                        }
                        if (planned.size() > beforeSize) {
                            continue;
                        }
                    }

                    // 仅对高于地面支撑层的立体坡体/山壁/建筑墙体生效，杜绝水平移动把脚下垫板铲穿
                    if (wy <= floorGuardY) {
                        continue;
                    }
                    if (protect && hasProtectedAboveDependency(level, cursor)) {
                        continue;
                    }

                    StompImpactPhysics.BlockResistance sweepRes =
                            StompImpactPhysics.evaluateBlock(level, cursor, state, boxProfile);
                    boolean canBreak = sweepRes.canBreak(boxEnergy, boxProfile, mode);
                    if (!canBreak) {
                        if (sweepRes.canCrack(boxEnergy, boxProfile, mode)) {
                            BlockState cracked = StompImpactPhysics.chooseCrackedState(level, cursor, state, rng);
                            if (cracked != null && !cracked.equals(state)) {
                                tryAddOp(planned, seenPos, new BlockOp(
                                        cursor.immutable(), cracked, OpType.REPLACE,
                                        tieDist(distSq, wy), (rng.nextInt(4) == 0), false, null, null
                                ), MAX_OPS_PER_BODY_SWEEP);
                            }
                        }
                        continue;
                    }

                    BlockPos imm = cursor.immutable();
                    boolean worthy = isDebrisWorthy(state);
                    int idx = planned.size();
                    if (tryAddOp(planned, seenPos, new BlockOp(
                            imm, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                            tieDist(distSq, wy), (rng.nextInt(3) == 0),
                            false, worthy ? state : null, null
                    ), MAX_OPS_PER_BODY_SWEEP)) {
                        if (worthy) {
                            debrisCandidates.add(idx);
                            debrisDirections.add(sweepDir);
                        }
                    }
                }
            }
        }
    }

    /**
     * 计算水平点 (wx, sampleY, wz) 到一组贴地 OBB 的最小近似水平有符号距离（内部为负，外部为正）。
     */
    private static double computeMinBoxesHorizontalSdf(List<OrientedBox> boxes, double wx, double sampleY, double wz) {
        double minSdf = Double.POSITIVE_INFINITY;
        Vec3 pt = new Vec3(wx, sampleY, wz);
        for (OrientedBox box : boxes) {
            Vec3 local = box.worldToLocal(pt);
            // 在 OBB 局部空间计算与盒面的距离，并忽略略高/略低垂直容差以稳定投影贴地轮廓
            double dx = Math.abs(local.x) - box.hx;
            double dy = Math.abs(local.y) - (box.hy + 1.2D);
            double dz = Math.abs(local.z) - box.hz;
            double outDist = Math.hypot(Math.max(dx, 0.0D), Math.hypot(Math.max(dy, 0.0D), Math.max(dz, 0.0D)));
            double inDist = Math.min(Math.max(dx, Math.max(dy, dz)), 0.0D);
            double sdf = outDist + inDist;
            if (sdf < minSdf) {
                minSdf = sdf;
            }
        }
        return minSdf;
    }

    /**
     * 为全身 OBB 扫掠挑出的少量破坏格附加顺着肢体扫动方向的受控飞溅碎块。
     */
    private static void assignDirectionalDebris(
            List<BlockOp> planned,
            List<Integer> candidateIndices,
            List<Vec3> directions,
            float scale,
            DestructionLevel mode,
            int tickSeed
    ) {
        if (!enableDebrisEntities || !mode.isAtLeast(DestructionLevel.COLLAPSE) || candidateIndices.isEmpty()) {
            return;
        }
        int count = Math.min(MAX_DEBRIS_PER_BODY_SWEEP, candidateIndices.size());
        RandomSource rng = RandomSource.create(tickSeed * 6364136223846793005L + 1442695040888963407L);
        double speedScale = Mth.clamp(0.28D + scale * 0.007D, 0.32D, 1.05D);

        for (int i = 0; i < count; i++) {
            int slot = (count == 1)
                    ? candidateIndices.size() / 2
                    : (int) ((long) i * (candidateIndices.size() - 1) / (count - 1));
            int opIndex = candidateIndices.get(slot);
            BlockOp op = planned.get(opIndex);
            if (op.opType() != OpType.BREAK) {
                continue;
            }
            Vec3 dir = (slot < directions.size()) ? directions.get(slot) : new Vec3(0.0D, 0.5D, 1.0D);
            double hSpeed = speedScale * (0.60D + rng.nextDouble() * 0.55D);
            double vy = Mth.clamp(dir.y * hSpeed + 0.28D + rng.nextDouble() * 0.28D, 0.22D, 0.92D);
            Vec3 impulse = new Vec3(
                    dir.x * hSpeed + (rng.nextDouble() - 0.5D) * 0.14D,
                    vy,
                    dir.z * hSpeed + (rng.nextDouble() - 0.5D) * 0.14D
            );
            BlockState visualState = (op.debrisState() != null)
                    ? mapDebrisVisualState(op.debrisState(), rng)
                    : Blocks.COARSE_DIRT.defaultBlockState();
            planned.set(opIndex, op.withDebris(visualState, impulse));
        }
    }

    // ==================== 2. 分帧执行与维度卸载事件 ====================

    /**
     * 每服务端 tick 末按 {@link #maxBlocksPerTick} 预算推进各维度破坏波浪。
     */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        DestructionLevel activeMode = destructionLevel;
        MinecraftServer server = event.getServer();
        if (server == null) {
            return;
        }
        tickCrackOverlays(server);

        int budget = Mth.clamp(maxBlocksPerTick, MIN_BLOCKS_PER_TICK, MAX_BLOCKS_PER_TICK);
        List<ResourceKey<Level>> dims;
        synchronized (QUEUE_LOCK) {
            if (DIMENSION_QUEUES.isEmpty()) {
                return;
            }
            dims = new ArrayList<>(DIMENSION_QUEUES.keySet());
        }

        for (ResourceKey<Level> dimKey : dims) {
            ServerLevel level = server.getLevel(dimKey);
            if (level == null) {
                clearDimensionQueue(dimKey);
                continue;
            }

            List<BlockOp> batch = pollBatch(dimKey, budget, level.getGameTime());
            if (batch.isEmpty()) {
                continue;
            }

            int minSafeY = level.getMinBuildHeight() + MIN_BEDROCK_BUFFER;
            int maxWorldY = level.getMaxBuildHeight() - 1;
            boolean globalProtect = GiantessStompFeedback.protectBuildings;
            int debrisSpawned = 0;
            int particleBursts = 0;

            for (BlockOp op : batch) {
                DestructionLevel opMode = op.forceOverride() && op.overrideMode() != null
                        ? op.overrideMode()
                        : activeMode;
                if (opMode == DestructionLevel.OFF) {
                    continue;
                }
                boolean opProtect = !op.forceOverride() && globalProtect;
                boolean allowDebris = enableDebrisEntities && opMode.isAtLeast(DestructionLevel.COLLAPSE);

                BlockState oldState = executeSingleOp(level, op, minSafeY, maxWorldY, opProtect, opMode);
                if (oldState == null) {
                    continue;
                }

                // 局部方块碎屑粒子严格节流，保证 500x 宏大场景帧率稳定
                if (op.spawnParticles() && particleBursts < MAX_PARTICLES_PER_TICK) {
                    spawnBreakBurst(level, op.pos(), oldState);
                    particleBursts++;
                }

                // 仅在波浪前沿生成极少量受控飞溅碎块
                if (allowDebris && op.spawnDebris() && debrisSpawned < MAX_DEBRIS_PER_TICK
                        && op.debrisState() != null && op.impulseDir() != null) {
                    spawnControlledDebris(level, op.pos(), op.debrisState(), op.impulseDir());
                    debrisSpawned++;
                }
            }
        }
    }

    /**
     * 维度卸载时及时清理对应队列，避免切档/重启维度时产生跨档残留。
     */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            clearDimensionQueue(serverLevel.dimension());
        }
    }

    private static List<BlockOp> pollBatch(ResourceKey<Level> dimKey, int budget, long gameTime) {
        List<BlockOp> batch = new ArrayList<>(Math.min(budget, 256));
        synchronized (QUEUE_LOCK) {
            DimensionQueue queue = DIMENSION_QUEUES.get(dimKey);
            if (queue == null) {
                return List.of();
            }
            if (queue.droppedOpsCount > 0L && gameTime - queue.lastDropWarnTick >= 100L) {
                LOGGER.debug("[Destruction] 维度 {} 破坏队列超限，已丢弃最老低优先操作 {} 条",
                        dimKey.location(), queue.droppedOpsCount);
                queue.droppedOpsCount = 0L;
                queue.lastDropWarnTick = gameTime;
            }
            while (batch.size() < budget && !queue.pending.isEmpty()) {
                batch.add(queue.pending.pollFirst());
            }
            if (queue.pending.isEmpty()) {
                DIMENSION_QUEUES.remove(dimKey);
            }
        }
        return batch;
    }

    private static void pushOpsToQueue(ServerLevel level, List<BlockOp> ops) {
        ResourceKey<Level> dimKey = level.dimension();
        synchronized (QUEUE_LOCK) {
            DimensionQueue queue = DIMENSION_QUEUES.computeIfAbsent(dimKey, key -> new DimensionQueue());
            int overflow = (queue.pending.size() + ops.size()) - MAX_QUEUED_OPS_PER_DIM;
            if (overflow > 0) {
                int toDrop = Math.min(overflow, queue.pending.size());
                for (int i = 0; i < toDrop; i++) {
                    queue.pending.pollFirst();
                }
                queue.droppedOpsCount += toDrop;
            }
            for (BlockOp op : ops) {
                if (queue.pending.size() >= MAX_QUEUED_OPS_PER_DIM) {
                    queue.droppedOpsCount++;
                    break;
                }
                queue.pending.addLast(op);
            }
        }
    }

    // ==================== 3. 单操作执行期安全复核 ====================

    /**
     * 在主线程执行单条方块操作，返回变更前旧方块状态（若被安全拦截则返回 null）。
     */
    @Nullable
    private static BlockState executeSingleOp(
            ServerLevel level,
            BlockOp op,
            int minSafeY,
            int maxWorldY,
            boolean protect,
            DestructionLevel mode
    ) {
        BlockPos pos = op.pos();
        int y = pos.getY();
        if (y < minSafeY || y > maxWorldY || !level.isLoaded(pos)) {
            return null;
        }

        BlockState current = level.getBlockState(pos);
        if (isIndestructible(level, pos, current)) {
            return null;
        }

        // 1. 边缘挤出隆起：仅允许填入空气、雪层或柔性野生植被
        if (op.opType() == OpType.RIM_PLACE) {
            if (!mode.isAtLeast(DestructionLevel.FOOTPRINT)) {
                return null;
            }
            if (!canPlaceRimInto(current, protect)) {
                return null;
            }
            BlockPos belowPos = pos.below();
            if (!level.isLoaded(belowPos)) {
                return null;
            }
            BlockState belowState = level.getBlockState(belowPos);
            if (belowState.isAir() || !belowState.getFluidState().isEmpty()) {
                return null;
            }
            if (protect && GiantessStompFeedback.isProtectedBuildingBlock(belowState)) {
                return null;
            }
            level.setBlock(pos, op.targetState(), FAST_SET_FLAGS);
            return op.targetState();
        }

        if (current.isAir() || !current.getFluidState().isEmpty()) {
            return null;
        }

        // 2. 二次复核人工建筑、容器与功能方块保护白名单
        if (protect && isProtectedWithContext(level, pos, current)) {
            return null;
        }
        if (protect && op.opType() != OpType.REPLACE && hasProtectedAboveDependency(level, pos)) {
            return null;
        }

        // 3. SOFT 档二次防护：防止中途切档后误破坏泥土/岩石
        if (mode == DestructionLevel.SOFT && !isSoftCrushable(current, protect)) {
            return null;
        }

        // 4. 若将方格置为空气且目标为双格高野草/高花，同步清理配对半格防止掉落垃圾物品
        if (op.targetState().isAir()
                && current.getBlock() instanceof DoublePlantBlock
                && current.hasProperty(DoublePlantBlock.HALF)) {
            DoubleBlockHalf half = current.getValue(DoublePlantBlock.HALF);
            BlockPos otherPos = (half == DoubleBlockHalf.LOWER) ? pos.above() : pos.below();
            if (level.isLoaded(otherPos) && level.getBlockState(otherPos).is(current.getBlock())) {
                level.setBlock(otherPos, Blocks.AIR.defaultBlockState(), FAST_SET_FLAGS);
            }
        }

        level.setBlock(pos, op.targetState(), FAST_SET_FLAGS);
        return current;
    }

    // ==================== 4. 列规划、SDF、隆起、削坡与裂纹 ====================

    private static final class PlanningCounters {
        int treeOps = 0;
        int shaveOps = 0;
        int collapseOps = 0;
    }

    /**
     * 规划单列 (wx, wz) 的所有破坏/压实/隆起操作。
     */
    private static void planColumn(
            ServerLevel level,
            int wx,
            int wz,
            int baseFloorY,
            int scanUp,
            int scanDown,
            int minSafeY,
            int maxWorldY,
            double sdf,
            double rimWidth,
            double halfW,
            double vNorm,
            int maxDepth,
            float scale,
            boolean isStrideRun,
            DestructionLevel mode,
            boolean protect,
            boolean giantTerracedMode,
            double distSq,
            long seed,
            int budgetLimit,
            StompImpactPhysics.ImpactProfile profile,
            List<BlockOp> planned,
            Set<Long> seenPos,
            List<Integer> debrisCandidates,
            PlanningCounters counters
    ) {
        int topScanY = Math.min(maxWorldY, baseFloorY + scanUp);
        int bottomScanY = Math.max(minSafeY, baseFloorY - scanDown);
        if (topScanY < bottomScanY) {
            return;
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(wx, topScanY, wz);
        RandomSource rng = level.random;
        BlockPos surfacePos = null;
        BlockState surfaceState = null;
        int topSoftCount = 0;

        // 1. 自上而下寻找实心顶层地表，同时顺手压碎沿途柔性草花/雪层/脆弱玻璃
        for (int y = topScanY; y >= bottomScanY; y--) {
            cursor.setY(y);
            BlockState state = level.getBlockState(cursor);
            if (state.isAir() || !state.getFluidState().isEmpty()) {
                continue;
            }

            if (isIndestructible(level, cursor, state)) {
                return;
            }

            // 柔性植被 / 雪层 /（关闭保护时的）脆弱玻璃
            if (isSoftCrushable(state, protect)) {
                if (sdf <= 0.18D && topSoftCount < 3 && planned.size() < budgetLimit) {
                    enqueueSoftCrush(level, cursor, state, isStrideRun, protect, distSq, budgetLimit, seenPos, planned);
                    topSoftCount++;
                }
                continue;
            }

            // 树木树叶与树干处理（FOOTPRINT 清天然树叶，COLLAPSE+ 折断整段树干）
            if (state.is(BlockTags.LEAVES)) {
                if (sdf <= 0.12D && mode.isAtLeast(DestructionLevel.FOOTPRINT)) {
                    boolean persistent = state.hasProperty(LeavesBlock.PERSISTENT)
                            && state.getValue(LeavesBlock.PERSISTENT);
                    if ((!protect || !persistent) && counters.treeOps < MAX_TREE_OPS_PER_FOOTPRINT) {
                        BlockPos imm = cursor.immutable();
                        if (tryAddOp(planned, seenPos, new BlockOp(
                                imm, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                                tieDist(distSq, y), (rng.nextInt(5) == 0), false, null, null
                        ), budgetLimit)) {
                            counters.treeOps++;
                        }
                    }
                }
                continue;
            }

            if (mode.isAtLeast(DestructionLevel.COLLAPSE) && state.is(BlockTags.LOGS)
                    && sdf <= 0.08D && (!protect || isLikelyNaturalTreeLog(level, cursor, state))) {
                snapTreeColumn(level, cursor, scale, protect, distSq, budgetLimit, planned, seenPos, debrisCandidates, counters);
                continue;
            }

            // 命中实心地表/建筑顶层
            surfacePos = cursor.immutable();
            surfaceState = state;
            break;
        }

        if (surfacePos == null || surfaceState == null || mode == DestructionLevel.SOFT) {
            return;
        }

        // 2. 边缘隆起（Rim Upheaval）：sdf ∈ [0, rimWidth]
        if (sdf >= 0.0D) {
            planRimUpheaval(
                    level, surfacePos, surfaceState, sdf, rimWidth, baseFloorY, scale,
                    mode, protect, distSq, seed, budgetLimit, profile, planned, seenPos
            );
            return;
        }

        // 3. 建筑保护检查（关闭保护且 >= COLLAPSE 时允许压塌建筑）
        boolean isProtected = GiantessStompFeedback.isProtectedBuildingBlock(surfaceState);
        if (protect && (isProtected || hasProtectedAboveDependency(level, surfacePos))) {
            return;
        }

        if (isProtected && mode.isAtLeast(DestructionLevel.COLLAPSE)) {
            planBuildingCollapse(
                    level, surfacePos, scale, baseFloorY, minSafeY, maxWorldY, distSq,
                    budgetLimit, profile, mode, planned, seenPos, debrisCandidates, counters
            );
            return;
        }

        // 4. 计算本列目标压陷深度与穿透能量（由足底 SDF 与前掌/脚跟/足弓受力曲线共同驱动）
        double depthNorm = Mth.clamp(-sdf / Math.max(0.6D, halfW * 0.82D), 0.0D, 1.0D);
        double sdfProfile = Math.pow(depthNorm, 0.65D);
        double pressureWeight = Double.isNaN(vNorm) ? 1.0D : computeSolePressureWeight(vNorm);
        double columnEnergy = profile.effectiveEnergyDensity(mode) * (0.45D + 0.85D * sdfProfile) * pressureWeight;
        int colDepth = computeColumnDepth(sdf, halfW, vNorm, maxDepth, giantTerracedMode, wx, wz, seed);

        // 5. 天崩地裂档山体削坡：自顶向下逐层消耗能量，遇超硬岩体或能量耗尽时压裂后停止
        int shaveStartY = surfacePos.getY();
        if (mode == DestructionLevel.CATACLYSM && shaveStartY > baseFloorY + 1
                && counters.shaveOps < MAX_SHAVE_OPS_PER_FOOTPRINT) {
            int maxShaveLayers = Math.min(8, shaveStartY - baseFloorY);
            double remainingShaveEnergy = profile.effectiveEnergyDensity(mode) * (1.15D + 0.65D * sdfProfile);
            for (int i = 0; i < maxShaveLayers && planned.size() < budgetLimit
                    && counters.shaveOps < MAX_SHAVE_OPS_PER_FOOTPRINT; i++) {
                int y = shaveStartY - i;
                if (y < minSafeY) {
                    break;
                }
                cursor.set(wx, y, wz);
                BlockState layerState = level.getBlockState(cursor);
                if (layerState.isAir() || !layerState.getFluidState().isEmpty()
                        || isIndestructible(level, cursor, layerState)) {
                    break;
                }
                if (protect && isProtectedWithContext(level, cursor, layerState)) {
                    break;
                }
                StompImpactPhysics.BlockResistance layerRes =
                        StompImpactPhysics.evaluateBlock(level, cursor, layerState, profile);
                if (!layerRes.canBreak(remainingShaveEnergy, profile, mode)) {
                    if (layerRes.canCrack(remainingShaveEnergy, profile, mode)) {
                        BlockState cracked = StompImpactPhysics.chooseCrackedState(level, cursor, layerState, rng);
                        if (cracked != null && !cracked.equals(layerState)) {
                            tryAddOp(planned, seenPos, new BlockOp(
                                    cursor.immutable(), cracked, OpType.REPLACE,
                                    tieDist(distSq, y), (i == 0 && rng.nextInt(3) == 0), false, null, null
                            ), budgetLimit);
                            counters.shaveOps++;
                        }
                    }
                    break;
                }
                remainingShaveEnergy -= layerRes.breakEnergyCost() * 0.65D;
                boolean isLast = (i == maxShaveLayers - 1) || (remainingShaveEnergy <= 0.15D);
                BlockPos imm = cursor.immutable();
                BlockState next = isLast ? chooseCrushedFloorState(layerState, mode, rng) : Blocks.AIR.defaultBlockState();
                OpType type = isLast ? OpType.REPLACE : OpType.BREAK;
                boolean worthy = (type == OpType.BREAK && isDebrisWorthy(layerState));
                int idx = planned.size();
                if (tryAddOp(planned, seenPos, new BlockOp(
                        imm, next, type, tieDist(distSq, y), (i == 0 && rng.nextInt(3) == 0),
                        false, worthy ? layerState : null, null
                ), budgetLimit)) {
                    counters.shaveOps++;
                    if (worthy) {
                        debrisCandidates.add(idx);
                    }
                }
                if (isLast) {
                    break;
                }
            }
            return;
        }

        // 6. 常规地表压实与基于动能/硬度的逐层能量衰减凿坑
        if (colDepth <= 0) {
            // 极浅边缘或低动能：仅当能量达到表层压裂门槛时将草皮压成土径/石头压裂成圆石砂砾
            StompImpactPhysics.BlockResistance topRes =
                    StompImpactPhysics.evaluateBlock(level, surfacePos, surfaceState, profile);
            if (topRes.canCrack(columnEnergy, profile, mode)) {
                BlockState cracked = StompImpactPhysics.chooseCrackedState(level, surfacePos, surfaceState, rng);
                if (cracked == null) {
                    cracked = chooseCompactedSurface(level, surfacePos, surfaceState, mode, rng);
                }
                if (cracked != null && !cracked.equals(surfaceState)) {
                    tryAddOp(planned, seenPos, new BlockOp(
                            surfacePos, cracked, OpType.REPLACE, tieDist(distSq, surfacePos.getY()),
                            (rng.nextInt(4) == 0), false, null, null
                    ), budgetLimit);
                }
            }
            return;
        }

        // 检查最深层下方是否有安全实心承托（防止在薄桥面/洞顶凿穿漏空）
        int plannedBottomY = Math.max(minSafeY, surfacePos.getY() - colDepth + 1);
        BlockPos belowBottom = new BlockPos(wx, plannedBottomY - 1, wz);
        boolean safeFloor = level.isLoaded(belowBottom) && hasSolidBase(level, belowBottom);
        if (!safeFloor && !mode.isAtLeast(DestructionLevel.COLLAPSE)) {
            BlockState compacted = chooseCompactedSurface(level, surfacePos, surfaceState, mode, rng);
            if (compacted != null && !compacted.equals(surfaceState)) {
                tryAddOp(planned, seenPos, new BlockOp(
                        surfacePos, compacted, OpType.REPLACE, tieDist(distSq, surfacePos.getY()),
                        false, false, null, null
                ), budgetLimit);
            }
            return;
        }

        int carved = 0;
        double remainingEnergy = columnEnergy;
        for (int layer = 0; layer < colDepth && planned.size() < budgetLimit; layer++) {
            int y = surfacePos.getY() - layer;
            if (y < minSafeY) {
                break;
            }
            cursor.set(wx, y, wz);
            BlockState curState = level.getBlockState(cursor);
            if (curState.isAir() || !curState.getFluidState().isEmpty()
                    || isIndestructible(level, cursor, curState)) {
                break;
            }
            if (protect && isProtectedWithContext(level, cursor, curState)) {
                break;
            }

            // 按方块真实硬度/抗爆性与剩余穿透能量分级处理：击碎 → 压裂停住 → 无损弹开
            StompImpactPhysics.BlockResistance curRes =
                    StompImpactPhysics.evaluateBlock(level, cursor, curState, profile);
            // FOOTPRINT 档对人工建筑默认保护已拦截，此处进一步约束硬岩穿透成本
            boolean canBreakLayer = curRes.canBreak(remainingEnergy, profile, mode);
            if (!canBreakLayer) {
                if (curRes.canCrack(remainingEnergy, profile, mode)) {
                    BlockState cracked = StompImpactPhysics.chooseCrackedState(level, cursor, curState, rng);
                    if (cracked != null && !cracked.equals(curState)) {
                        tryAddOp(planned, seenPos, new BlockOp(
                                cursor.immutable(), cracked, OpType.REPLACE,
                                tieDist(distSq, y), (rng.nextInt(4) == 0), false, null, null
                        ), budgetLimit);
                        carved++;
                    } else if (rng.nextInt(3) == 0) {
                        // 坚硬岩层/阻挡层无法替换形态时，施加短暂原版裂纹贴图体现受力阻挡
                        int stage = Mth.clamp(Math.round(3.0F + (float) (remainingEnergy * 1.4D)), 3, 7);
                        registerCrackOverlay(level, cursor.immutable(), stage);
                    }
                }
                break;
            }

            remainingEnergy -= curRes.breakEnergyCost();
            boolean isFloorLayer = (layer == colDepth - 1) || (remainingEnergy < 0.25D);
            BlockPos imm = cursor.immutable();
            // 坑底保留一层碾碎后的质感过渡层（砂土/砂砾/泥巴）让脚印极富立体层次
            if (isFloorLayer && mode.isAtLeast(DestructionLevel.FOOTPRINT) && rng.nextFloat() < 0.42F) {
                BlockState lined = chooseCrushedFloorState(curState, mode, rng);
                tryAddOp(planned, seenPos, new BlockOp(
                        imm, lined, OpType.REPLACE, tieDist(distSq, y),
                        (layer == 0 && rng.nextInt(4) == 0), false, null, null
                ), budgetLimit);
            } else {
                boolean worthy = (layer == 0 && isDebrisWorthy(curState));
                int idx = planned.size();
                if (tryAddOp(planned, seenPos, new BlockOp(
                        imm, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                        tieDist(distSq, y), (layer == 0 && rng.nextInt(3) == 0),
                        false, worthy ? curState : null, null
                ), budgetLimit)) {
                    if (worthy) {
                        debrisCandidates.add(idx);
                    }
                }
            }
            carved++;
            if (remainingEnergy <= 0.10D) {
                break;
            }
        }

        // 若完全没有凿开且处于可压裂表层，仍压出浅痕避免硬切空白
        if (carved == 0) {
            StompImpactPhysics.BlockResistance topRes =
                    StompImpactPhysics.evaluateBlock(level, surfacePos, surfaceState, profile);
            if (topRes.canCrack(columnEnergy, profile, mode)) {
                BlockState compacted = StompImpactPhysics.chooseCrackedState(level, surfacePos, surfaceState, rng);
                if (compacted == null) {
                    compacted = chooseCompactedSurface(level, surfacePos, surfaceState, mode, rng);
                }
                if (compacted != null && !compacted.equals(surfaceState)) {
                    tryAddOp(planned, seenPos, new BlockOp(
                            surfacePos, compacted, OpType.REPLACE, tieDist(distSq, surfacePos.getY()),
                            false, false, null, null
                    ), budgetLimit);
                }
            }
        }
    }

    /**
     * 脚掌边缘泥土挤出隆起：利用空间连贯噪声形成成片厚实的受压边楞，避免零碎噪点。
     */
    private static void planRimUpheaval(
            ServerLevel level,
            BlockPos surfacePos,
            BlockState surfaceState,
            double sdf,
            double rimWidth,
            int baseFloorY,
            float scale,
            DestructionLevel mode,
            boolean protect,
            double distSq,
            long seed,
            int budgetLimit,
            StompImpactPhysics.ImpactProfile profile,
            List<BlockOp> planned,
            Set<Long> seenPos
    ) {
        if (!isMalleableTerrain(surfaceState)) {
            return;
        }
        if (protect && GiantessStompFeedback.isProtectedBuildingBlock(surfaceState)) {
            return;
        }
        // 避免在远离脚底高度的陡崖顶上凭空垒土
        int maxRiseDiff = Mth.clamp(Mth.ceil(scale * 0.08F), 2, 7);
        if (Math.abs(surfacePos.getY() - baseFloorY) > maxRiseDiff) {
            return;
        }

        BlockPos abovePos = surfacePos.above();
        if (abovePos.getY() >= level.getMaxBuildHeight() - 1 || !level.isLoaded(abovePos)) {
            return;
        }
        BlockState aboveState = level.getBlockState(abovePos);
        if (!canPlaceRimInto(aboveState, protect)) {
            return;
        }

        // 隆起概率在靠近足缘约 30% 宽度处达到峰值，向外平滑衰减；并随动能密度适度增强挤出幅度
        double norm = Mth.clamp(sdf / Math.max(0.1D, rimWidth), 0.0D, 1.0D);
        double rimCurve = Math.sin(Math.min(1.0D, norm * 1.15D) * Math.PI);
        if (norm < 0.28D) {
            rimCurve = Math.max(rimCurve, 0.78D);
        }
        double energyBoost = Mth.clamp((profile.effectiveEnergyDensity(mode) - 0.8D) * 0.04D, -0.06D, 0.16D);
        double noise = coherentNoise(surfacePos.getX() * 0.42D, surfacePos.getZ() * 0.42D, seed + 91L);
        double threshold = (mode == DestructionLevel.CATACLYSM ? 0.34D : 0.42D) + (1.0D - rimCurve) * 0.42D - energyBoost;
        if (noise < threshold) {
            return;
        }

        BlockState rimBlock = resolveRimBlockState(surfaceState, level.random, mode);
        tryAddOp(planned, seenPos, new BlockOp(
                abovePos, rimBlock, OpType.RIM_PLACE,
                distSq + 0.5D, (level.random.nextInt(5) == 0), false, null, null
        ), budgetLimit);
    }

    /**
     * 天崩地裂档：从足底外轮廓向四周撕开 5~9 条锯齿状放射地震裂纹沟壑。
     */
    private static void planCataclysmFissures(
            ServerLevel level,
            SoleFrame frame,
            int baseFloorY,
            int minSafeY,
            int maxWorldY,
            float scale,
            boolean protect,
            long seed,
            int totalBudgetLimit,
            StompImpactPhysics.ImpactProfile profile,
            List<BlockOp> planned,
            Set<Long> seenPos,
            List<Integer> debrisCandidates
    ) {
        RandomSource rng = RandomSource.create(seed ^ 0x5DEECE66DL);
        int rayCount = Mth.clamp(Math.round(5.0F + scale * 0.015F), 5, 9);
        double fissureLen = Mth.clamp(scale * 0.28D, 8.0D, 56.0D);
        double baseAngleOffset = rng.nextDouble() * TWO_PI;

        for (int ray = 0; ray < rayCount && planned.size() < totalBudgetLimit; ray++) {
            double angle = baseAngleOffset + (TWO_PI * ray / rayCount) + (rng.nextDouble() - 0.5D) * 0.35D;
            double dirU = Math.cos(angle);
            double dirV = Math.sin(angle);

            // 沿局部射线找到准确离开脚掌轮廓 SDF = 0 的起点
            double startU = 0.0D;
            double startV = 0.0D;
            double stepProbe = Math.max(0.75D, frame.halfW * 0.08D);
            double probeDist = Math.min(frame.halfW, frame.halfL) * 0.55D;
            for (int p = 0; p < 30; p++) {
                double pu = dirU * probeDist;
                double pv = dirV * probeDist;
                if (computeFootprintSdf(pu, pv, frame.halfW, frame.halfL, frame.footSideSign()) >= 0.0D) {
                    startU = pu;
                    startV = pv;
                    break;
                }
                probeDist += stepProbe;
            }

            double curX = frame.toWorldX(startU, startV);
            double curZ = frame.toWorldZ(startU, startV);
            double walkAngle = Math.atan2(
                    dirU * frame.axisUz + dirV * frame.axisVz,
                    dirU * frame.axisUx + dirV * frame.axisVx
            );

            int steps = Mth.ceil(fissureLen);
            for (int s = 0; s < steps && planned.size() < totalBudgetLimit; s++) {
                double progress = (double) s / Math.max(1, steps);
                // 裂纹自然折线摆动
                walkAngle += (rng.nextDouble() - 0.5D) * 0.32D;
                curX += Math.cos(walkAngle);
                curZ += Math.sin(walkAngle);

                int wx = Mth.floor(curX);
                int wz = Mth.floor(curZ);
                if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                    continue;
                }

                // 近脚缘 2 格宽、2~3 格深，远端收窄为 1 格浅裂隙与砂砾缝
                int halfCrackW = (progress < 0.35D && scale >= 24.0F) ? 1 : 0;
                int crackDepth = progress < 0.30D ? (scale >= 60.0F ? 3 : 2) : (progress < 0.72D ? 1 : 0);

                for (int ox = -halfCrackW; ox <= halfCrackW && planned.size() < totalBudgetLimit; ox++) {
                    for (int oz = -halfCrackW; oz <= halfCrackW && planned.size() < totalBudgetLimit; oz++) {
                        if (halfCrackW > 0 && Math.abs(ox) + Math.abs(oz) > 1) {
                            continue;
                        }
                        int tx = wx + ox;
                        int tz = wz + oz;
                        BlockPos top = findSurfaceSolidPos(level, tx, tz, baseFloorY + 4, Math.max(minSafeY, baseFloorY - 6), maxWorldY);
                        if (top == null) {
                            continue;
                        }
                        double distSq = (tx + 0.5D - frame.centerX) * (tx + 0.5D - frame.centerX)
                                + (tz + 0.5D - frame.centerZ) * (tz + 0.5D - frame.centerZ);

                        if (crackDepth <= 0) {
                            BlockState topState = level.getBlockState(top);
                            if (isIndestructible(level, top, topState)
                                    || (protect && isProtectedWithContext(level, top, topState))) {
                                continue;
                            }
                            double crackEnergy = profile.effectiveEnergyDensity(DestructionLevel.CATACLYSM)
                                    * (1.0D - progress * 0.55D);
                            StompImpactPhysics.BlockResistance topRes =
                                    StompImpactPhysics.evaluateBlock(level, top, topState, profile);
                            if (topRes.canCrack(crackEnergy, profile, DestructionLevel.CATACLYSM)) {
                                BlockState cracked = StompImpactPhysics.chooseCrackedState(level, top, topState, rng);
                                if (cracked != null && !cracked.equals(topState)) {
                                    tryAddOp(planned, seenPos, new BlockOp(
                                            top, cracked, OpType.REPLACE, tieDist(distSq, top.getY()),
                                            false, false, null, null
                                    ), totalBudgetLimit);
                                }
                            }
                            continue;
                        }

                        double rayEnergy = profile.effectiveEnergyDensity(DestructionLevel.CATACLYSM)
                                * (1.10D - progress * 0.55D);
                        for (int d = 0; d < crackDepth && planned.size() < totalBudgetLimit; d++) {
                            int y = top.getY() - d;
                            if (y < minSafeY) {
                                break;
                            }
                            BlockPos crackPos = new BlockPos(tx, y, tz);
                            BlockState state = level.getBlockState(crackPos);
                            if (state.isAir() || !state.getFluidState().isEmpty()
                                    || isIndestructible(level, crackPos, state)) {
                                break;
                            }
                            if (protect && isProtectedWithContext(level, crackPos, state)) {
                                break;
                            }
                            StompImpactPhysics.BlockResistance crackRes =
                                    StompImpactPhysics.evaluateBlock(level, crackPos, state, profile);
                            if (!crackRes.canBreak(rayEnergy, profile, DestructionLevel.CATACLYSM)) {
                                if (crackRes.canCrack(rayEnergy, profile, DestructionLevel.CATACLYSM)) {
                                    BlockState cracked = StompImpactPhysics.chooseCrackedState(level, crackPos, state, rng);
                                    if (cracked != null && !cracked.equals(state)) {
                                        tryAddOp(planned, seenPos, new BlockOp(
                                                crackPos, cracked, OpType.REPLACE, tieDist(distSq, y),
                                                false, false, null, null
                                        ), totalBudgetLimit);
                                    }
                                }
                                break;
                            }
                            rayEnergy -= crackRes.breakEnergyCost() * 0.75D;
                            boolean worthy = (d == 0 && isDebrisWorthy(state));
                            int idx = planned.size();
                            if (tryAddOp(planned, seenPos, new BlockOp(
                                    crackPos, Blocks.AIR.defaultBlockState(), OpType.FISSURE,
                                    tieDist(distSq, y), (d == 0 && rng.nextInt(4) == 0),
                                    false, worthy ? state : null, null
                            ), totalBudgetLimit)) {
                                if (worthy) {
                                    debrisCandidates.add(idx);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * COLLAPSE / CATACLYSM 档树木折断：从命中树干起向上有限扫描并连带清除邻近非手摆树叶。
     */
    private static void snapTreeColumn(
            ServerLevel level,
            BlockPos baseLogPos,
            float scale,
            boolean protect,
            double distSq,
            int budgetLimit,
            List<BlockOp> planned,
            Set<Long> seenPos,
            List<Integer> debrisCandidates,
            PlanningCounters counters
    ) {
        int maxScan = Mth.clamp(Math.round(6.0F + scale * 0.16F), 6, 14);
        int maxY = level.getMaxBuildHeight() - 1;
        for (int dy = 0; dy < maxScan && planned.size() < budgetLimit
                && counters.treeOps < MAX_TREE_OPS_PER_FOOTPRINT; dy++) {
            int y = baseLogPos.getY() + dy;
            if (y > maxY) {
                break;
            }
            BlockPos logPos = new BlockPos(baseLogPos.getX(), y, baseLogPos.getZ());
            if (!level.isLoaded(logPos)) {
                break;
            }
            BlockState state = level.getBlockState(logPos);
            if (state.is(BlockTags.LOGS)) {
                if (protect && !isLikelyNaturalTreeLog(level, logPos, state)) {
                    break;
                }
                boolean worthy = (dy == 0 && isDebrisWorthy(state));
                int idx = planned.size();
                if (tryAddOp(planned, seenPos, new BlockOp(
                        logPos, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                        tieDist(distSq, y), (dy == 0), false, worthy ? state : null, null
                ), budgetLimit)) {
                    counters.treeOps++;
                    if (worthy) {
                        debrisCandidates.add(idx);
                    }
                }
                continue;
            }
            if (state.is(BlockTags.LEAVES)) {
                boolean persistent = state.hasProperty(LeavesBlock.PERSISTENT)
                        && state.getValue(LeavesBlock.PERSISTENT);
                if (!protect || !persistent) {
                    if (tryAddOp(planned, seenPos, new BlockOp(
                            logPos, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                            tieDist(distSq, y), false, false, null, null
                    ), budgetLimit)) {
                        counters.treeOps++;
                    }
                }
                continue;
            }
            break;
        }
    }

    /**
     * 仅在关闭 {@code protectBuildings} 且等级 >= COLLAPSE 时触发受限高度建筑崩塌。
     */
    private static void planBuildingCollapse(
            ServerLevel level,
            BlockPos basePos,
            float scale,
            int baseFloorY,
            int minSafeY,
            int maxWorldY,
            double distSq,
            int budgetLimit,
            StompImpactPhysics.ImpactProfile profile,
            DestructionLevel mode,
            List<BlockOp> planned,
            Set<Long> seenPos,
            List<Integer> debrisCandidates,
            PlanningCounters counters
    ) {
        if (counters.collapseOps >= MAX_COLLAPSE_OPS_PER_FOOTPRINT) {
            return;
        }
        int upHeight = Mth.clamp(Math.round(4.0F + scale * 0.22F), 4, 14);
        int maxColOps = 6;
        int added = 0;
        double remainingEnergy = profile.effectiveEnergyDensity(mode) * 1.15D;

        // 从命中建筑表层向下碾碎并同步拆解上方承重墙体（依据真实方块硬度与抗爆性扣减能量，避免轻踩拆毁黑曜石/下界合金）
        int startY = Math.max(minSafeY, Math.min(baseFloorY, basePos.getY() - 1));
        int endY = Math.min(maxWorldY, Math.max(baseFloorY, basePos.getY()) + upHeight);
        for (int y = startY; y <= endY && added < maxColOps
                && planned.size() < budgetLimit && counters.collapseOps < MAX_COLLAPSE_OPS_PER_FOOTPRINT; y++) {
            BlockPos p = new BlockPos(basePos.getX(), y, basePos.getZ());
            if (!level.isLoaded(p)) {
                break;
            }
            BlockState state = level.getBlockState(p);
            if (state.isAir() || !state.getFluidState().isEmpty() || isIndestructible(level, p, state)) {
                continue;
            }
            StompImpactPhysics.BlockResistance res =
                    StompImpactPhysics.evaluateBlock(level, p, state, profile);
            if (!res.canBreak(remainingEnergy, profile, mode)) {
                if (res.canCrack(remainingEnergy, profile, mode)) {
                    BlockState cracked = StompImpactPhysics.chooseCrackedState(level, p, state, level.random);
                    if (cracked != null && !cracked.equals(state)) {
                        tryAddOp(planned, seenPos, new BlockOp(
                                p, cracked, OpType.REPLACE, tieDist(distSq, y), (added == 0), false, null, null
                        ), budgetLimit);
                        counters.collapseOps++;
                    }
                }
                continue;
            }
            remainingEnergy -= res.breakEnergyCost() * 0.50D;
            boolean worthy = isDebrisWorthy(state);
            int idx = planned.size();
            if (tryAddOp(planned, seenPos, new BlockOp(
                    p, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                    tieDist(distSq, y), (added == 0), false, worthy ? state : null, null
            ), budgetLimit)) {
                counters.collapseOps++;
                added++;
                if (worthy) {
                    debrisCandidates.add(idx);
                }
            }
            if (remainingEnergy <= 0.15D) {
                break;
            }
        }
    }

    private static void enqueueSoftCrush(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            boolean isStrideRun,
            boolean protect,
            double distSq,
            int budgetLimit,
            Set<Long> seenPos,
            List<BlockOp> planned
    ) {
        BlockPos imm = pos.immutable();
        if (state.is(Blocks.SNOW) && state.hasProperty(SnowLayerBlock.LAYERS)) {
            if (protect) {
                BlockPos below = imm.below();
                if (level.isLoaded(below) && GiantessStompFeedback.isProtectedBuildingBlock(level.getBlockState(below))) {
                    return;
                }
            }
            int layers = state.getValue(SnowLayerBlock.LAYERS);
            int removeCount = isStrideRun ? 2 : 1;
            BlockState next = (layers > removeCount)
                    ? state.setValue(SnowLayerBlock.LAYERS, layers - removeCount)
                    : Blocks.AIR.defaultBlockState();
            OpType type = next.isAir() ? OpType.BREAK : OpType.REPLACE;
            tryAddOp(planned, seenPos, new BlockOp(
                    imm, next, type, tieDist(distSq, imm.getY()), false, false, null, null
            ), budgetLimit);
            return;
        }
        if (protect && state.is(Blocks.VINE) && isAttachedToProtectedBlock(level, imm)) {
            return;
        }
        tryAddOp(planned, seenPos, new BlockOp(
                imm, Blocks.AIR.defaultBlockState(), OpType.BREAK,
                tieDist(distSq, imm.getY()), false, false, null, null
        ), budgetLimit);
    }

    // ==================== 5. 数学 SDF、深度剖面与噪声工具 ====================

    /**
     * 解剖学 / 鞋靴底轮廓有符号距离场（SDF，返回世界格单位的近似有符号距离）：
     * <ul>
     *   <li>{@code footSideSign}: {@code -1} 左脚（内侧足弓在 {@code -u}）、{@code +1} 右脚（内侧足弓在 {@code +u}）、{@code 0} 对称脚型；</li>
     *   <li>前掌宽圆且大脚趾一侧略前伸（斜弧脚尖），内侧足弓显著收腰，外侧微弧平滑，脚跟紧凑饱满；</li>
     *   <li>{@code sdf < 0} 表示位于脚掌内部，{@code sdf >= 0} 表示距脚缘外距。</li>
     * </ul>
     */
    private static double computeFootprintSdf(
            double u,
            double v,
            double halfW,
            double halfL,
            double footSideSign
    ) {
        double heelR = halfW * 0.60D;
        double ballR = halfW * 0.88D;
        double heelY = -halfL + heelR;
        double ballY = halfL - ballR;
        if (ballY < heelY + 0.05D) {
            heelY = -0.025D;
            ballY = 0.025D;
        }

        // 内侧坐标：> 0 为大脚趾/足弓内侧，< 0 为小脚趾外侧
        double medialU = (footSideSign == 0.0D) ? 0.0D : (u * footSideSign);
        double heelOffsetU = (footSideSign == 0.0D) ? 0.0D : (-footSideSign * halfW * 0.08D);
        double ballOffsetU = (footSideSign == 0.0D) ? 0.0D : (footSideSign * halfW * 0.04D);

        // 前掌自然斜切脚尖（大脚趾侧略前突、小脚趾侧微向后收）
        double frontV = (footSideSign == 0.0D || v <= 0.0D)
                ? v
                : (v - medialU * 0.14D * Mth.clamp(v / Math.max(0.5D, halfL), 0.0D, 1.0D));

        double dHeel = Math.hypot(u - heelOffsetU, v - heelY) - heelR;
        if (v < heelY) {
            return dHeel;
        }

        double dBall = Math.hypot(u - ballOffsetU, frontV - ballY) - ballR;
        if (frontV > ballY) {
            return dBall;
        }

        double t = Mth.clamp((v - heelY) / (ballY - heelY), 0.0D, 1.0D);
        double archWave = Math.sin(t * Math.PI);
        double baseHalfW = Mth.lerp(t, heelR, ballR);

        double dBridge;
        if (footSideSign == 0.0D) {
            // 对称回退：居中平滑收腰
            double symHalfW = baseHalfW * (1.0D - 0.28D * archWave);
            dBridge = Math.abs(u) - symHalfW;
        } else {
            // 左右脚不对称足弓：内侧显著内收（足弓腰线），外侧微弧平缓贴合真实脚型/靴底
            double medialCenterOffset = Mth.lerp(t, -0.08D, 0.04D) * halfW;
            double medialEdge = medialCenterOffset + baseHalfW * (1.0D - 0.42D * archWave);
            double lateralEdge = medialCenterOffset - baseHalfW * (1.0D - 0.08D * archWave);
            dBridge = Math.max(medialU - medialEdge, lateralEdge - medialU);
        }
        return Math.min(Math.min(dHeel, dBall), dBridge);
    }

    /**
     * 前掌/脚跟双深坑与足弓浅压脊受力权重（vNorm: -1 脚跟 -> +1 脚尖）。
     */
    private static double computeSolePressureWeight(double vNorm) {
        double heelBump = Math.exp(-Math.pow((vNorm + 0.62D) / 0.34D, 2.0D));
        double ballBump = Math.exp(-Math.pow((vNorm - 0.46D) / 0.36D, 2.0D));
        double archDip = Math.exp(-Math.pow((vNorm + 0.06D) / 0.24D, 2.0D));
        return Mth.clamp(0.68D + 0.38D * Math.max(heelBump, ballBump) - 0.24D * archDip, 0.46D, 1.08D);
    }

    private static int computeColumnDepth(
            double sdf,
            double halfW,
            double vNorm,
            int maxDepth,
            boolean giantTerracedMode,
            int wx,
            int wz,
            long seed
    ) {
        if (maxDepth <= 0) {
            return 0;
        }
        double depthNorm = Mth.clamp(-sdf / Math.max(0.6D, halfW * 0.82D), 0.0D, 1.0D);
        double pressureWeight = Double.isNaN(vNorm) ? 1.0D : computeSolePressureWeight(vNorm);
        double profile = Math.pow(depthNorm, 0.62D) * pressureWeight;

        if (giantTerracedMode) {
            // 超大尺度实心连续阶梯坑底：内部每列至少压出 1 格浅凹/压实，绝不出现点阵方孔
            int levels = Math.min(3, maxDepth);
            int shallow = (int) Math.round(Mth.clamp(profile, 0.0D, 1.0D) * levels);
            return Math.max(depthNorm > 0.04D ? 1 : 0, Math.min(levels, shallow));
        }

        double jitter = (coherentNoise(wx * 0.5D, wz * 0.5D, seed + 19L) - 0.5D) * 0.32D;
        int depth = (int) Math.round(profile * maxDepth + jitter);
        return Mth.clamp(depth, depthNorm > 0.14D ? 1 : 0, maxDepth);
    }

    private static int computeScanUpHeight(DestructionLevel mode, float scale) {
        return switch (mode) {
            case OFF -> 0;
            case SOFT -> 2;
            case FOOTPRINT -> Mth.clamp(Mth.ceil(scale * 0.08F), 2, 6);
            case COLLAPSE -> Mth.clamp(Mth.ceil(scale * 0.14F), 3, 12);
            case CATACLYSM -> Mth.clamp(Mth.ceil(scale * 0.25F), 6, 28);
        };
    }

    private static int computeScanDownDepth(DestructionLevel mode, int maxDepth) {
        return switch (mode) {
            case OFF -> 0;
            case SOFT -> 2;
            case FOOTPRINT -> Math.max(3, maxDepth + 2);
            case COLLAPSE -> Math.max(4, maxDepth + 2);
            case CATACLYSM -> Math.max(5, maxDepth + 3);
        };
    }

    private static long computeSpatialSeed(double x, double z, float yawDeg) {
        long hx = Double.doubleToLongBits(Math.floor(x * 2.0D));
        long hz = Double.doubleToLongBits(Math.floor(z * 2.0D));
        long hy = Math.round(yawDeg * 10.0F);
        return hx * 341873128712L ^ hz * 132897987541L ^ hy * 42317861L;
    }

    /** 双线性平滑值噪声 [0, 1]，用于边楞、裂纹边缘与坑底微起伏。 */
    private static double coherentNoise(double x, double z, long seed) {
        int ix = Mth.floor(x);
        int iz = Mth.floor(z);
        double fx = x - ix;
        double fz = z - iz;
        double ux = fx * fx * (3.0D - 2.0D * fx);
        double uz = fz * fz * (3.0D - 2.0D * fz);

        double n00 = hash01(ix, iz, seed);
        double n10 = hash01(ix + 1, iz, seed);
        double n01 = hash01(ix, iz + 1, seed);
        double n11 = hash01(ix + 1, iz + 1, seed);
        double nx0 = Mth.lerp(ux, n00, n10);
        double nx1 = Mth.lerp(ux, n01, n11);
        return Mth.lerp(uz, nx0, nx1);
    }

    private static double hash01(int x, int z, long seed) {
        long h = seed ^ (x * 374761393L) ^ (z * 668265263L);
        h = (h ^ (h >>> 13)) * 1274126177L;
        h ^= (h >>> 16);
        return ((h & 0xFFFFFFL) / (double) 0x1000000L);
    }

    private static double tieDist(double horizDistSq, int y) {
        // 同列内更高方块拥有略小的排序键，保证自顶向下有序碎裂
        return horizDistSq - y * 1.0E-4D;
    }

    private static boolean tryAddOp(
            List<BlockOp> planned,
            Set<Long> seenPos,
            BlockOp op,
            int limit
    ) {
        if (planned.size() >= limit) {
            return false;
        }
        long packed = op.pos().asLong();
        if (!seenPos.add(packed)) {
            return false;
        }
        planned.add(op);
        return true;
    }

    @Nullable
    private static BlockPos findSurfaceSolidPos(
            ServerLevel level,
            int wx,
            int wz,
            int topY,
            int bottomY,
            int maxWorldY
    ) {
        int hi = Math.min(maxWorldY, topY);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(wx, hi, wz);
        for (int y = hi; y >= bottomY; y--) {
            cursor.setY(y);
            BlockState state = level.getBlockState(cursor);
            if (!state.isAir() && state.getFluidState().isEmpty()
                    && !isSoftCrushable(state, GiantessStompFeedback.protectBuildings)
                    && !state.is(BlockTags.LEAVES)) {
                return cursor.immutable();
            }
        }
        return null;
    }

    // ==================== 6. 方块分类与建筑保护复核 ====================

    /** 无论是否开启建筑保护均绝对禁止破坏的系统/基岩类方块。 */
    private static boolean isIndestructible(ServerLevel level, BlockPos pos, BlockState state) {
        return StompImpactPhysics.isIndestructibleBlock(level, pos, state);
    }

    private static boolean isProtectedWithContext(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.hasBlockEntity() || GiantessStompFeedback.isProtectedBuildingBlock(state)) {
            return true;
        }
        if (state.is(BlockTags.LEAVES)
                && state.hasProperty(LeavesBlock.PERSISTENT)
                && state.getValue(LeavesBlock.PERSISTENT)) {
            return true;
        }
        if (state.is(BlockTags.LOGS) && !isLikelyNaturalTreeLog(level, pos, state)) {
            return true;
        }
        if (state.is(Blocks.SNOW) || state.is(Blocks.VINE)) {
            BlockPos below = pos.below();
            if (level.isLoaded(below) && GiantessStompFeedback.isProtectedBuildingBlock(level.getBlockState(below))) {
                return true;
            }
            if (state.is(Blocks.VINE) && isAttachedToProtectedBlock(level, pos)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasProtectedAboveDependency(ServerLevel level, BlockPos pos) {
        BlockPos above = pos.above();
        if (!level.isLoaded(above)) {
            return false;
        }
        BlockState aboveState = level.getBlockState(above);
        if (aboveState.isAir()) {
            return false;
        }
        return GiantessStompFeedback.isProtectedBuildingBlock(aboveState)
                || aboveState.is(BlockTags.CROPS)
                || aboveState.is(Blocks.FARMLAND)
                || aboveState.getBlock() instanceof CropBlock;
    }

    private static boolean isAttachedToProtectedBlock(ServerLevel level, BlockPos pos) {
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = pos.relative(dir);
            if (level.isLoaded(neighbor) && GiantessStompFeedback.isProtectedBuildingBlock(level.getBlockState(neighbor))) {
                return true;
            }
        }
        return false;
    }

    /** 区分野外天然树干与原木小屋承重柱（避开毗邻人造建材的原木）。 */
    private static boolean isLikelyNaturalTreeLog(ServerLevel level, BlockPos pos, BlockState state) {
        if (!state.is(BlockTags.LOGS) || GiantessStompFeedback.isProtectedBuildingBlock(state)) {
            return false;
        }
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = pos.relative(dir);
            if (level.isLoaded(neighbor) && GiantessStompFeedback.isProtectedBuildingBlock(level.getBlockState(neighbor))) {
                return false;
            }
        }
        BlockPos above = pos.above();
        int maxY = level.getMaxBuildHeight() - 1;
        for (int i = 1; i <= 10; i++) {
            int y = above.getY() + i - 1;
            if (y > maxY) {
                break;
            }
            BlockPos check = new BlockPos(pos.getX(), y, pos.getZ());
            if (!level.isLoaded(check)) {
                break;
            }
            BlockState upState = level.getBlockState(check);
            if (upState.is(BlockTags.LOGS)) {
                continue;
            }
            if (GiantessStompFeedback.isProtectedBuildingBlock(upState)) {
                return false;
            }
            break;
        }
        return true;
    }

    private static boolean isSoftCrushable(BlockState state, boolean protect) {
        if (state.isAir()
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.CROPS)
                || state.is(BlockTags.FLOWER_POTS)) {
            return false;
        }
        if (state.is(Blocks.GRASS)
                || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN)
                || state.is(Blocks.LARGE_FERN)
                || state.is(Blocks.SNOW)
                || state.is(Blocks.DEAD_BUSH)
                || state.is(Blocks.VINE)
                || state.is(Blocks.SWEET_BERRY_BUSH)) {
            return true;
        }
        if (state.is(BlockTags.FLOWERS)
                && !state.is(Blocks.CHORUS_FLOWER)
                && !state.is(Blocks.SPORE_BLOSSOM)) {
            return true;
        }
        // 可直接替换且无碰撞箱的薄层装饰（如扩展包贴地血迹）视作软层跳过，防止误判为地表挡住挖坑
        if (!state.hasBlockEntity()
                && state.getFluidState().isEmpty()
                && state.canBeReplaced()
                && state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()
                && !GiantessStompFeedback.isProtectedBuildingBlock(state)) {
            return true;
        }
        // 仅在关闭建筑保护时允许 SOFT 档震碎脆弱玻璃窗
        return !protect && isFragileGlass(state);
    }

    private static boolean isFragileGlass(BlockState state) {
        return state.getBlock() instanceof AbstractGlassBlock
                || state.is(Tags.Blocks.GLASS)
                || state.is(Tags.Blocks.GLASS_PANES)
                || state.is(Tags.Blocks.STAINED_GLASS)
                || state.is(Tags.Blocks.STAINED_GLASS_PANES);
    }

    private static boolean isMalleableTerrain(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.SAND)
                || state.is(Blocks.RED_SAND)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.MUD)
                || state.is(Blocks.PACKED_MUD)
                || state.is(Blocks.CLAY)
                || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.SOUL_SAND)
                || state.is(Blocks.SOUL_SOIL)
                || state.is(Blocks.MOSS_BLOCK);
    }

    private static boolean isNaturalRock(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(Blocks.STONE)
                || state.is(Blocks.DEEPSLATE)
                || state.is(Blocks.GRANITE)
                || state.is(Blocks.DIORITE)
                || state.is(Blocks.ANDESITE)
                || state.is(Blocks.TUFF)
                || state.is(Blocks.CALCITE)
                || state.is(Blocks.DRIPSTONE_BLOCK)
                || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.BASALT)
                || state.is(Blocks.BLACKSTONE)
                || state.is(Blocks.NETHERRACK)
                || state.is(Blocks.END_STONE)
                || state.is(Blocks.CRIMSON_NYLIUM)
                || state.is(Blocks.WARPED_NYLIUM);
    }

    private static boolean isNaturalIce(BlockState state) {
        return state.is(Blocks.ICE)
                || state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.BLUE_ICE)
                || state.is(Blocks.FROSTED_ICE);
    }

    private static boolean canPlaceRimInto(BlockState state, boolean protect) {
        if (state.isAir()) {
            return true;
        }
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        if (protect && GiantessStompFeedback.isProtectedBuildingBlock(state)) {
            return false;
        }
        return isSoftCrushable(state, protect);
    }

    private static boolean hasSolidBase(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir()
                && state.getFluidState().isEmpty()
                && state.isFaceSturdy(level, pos, Direction.UP);
    }

    @Nullable
    private static BlockState chooseCompactedSurface(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            DestructionLevel mode,
            RandomSource rng
    ) {
        if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM)) {
            BlockPos above = pos.above();
            boolean openTop = level.isLoaded(above) && level.getBlockState(above).isAir();
            return (openTop && rng.nextFloat() < 0.42F)
                    ? Blocks.DIRT_PATH.defaultBlockState()
                    : Blocks.COARSE_DIRT.defaultBlockState();
        }
        if (state.is(Blocks.DIRT)) {
            return Blocks.COARSE_DIRT.defaultBlockState();
        }
        if (isNaturalRock(state) && mode.isAtLeast(DestructionLevel.FOOTPRINT) && rng.nextFloat() < 0.50F) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        return null;
    }

    private static BlockState chooseCrushedFloorState(
            BlockState original,
            DestructionLevel mode,
            RandomSource rng
    ) {
        if (original.is(Blocks.SAND) || original.is(Blocks.RED_SAND)) {
            return original;
        }
        if (original.is(Blocks.SNOW_BLOCK)) {
            return Blocks.SNOW_BLOCK.defaultBlockState();
        }
        if (original.is(Blocks.MUD) || original.is(Blocks.CLAY)) {
            return Blocks.MUD.defaultBlockState();
        }
        if (isNaturalRock(original)) {
            return (mode == DestructionLevel.CATACLYSM && rng.nextFloat() < 0.35F)
                    ? Blocks.COBBLESTONE.defaultBlockState()
                    : Blocks.GRAVEL.defaultBlockState();
        }
        return rng.nextFloat() < 0.35F
                ? Blocks.GRAVEL.defaultBlockState()
                : Blocks.COARSE_DIRT.defaultBlockState();
    }

    private static BlockState resolveRimBlockState(
            BlockState baseState,
            RandomSource rng,
            DestructionLevel mode
    ) {
        if (baseState.is(Blocks.SAND)) {
            return Blocks.SAND.defaultBlockState();
        }
        if (baseState.is(Blocks.RED_SAND)) {
            return Blocks.RED_SAND.defaultBlockState();
        }
        if (baseState.is(Blocks.GRAVEL)) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        if (baseState.is(Blocks.SNOW_BLOCK)) {
            return Blocks.SNOW_BLOCK.defaultBlockState();
        }
        if (baseState.is(Blocks.MUD) || baseState.is(Blocks.PACKED_MUD)) {
            return Blocks.MUD.defaultBlockState();
        }
        if (baseState.is(Blocks.CLAY)) {
            return Blocks.CLAY.defaultBlockState();
        }
        if (baseState.is(Blocks.SOUL_SAND)) {
            return Blocks.SOUL_SAND.defaultBlockState();
        }
        if (baseState.is(Blocks.SOUL_SOIL)) {
            return Blocks.SOUL_SOIL.defaultBlockState();
        }
        if (mode.isAtLeast(DestructionLevel.COLLAPSE) && rng.nextFloat() < 0.25F) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        return rng.nextFloat() < 0.65F
                ? Blocks.COARSE_DIRT.defaultBlockState()
                : Blocks.DIRT.defaultBlockState();
    }

    private static boolean isDebrisWorthy(BlockState state) {
        if (state.isAir() || state.hasBlockEntity() || !state.getFluidState().isEmpty()) {
            return false;
        }
        return isMalleableTerrain(state)
                || isNaturalRock(state)
                || isNaturalIce(state)
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.PLANKS)
                || state.is(BlockTags.STONE_BRICKS);
    }

    private static BlockState mapDebrisVisualState(BlockState original, RandomSource rng) {
        if (original.is(Blocks.SAND) || original.is(Blocks.RED_SAND) || original.is(Blocks.GRAVEL)
                || original.is(Blocks.SNOW_BLOCK) || original.is(Blocks.MUD) || original.is(Blocks.CLAY)
                || original.is(Blocks.SOUL_SAND) || original.is(Blocks.SOUL_SOIL)) {
            return original;
        }
        if (original.is(Blocks.DEEPSLATE)) {
            return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        }
        if (isNaturalRock(original) || original.is(BlockTags.STONE_BRICKS)) {
            return rng.nextFloat() < 0.50F
                    ? Blocks.COBBLESTONE.defaultBlockState()
                    : Blocks.GRAVEL.defaultBlockState();
        }
        if (original.is(BlockTags.LOGS) || original.is(BlockTags.PLANKS)) {
            return Blocks.OAK_PLANKS.defaultBlockState();
        }
        return rng.nextFloat() < 0.55F
                ? Blocks.COARSE_DIRT.defaultBlockState()
                : Blocks.DIRT.defaultBlockState();
    }

    // ==================== 7. 受控飞溅碎块与远距尘烟柱 ====================

    private static void assignControlledDebris(
            List<BlockOp> planned,
            List<Integer> candidateIndices,
            Vec3 origin,
            float scale,
            DestructionLevel mode,
            long seed
    ) {
        if (!enableDebrisEntities || !mode.isAtLeast(DestructionLevel.COLLAPSE) || candidateIndices.isEmpty()) {
            return;
        }
        int maxDebris = Mth.clamp(Math.round(4.0F + scale * 0.05F), 4, MAX_DEBRIS_PER_STOMP);
        int count = Math.min(maxDebris, candidateIndices.size());
        RandomSource rng = RandomSource.create(seed ^ 0x9E3779B97F4A7C15L);

        double speedScale = Mth.clamp(0.30D + scale * 0.008D, 0.34D, 1.15D);
        for (int i = 0; i < count; i++) {
            int pickSlot = (count == 1)
                    ? candidateIndices.size() / 2
                    : (int) ((long) i * (candidateIndices.size() - 1) / (count - 1));
            int opIndex = candidateIndices.get(pickSlot);
            BlockOp op = planned.get(opIndex);
            if (op.opType() != OpType.BREAK && op.opType() != OpType.FISSURE) {
                continue;
            }

            double dx = (op.pos().getX() + 0.5D) - origin.x;
            double dz = (op.pos().getZ() + 0.5D) - origin.z;
            double len = Math.hypot(dx, dz);
            double nx = (len > 1.0E-3D) ? (dx / len) : Math.cos(rng.nextDouble() * TWO_PI);
            double nz = (len > 1.0E-3D) ? (dz / len) : Math.sin(rng.nextDouble() * TWO_PI);
            double hSpeed = speedScale * (0.55D + rng.nextDouble() * 0.65D);
            double vSpeed = (0.34D + rng.nextDouble() * 0.38D) * Mth.clamp(0.9D + scale * 0.004D, 0.9D, 1.5D);

            // 使用记录在原方块上的安全视觉材质生成碎块（无复杂方块实体状态）
            BlockState visualState = (op.debrisState() != null)
                    ? mapDebrisVisualState(op.debrisState(), rng)
                    : (rng.nextFloat() < 0.5F ? Blocks.COARSE_DIRT.defaultBlockState() : Blocks.GRAVEL.defaultBlockState());
            planned.set(opIndex, op.withDebris(visualState, new Vec3(nx * hSpeed, vSpeed, nz * hSpeed)));
        }
    }

    private static void spawnControlledDebris(
            ServerLevel level,
            BlockPos pos,
            BlockState visualState,
            Vec3 impulseDir
    ) {
        if (visualState.isAir() || visualState.hasBlockEntity()) {
            return;
        }
        FallingBlockEntity debris = FallingBlockEntity.fall(level, pos, visualState);
        debris.dropItem = false;
        debris.disableDrop();
        // 预设较老 age 跳过 time==0 拆块流程，并限制悬空最长生存约 3 秒防止实体泄露
        debris.time = DEBRIS_START_AGE_TICKS;
        debris.setDeltaMovement(impulseDir);
        debris.hurtMarked = true;
    }

    private static void spawnBreakBurst(ServerLevel level, BlockPos pos, BlockState oldState) {
        double x = pos.getX() + 0.5D;
        double y = pos.getY() + 0.5D;
        double z = pos.getZ() + 0.5D;
        BlockParticleOption option = new BlockParticleOption(ParticleTypes.BLOCK, oldState);
        level.sendParticles(option, x, y, z, 3, 0.25D, 0.25D, 0.25D, 0.08D);
    }

    /**
     * 天崩地裂专属远距尘烟柱/水雾柱（最远 512 格可见）。
     */
    private static void spawnCataclysmPlume(ServerLevel level, Vec3 origin, float scale, boolean isWater) {
        double viewRadius = Mth.clamp(128.0D + scale * 4.5D, 160.0D, 512.0D);
        double maxDistSqr = viewRadius * viewRadius;
        float heightFactor = Mth.clamp(scale / 120.0F, 0.25F, 2.2F);
        int layers = Mth.clamp(Math.round(5.0F + heightFactor * 4.0F), 5, 11);

        ParticleOptions mainSmoke = isWater ? ParticleTypes.CLOUD : ParticleTypes.CAMPFIRE_SIGNAL_SMOKE;
        for (int i = 0; i < layers; i++) {
            double py = origin.y + 0.8D + i * (1.8D + heightFactor * 2.2D);
            double spread = 0.8D + i * (0.45D + heightFactor * 0.55D);
            double riseSpeed = 0.04D + i * 0.012D;
            broadcastParticle(level, mainSmoke, origin.x, py, origin.z, 2, spread, 0.5D, spread, riseSpeed, maxDistSqr);
        }

        if (!isWater) {
            broadcastParticle(
                    level, ParticleTypes.EXPLOSION,
                    origin.x, origin.y + 0.6D, origin.z,
                    2, Math.min(8.0D, scale * 0.08D), 0.6D, Math.min(8.0D, scale * 0.08D), 0.05D, maxDistSqr
            );
            broadcastParticle(
                    level, ParticleTypes.POOF,
                    origin.x, origin.y + 0.35D, origin.z,
                    6, Math.min(12.0D, scale * 0.14D), 0.35D, Math.min(12.0D, scale * 0.14D), 0.12D, maxDistSqr
            );
        }
    }

    private static <T extends ParticleOptions> void broadcastParticle(
            ServerLevel level,
            T particle,
            double x,
            double y,
            double z,
            int count,
            double dx,
            double dy,
            double dz,
            double speed,
            double maxDistSqr
    ) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) <= maxDistSqr) {
                level.sendParticles(player, particle, true, x, y, z, count, dx, dy, dz, speed);
            }
        }
    }

    // ==================== 8. 冲击波外环震碎与阻挡裂纹视觉反馈 ====================

    /**
     * 在脚掌/重击外围冲击波环内低开销震碎少量脆弱玻璃（需关闭建筑保护）与表层薄冰，强化震荡波真实感。
     */
    private static void planShockwaveFragileShatter(
            ServerLevel level,
            Vec3 center,
            double innerRadius,
            float scale,
            boolean protect,
            long seed,
            int maxTotalOps,
            List<BlockOp> planned,
            Set<Long> seenPos
    ) {
        if (planned.size() >= maxTotalOps) {
            return;
        }
        double outerRadius = Math.min(innerRadius + Mth.clamp(scale * 0.24D, 2.5D, 16.0D), innerRadius + 16.0D);
        int rays = Mth.clamp(Math.round(8.0F + scale * 0.12F), 8, 22);
        int minY = Math.max(level.getMinBuildHeight() + MIN_BEDROCK_BUFFER, Mth.floor(center.y) - 1);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, Mth.floor(center.y) + Mth.clamp(Mth.ceil(scale * 0.20F), 3, 8));
        RandomSource rng = RandomSource.create(seed ^ 0x517CC1B727220A95L);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int added = 0;

        for (int i = 0; i < rays && added < SHOCKWAVE_GLASS_BUDGET && planned.size() < maxTotalOps; i++) {
            double angle = (TWO_PI * i) / rays + (rng.nextDouble() - 0.5D) * 0.22D;
            double dist = Mth.lerp(rng.nextDouble(), innerRadius + 0.5D, outerRadius);
            int wx = Mth.floor(center.x + Math.cos(angle) * dist);
            int wz = Mth.floor(center.z + Math.sin(angle) * dist);
            if (!level.hasChunk(SectionPos.blockToSectionCoord(wx), SectionPos.blockToSectionCoord(wz))) {
                continue;
            }
            for (int wy = minY; wy <= maxY && added < SHOCKWAVE_GLASS_BUDGET && planned.size() < maxTotalOps; wy++) {
                cursor.set(wx, wy, wz);
                BlockState state = level.getBlockState(cursor);
                if (state.isAir()) {
                    continue;
                }
                boolean shatterable = state.is(Blocks.ICE) || (!protect && isFragileGlass(state));
                if (!shatterable) {
                    continue;
                }
                double distSq = dist * dist;
                if (tryAddOp(planned, seenPos, new BlockOp(
                        cursor.immutable(), Blocks.AIR.defaultBlockState(), OpType.BREAK,
                        tieDist(distSq, wy), true, false, null, null
                ), maxTotalOps)) {
                    added++;
                }
            }
        }
    }

    /** 为受力受阻的坚硬方块发送短暂原版破坏裂纹贴图（仅展示裂痕，不真正破坏方块）。 */
    private static void registerCrackOverlay(ServerLevel level, BlockPos pos, int stage) {
        int clampedStage = Mth.clamp(stage, 1, 8);
        long expireTick = level.getGameTime() + CRACK_LIFETIME_TICKS;
        int breakerId;
        synchronized (QUEUE_LOCK) {
            if (ACTIVE_CRACKS.size() >= MAX_ACTIVE_CRACKS) {
                ActiveCrackOverlay oldest = ACTIVE_CRACKS.remove(0);
                ServerLevel oldLevel = level.getServer().getLevel(oldest.dimension());
                if (oldLevel != null) {
                    oldLevel.destroyBlockProgress(oldest.breakerId(), oldest.pos(), -1);
                }
            }
            breakerId = nextCrackBreakerId--;
            if (nextCrackBreakerId < -79000) {
                nextCrackBreakerId = -71000;
            }
            ACTIVE_CRACKS.add(new ActiveCrackOverlay(level.dimension(), pos, breakerId, expireTick));
        }
        level.destroyBlockProgress(breakerId, pos, clampedStage);
    }

    /** 定时清理到期的方块裂纹贴图，防止客户端永久残留裂痕。 */
    private static void tickCrackOverlays(MinecraftServer server) {
        List<ActiveCrackOverlay> expired = null;
        synchronized (QUEUE_LOCK) {
            if (ACTIVE_CRACKS.isEmpty()) {
                return;
            }
            var it = ACTIVE_CRACKS.iterator();
            while (it.hasNext()) {
                ActiveCrackOverlay entry = it.next();
                ServerLevel lvl = server.getLevel(entry.dimension());
                if (lvl == null || lvl.getGameTime() >= entry.expireTick()) {
                    if (expired == null) {
                        expired = new ArrayList<>();
                    }
                    expired.add(entry);
                    it.remove();
                }
            }
        }
        if (expired != null) {
            for (ActiveCrackOverlay entry : expired) {
                ServerLevel lvl = server.getLevel(entry.dimension());
                if (lvl != null) {
                    lvl.destroyBlockProgress(entry.breakerId(), entry.pos(), -1);
                }
            }
        }
    }
}
