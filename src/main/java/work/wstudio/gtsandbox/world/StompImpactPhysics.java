package work.wstudio.gtsandbox.world;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.AbstractGlassBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.Tags;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.physics.OrientedBox;

/**
 * 踩踏与全身撞击的动能 / 方块硬度统一物理估算模型（纯服务端，零客户端依赖）。
 * <p>
 * 核心思路：
 * <ul>
 *   <li>以 {@code 10x}（身高 20 格）为基准尺度，将 {@code 1.5x ~ 500x} 的巨幅质量跨度映射为平滑的单位面积比动能（energyDensity）；</li>
 *   <li>综合考虑动作类型、实际撞击速度、坠落高度、有效质量系数、接触面积集中度与连踩疲劳弱化；</li>
 *   <li>综合读取原版方块 {@code getDestroySpeed} 硬度与 {@code getExplosionResistance} 抗爆性（避免只硬编码防黑曜石），
 *       驱动破坏引擎的「完全击碎 → 压裂降级 → 无损阻挡」三级物理反馈。</li>
 * </ul>
 */
public final class StompImpactPhysics {

    /** 踩踏/撞击动作类别。 */
    public enum ImpactKind {
        WALK_STEP,        // 常规步行落脚
        JOG_STEP,         // 轻快慢跑落脚
        STRIDE_RUN,       // 压迫大步跑重踏
        DIRECTED_STOMP,   // 指哪踩哪单脚高抬猛跺
        DIRECTED_CRUSH,   // 连续踩扁重复重踏
        PALM_SLAM,        // 俯身手掌拍砸
        HEAVY_LANDING,    // 高空坠落重击砸地
        POSTURE_SETTLE,   // 生活姿态落座/趴卧静压
        CLIMB_GRIP,       // 攀爬手指扣岩刮擦
        BODY_SWEEP        // 全身 3D OBB 肢体扫掠撞击
    }

    /**
     * 单次踩踏/撞击的物理快照（单位均为归一化工程量，适配 1.5x ~ 500x 全尺度）。
     *
     * @param kind               动作类别
     * @param scale              当前巨大娘体型倍率
     * @param impactSpeed        归一化撞击速度（格/tick）
     * @param massFactor         有效动质量系数（全身=1.0，单脚/手臂/手指按比例折算）
     * @param contactAreaFactor  接触面积系数（越大压强越分散）
     * @param fallHeight         坠落高度（非高空坠落为 0）
     * @param hitIndex           连击序号（0 = 首击；仅 {@link ImpactKind#DIRECTED_CRUSH} 用于计算局部疲劳弱化）
     * @param kineticEnergy      等效动能标量（用于伤害、粒子、震屏缩放）
     * @param energyDensity      单位面积能量密度 / 压强标量（直接驱动穿透深度与硬度门槛）
     * @param maxBreakHardness   可完全击碎的方块等效硬度上限
     * @param maxCrackHardness   可压裂降级的方块等效硬度上限
     * @param fatigueMultiplier  连续踩踏导致的局部硬度疲劳衰减乘数（<= 1.0）
     */
    public record ImpactProfile(
            ImpactKind kind,
            float scale,
            double impactSpeed,
            double massFactor,
            double contactAreaFactor,
            double fallHeight,
            int hitIndex,
            double kineticEnergy,
            double energyDensity,
            double maxBreakHardness,
            double maxCrackHardness,
            double fatigueMultiplier
    ) {
        /** 返回叠加破坏等级系数后的有效单位面积能量密度。 */
        public double effectiveEnergyDensity(GiantessDestructionEngine.DestructionLevel mode) {
            double modeMul = switch (mode) {
                case OFF -> 0.0D;
                case SOFT -> 0.35D;
                case FOOTPRINT -> 1.00D;
                case COLLAPSE -> 1.25D;
                case CATACLYSM -> 1.55D;
            };
            return this.energyDensity * modeMul;
        }

        /** 返回叠加破坏等级系数后的最大可击碎硬度上限。 */
        public double effectiveMaxBreakHardness(GiantessDestructionEngine.DestructionLevel mode) {
            double modeMul = switch (mode) {
                case OFF -> 0.0D;
                case SOFT -> 0.35D;
                case FOOTPRINT -> 1.00D;
                case COLLAPSE -> 1.35D;
                case CATACLYSM -> 1.75D;
            };
            return this.maxBreakHardness * modeMul;
        }

        /** 返回叠加破坏等级系数后的最大可压裂硬度上限。 */
        public double effectiveMaxCrackHardness(GiantessDestructionEngine.DestructionLevel mode) {
            double modeMul = switch (mode) {
                case OFF -> 0.0D;
                case SOFT -> 0.35D;
                case FOOTPRINT -> 1.05D;
                case COLLAPSE -> 1.45D;
                case CATACLYSM -> 1.90D;
            };
            return this.maxCrackHardness * modeMul;
        }

        /** 将当前快照按指定系数微调（如悬崖边坐姿降压或局部衰减）。 */
        public ImpactProfile scaled(double energyMul) {
            double mul = Math.max(0.05D, energyMul);
            return new ImpactProfile(
                    this.kind, this.scale, this.impactSpeed, this.massFactor,
                    this.contactAreaFactor, this.fallHeight, this.hitIndex,
                    this.kineticEnergy * mul,
                    this.energyDensity * mul,
                    this.maxBreakHardness * mul,
                    this.maxCrackHardness * mul,
                    this.fatigueMultiplier
            );
        }
    }

    /**
     * 单个方块的物理抵抗属性（综合硬度、抗爆性及能量消耗）。
     *
     * @param hardness             原版 {@code getDestroySpeed}
     * @param blastResistance      原版抗爆性
     * @param effectiveHardness    综合有效硬度
     * @param breakEnergyCost      完全击碎该方块消耗的列穿透能量
     * @param crackEnergyThreshold 压裂/降级破坏该方块的最低能量门槛
     * @param indestructible       是否属于基岩/命令方块/传送门等绝对不可破坏方块
     */
    public record BlockResistance(
            float hardness,
            float blastResistance,
            double effectiveHardness,
            double breakEnergyCost,
            double crackEnergyThreshold,
            boolean indestructible
    ) {
        /** 给定当前剩余能量与快照上限，判断能否完全击碎该方块。 */
        public boolean canBreak(
                double remainingEnergy,
                ImpactProfile profile,
                GiantessDestructionEngine.DestructionLevel mode
        ) {
            if (this.indestructible) {
                return false;
            }
            if (this.effectiveHardness > profile.effectiveMaxBreakHardness(mode)) {
                return false;
            }
            return remainingEnergy >= this.breakEnergyCost;
        }

        /** 给定当前剩余能量与快照上限，判断能否将其压裂或压实降级。 */
        public boolean canCrack(
                double remainingEnergy,
                ImpactProfile profile,
                GiantessDestructionEngine.DestructionLevel mode
        ) {
            if (this.indestructible) {
                return false;
            }
            if (this.effectiveHardness > profile.effectiveMaxCrackHardness(mode)) {
                return false;
            }
            return remainingEnergy >= this.crackEnergyThreshold;
        }
    }

    // ==================== 物理标定常量 ====================

    private static final double BASE_SCALE = 10.0D;             // 基准参考体型（10x = 20 格高）
    private static final double BASE_ENERGY_AT_REF = 1.60D;     // 10x 基准比动能常数
    private static final double SCALE_ENERGY_EXPONENT = 0.72D;  // 亚线性比动能幂律指数（兼顾 1.5x ~ 500x）
    private static final double GRAVITY_PER_TICK = 0.08D;       // MC 原版垂直重力加速度（格/tick²）
    private static final double BLAST_HARDNESS_FACTOR = 0.08D;  // 抗爆性折算有效硬度系数（黑曜石 1200 → 96）
    private static final double DEFAULT_SURFACE_HARDNESS = 0.6D;// 采样失败时的默认地表硬度（草方块）

    private StompImpactPhysics() {
    }

    // ==================== 1. 动作动能快照构建 ====================

    /** 构建日常步行 / 慢跑 / 压迫大步跑落脚物理快照。 */
    public static ImpactProfile forFootstep(
            float scale,
            boolean isJog,
            boolean isStrideRun,
            double horizSpeed,
            double downSpeed,
            boolean isWater
    ) {
        ImpactKind kind = isStrideRun
                ? ImpactKind.STRIDE_RUN
                : (isJog ? ImpactKind.JOG_STEP : ImpactKind.WALK_STEP);
        double defaultSpeed = isStrideRun ? 0.85D : (isJog ? 0.55D : 0.30D);
        double measuredSpeed = Math.max(defaultSpeed, Math.hypot(horizSpeed, downSpeed * 1.4D));
        double massFactor = isStrideRun ? 0.92D : (isJog ? 0.74D : 0.60D);
        double contactArea = isStrideRun ? 0.88D : (isJog ? 0.95D : 1.00D);
        double speedBoost = isStrideRun
                ? Mth.clamp(1.28D + measuredSpeed * 0.42D, 1.32D, 2.25D)
                : (isJog
                        ? Mth.clamp(0.88D + measuredSpeed * 0.36D, 0.94D, 1.65D)
                        : Mth.clamp(0.56D + measuredSpeed * 0.30D, 0.60D, 1.15D));
        if (isWater) {
            speedBoost *= 0.68D;
        }
        return buildProfile(kind, scale, measuredSpeed, massFactor, contactArea, 0.0D, 0, speedBoost);
    }

    /** 构建「指哪踩哪 / 连续踩扁」单脚爆发重踏物理快照。 */
    public static ImpactProfile forDirectedStomp(
            float scale,
            boolean heavyCrush,
            double slamSpeed,
            int hitIndex,
            boolean isWater
    ) {
        ImpactKind kind = heavyCrush ? ImpactKind.DIRECTED_CRUSH : ImpactKind.DIRECTED_STOMP;
        double effSpeed = Math.max(heavyCrush ? 1.55D : 1.35D, slamSpeed);
        double massFactor = heavyCrush ? 1.12D : 1.00D;
        double contactArea = heavyCrush ? 0.76D : 0.82D;
        double speedBoost = Mth.clamp(1.38D + Math.sqrt(effSpeed) * 0.62D, 1.65D, 3.20D);
        if (isWater) {
            speedBoost *= 0.72D;
        }
        return buildProfile(kind, scale, effSpeed, massFactor, contactArea, 0.0D, Math.max(0, hitIndex), speedBoost);
    }

    /** 构建「俯身手掌拍砸」物理快照（挥拍速度高但受力面积宽于单脚尖）。 */
    public static ImpactProfile forPalmSlam(
            float scale,
            double slamSpeed,
            float pitchFactor,
            boolean isWater
    ) {
        double effSpeed = Math.max(1.25D, slamSpeed);
        // 弯腰俯冲砸地比直身平拍多出部分上半身动能
        double massFactor = Mth.lerp(Mth.clamp(pitchFactor, 0.0F, 1.0F), 0.58D, 0.88D);
        double contactArea = 1.12D;
        double speedBoost = Mth.clamp(1.22D + Math.sqrt(effSpeed) * 0.54D, 1.45D, 2.75D);
        if (isWater) {
            speedBoost *= 0.72D;
        }
        return buildProfile(ImpactKind.PALM_SLAM, scale, effSpeed, massFactor, contactArea, 0.0D, 0, speedBoost);
    }

    /** 构建高空坠落重击砸地物理快照（直接依据坠落高度与着地垂直速度计算势能转动能）。 */
    public static ImpactProfile forHeavyLanding(
            float scale,
            float fallDistance,
            double impactSpeedY,
            boolean isWater
    ) {
        double clampedFall = Math.max(0.0D, fallDistance);
        double freeFallSpeed = Math.sqrt(2.0D * GRAVITY_PER_TICK * clampedFall);
        double effSpeed = Math.max(Math.abs(impactSpeedY), freeFallSpeed);
        double refFall = Math.max(4.0D, scale * 0.45D);
        double fallNorm = clampedFall / refFall;
        // 结合高度势能与撞击末速，确保 5 格跳落与 120 格高空砸地动能差距鲜明
        double speedBoost = Mth.clamp(0.92D + Math.sqrt(fallNorm) * 1.25D + effSpeed * 0.28D, 0.95D, 4.80D);
        if (isWater) {
            speedBoost *= 0.62D;
        }
        return buildProfile(ImpactKind.HEAVY_LANDING, scale, effSpeed, 1.35D, 1.05D, clampedFall, 0, speedBoost);
    }

    /** 构建生活姿态（坐下 / 单膝 / 趴下 / 蜷缩睡觉）静态落座压痕快照。 */
    public static ImpactProfile forPostureSettle(float scale, boolean cliffEdgeSitting, boolean isWater) {
        double massFactor = cliffEdgeSitting ? 0.50D : 0.78D;
        double contactArea = cliffEdgeSitting ? 1.35D : 1.55D;
        double speedBoost = isWater ? 0.42D : 0.62D;
        return buildProfile(ImpactKind.POSTURE_SETTLE, scale, 0.22D, massFactor, contactArea, 0.0D, 0, speedBoost);
    }

    /** 构建攀爬手指扣紧岩壁时的局部抓痕快照。 */
    public static ImpactProfile forClimbGrip(float scale) {
        return buildProfile(ImpactKind.CLIMB_GRIP, scale, 0.35D, 0.34D, 0.65D, 0.0D, 0, 0.72D);
    }

    /** 构建单个全身 3D OBB 部件在帧间扫掠时的动能快照。 */
    public static ImpactProfile forBodySweepBox(
            float scale,
            OrientedBox.BodyRegion region,
            double boxSpeed,
            boolean highMomentum
    ) {
        double regionMass = switch (region) {
            case FOOT, LEG -> 0.85D;
            case TORSO -> 1.00D;
            case SHOULDER -> 0.72D;
            case ARM -> 0.56D;
            case HEAD -> 0.48D;
        };
        double speedFactor = highMomentum
                ? Mth.clamp(0.85D + boxSpeed * 1.15D, 1.05D, 2.35D)
                : Mth.clamp(0.32D + boxSpeed * 0.90D, 0.35D, 1.45D);
        return buildProfile(ImpactKind.BODY_SWEEP, scale, boxSpeed, regionMass, 1.10D, 0.0D, 0, speedFactor);
    }

    private static ImpactProfile buildProfile(
            ImpactKind kind,
            float scale,
            double impactSpeed,
            double massFactor,
            double contactAreaFactor,
            double fallHeight,
            int hitIndex,
            double speedBoost
    ) {
        double clampedScale = Math.max(1.0D, scale);
        double sizeRatio = Math.max(0.15D, clampedScale / BASE_SCALE);
        double sizeEnergy = BASE_ENERGY_AT_REF * Math.pow(sizeRatio, SCALE_ENERGY_EXPONENT);
        double focus = massFactor / Math.max(0.25D, contactAreaFactor);

        // 连踩疲劳弱化：同一位置反复猛跺时每多一脚局部抵抗下降约 12%，最多降 38%
        double fatigueMul = (kind == ImpactKind.DIRECTED_CRUSH && hitIndex > 0)
                ? Math.max(0.62D, 1.0D - hitIndex * 0.12D)
                : 1.0D;

        double energyDensity = sizeEnergy * speedBoost * focus;
        // 动能标量按面积展开用于伤害/粒子/震屏反馈，并限制极值防止 500x 数值失控
        double kineticEnergy = energyDensity * Math.max(0.5D, contactAreaFactor);

        // 硬度门槛：击碎需要高于压裂更多的能量密度（确保硬岩先裂后碎、极硬块有真实阻挡感）
        double maxBreakHardness = energyDensity * 1.45D;
        double maxCrackHardness = energyDensity * 2.55D;
        return new ImpactProfile(
                kind, (float) clampedScale, impactSpeed, massFactor, contactAreaFactor,
                fallHeight, hitIndex, kineticEnergy, energyDensity,
                maxBreakHardness, maxCrackHardness, fatigueMul
        );
    }

    // ==================== 2. 方块真实硬度与抗爆抵抗评估 ====================

    /** 无论是否开启建筑保护均绝对禁止破坏的系统/基岩类方块。 */
    public static boolean isIndestructibleBlock(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.is(Blocks.BEDROCK)
                || state.is(Blocks.BARRIER)
                || state.is(Blocks.END_PORTAL_FRAME)
                || state.is(Blocks.REINFORCED_DEEPSLATE)
                || state.is(Blocks.COMMAND_BLOCK)
                || state.is(Blocks.CHAIN_COMMAND_BLOCK)
                || state.is(Blocks.REPEATING_COMMAND_BLOCK)
                || state.is(Blocks.STRUCTURE_BLOCK)
                || state.is(Blocks.JIGSAW)
                || state.is(Blocks.LIGHT)
                || state.is(BlockTags.WITHER_IMMUNE)
                || state.is(BlockTags.DRAGON_IMMUNE)
                || state.is(BlockTags.PORTALS)) {
            return true;
        }
        return state.getDestroySpeed(level, pos) < 0.0F;
    }

    /**
     * 评估单个方块面对本次撞击的综合抵抗属性。
     * 自动读取原版 {@code getDestroySpeed} 与 {@code getExplosionResistance}，兼顾所有模组方块。
     */
    public static BlockResistance evaluateBlock(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            ImpactProfile profile
    ) {
        if (isIndestructibleBlock(level, pos, state)) {
            return new BlockResistance(-1.0F, Float.MAX_VALUE, Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, true);
        }

        float hardness = Math.max(0.0F, state.getDestroySpeed(level, pos));
        float blast = 0.0F;
        try {
            blast = Math.max(0.0F, state.getBlock().getExplosionResistance());
        } catch (Exception ignored) {
            // 部分特殊方块未实现无参抗爆查询时退回纯硬度计算
        }

        // 综合硬度取破坏硬度与抗爆折算值的较大者（自然保护黑曜石 96、下界合金 96、远古残骸 96 等超高抗爆块）
        double effectiveHardness = Math.max(hardness, blast * BLAST_HARDNESS_FACTOR);
        // 脆性材质（玻璃/冰）受瞬间冲击时抵抗显著低于慢速徒手挖掘
        if (isBrittleMaterial(state)) {
            effectiveHardness *= 0.62D;
        } else if (state.is(BlockTags.LEAVES)) {
            effectiveHardness *= 0.45D;
        } else if (state.is(BlockTags.LOGS)) {
            effectiveHardness *= 0.90D;
        } else if (isLooseNaturalSoil(state)) {
            effectiveHardness *= 0.85D;
        }

        // 叠加连踩疲劳弱化（反复踩同一处会让结构松动，但绝对不可破坏块除外）
        effectiveHardness *= profile.fatigueMultiplier();

        // 计算完全击碎消耗与压裂最低门槛（随硬度平滑递增，保证泥土轻松穿透、岩石快速吸能停住）
        double breakCost = 0.22D + effectiveHardness * 0.68D;
        if (hardness <= 0.05F) {
            breakCost = 0.05D;
        }
        double crackThreshold = Math.max(0.10D, breakCost * 0.50D);

        return new BlockResistance(hardness, blast, effectiveHardness, breakCost, crackThreshold, false);
    }

    private static boolean isBrittleMaterial(BlockState state) {
        return state.getBlock() instanceof AbstractGlassBlock
                || state.is(Tags.Blocks.GLASS)
                || state.is(Tags.Blocks.GLASS_PANES)
                || state.is(Tags.Blocks.STAINED_GLASS)
                || state.is(Tags.Blocks.STAINED_GLASS_PANES)
                || state.is(Blocks.ICE)
                || state.is(Blocks.FROSTED_ICE)
                || state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.BLUE_ICE)
                || state.is(Blocks.GLOWSTONE)
                || state.is(Blocks.SEA_LANTERN);
    }

    private static boolean isLooseNaturalSoil(BlockState state) {
        return state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.SAND)
                || state.is(Blocks.RED_SAND)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.MUD)
                || state.is(Blocks.CLAY)
                || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.SOUL_SAND)
                || state.is(Blocks.SOUL_SOIL)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.MYCELIUM);
    }

    // ==================== 3. 压裂/降级过渡材质映射 ====================

    /**
     * 当本次撞击的能量足以「压裂」该方块但不足以「完全击碎」时，返回对应的受损过渡形态；
     * 若无明确过渡形态且不属于可击碎软块则返回 {@code null}（保持原样）。
     */
    @Nullable
    public static BlockState chooseCrackedState(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            RandomSource rng
    ) {
        if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM)) {
            BlockPos above = pos.above();
            boolean openTop = level.isLoaded(above) && level.getBlockState(above).isAir();
            return (openTop && rng.nextFloat() < 0.45F)
                    ? Blocks.DIRT_PATH.defaultBlockState()
                    : Blocks.COARSE_DIRT.defaultBlockState();
        }
        if (state.is(Blocks.DIRT) || state.is(Blocks.ROOTED_DIRT)) {
            return Blocks.COARSE_DIRT.defaultBlockState();
        }
        if (state.is(Blocks.PACKED_MUD)) {
            return Blocks.MUD.defaultBlockState();
        }
        if (state.is(Blocks.STONE)) {
            return rng.nextFloat() < 0.42F
                    ? Blocks.GRAVEL.defaultBlockState()
                    : Blocks.COBBLESTONE.defaultBlockState();
        }
        if (state.is(Blocks.COBBLESTONE)) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        if (state.is(Blocks.MOSSY_COBBLESTONE)) {
            return rng.nextFloat() < 0.55F
                    ? Blocks.COBBLESTONE.defaultBlockState()
                    : Blocks.GRAVEL.defaultBlockState();
        }
        if (state.is(Blocks.DEEPSLATE)) {
            return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        }
        if (state.is(Blocks.COBBLED_DEEPSLATE)) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        if (state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE) || state.is(Blocks.ANDESITE)
                || state.is(Blocks.TUFF) || state.is(Blocks.CALCITE) || state.is(Blocks.DRIPSTONE_BLOCK)) {
            return rng.nextFloat() < 0.55F
                    ? Blocks.GRAVEL.defaultBlockState()
                    : Blocks.COBBLESTONE.defaultBlockState();
        }
        if (state.is(Blocks.BLACKSTONE) || state.is(Blocks.BASALT) || state.is(Blocks.SMOOTH_BASALT)) {
            return Blocks.COBBLESTONE.defaultBlockState();
        }
        if (state.is(Blocks.NETHERRACK)) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        if (state.is(Blocks.SANDSTONE) || state.is(Blocks.CHISELED_SANDSTONE) || state.is(Blocks.CUT_SANDSTONE)) {
            return Blocks.SAND.defaultBlockState();
        }
        if (state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.CHISELED_RED_SANDSTONE) || state.is(Blocks.CUT_RED_SANDSTONE)) {
            return Blocks.RED_SAND.defaultBlockState();
        }
        if (state.is(Blocks.PRISMARINE_BRICKS) || state.is(Blocks.DARK_PRISMARINE)) {
            return Blocks.PRISMARINE.defaultBlockState();
        }
        if (state.is(Blocks.ICE)) {
            return Blocks.PACKED_ICE.defaultBlockState();
        }
        if (state.is(Blocks.PACKED_ICE)) {
            return Blocks.ICE.defaultBlockState();
        }
        if (state.is(Blocks.BLUE_ICE)) {
            return Blocks.PACKED_ICE.defaultBlockState();
        }
        if (state.is(Blocks.CLAY)) {
            return Blocks.MUD.defaultBlockState();
        }
        if (state.is(Blocks.STONE_BRICKS)) {
            return Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
        }
        if (state.is(Blocks.DEEPSLATE_BRICKS)) {
            return Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState();
        }
        if (state.is(Blocks.DEEPSLATE_TILES)) {
            return Blocks.CRACKED_DEEPSLATE_TILES.defaultBlockState();
        }
        if (state.is(Blocks.NETHER_BRICKS)) {
            return Blocks.CRACKED_NETHER_BRICKS.defaultBlockState();
        }
        if (state.is(Blocks.POLISHED_BLACKSTONE_BRICKS)) {
            return Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        }
        if (state.is(Blocks.SNOW_BLOCK)) {
            return Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4);
        }
        return null;
    }

    // ==================== 4. 地表平均硬度采样（供震屏与粒子反馈） ====================

    /**
     * 采样落点下方小范围地表的平均硬度系数，并映射为震感修正系数 {@code [0.78, 1.25]}：
     * 松软泥土/沙地/雪地略微吸收震动，坚硬岩石/深板岩/金属表面震感更干脆强烈。
     */
    public static float sampleSurfaceHardnessFactor(ServerLevel level, Vec3 impactPos) {
        if (level == null || impactPos == null) {
            return 1.0F;
        }
        int cx = Mth.floor(impactPos.x);
        int cy = Mth.floor(impactPos.y - 0.25D);
        int cz = Mth.floor(impactPos.z);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        double total = 0.0D;
        int samples = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                cursor.set(cx + dx, cy, cz + dz);
                if (!level.isLoaded(cursor)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                if (state.isAir() || !state.getFluidState().isEmpty()) {
                    cursor.setY(cy - 1);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    state = level.getBlockState(cursor);
                    if (state.isAir() || !state.getFluidState().isEmpty()) {
                        continue;
                    }
                }
                float h = state.getDestroySpeed(level, cursor);
                total += (h < 0.0F) ? 50.0D : Math.min(h, 50.0D);
                samples++;
            }
        }
        double avgHardness = (samples > 0) ? (total / samples) : DEFAULT_SURFACE_HARDNESS;
        // 硬度 0.5 -> ~0.88；硬度 1.5 -> ~1.00；硬度 3.0 -> ~1.10；硬度 >= 15 -> 1.25
        double mapped = 0.78D + Math.log1p(avgHardness) * 0.22D;
        return (float) Mth.clamp(mapped, 0.78D, 1.25D);
    }

    /**
     * 基于动能快照计算最大建议凿坑深度上限（实际深度还会被每列遭遇的方块硬度能量衰减提前终止）。
     */
    public static int computeMaxCarveDepth(
            ImpactProfile profile,
            GiantessDestructionEngine.DestructionLevel mode
    ) {
        if (mode == GiantessDestructionEngine.DestructionLevel.OFF
                || mode == GiantessDestructionEngine.DestructionLevel.SOFT) {
            return 0;
        }
        double effEnergy = profile.effectiveEnergyDensity(mode);
        double raw = Math.log1p(effEnergy * 1.15D) * 2.15D;
        int cap = switch (mode) {
            case FOOTPRINT -> 6;
            case COLLAPSE -> 8;
            case CATACLYSM -> 10;
            default -> 0;
        };
        if (profile.kind() == ImpactKind.HEAVY_LANDING && profile.fallHeight() >= profile.scale() * 0.5D) {
            cap = Math.min(12, cap + 2);
        }
        int depth = (int) Math.round(raw);
        if (mode.isAtLeast(GiantessDestructionEngine.DestructionLevel.COLLAPSE) && effEnergy >= 1.2D) {
            depth = Math.max(1, depth);
        }
        return Mth.clamp(depth, 0, cap);
    }
}
