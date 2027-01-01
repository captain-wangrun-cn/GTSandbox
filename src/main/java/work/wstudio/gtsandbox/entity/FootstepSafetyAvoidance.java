package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.world.StompDamageRules;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 巨娘落脚点预判与实体避让系统（纯通用/服务端逻辑，零客户端引用）。
 *
 * <p>核心特性：
 * <ol>
 *   <li>严格尊重调用方传入的 {@code awarenessPredicate}（如视觉与记忆系统），仅对她真正察觉到的生物提前优雅避让；</li>
 *   <li>基于旋转脚掌水平投影与安全缓冲边距，兼容 1.5x ~ 500x 全尺度体型；</li>
 *   <li>按「主人 &gt; 其他玩家 &gt; 村民/友好/宠物 &gt; 中立 &gt; 敌对」赋权，在符合人体重心与双腿分离约束的 14 个候选落点中择优；</li>
 *   <li>提供迈步中途 {@code [0.25, 0.78]} 急刹复检接口，支持突发闯入时的小幅安全偏步、慌张缩脚与低头注视提示。</li>
 * </ol>
 */
public final class FootstepSafetyAvoidance {

    /**
     * 落脚避让行为模式（支持配置、指令与控制面板实时切换）。
     */
    public enum AvoidanceMode {
        CAUTIOUS(0, "cautious", "谨慎避让", "默认模式：主动避开视觉察觉的所有生物（优先保护主人、村民与动物）"),
        ALLY_ONLY(1, "ally", "仅避友方", "仅避开主人、其他玩家、村民、宠物及受保护分类生物，不避敌对怪物"),
        UNCONSCIOUS(2, "unconscious", "无意识放开", "关闭落脚避让，走路不再刻意避开脚下生物");

        public static final AvoidanceMode[] VALUES = values();

        private final int id;
        private final String commandKey;
        private final String displayName;
        private final String description;

        AvoidanceMode(int id, String commandKey, String displayName, String description) {
            this.id = id;
            this.commandKey = commandKey;
            this.displayName = displayName;
            this.description = description;
        }

        public int getId() {
            return this.id;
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

        /** 返回避让模式显示名的本地化键。 */
        public String getTranslationKey() {
            return "gtsandbox.avoid." + this.commandKey + ".name";
        }

        /** 返回避让模式说明文本的本地化键。 */
        public String getDescriptionKey() {
            return "gtsandbox.avoid." + this.commandKey + ".desc";
        }

        /**
         * 按数值 ID 查找避让模式，非法值默认回退至 {@link #CAUTIOUS}。
         */
        public static AvoidanceMode byId(int id) {
            for (AvoidanceMode mode : VALUES) {
                if (mode.id == id) {
                    return mode;
                }
            }
            return CAUTIOUS;
        }

        /**
         * 按指令关键字（忽略大小写）查找避让模式，未匹配时返回 {@code null}。
         */
        @Nullable
        public static AvoidanceMode byCommandKey(@Nullable String key) {
            if (key == null || key.isBlank()) {
                return null;
            }
            for (AvoidanceMode mode : VALUES) {
                if (mode.commandKey.equalsIgnoreCase(key)) {
                    return mode;
                }
            }
            return null;
        }
    }

    /**
     * 地形高度采样函数式接口，复用外部精准地表采样而不引入循环依赖。
     */
    @FunctionalInterface
    public interface GroundHeightSampler {
        double sampleGroundY(double x, double z, double refY);
    }

    /**
     * 落脚点避让评估结果。
     *
     * @param adjustedFootPos  最终选定的安全落点（世界坐标）
     * @param wasAdjusted      是否为了避让而偏离了原计划落点
     * @param shouldHesitate   周围全被高优先生物占据无处下脚时为 {@code true}，建议缓步/踮脚等待
     * @param startledPullback 脚底突然遇到主人等极重要目标时为 {@code true}，建议触发慌张缩脚/高抬腿提示
     * @param threatCenterPos  需要低头注视的脚下威胁实体加权中心坐标
     * @param avoidedCount     本次偏移成功避开或脱离硬重叠的生物数量
     */
    public record AvoidanceResult(
            Vec3 adjustedFootPos,
            boolean wasAdjusted,
            boolean shouldHesitate,
            boolean startledPullback,
            @Nullable Vec3 threatCenterPos,
            int avoidedCount
    ) {
        /**
         * 构造零开销未修改结果。
         */
        public static AvoidanceResult unchanged(Vec3 proposedFootPos) {
            return new AvoidanceResult(proposedFootPos, false, false, false, null, 0);
        }
    }

    /**
     * 全局默认避让模式（默认谨慎避让）。
     */
    public static volatile AvoidanceMode globalMode = AvoidanceMode.CAUTIOUS;

    // 单实体模式覆写表（未设置时读取 globalMode）
    private static final Map<UUID, AvoidanceMode> ENTITY_MODE_OVERRIDES = new ConcurrentHashMap<>();

    // 实体优先级权重
    private static final int WEIGHT_OWNER = 100;             // 主人
    private static final int WEIGHT_OTHER_PLAYER = 80;       // 其他玩家
    private static final int WEIGHT_FRIENDLY = 60;           // 村民、动物、宠物及友好分类生物
    private static final int WEIGHT_NEUTRAL = 35;            // 中立生物
    private static final int WEIGHT_HOSTILE_CAUTIOUS = 15;   // 谨慎模式下的敌对怪物

    // 惩罚与代价参数
    private static final double CORE_OVERLAP_BASE = 100.0D;          // 硬踩踏基础惩罚倍率
    private static final double CORE_OVERLAP_DEPTH = 60.0D;          // 越靠脚心附加惩罚倍率
    private static final double BUFFER_PENALTY_SCALE = 12.0D;        // 安全边距侵入柔和惩罚倍率
    private static final double DISPLACEMENT_COST_SCALE = 26.0D;     // 偏移距离自然度代价系数
    private static final double TERRAIN_DIFF_COST_SCALE = 18.0D;     // 地形高差代价系数
    private static final double EMERGENCY_DISP_MULTIPLIER = 1.65D;   // 迈步中途优先选最小修正幅度的额外系数
    private static final double MIN_EFFECTIVE_SHIFT = 0.05D;         // 判定发生有效偏步的最小水平位移（格）

    // 迈步中途急刹复检进度窗口
    private static final float MID_STEP_MIN_PROGRESS = 0.25F;
    private static final float MID_STEP_MAX_PROGRESS = 0.78F;

    // 极端实体堆叠保护上限（优先保留高权重目标）
    private static final int MAX_TRACKED_THREATS = 64;

    // 14 个预计算人体工学候选偏移系数：{外侧系数(+外/-内), 前后系数(+前/-后)}
    // 外侧系数会乘以 sideSign（左脚 +1 / 右脚 -1），保证左右脚镜像且不打结交叉
    private static final double[][] PRE_STEP_CANDIDATE_FACTORS = {
            { 0.65D,  0.00D},  // 1. 外偏半步（微移）
            { 1.05D,  0.00D},  // 2. 外偏一步（精准让出脚宽）
            { 1.45D,  0.00D},  // 3. 外偏大步（绕开成群实体）
            { 0.00D,  0.78D},  // 4. 向前多跨小步
            { 0.00D,  1.15D},  // 5. 向前大步跨过目标
            { 0.00D, -0.78D},  // 6. 稍收短步
            { 0.00D, -1.15D},  // 7. 明显收步退落
            { 0.72D,  0.72D},  // 8. 外前斜跨
            { 1.10D,  0.95D},  // 9. 外前大斜跨
            { 0.72D, -0.72D},  // 10. 外后收步
            { 1.10D, -0.88D},  // 11. 外后宽收
            {-0.48D,  0.68D},  // 12. 微内前斜跨（受双脚分离护栏约束）
            {-0.55D,  0.00D},  // 13. 微内侧移（受双脚分离护栏约束）
            {-0.48D, -0.68D}   // 14. 微内后收（受双脚分离护栏约束）
    };

    // 迈步中途急刹小幅修正候选（优先近距轻推，仅当无法避开主人/村民时才启用稍大偏步）
    private static final double[][] MID_STEP_CANDIDATE_FACTORS = {
            { 0.58D,  0.00D},  // 外侧轻挪
            { 0.00D,  0.60D},  // 略微前伸
            { 0.00D, -0.60D},  // 略微收脚
            { 0.55D,  0.52D},  // 外前微偏
            { 0.55D, -0.52D},  // 外后微偏
            {-0.38D,  0.48D},  // 内前微偏
            {-0.38D, -0.48D},  // 内后微偏
            { 0.96D,  0.00D},  // 应急外让一步
            { 0.00D,  1.02D},  // 应急跨过
            { 0.00D, -1.02D}   // 应急急收
    };

    private static final Comparator<ThreatInfo> THREAT_PRIORITY_ORDER = (a, b) -> {
        int weightCmp = Integer.compare(b.weight, a.weight);
        if (weightCmp != 0) {
            return weightCmp;
        }
        return Double.compare(a.distSqToProposed, b.distSqToProposed);
    };

    private record FootprintBasis(
            double leftX,
            double leftZ,
            double fwdX,
            double fwdZ,
            double footHalfWidth,
            double footHalfLength,
            double safetyMargin,
            double clearUnitSide,
            double clearUnitFwd,
            double maxBelowY,
            double maxAboveY,
            double maxVertStep,
            double maxStanceDiff,
            double minFootGap,
            double maxLateralSpan,
            double maxLegSpan
    ) {
        double offsetWorldX(double localLeft, double localFwd) {
            return localLeft * this.leftX + localFwd * this.fwdX;
        }

        double offsetWorldZ(double localLeft, double localFwd) {
            return localLeft * this.leftZ + localFwd * this.fwdZ;
        }
    }

    private record ThreatInfo(
            double x,
            double z,
            double minY,
            double maxY,
            double halfSize,
            int weight,
            double distSqToProposed
    ) {
    }

    private record CandidateScore(
            double totalPenalty,
            double corePenalty,
            int coreHits,
            int maxCoreWeight,
            @Nullable Vec3 threatCenterPos
    ) {
        static final CandidateScore SAFE = new CandidateScore(0.0D, 0.0D, 0, 0, null);
    }

    private FootstepSafetyAvoidance() {
    }

    // ==================== 避让模式解析与单实体覆写 ====================

    /**
     * 获取指定巨娘当前生效的避让模式（单实体覆写优先，其次使用 {@link #globalMode}）。
     */
    public static AvoidanceMode resolveMode(@Nullable GiantessDummyEntity giantess) {
        if (giantess != null) {
            AvoidanceMode override = ENTITY_MODE_OVERRIDES.get(giantess.getUUID());
            if (override != null) {
                return override;
            }
        }
        AvoidanceMode mode = globalMode;
        return mode != null ? mode : AvoidanceMode.CAUTIOUS;
    }

    /**
     * 为指定巨娘设置独立的避让模式覆写；传入 {@code null} 时恢复跟随全局默认模式。
     */
    public static void setEntityModeOverride(@Nullable GiantessDummyEntity giantess, @Nullable AvoidanceMode mode) {
        if (giantess == null) {
            return;
        }
        setEntityModeOverride(giantess.getUUID(), mode);
    }

    /**
     * 按实体 UUID 设置独立避让模式覆写；传入 {@code null} 时移除覆写。
     */
    public static void setEntityModeOverride(@Nullable UUID entityUuid, @Nullable AvoidanceMode mode) {
        if (entityUuid == null) {
            return;
        }
        if (mode == null) {
            ENTITY_MODE_OVERRIDES.remove(entityUuid);
        } else {
            ENTITY_MODE_OVERRIDES.put(entityUuid, mode);
        }
    }

    /**
     * 查询指定实体的独立避让模式覆写，未设置时返回 {@code null}。
     */
    @Nullable
    public static AvoidanceMode getEntityModeOverride(@Nullable UUID entityUuid) {
        return entityUuid != null ? ENTITY_MODE_OVERRIDES.get(entityUuid) : null;
    }

    /**
     * 清理指定实体的避让模式覆写记录（可在实体移除时调用避免长期残留）。
     */
    public static void clearEntityModeOverride(@Nullable UUID entityUuid) {
        if (entityUuid != null) {
            ENTITY_MODE_OVERRIDES.remove(entityUuid);
        }
    }

    // ==================== 核心预判与安全偏移入口 ====================

    /**
     * 评估预计落脚点是否会踩到已察觉的生物，并在必要时从 14 个符合人体重心与双腿分离约束的候选点中选出最自然的安全落点。
     *
     * @param giantess           巨娘实体
     * @param isLeftFoot         {@code true} 表示左脚，{@code false} 表示右脚
     * @param proposedFootPos    原计划落脚点（世界坐标）
     * @param stanceFootPos      另一只支撑脚世界坐标（为 {@code null} 时跳过相对双脚约束）
     * @param bodyYawDeg         身体朝向角（度，匹配 {@code GiantessKinematics}）
     * @param scale              当前体型倍率（兼容 1.5x ~ 500x）
     * @param awarenessPredicate 感知过滤谓词（建议接入 {@code GiantessVisionSystem::isAwareOf}；为 {@code null} 时视作全部察觉）
     * @param groundSampler      地形高度采样器（为 {@code null} 时回退使用原落点 Y）
     * @return 落脚点安全评估与调整结果
     */
    public static AvoidanceResult evaluateAndAdjustFoothold(
            GiantessDummyEntity giantess,
            boolean isLeftFoot,
            Vec3 proposedFootPos,
            @Nullable Vec3 stanceFootPos,
            float bodyYawDeg,
            float scale,
            @Nullable Predicate<Entity> awarenessPredicate,
            @Nullable GroundHeightSampler groundSampler
    ) {
        // 1. 参数与模式快速卫语句
        if (proposedFootPos == null) {
            return AvoidanceResult.unchanged(Vec3.ZERO);
        }
        if (giantess == null || scale <= 0.0F || giantess.level() == null) {
            return AvoidanceResult.unchanged(proposedFootPos);
        }
        AvoidanceMode mode = resolveMode(giantess);
        if (mode == AvoidanceMode.UNCONSCIOUS) {
            return AvoidanceResult.unchanged(proposedFootPos);
        }

        // 2. 构建当前体型（1.5x ~ 500x）与朝向对应的脚掌包络及步幅约束参数
        FootprintBasis basis = buildFootprintBasis(giantess, bodyYawDeg, scale);
        double maxCandidateReach = Math.max(basis.clearUnitSide * 1.45D, basis.clearUnitFwd * 1.46D);
        double searchHalfXZ = maxCandidateReach + Math.max(basis.footHalfWidth, basis.footHalfLength)
                + basis.safetyMargin + 4.0D;

        // 3. 单次宽包络捞取潜在受避让实体，严格过滤自身/抓持/攀爬/高处躯体上实体及未察觉目标
        List<ThreatInfo> threats = collectAwareThreats(
                giantess, mode, proposedFootPos, scale, searchHalfXZ, basis, 1, awarenessPredicate);
        if (threats == null) {
            return AvoidanceResult.unchanged(proposedFootPos);
        }

        // 4. 原落点零危险时立刻返回（零额外地形采样与候选循环开销）
        CandidateScore proposedScore = evaluateFootScore(proposedFootPos, threats, basis, 1);
        if (proposedScore.totalPenalty <= 0.0D) {
            return AvoidanceResult.unchanged(proposedFootPos);
        }

        // 5. 遍历 14 个符合人体重心与步幅约束的候选偏移点，综合实体惩罚、地形高差与偏移自然度择优
        double sideSign = isLeftFoot ? 1.0D : -1.0D;
        double proposedToStance = stanceFootPos != null
                ? Math.hypot(proposedFootPos.x - stanceFootPos.x, proposedFootPos.z - stanceFootPos.z)
                : 0.0D;
        double effectiveMaxLegSpan = Math.max(basis.maxLegSpan,
                Math.min(proposedToStance * 1.03D, basis.maxLegSpan * 1.12D));

        Vec3 bestPos = proposedFootPos;
        CandidateScore bestScore = proposedScore;
        double bestTotalCost = proposedScore.totalPenalty;

        double dispNorm = Math.max(0.8D, Math.max(basis.clearUnitSide, basis.clearUnitFwd));
        double terrainNorm = Math.max(0.8D, scale * 0.12D);

        for (double[] factor : PRE_STEP_CANDIDATE_FACTORS) {
            double localLeft = factor[0] * sideSign * basis.clearUnitSide;
            double localFwd = factor[1] * basis.clearUnitFwd;
            double candX = proposedFootPos.x + basis.offsetWorldX(localLeft, localFwd);
            double candZ = proposedFootPos.z + basis.offsetWorldZ(localLeft, localFwd);

            // 校验双腿分离防交叉与单腿极限跨距
            if (!isWithinLegConstraints(candX, candZ, stanceFootPos, sideSign, basis, effectiveMaxLegSpan)) {
                continue;
            }

            // 校验候选点地形高差合法性（避免挪到悬崖、深渊或过陡墙体上）
            double candY = groundSampler != null
                    ? groundSampler.sampleGroundY(candX, candZ, proposedFootPos.y)
                    : proposedFootPos.y;
            if (!isTerrainSafe(candY, proposedFootPos.y, stanceFootPos, basis)) {
                continue;
            }

            Vec3 candPos = new Vec3(candX, candY, candZ);
            CandidateScore candScore = evaluateFootScore(candPos, threats, basis, 1);

            double dispDist = Math.hypot(localLeft, localFwd);
            double dispCost = (dispDist / dispNorm) * DISPLACEMENT_COST_SCALE;
            double terrainCost = (Math.abs(candY - proposedFootPos.y) / terrainNorm) * TERRAIN_DIFF_COST_SCALE;
            double totalCost = candScore.totalPenalty + dispCost + terrainCost;

            if (totalCost < bestTotalCost) {
                bestTotalCost = totalCost;
                bestPos = candPos;
                bestScore = candScore;
            }
        }

        // 6. 汇总避让状态、慌张缩脚提示与需要低头注视的威胁中心
        boolean wasAdjusted = bestPos != proposedFootPos
                && Math.hypot(bestPos.x - proposedFootPos.x, bestPos.z - proposedFootPos.z) >= MIN_EFFECTIVE_SHIFT;
        boolean shouldHesitate = bestScore.coreHits > 0
                && (bestScore.maxCoreWeight >= WEIGHT_FRIENDLY
                || bestScore.corePenalty >= WEIGHT_FRIENDLY * CORE_OVERLAP_BASE);
        boolean startledPullback = proposedScore.coreHits > 0
                && proposedScore.maxCoreWeight >= WEIGHT_OTHER_PLAYER;

        if (!wasAdjusted && !shouldHesitate && !startledPullback) {
            return AvoidanceResult.unchanged(proposedFootPos);
        }

        Vec3 threatCenter = proposedScore.threatCenterPos != null
                ? proposedScore.threatCenterPos
                : bestScore.threatCenterPos;
        int avoidedCount = wasAdjusted
                ? countAvoidedThreats(proposedFootPos, bestPos, threats, basis, 1)
                : 0;
        return new AvoidanceResult(bestPos, wasAdjusted, shouldHesitate, startledPullback, threatCenter, avoidedCount);
    }

    /**
     * 摆动脚迈步中途急刹复检：当摆动进度处于 {@code [0.25, 0.78]} 区间时，
     * 若新看见主人、其他玩家、村民或宠物突然冲到即将落下的脚底，允许中途小幅偏移或触发慌张高抬腿微调。
     *
     * @param giantess           巨娘实体
     * @param isLeftFoot         {@code true} 表示左脚，{@code false} 表示右脚
     * @param stepProgress       当前摆动脚归一化进度 {@code [0, 1]}
     * @param stepTargetPos      当前已锁定的落脚目标世界坐标
     * @param stanceFootPos      支撑脚世界坐标（可为 {@code null}）
     * @param bodyYawDeg         身体朝向角（度）
     * @param scale              当前体型倍率（兼容 1.5x ~ 500x）
     * @param awarenessPredicate 感知过滤谓词（建议接入 {@code GiantessVisionSystem::isAwareOf}；为 {@code null} 时视作全部察觉）
     * @param groundSampler      地形高度采样器（为 {@code null} 时回退使用当前目标 Y）
     * @return 急刹复检结果；不在窗口内、模式关闭或无突发高优先威胁时返回未修改结果
     */
    public static AvoidanceResult checkMidStepEmergency(
            GiantessDummyEntity giantess,
            boolean isLeftFoot,
            float stepProgress,
            Vec3 stepTargetPos,
            @Nullable Vec3 stanceFootPos,
            float bodyYawDeg,
            float scale,
            @Nullable Predicate<Entity> awarenessPredicate,
            @Nullable GroundHeightSampler groundSampler
    ) {
        // 1. 仅在迈步中途可控窗口 [0.25, 0.78] 执行急刹复检
        if (stepTargetPos == null) {
            return AvoidanceResult.unchanged(Vec3.ZERO);
        }
        if (stepProgress < MID_STEP_MIN_PROGRESS || stepProgress > MID_STEP_MAX_PROGRESS
                || giantess == null || scale <= 0.0F || giantess.level() == null) {
            return AvoidanceResult.unchanged(stepTargetPos);
        }
        AvoidanceMode mode = resolveMode(giantess);
        if (mode == AvoidanceMode.UNCONSCIOUS) {
            return AvoidanceResult.unchanged(stepTargetPos);
        }

        // 2. 进度越接近落地，允许中途横挪的幅度越克制，防止半空瞬移抽搐
        float windowT = (stepProgress - MID_STEP_MIN_PROGRESS) / (MID_STEP_MAX_PROGRESS - MID_STEP_MIN_PROGRESS);
        double emergencyScale = Mth.lerp(Mth.clamp(windowT, 0.0F, 1.0F), 0.90D, 0.56D);

        FootprintBasis basis = buildFootprintBasis(giantess, bodyYawDeg, scale);
        double searchHalfXZ = Math.max(basis.clearUnitSide, basis.clearUnitFwd) * 1.15D
                + Math.max(basis.footHalfWidth, basis.footHalfLength) + basis.safetyMargin + 2.5D;

        // 仅对高优先目标（主人、玩家、村民、动物、宠物）触发中途急刹微调
        List<ThreatInfo> threats = collectAwareThreats(
                giantess, mode, stepTargetPos, scale, searchHalfXZ, basis, WEIGHT_FRIENDLY, awarenessPredicate);
        if (threats == null) {
            return AvoidanceResult.unchanged(stepTargetPos);
        }

        CandidateScore currentScore = evaluateFootScore(stepTargetPos, threats, basis, WEIGHT_FRIENDLY);
        if (currentScore.coreHits <= 0) {
            return AvoidanceResult.unchanged(stepTargetPos);
        }

        // 3. 搜索受限的小幅紧急偏移落点
        double sideSign = isLeftFoot ? 1.0D : -1.0D;
        double currentToStance = stanceFootPos != null
                ? Math.hypot(stepTargetPos.x - stanceFootPos.x, stepTargetPos.z - stanceFootPos.z)
                : 0.0D;
        double effectiveMaxLegSpan = Math.max(basis.maxLegSpan,
                Math.min(currentToStance * 1.03D, basis.maxLegSpan * 1.12D));

        Vec3 bestPos = stepTargetPos;
        CandidateScore bestScore = currentScore;
        double bestTotalCost = currentScore.totalPenalty;

        double dispNorm = Math.max(0.8D, Math.max(basis.clearUnitSide, basis.clearUnitFwd));
        double terrainNorm = Math.max(0.8D, scale * 0.12D);

        for (double[] factor : MID_STEP_CANDIDATE_FACTORS) {
            double localLeft = factor[0] * sideSign * basis.clearUnitSide * emergencyScale;
            double localFwd = factor[1] * basis.clearUnitFwd * emergencyScale;
            double candX = stepTargetPos.x + basis.offsetWorldX(localLeft, localFwd);
            double candZ = stepTargetPos.z + basis.offsetWorldZ(localLeft, localFwd);

            if (!isWithinLegConstraints(candX, candZ, stanceFootPos, sideSign, basis, effectiveMaxLegSpan)) {
                continue;
            }
            double candY = groundSampler != null
                    ? groundSampler.sampleGroundY(candX, candZ, stepTargetPos.y)
                    : stepTargetPos.y;
            if (!isTerrainSafe(candY, stepTargetPos.y, stanceFootPos, basis)) {
                continue;
            }

            Vec3 candPos = new Vec3(candX, candY, candZ);
            CandidateScore candScore = evaluateFootScore(candPos, threats, basis, WEIGHT_FRIENDLY);

            double dispDist = Math.hypot(localLeft, localFwd);
            double dispCost = (dispDist / dispNorm) * DISPLACEMENT_COST_SCALE * EMERGENCY_DISP_MULTIPLIER;
            double terrainCost = (Math.abs(candY - stepTargetPos.y) / terrainNorm) * TERRAIN_DIFF_COST_SCALE;
            double totalCost = candScore.totalPenalty + dispCost + terrainCost;

            if (totalCost < bestTotalCost) {
                bestTotalCost = totalCost;
                bestPos = candPos;
                bestScore = candScore;
            }
        }

        boolean wasAdjusted = bestPos != stepTargetPos
                && Math.hypot(bestPos.x - stepTargetPos.x, bestPos.z - stepTargetPos.z) >= MIN_EFFECTIVE_SHIFT;
        boolean shouldHesitate = bestScore.coreHits > 0;
        Vec3 threatCenter = currentScore.threatCenterPos != null
                ? currentScore.threatCenterPos
                : bestScore.threatCenterPos;
        int avoidedCount = wasAdjusted
                ? countAvoidedThreats(stepTargetPos, bestPos, threats, basis, WEIGHT_FRIENDLY)
                : 0;
        return new AvoidanceResult(bestPos, wasAdjusted, shouldHesitate, true, threatCenter, avoidedCount);
    }

    // ==================== 内部几何与评分辅助 ====================

    private static FootprintBasis buildFootprintBasis(GiantessDummyEntity giantess, float bodyYawDeg, float scale) {
        float yawRad = bodyYawDeg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);
        // 与 GiantessKinematics 严格一致：+X 为左（cos, sin），-Z 为前（-sin, cos）
        double leftX = cos;
        double leftZ = sin;
        double fwdX = -sin;
        double fwdZ = cos;

        float footRadius = Mth.clamp(scale * 0.16F, 0.45F, 82.0F);
        double footHalfWidth = footRadius * 0.80D;
        double footHalfLength = footRadius * 1.15D;
        double safetyMargin = Mth.clamp(scale * 0.045D, 0.25D, 14.0D);

        double clearUnitSide = footHalfWidth + safetyMargin + 0.38D;
        double clearUnitFwd = footHalfLength + safetyMargin + 0.38D;

        double maxBelowY = Math.max(1.8D, scale * 0.18D);
        double maxAboveY = Math.max(2.2D, scale * 0.28D);
        double maxVertStep = Math.max(1.8D, scale * 0.34D);
        double maxStanceDiff = Math.max(2.0D, scale * 0.38D);

        // 双脚最小横向分离距离（避免左右脚打结交叉）与单腿最大水平跨距（适配自定义长腿模型）
        double minFootGap = Math.max(footHalfWidth * 0.55D, scale * 0.14D);
        double maxLateralSpan = Math.max(1.8D, scale * 0.52D);
        GiantessRigProportions rig = giantess.getRigProportions();
        double unit = scale / 16.0D;
        double maxLegSpan = Math.max(2.2D, Math.max(rig.totalLegLen() * unit * 1.15D, scale * 0.86D));

        return new FootprintBasis(
                leftX, leftZ, fwdX, fwdZ,
                footHalfWidth, footHalfLength, safetyMargin,
                clearUnitSide, clearUnitFwd,
                maxBelowY, maxAboveY,
                maxVertStep, maxStanceDiff,
                minFootGap, maxLateralSpan, maxLegSpan
        );
    }

    @Nullable
    private static List<ThreatInfo> collectAwareThreats(
            GiantessDummyEntity giantess,
            AvoidanceMode mode,
            Vec3 centerPos,
            float scale,
            double searchHalfXZ,
            FootprintBasis basis,
            int minWeight,
            @Nullable Predicate<Entity> awarenessPredicate
    ) {
        Level level = giantess.level();
        // 向下包络覆盖最低可达候选地形高差，避免坡下目标漏检
        double minY = centerPos.y - Math.max(basis.maxVertStep + 1.0D, scale * 0.30D);
        double maxY = centerPos.y + basis.maxAboveY;
        AABB searchBox = new AABB(
                centerPos.x - searchHalfXZ, minY, centerPos.z - searchHalfXZ,
                centerPos.x + searchHalfXZ, maxY, centerPos.z + searchHalfXZ
        );

        Entity grabbed = giantess.getGrabbedEntity();
        List<Entity> rawEntities = level.getEntities(
                giantess,
                searchBox,
                entity -> isCandidateEntity(entity, giantess, grabbed, maxY, minY)
        );
        if (rawEntities.isEmpty()) {
            return null;
        }

        List<ThreatInfo> threats = null;
        for (Entity entity : rawEntities) {
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }
            int weight = resolveThreatWeight(living, giantess, mode);
            if (weight < minWeight) {
                continue;
            }
            // 廉价类型/高度/权重过滤后再执行视觉感知谓词，避免无谓开销并杜绝“上帝视角”提前避让
            if (awarenessPredicate != null && !awarenessPredicate.test(living)) {
                continue;
            }
            if (threats == null) {
                threats = new ArrayList<>(Math.min(rawEntities.size(), 16));
            }
            double dx = living.getX() - centerPos.x;
            double dz = living.getZ() - centerPos.z;
            AABB bb = living.getBoundingBox();
            double halfSize = Math.max(0.20D, living.getBbWidth() * 0.5D);
            threats.add(new ThreatInfo(
                    living.getX(), living.getZ(),
                    bb.minY, bb.maxY,
                    halfSize, weight,
                    dx * dx + dz * dz
            ));
        }

        if (threats == null || threats.isEmpty()) {
            return null;
        }
        if (threats.size() > MAX_TRACKED_THREATS) {
            threats.sort(THREAT_PRIORITY_ORDER);
            return new ArrayList<>(threats.subList(0, MAX_TRACKED_THREATS));
        }
        return threats;
    }

    private static boolean isCandidateEntity(
            Entity entity,
            GiantessDummyEntity giantess,
            @Nullable Entity grabbed,
            double maxThreatY,
            double minThreatY
    ) {
        if (!(entity instanceof LivingEntity living)
                || living == giantess
                || living instanceof GiantessDummyEntity
                || living instanceof ArmorStand
                || living == grabbed
                || giantess.isDirectedAttackTarget(living)
                || !living.isAlive()
                || living.isSpectator()
                || giantess.hasPassenger(living)) {
            return false;
        }
        // 严禁把站在她肩上/头顶/高处躯体上的玩家误判成脚底要踩到的目标
        if (living.getY() > maxThreatY || living.getBoundingBox().maxY < minThreatY) {
            return false;
        }
        if (living instanceof Player player && BodyClimbStateRegistry.isClimbing(player)) {
            return false;
        }
        return true;
    }

    private static int resolveThreatWeight(
            LivingEntity living,
            GiantessDummyEntity giantess,
            AvoidanceMode mode
    ) {
        if (mode == AvoidanceMode.UNCONSCIOUS) {
            return 0;
        }
        // 已驯服宠物（如驯服的狼/猫/鹦鹉）一律按友好保护权重处理
        if (living instanceof TamableAnimal tamable && tamable.isTame()) {
            return WEIGHT_FRIENDLY;
        }
        StompDamageRules.Category category = StompDamageRules.classify(living, giantess);
        // 仅避友方模式：玩家已明确打开该分类的踩踏伤害开关时，不再把该目标当作受保护分类刻意避让
        if (mode == AvoidanceMode.ALLY_ONLY && StompDamageRules.canDamageCategory(category)) {
            return 0;
        }
        return switch (category) {
            case OWNER -> WEIGHT_OWNER;
            case OTHER_PLAYER -> WEIGHT_OTHER_PLAYER;
            case FRIENDLY -> WEIGHT_FRIENDLY;
            case NEUTRAL -> (mode == AvoidanceMode.ALLY_ONLY && StompDamageRules.isCategoryEnabled(category))
                    ? 0
                    : WEIGHT_NEUTRAL;
            case HOSTILE -> {
                if (mode == AvoidanceMode.CAUTIOUS) {
                    yield WEIGHT_HOSTILE_CAUTIOUS;
                }
                // 仅避友方模式下，默认忽略敌对怪物；若用户专门关闭了敌对踩踏开关则视为受保护分类
                yield StompDamageRules.isCategoryEnabled(category) ? 0 : WEIGHT_HOSTILE_CAUTIOUS;
            }
        };
    }

    private static boolean isWithinLegConstraints(
            double candX,
            double candZ,
            @Nullable Vec3 stanceFootPos,
            double sideSign,
            FootprintBasis basis,
            double effectiveMaxLegSpan
    ) {
        if (stanceFootPos == null) {
            return true;
        }
        double dx = candX - stanceFootPos.x;
        double dz = candZ - stanceFootPos.z;
        double lateralFromStance = sideSign * (dx * basis.leftX + dz * basis.leftZ);
        if (lateralFromStance < basis.minFootGap || lateralFromStance > basis.maxLateralSpan) {
            return false;
        }
        double spanSq = dx * dx + dz * dz;
        return spanSq <= effectiveMaxLegSpan * effectiveMaxLegSpan;
    }

    private static boolean isTerrainSafe(
            double candY,
            double proposedY,
            @Nullable Vec3 stanceFootPos,
            FootprintBasis basis
    ) {
        if (!Double.isFinite(candY)) {
            return false;
        }
        if (Math.abs(candY - proposedY) > basis.maxVertStep) {
            return false;
        }
        return stanceFootPos == null || Math.abs(candY - stanceFootPos.y) <= basis.maxStanceDiff;
    }

    private static CandidateScore evaluateFootScore(
            Vec3 footPos,
            List<ThreatInfo> threats,
            FootprintBasis basis,
            int minWeight
    ) {
        double totalPenalty = 0.0D;
        double corePenalty = 0.0D;
        int coreHits = 0;
        int maxCoreWeight = 0;

        double weightedSumX = 0.0D;
        double weightedSumY = 0.0D;
        double weightedSumZ = 0.0D;
        double weightTotal = 0.0D;

        for (ThreatInfo threat : threats) {
            if (threat.weight < minWeight) {
                continue;
            }
            double threatPenalty = computeSingleThreatPenalty(footPos, threat, basis);
            if (threatPenalty <= 0.0D) {
                continue;
            }

            totalPenalty += threatPenalty;
            boolean isCoreHit = isCoreOverlap(footPos, threat, basis);
            if (isCoreHit) {
                coreHits++;
                corePenalty += threatPenalty;
                if (threat.weight > maxCoreWeight) {
                    maxCoreWeight = threat.weight;
                }
            }

            double focusWeight = isCoreHit ? threat.weight * 2.0D : threat.weight * 0.5D;
            weightedSumX += threat.x * focusWeight;
            weightedSumY += (threat.minY + (threat.maxY - threat.minY) * 0.5D) * focusWeight;
            weightedSumZ += threat.z * focusWeight;
            weightTotal += focusWeight;
        }

        if (totalPenalty <= 0.0D) {
            return CandidateScore.SAFE;
        }
        Vec3 threatCenter = weightTotal > 0.0D
                ? new Vec3(weightedSumX / weightTotal, weightedSumY / weightTotal, weightedSumZ / weightTotal)
                : null;
        return new CandidateScore(totalPenalty, corePenalty, coreHits, maxCoreWeight, threatCenter);
    }

    private static boolean isCoreOverlap(Vec3 footPos, ThreatInfo threat, FootprintBasis basis) {
        if (threat.maxY < footPos.y - basis.maxBelowY || threat.minY > footPos.y + basis.maxAboveY) {
            return false;
        }
        double dx = threat.x - footPos.x;
        double dz = threat.z - footPos.z;
        double localLeft = dx * basis.leftX + dz * basis.leftZ;
        double localFwd = dx * basis.fwdX + dz * basis.fwdZ;
        double gapLeft = Math.abs(localLeft) - (basis.footHalfWidth + threat.halfSize);
        double gapFwd = Math.abs(localFwd) - (basis.footHalfLength + threat.halfSize);
        return gapLeft <= 0.0D && gapFwd <= 0.0D;
    }

    private static double computeSingleThreatPenalty(Vec3 footPos, ThreatInfo threat, FootprintBasis basis) {
        if (threat.maxY < footPos.y - basis.maxBelowY || threat.minY > footPos.y + basis.maxAboveY) {
            return 0.0D;
        }
        double dx = threat.x - footPos.x;
        double dz = threat.z - footPos.z;
        double localLeft = dx * basis.leftX + dz * basis.leftZ;
        double localFwd = dx * basis.fwdX + dz * basis.fwdZ;

        double gapLeft = Math.abs(localLeft) - (basis.footHalfWidth + threat.halfSize);
        double gapFwd = Math.abs(localFwd) - (basis.footHalfLength + threat.halfSize);

        // 1. 脚掌投影与目标实体发生硬重叠：按侵入脚心程度叠加高额惩罚
        if (gapLeft <= 0.0D && gapFwd <= 0.0D) {
            double denom = Math.max(0.15D, threat.halfSize * 2.0D);
            double penLeft = Math.min(1.0D, -gapLeft / denom);
            double penFwd = Math.min(1.0D, -gapFwd / denom);
            double centerDepth = 0.5D + 0.5D * Math.max(penLeft, penFwd);
            return threat.weight * (CORE_OVERLAP_BASE + CORE_OVERLAP_DEPTH * centerDepth);
        }

        // 2. 落在安全缓冲边距内：按距离平方衰减施加柔和惩罚，引导留出舒适空间
        double edgeDist = Math.hypot(Math.max(0.0D, gapLeft), Math.max(0.0D, gapFwd));
        if (edgeDist >= basis.safetyMargin) {
            return 0.0D;
        }
        double closeness = 1.0D - (edgeDist / basis.safetyMargin);
        return threat.weight * BUFFER_PENALTY_SCALE * closeness * closeness;
    }

    private static int countAvoidedThreats(
            Vec3 proposedPos,
            Vec3 chosenPos,
            List<ThreatInfo> threats,
            FootprintBasis basis,
            int minWeight
    ) {
        int avoided = 0;
        for (ThreatInfo threat : threats) {
            if (threat.weight < minWeight) {
                continue;
            }
            double oldPenalty = computeSingleThreatPenalty(proposedPos, threat, basis);
            if (oldPenalty <= 0.0D) {
                continue;
            }
            double newPenalty = computeSingleThreatPenalty(chosenPos, threat, basis);
            boolean clearedCore = isCoreOverlap(proposedPos, threat, basis)
                    && !isCoreOverlap(chosenPos, threat, basis);
            if (clearedCore || newPenalty <= 0.0D || newPenalty < oldPenalty * 0.5D) {
                avoided++;
            }
        }
        return avoided;
    }
}
