package work.wstudio.gtsandbox.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractGlassBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.ConcretePowderBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.EnchantmentTableBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.GlazedTerracottaBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.Tags;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonEvents;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.network.S2CCameraShakePacket;

/**
 * 纯服务端巨足落地视听冲击、柔性地表印痕与建筑安全重踏破坏工具类。
 * 零客户端类引用，所有开关均支持运行时由 Forge Config / GUI / 指令实时热更新。
 */
public final class GiantessStompFeedback {

    public static volatile boolean enableCameraShake = true;
    public static volatile boolean enableParticles = true;
    public static volatile boolean enableFoliageTrample = true;
    public static volatile boolean enableHeavyDestruction = false;
    public static volatile boolean protectBuildings = true;

    private static final double TWO_PI = Math.PI * 2.0D;

    private GiantessStompFeedback() {
    }

    /**
     * 巨足踩实地面或踏入水体瞬间调用：统一派发冲击波粒子、低频相机震感与可选环境踩踏。
     */
    public static void emitFootImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater
    ) {
        emitFootImpact(level, giantess, footPos, scale, isJog, isStrideRun, isWater, 0.0D, 0.0D);
    }

    /**
     * 巨足踩实地面或踏入水体瞬间调用（携带真实水平速度与下落速度以精确驱动动能与硬度判定）。
     */
    public static void emitFootImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater,
            double horizSpeed,
            double downSpeed
    ) {
        if (level == null || footPos == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        float footR = Mth.clamp(clampedScale * 0.14F, 0.35F, 14.0F);
        StompImpactPhysics.ImpactProfile profile = StompImpactPhysics.forFootstep(
                clampedScale, isJog, isStrideRun, horizSpeed, downSpeed, isWater
        );
        float hardnessFactor = isWater ? 0.80F : StompImpactPhysics.sampleSurfaceHardnessFactor(level, footPos);
        double baseRefEnergy = Math.max(0.4D, 1.60D * Math.pow(Math.max(0.15D, clampedScale / 10.0D), 0.72D));
        float kineticRatio = (float) Mth.clamp(profile.kineticEnergy() / baseRefEnergy, 0.55D, 2.40D);

        if (enableParticles) {
            spawnImpactParticles(level, footPos, clampedScale, footR, isJog, isStrideRun, isWater);
        }

        if (enableCameraShake) {
            broadcastCameraShake(level, footPos, clampedScale, isJog, isStrideRun,
                    Mth.clamp(kineticRatio * hardnessFactor, 0.65F, 2.35F));
        }

        // 统一委托给分帧预算破坏与真实脚掌 OBB 轮廓脚印引擎（依据真实动能与方块硬度逐层衰减）
        GiantessDestructionEngine.enqueueFootprintDestruction(
                level, giantess, footPos, clampedScale, isJog, isStrideRun, isWater, profile
        );

        // 按踩踏伤害总开关、动能系数与 5 类目标开关结算脚底伤害
        StompDamageRules.applyFootStompDamage(
                level, giantess, footPos, clampedScale, footR, isJog, isStrideRun, isWater,
                Mth.clamp(kineticRatio * 0.90D + (hardnessFactor - 1.0F) * 0.35D, 0.60D, 2.40D)
        );
    }

    /**
     * 玩家下达「指哪踩哪 / 连续踩扁」重踏落地瞬间调用：
     * 派发强化冲击波、强相机震感、定点破坏（受 {@link GiantessDestructionEngine#directedStompFollowGlobal} 控制）与高倍率重击伤害。
     */
    public static void emitDirectedStompImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean heavyCrush,
            boolean isWater,
            @Nullable Entity priorityTarget
    ) {
        emitDirectedStompImpact(level, giantess, footPos, footYawDeg, scale, heavyCrush, 0.0D, 0, isWater, priorityTarget);
    }

    /**
     * 玩家下达「指哪踩哪 / 连续踩扁」重踏落地瞬间调用（携带真实落脚末速与连击序号以计算动能与硬度疲劳衰减）。
     */
    public static void emitDirectedStompImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float footYawDeg,
            float scale,
            boolean heavyCrush,
            double slamSpeed,
            int hitIndex,
            boolean isWater,
            @Nullable Entity priorityTarget
    ) {
        if (level == null || footPos == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        float footR = Mth.clamp(clampedScale * 0.16F, 0.55F, 18.0F);
        StompImpactPhysics.ImpactProfile profile = StompImpactPhysics.forDirectedStomp(
                clampedScale, heavyCrush, slamSpeed, hitIndex, isWater
        );
        float hardnessFactor = isWater ? 0.82F : StompImpactPhysics.sampleSurfaceHardnessFactor(level, footPos);
        double baseRefEnergy = Math.max(0.4D, 1.60D * Math.pow(Math.max(0.15D, clampedScale / 10.0D), 0.72D));
        float kineticRatio = (float) Mth.clamp(profile.kineticEnergy() / baseRefEnergy, 1.05D, 2.85D);

        if (enableParticles) {
            spawnImpactParticles(level, footPos, clampedScale, footR, true, true, isWater);
        }

        if (enableCameraShake) {
            float radius = Mth.clamp(32.0F + clampedScale * 5.2F, 36.0F, 1450.0F)
                    * Mth.clamp(0.88F + kineticRatio * 0.22F * hardnessFactor, 1.00F, 1.65F);
            float intensity = Mth.clamp(0.34F + clampedScale * 0.048F, 0.40F, 4.4F)
                    * Mth.clamp(0.80F + kineticRatio * 0.25F * hardnessFactor, 0.95F, 1.70F);
            broadcastCustomCameraShake(level, footPos, intensity, radius, heavyCrush ? 18 : 14);
        }

        GiantessDestructionEngine.enqueueDirectedFootStomp(
                level, giantess, footPos, footYawDeg, clampedScale, heavyCrush, isWater, profile
        );

        float forceMul = (heavyCrush ? 1.85F : 1.55F) * Mth.clamp(kineticRatio * 0.58F + 0.35F, 0.85F, 2.00F);
        StompDamageRules.applyDirectedImpactDamage(
                level, giantess, footPos, clampedScale, footR * 1.18F,
                forceMul, isWater, priorityTarget, GtsandboxAddonEvents.StompKind.DIRECTED_STOMP
        );
    }

    /**
     * 玩家下达「俯身手掌拍砸」命中瞬间调用：
     * 派发掌击冲击波、强相机震感、3D 球形砸碎+地表冲击坑与高倍率掌击伤害。
     */
    public static void emitDirectedPalmSlamImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 palmPos,
            float scale,
            boolean isWater,
            @Nullable Entity priorityTarget
    ) {
        emitDirectedPalmSlamImpact(level, giantess, palmPos, scale, 0.0D, 0.65F, isWater, priorityTarget);
    }

    /**
     * 玩家下达「俯身手掌拍砸」命中瞬间调用（携带真实挥拍末速与俯身质量系数）。
     */
    public static void emitDirectedPalmSlamImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 palmPos,
            float scale,
            double slamSpeed,
            float pitchFactor,
            boolean isWater,
            @Nullable Entity priorityTarget
    ) {
        if (level == null || palmPos == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        float slamRadius = Mth.clamp(clampedScale * 0.22F, 1.35F, 26.0F);
        StompImpactPhysics.ImpactProfile profile = StompImpactPhysics.forPalmSlam(
                clampedScale, slamSpeed, pitchFactor, isWater
        );
        float hardnessFactor = isWater ? 0.82F : StompImpactPhysics.sampleSurfaceHardnessFactor(level, palmPos);
        double baseRefEnergy = Math.max(0.4D, 1.60D * Math.pow(Math.max(0.15D, clampedScale / 10.0D), 0.72D));
        float kineticRatio = (float) Mth.clamp(profile.kineticEnergy() / baseRefEnergy, 0.90D, 2.50D);

        if (enableParticles) {
            spawnImpactParticles(level, palmPos, clampedScale, Math.min(slamRadius, 18.0F), true, true, isWater);
        }

        if (enableCameraShake) {
            float radius = Mth.clamp(30.0F + clampedScale * 4.8F, 32.0F, 1350.0F)
                    * Mth.clamp(0.85F + kineticRatio * 0.20F * hardnessFactor, 0.95F, 1.55F);
            float intensity = Mth.clamp(0.30F + clampedScale * 0.042F, 0.35F, 4.0F)
                    * Mth.clamp(0.78F + kineticRatio * 0.22F * hardnessFactor, 0.90F, 1.55F);
            broadcastCustomCameraShake(level, palmPos, intensity, radius, 15);
        }

        GiantessDestructionEngine.enqueueDirectedPalmSlam(level, palmPos, slamRadius, clampedScale, isWater, profile);

        float forceMul = 1.65F * Mth.clamp(kineticRatio * 0.55F + 0.35F, 0.85F, 1.85F);
        StompDamageRules.applyDirectedImpactDamage(
                level, giantess, palmPos, clampedScale, Math.min(slamRadius * 1.15F, 24.0F),
                forceMul, isWater, priorityTarget, GtsandboxAddonEvents.StompKind.PALM_SLAM
        );
    }

    /**
     * 高空坠落重击砸地瞬间调用：派发强化冲击波粒子、远距强震感、大范围局部冲击坑与坠落压伤。
     */
    public static void emitHeavyLandingImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 impactPos,
            float scale,
            float fallDistance,
            boolean isWater
    ) {
        emitHeavyLandingImpact(level, giantess, impactPos, scale, fallDistance, 0.0D, isWater);
    }

    /**
     * 高空坠落重击砸地瞬间调用（携带坠落高度与撞击瞬间垂直速度以精准估算势能转动能）。
     */
    public static void emitHeavyLandingImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 impactPos,
            float scale,
            float fallDistance,
            double impactSpeedY,
            boolean isWater
    ) {
        if (level == null || impactPos == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        StompImpactPhysics.ImpactProfile profile = StompImpactPhysics.forHeavyLanding(
                clampedScale, fallDistance, impactSpeedY, isWater
        );
        float hardnessFactor = isWater ? 0.78F : StompImpactPhysics.sampleSurfaceHardnessFactor(level, impactPos);
        double baseRefEnergy = Math.max(0.4D, 1.60D * Math.pow(Math.max(0.15D, clampedScale / 10.0D), 0.72D));
        float kineticRatio = (float) Mth.clamp(profile.kineticEnergy() / baseRefEnergy, 0.85D, 4.20D);
        float fallRatio = Mth.clamp(fallDistance / Math.max(6.0F, clampedScale * 0.65F), 0.35F, 2.8F);
        boolean heavy = fallDistance >= Math.max(6.0F, clampedScale * 0.42F) || kineticRatio >= 1.9F;
        float impactR = Mth.clamp(clampedScale * (0.20F + Math.min(0.32F, fallRatio * 0.14F + (kineticRatio - 1.0F) * 0.06F)), 1.0F, 52.0F);

        if (enableParticles) {
            spawnImpactParticles(level, impactPos, clampedScale, Math.min(impactR, 18.0F), true, heavy, isWater);
        }

        if (enableCameraShake) {
            float radius = Mth.clamp(28.0F + clampedScale * 4.8F, 30.0F, 1400.0F)
                    * Mth.clamp(0.90F + kineticRatio * 0.24F * hardnessFactor, 1.00F, 1.85F);
            float intensity = Mth.clamp(0.30F + clampedScale * 0.042F, 0.35F, 4.2F)
                    * Mth.clamp(0.85F + kineticRatio * 0.32F * hardnessFactor, 0.95F, 2.15F);
            int durationTicks = heavy ? Mth.clamp(16 + Math.round(kineticRatio * 2.5F), 16, 26) : 13;
            broadcastCustomCameraShake(level, impactPos, intensity, radius, durationTicks);
        }

        if (!isWater) {
            if (GiantessDestructionEngine.enableFullBodyDestruction) {
                GiantessDestructionEngine.enqueueLocalizedImpact(level, impactPos, impactR, clampedScale, heavy, profile);
            }
        } else if (GiantessDestructionEngine.destructionLevel == GiantessDestructionEngine.DestructionLevel.CATACLYSM
                && clampedScale >= 18.0F) {
            GiantessDestructionEngine.enqueueFootprintDestruction(
                    level, giantess, impactPos, clampedScale, true, heavy, true, profile
            );
        }

        StompDamageRules.applyFootStompDamage(
                level, giantess, impactPos, clampedScale, Math.min(impactR, 22.0F), true, heavy, isWater,
                Mth.clamp(kineticRatio * 0.95D, 0.85D, 3.40D), GtsandboxAddonEvents.StompKind.HEAVY_LANDING
        );
    }

    /**
     * 生活姿态（坐下 / 单膝 / 趴下 / 猫咪蜷缩睡觉）稳定落座瞬间调用：
     * 派发柔和贴地尘雾、沉稳微震与基于真实贴地 OBB 轮廓的全身地表压痕。
     */
    public static void emitPostureSettleImpact(
            ServerLevel level,
            GiantessDummyEntity giantess,
            int posture,
            boolean cliffEdgeSitting
    ) {
        if (level == null || giantess == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, giantess.getGiantessScale());
        Vec3 pos = giantess.position();
        boolean isWater = giantess.isInWater();
        float spreadR = Mth.clamp(clampedScale * 0.18F, 0.65F, 16.0F);

        if (enableParticles) {
            spawnImpactParticles(level, pos, clampedScale, spreadR, false, false, isWater);
        }

        if (enableCameraShake) {
            float radius = Mth.clamp(18.0F + clampedScale * 2.8F, 20.0F, 900.0F);
            float intensity = Mth.clamp(0.14F + clampedScale * 0.022F, 0.16F, 2.2F);
            broadcastCustomCameraShake(level, pos, intensity, radius, 9);
        }

        GiantessDestructionEngine.enqueuePostureSettleDestruction(level, giantess, posture, cliffEdgeSitting);
    }

    /**
     * 攀爬手掌扣紧岩壁瞬间调用：派发局部碎石粒子、极轻镜头微震与受保护的岩壁抓痕清理。
     */
    public static void emitClimbGripImpact(ServerLevel level, Vec3 handPos, float scale) {
        if (level == null || handPos == null) {
            return;
        }
        float clampedScale = Math.max(1.0F, scale);
        if (enableParticles) {
            BlockState groundState = sampleGroundState(level, handPos);
            BlockParticleOption dust = new BlockParticleOption(ParticleTypes.BLOCK, groundState);
            double viewRadius = Mth.clamp(48.0D + clampedScale * 2.5D, 64.0D, 640.0D);
            spawnLongRangeParticles(
                    level, dust,
                    handPos.x, handPos.y + 0.1D, handPos.z,
                    Math.min(10, 4 + Mth.floor(clampedScale * 0.08F)),
                    0.25D + clampedScale * 0.015D,
                    0.20D,
                    0.25D + clampedScale * 0.015D,
                    0.12D,
                    viewRadius * viewRadius
            );
        }

        if (enableCameraShake && clampedScale >= 6.0F) {
            float radius = Mth.clamp(14.0F + clampedScale * 1.8F, 16.0F, 520.0F);
            float intensity = Mth.clamp(0.08F + clampedScale * 0.012F, 0.09F, 1.2F);
            broadcastCustomCameraShake(level, handPos, intensity, radius, 6);
        }

        GiantessDestructionEngine.enqueueClimbGripDestruction(level, handPos, clampedScale);
    }

    // ==================== 1. 冲击波粒子 ====================

    private static void spawnImpactParticles(
            ServerLevel level,
            Vec3 footPos,
            float scale,
            float footR,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater
    ) {
        RandomSource rng = level.random;
        float sizeFactor = Mth.clamp((scale - 1.5F) / 98.5F, 0.0F, 1.0F);
        float paceBoost = isStrideRun ? 1.6F : (isJog ? 1.18F : 1.0F);

        // 远景可视距离随巨人尺度放大（最高 1200 格），确保远眺 100x~500x 破云泰坦时冲击环依然可见
        double viewRadius = Mth.clamp(64.0D + scale * 4.0D, 80.0D, 1200.0D);
        double maxViewDistSqr = viewRadius * viewRadius;

        if (isWater) {
            double surfaceY = findWaterSurfaceY(level, footPos, scale);
            int ringPoints = Mth.clamp(Math.round((8.0F + sizeFactor * 6.0F) * (isStrideRun ? 1.28F : 1.0F)), 8, 16);
            int splashPerPoint = isStrideRun ? 2 : 1;

            for (int i = 0; i < ringPoints; i++) {
                double angle = (TWO_PI * i / ringPoints) + (rng.nextDouble() - 0.5D) * 0.25D;
                double cos = Math.cos(angle);
                double sin = Math.sin(angle);
                double r = footR * (0.76D + rng.nextDouble() * 0.34D);
                double px = footPos.x + cos * r;
                double pz = footPos.z + sin * r;

                // 环形水花喷溅
                spawnLongRangeParticles(
                        level, ParticleTypes.SPLASH,
                        px, surfaceY + 0.15D, pz,
                        splashPerPoint,
                        0.12D + footR * 0.08D,
                        0.22D + sizeFactor * 0.65D * paceBoost,
                        0.12D + footR * 0.08D,
                        0.16D + sizeFactor * 0.24D,
                        maxViewDistSqr
                );

                // 气泡破裂
                if ((i & 1) == 0) {
                    spawnLongRangeParticles(
                            level, ParticleTypes.BUBBLE_POP,
                            px, surfaceY + 0.08D, pz,
                            1,
                            0.18D, 0.12D, 0.18D,
                            0.08D,
                            maxViewDistSqr
                    );
                }

                // 向外辐射的白色水雾环（count == 0 表示定向速度）
                if ((i % (isStrideRun ? 2 : 3)) == 0) {
                    double mistSpeed = (0.10D + sizeFactor * 0.22D) * paceBoost;
                    spawnLongRangeParticles(
                            level, ParticleTypes.CLOUD,
                            px, surfaceY + 0.22D, pz,
                            0,
                            cos * mistSpeed,
                            0.06D + sizeFactor * 0.14D,
                            sin * mistSpeed,
                            1.0D,
                            maxViewDistSqr
                    );
                }
            }
            return;
        }

        // 陆地冲击波环：脚下采样方块碎屑 + 向外扩散的尘浪与低空烟尘
        BlockState groundState = sampleGroundState(level, footPos);
        BlockParticleOption blockDust = new BlockParticleOption(ParticleTypes.BLOCK, groundState);
        boolean isSnowOrIce = groundState.is(Blocks.SNOW) || groundState.is(Blocks.SNOW_BLOCK)
                || groundState.is(Blocks.POWDER_SNOW) || groundState.is(Blocks.ICE)
                || groundState.is(Blocks.PACKED_ICE) || groundState.is(Blocks.BLUE_ICE);
        boolean isHardSurface = !isSnowOrIce
                && groundState.getDestroySpeed(level, BlockPos.containing(footPos.x, footPos.y - 0.25D, footPos.z)) >= 1.5F;

        int ringPoints = Mth.clamp(Math.round((8.0F + sizeFactor * 6.0F) * (isStrideRun ? 1.25F : 1.0F)), 8, 16);
        int debrisPerPoint = isStrideRun ? 2 : 1;
        double py = footPos.y + 0.12D;

        for (int i = 0; i < ringPoints; i++) {
            double angle = (TWO_PI * i / ringPoints) + (rng.nextDouble() - 0.5D) * 0.22D;
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double r = footR * (0.82D + rng.nextDouble() * 0.28D);
            double px = footPos.x + cos * r;
            double pz = footPos.z + sin * r;

            // 材质对应方块碎屑（~10~32 颗）
            spawnLongRangeParticles(
                    level, blockDust,
                    px, py, pz,
                    debrisPerPoint,
                    0.12D + footR * 0.06D,
                    0.12D + sizeFactor * 0.28D,
                    0.12D + footR * 0.06D,
                    0.14D + sizeFactor * 0.20D,
                    maxViewDistSqr
            );

            // 沿足缘径向扩散的冲击尘环（~4~8 颗）
            if ((i & 1) == 0) {
                double radialSpeed = (0.09D + sizeFactor * 0.20D) * paceBoost;
                ParticleOptions ringParticle = isSnowOrIce ? ParticleTypes.SNOWFLAKE : ParticleTypes.POOF;
                spawnLongRangeParticles(
                        level, ringParticle,
                        px, py + 0.06D, pz,
                        0,
                        cos * radialSpeed,
                        0.035D + sizeFactor * 0.065D,
                        sin * radialSpeed,
                        1.0D,
                        maxViewDistSqr
                );
            }

            // 坚硬石面/金属/砖石重踏时额外迸发少量贴地火星碎屑，区分松软泥土的闷尘手感
            if (isHardSurface && (scale >= 6.0F || isStrideRun) && (i % 4) == 0) {
                double sparkSpeed = (0.14D + sizeFactor * 0.22D) * paceBoost;
                spawnLongRangeParticles(
                        level, ParticleTypes.CRIT,
                        px, py + 0.08D, pz,
                        0,
                        cos * sparkSpeed,
                        0.08D + sizeFactor * 0.14D,
                        sin * sparkSpeed,
                        1.0D,
                        maxViewDistSqr
                );
            }

            // 中大体型或冲刺附加低空滞留尘雾（~3~6 颗）
            if ((scale >= 8.0F || isStrideRun) && (i % 3) == 0) {
                double driftSpeed = (0.04D + sizeFactor * 0.09D) * paceBoost;
                spawnLongRangeParticles(
                        level, ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        px, py + 0.16D, pz,
                        0,
                        cos * driftSpeed,
                        0.025D + sizeFactor * 0.045D,
                        sin * driftSpeed,
                        1.0D,
                        maxViewDistSqr
                );
            }
        }
    }

    private static <T extends ParticleOptions> void spawnLongRangeParticles(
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
            double maxViewDistSqr
    ) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) <= maxViewDistSqr) {
                level.sendParticles(player, particle, true, x, y, z, count, dx, dy, dz, speed);
            }
        }
    }

    private static BlockState sampleGroundState(ServerLevel level, Vec3 footPos) {
        BlockPos below = BlockPos.containing(footPos.x, footPos.y - 0.25D, footPos.z);
        if (level.isLoaded(below)) {
            BlockState state = level.getBlockState(below);
            if (!state.isAir() && state.getFluidState().isEmpty()) {
                return state;
            }
            BlockPos lower = below.below();
            if (level.isLoaded(lower)) {
                BlockState lowerState = level.getBlockState(lower);
                if (!lowerState.isAir() && lowerState.getFluidState().isEmpty()) {
                    return lowerState;
                }
            }
        }
        return Blocks.STONE.defaultBlockState();
    }

    private static double findWaterSurfaceY(ServerLevel level, Vec3 footPos, float scale) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(
                Mth.floor(footPos.x),
                Mth.floor(footPos.y),
                Mth.floor(footPos.z)
        );
        int maxScan = Mth.clamp(Mth.ceil(scale * 0.45F), 4, 16);
        int maxY = level.getMaxBuildHeight() - 1;
        for (int dy = 0; dy <= maxScan; dy++) {
            int y = cursor.getY();
            if (y > maxY) {
                break;
            }
            if (!level.isLoaded(cursor)) {
                break;
            }
            if (!level.getFluidState(cursor).is(FluidTags.WATER)) {
                return dy == 0 ? footPos.y : (double) y;
            }
            cursor.setY(y + 1);
        }
        return footPos.y;
    }

    // ==================== 2. 相机震感广播 ====================

    private static void broadcastCameraShake(
            ServerLevel level,
            Vec3 footPos,
            float scale,
            boolean isJog,
            boolean isStrideRun,
            float energyHardnessMul
    ) {
        float radius = Mth.clamp(22.0F + scale * 3.8F, 24.0F, 1200.0F)
                * (isStrideRun ? 1.45F : isJog ? 1.12F : 1.0F)
                * Mth.clamp(0.75F + energyHardnessMul * 0.25F, 0.80F, 1.55F);
        float intensity = Mth.clamp(0.18F + scale * 0.032F, 0.22F, 3.2F)
                * (isStrideRun ? 1.55F : isJog ? 1.15F : 0.85F)
                * Mth.clamp(energyHardnessMul, 0.70F, 1.75F);
        int durationTicks = isStrideRun ? 14 : 10;
        broadcastCustomCameraShake(level, footPos, intensity, radius, durationTicks);
    }

    private static void broadcastCustomCameraShake(
            ServerLevel level,
            Vec3 origin,
            float intensity,
            float radius,
            int durationTicks
    ) {
        S2CCameraShakePacket packet = new S2CCameraShakePacket(
                origin.x, origin.y, origin.z,
                intensity, radius, durationTicks
        );
        ModNetwork.CHANNEL.send(
                PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(
                        origin.x, origin.y, origin.z, radius, level.dimension())),
                packet
        );
    }

    // ==================== 3. 柔性野生植被/积雪印痕 ====================

    private static void trampleSoftFoliage(ServerLevel level, Vec3 footPos, float footR, boolean isStrideRun) {
        int radiusCeil = Mth.ceil(footR);
        double radiusSqr = (double) footR * (double) footR;
        int centerX = Mth.floor(footPos.x);
        int centerY = Mth.floor(footPos.y);
        int centerZ = Mth.floor(footPos.z);

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int minY = Math.max(level.getMinBuildHeight(), centerY - 1);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, centerY + 1);

        for (int dx = -radiusCeil; dx <= radiusCeil; dx++) {
            for (int dz = -radiusCeil; dz <= radiusCeil; dz++) {
                double distSqr = (dx + 0.5D - (footPos.x - centerX)) * (dx + 0.5D - (footPos.x - centerX))
                        + (dz + 0.5D - (footPos.z - centerZ)) * (dz + 0.5D - (footPos.z - centerZ));
                if (distSqr > radiusSqr) {
                    continue;
                }

                for (int y = maxY; y >= minY; y--) {
                    pos.set(centerX + dx, y, centerZ + dz);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!isSoftWildFoliage(state)) {
                        continue;
                    }
                    if (protectBuildings && isProtectedBuildingBlock(state)) {
                        continue;
                    }

                    // 保护建筑外墙上的装饰藤蔓
                    if (state.is(Blocks.VINE) && protectBuildings && isAttachedToProtectedBlock(level, pos)) {
                        continue;
                    }

                    // 积雪层压薄/清除，在雪地上留下清晰脚印而不乱刷雪球掉落
                    if (state.is(Blocks.SNOW) && state.hasProperty(SnowLayerBlock.LAYERS)) {
                        int layers = state.getValue(SnowLayerBlock.LAYERS);
                        int removeCount = isStrideRun ? 2 : 1;
                        if (layers > removeCount) {
                            level.setBlock(pos, state.setValue(SnowLayerBlock.LAYERS, layers - removeCount), Block.UPDATE_ALL);
                        } else {
                            level.removeBlock(pos, false);
                        }
                        continue;
                    }

                    // 双格高野草/高花：先清理配对半格再移除当前格，避免刷掉落物与音效泛滥
                    if (state.getBlock() instanceof DoublePlantBlock && state.hasProperty(DoublePlantBlock.HALF)) {
                        DoubleBlockHalf half = state.getValue(DoublePlantBlock.HALF);
                        BlockPos otherPos = (half == DoubleBlockHalf.LOWER) ? pos.above() : pos.below();
                        if (level.isLoaded(otherPos) && level.getBlockState(otherPos).is(state.getBlock())) {
                            level.setBlock(otherPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                        }
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                        continue;
                    }

                    level.removeBlock(pos, false);
                }
            }
        }
    }

    private static boolean isSoftWildFoliage(BlockState state) {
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
        return state.is(BlockTags.FLOWERS)
                && !state.is(Blocks.CHORUS_FLOWER)
                && !state.is(Blocks.SPORE_BLOSSOM);
    }

    // ==================== 4. 建筑安全重踏地形压陷（默认关闭） ====================

    private static void applyHeavyTerrainImprint(
            ServerLevel level,
            Vec3 footPos,
            float scale,
            float footR,
            boolean isStrideRun
    ) {
        double heavyR = footR * 0.75D;
        int radiusCeil = Mth.ceil(heavyR);
        double heavyRSqr = heavyR * heavyR;
        int centerX = Mth.floor(footPos.x);
        int centerY = Mth.floor(footPos.y);
        int centerZ = Mth.floor(footPos.z);
        int minSafeY = level.getMinBuildHeight() + 2;

        RandomSource rng = level.random;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int dx = -radiusCeil; dx <= radiusCeil; dx++) {
            for (int dz = -radiusCeil; dz <= radiusCeil; dz++) {
                double relX = (dx + 0.5D) - (footPos.x - centerX);
                double relZ = (dz + 0.5D) - (footPos.z - centerZ);
                double distSqr = relX * relX + relZ * relZ;
                if (distSqr > heavyRSqr) {
                    continue;
                }
                double distRatio = Math.sqrt(distSqr) / Math.max(0.001D, heavyR);

                // 每列每步最多向下处理最顶层 1 格，绝不单步深挖
                for (int y = centerY + 1; y >= centerY - 1; y--) {
                    if (y < minSafeY || y >= level.getMaxBuildHeight()) {
                        continue;
                    }
                    pos.set(centerX + dx, y, centerZ + dz);
                    if (!level.isLoaded(pos)) {
                        break;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir() || !state.getFluidState().isEmpty()) {
                        continue;
                    }

                    // 命中该列顶层实体方块，无论是否修改均终止该列扫描（每步 <= 1 格深度）
                    if (state.getDestroySpeed(level, pos) < 0.0F) {
                        break;
                    }
                    if (protectBuildings && isProtectedBuildingBlock(state)) {
                        break;
                    }

                    // 建筑支撑保护：若上方承载了受保护方块/农田/农作物，禁止破坏或塌陷下方基底
                    BlockPos abovePos = pos.above();
                    BlockState aboveState = level.isLoaded(abovePos) ? level.getBlockState(abovePos) : Blocks.AIR.defaultBlockState();
                    if (protectBuildings && isProtectedSupportDependent(aboveState)) {
                        break;
                    }

                    if (state.is(BlockTags.LEAVES)) {
                        // 保护玩家手摆树篱/装饰树叶 (PERSISTENT == true)
                        if (protectBuildings && state.hasProperty(LeavesBlock.PERSISTENT) && state.getValue(LeavesBlock.PERSISTENT)) {
                            break;
                        }
                        level.removeBlock(pos, false);
                        break;
                    }

                    if (isGrassSurfaceTerrain(state)) {
                        boolean deepCore = distRatio <= 0.55D && (isStrideRun || scale >= 38.0F);
                        if (deepCore && rng.nextFloat() < 0.55F && hasSafeSolidBaseBelow(level, pos)) {
                            level.removeBlock(pos, false);
                        } else {
                            BlockState compacted = (aboveState.isAir() && rng.nextFloat() < 0.45F)
                                    ? Blocks.DIRT_PATH.defaultBlockState()
                                    : Blocks.COARSE_DIRT.defaultBlockState();
                            level.setBlock(pos, compacted, Block.UPDATE_ALL);
                        }
                        break;
                    }

                    if (isLooseNaturalTerrain(state)) {
                        if (distRatio <= 0.60D) {
                            if (hasSafeSolidBaseBelow(level, pos)) {
                                level.removeBlock(pos, false);
                            } else if (state.is(Blocks.DIRT)) {
                                level.setBlock(pos, Blocks.COARSE_DIRT.defaultBlockState(), Block.UPDATE_ALL);
                            }
                        } else if (state.is(Blocks.DIRT)) {
                            level.setBlock(pos, Blocks.COARSE_DIRT.defaultBlockState(), Block.UPDATE_ALL);
                        } else if (rng.nextFloat() < 0.35F && hasSafeSolidBaseBelow(level, pos)) {
                            level.removeBlock(pos, false);
                        }
                        break;
                    }

                    // 遇到岩石或其他硬质方块直接停止
                    break;
                }
            }
        }
    }

    private static boolean isGrassSurfaceTerrain(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.MYCELIUM);
    }

    private static boolean isLooseNaturalTerrain(BlockState state) {
        return state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.SAND)
                || state.is(Blocks.RED_SAND)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.MUD)
                || state.is(Blocks.CLAY);
    }

    /**
     * 确保下方为非空气、非液体的实心承托，避免踩穿薄桥面、屋顶或洞穴顶板。
     */
    private static boolean hasSafeSolidBaseBelow(ServerLevel level, BlockPos pos) {
        BlockPos below = pos.below();
        if (!level.isLoaded(below)) {
            return false;
        }
        BlockState belowState = level.getBlockState(below);
        return !belowState.isAir()
                && belowState.getFluidState().isEmpty()
                && belowState.isFaceSturdy(level, below, Direction.UP);
    }

    private static boolean isProtectedSupportDependent(BlockState aboveState) {
        if (aboveState.isAir()) {
            return false;
        }
        return isProtectedBuildingBlock(aboveState)
                || aboveState.is(BlockTags.CROPS)
                || aboveState.is(Blocks.FARMLAND)
                || aboveState.getBlock() instanceof CropBlock;
    }

    private static boolean isAttachedToProtectedBlock(ServerLevel level, BlockPos pos) {
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = pos.relative(dir);
            if (level.isLoaded(neighbor) && isProtectedBuildingBlock(level.getBlockState(neighbor))) {
                return true;
            }
        }
        return false;
    }

    // ==================== 5. 严格建筑与设施方块保护判定 ====================

    /**
     * 判断方块是否属于建筑结构、人造装修、功能设施、农田或不可破坏方块。
     * 用于确保重踏或植被清理绝不误伤村庄、玩家基地与红石机关。
     */
    public static boolean isProtectedBuildingBlock(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }

        // 所有带方块实体（箱子、木桶、熔炉、床、告示牌、旗帜、钟、潜影盒、附魔台、信标、漏斗、刷怪笼等）
        if (state.hasBlockEntity()) {
            return true;
        }

        // 不可破坏与高价值关键结构
        if (state.is(Blocks.BEDROCK)
                || state.is(Blocks.OBSIDIAN)
                || state.is(Blocks.CRYING_OBSIDIAN)
                || state.is(Blocks.REINFORCED_DEEPSLATE)
                || state.is(Blocks.BARRIER)
                || state.is(Blocks.END_PORTAL_FRAME)
                || state.is(BlockTags.WITHER_IMMUNE)
                || state.is(BlockTags.DRAGON_IMMUNE)
                || state.is(BlockTags.PORTALS)
                || state.is(Tags.Blocks.OBSIDIAN)) {
            return true;
        }

        // 常见建筑、装修、农田、容器与红石标签
        if (state.is(BlockTags.PLANKS)
                || state.is(BlockTags.BAMBOO_BLOCKS)
                || state.is(BlockTags.STONE_BRICKS)
                || state.is(Tags.Blocks.COBBLESTONE)
                || state.is(Tags.Blocks.GLASS)
                || state.is(Tags.Blocks.GLASS_PANES)
                || state.is(Tags.Blocks.STAINED_GLASS)
                || state.is(Tags.Blocks.STAINED_GLASS_PANES)
                || state.is(BlockTags.DOORS)
                || state.is(BlockTags.TRAPDOORS)
                || state.is(BlockTags.FENCES)
                || state.is(BlockTags.FENCE_GATES)
                || state.is(Tags.Blocks.FENCES)
                || state.is(Tags.Blocks.FENCE_GATES)
                || state.is(BlockTags.STAIRS)
                || state.is(BlockTags.SLABS)
                || state.is(BlockTags.WALLS)
                || state.is(Tags.Blocks.CHESTS)
                || state.is(Tags.Blocks.BARRELS)
                || state.is(Tags.Blocks.BOOKSHELVES)
                || state.is(Tags.Blocks.STORAGE_BLOCKS)
                || state.is(BlockTags.BEDS)
                || state.is(BlockTags.BANNERS)
                || state.is(BlockTags.ALL_SIGNS)
                || state.is(BlockTags.WOOL)
                || state.is(BlockTags.WOOL_CARPETS)
                || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.ANVIL)
                || state.is(BlockTags.RAILS)
                || state.is(BlockTags.BUTTONS)
                || state.is(BlockTags.PRESSURE_PLATES)
                || state.is(BlockTags.SHULKER_BOXES)
                || state.is(BlockTags.CAMPFIRES)
                || state.is(BlockTags.CANDLES)
                || state.is(BlockTags.FLOWER_POTS)
                || state.is(BlockTags.CAULDRONS)
                || state.is(BlockTags.BEEHIVES)
                || state.is(BlockTags.CROPS)) {
            return true;
        }

        Block block = state.getBlock();

        // 类型继承判定（同时覆盖原版与绝大多数模组建筑方块）
        if (block instanceof DoorBlock
                || block instanceof TrapDoorBlock
                || block instanceof FenceBlock
                || block instanceof FenceGateBlock
                || block instanceof StairBlock
                || block instanceof SlabBlock
                || block instanceof WallBlock
                || block instanceof BedBlock
                || block instanceof TorchBlock
                || block instanceof LanternBlock
                || block instanceof AbstractBannerBlock
                || block instanceof SignBlock
                || block instanceof AbstractGlassBlock
                || block instanceof IronBarsBlock
                || block instanceof FarmBlock
                || block instanceof CropBlock
                || block instanceof BaseRailBlock
                || block instanceof CarpetBlock
                || block instanceof GlazedTerracottaBlock
                || block instanceof ConcretePowderBlock
                || block instanceof RedStoneWireBlock
                || block instanceof DiodeBlock
                || block instanceof ButtonBlock
                || block instanceof BasePressurePlateBlock
                || block instanceof LeverBlock
                || block instanceof CraftingTableBlock
                || block instanceof EnchantmentTableBlock
                || block instanceof AnvilBlock
                || block instanceof BellBlock
                || block instanceof FlowerPotBlock
                || block instanceof LadderBlock
                || block instanceof ChainBlock) {
            return true;
        }

        // 显式砖石、工作站、照明与红石方块
        if (state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.MOSSY_COBBLESTONE)
                || state.is(Blocks.COBBLED_DEEPSLATE)
                || state.is(Blocks.BRICKS)
                || state.is(Blocks.NETHER_BRICKS)
                || state.is(Blocks.RED_NETHER_BRICKS)
                || state.is(Blocks.MUD_BRICKS)
                || state.is(Blocks.PRISMARINE_BRICKS)
                || state.is(Blocks.END_STONE_BRICKS)
                || state.is(Blocks.DEEPSLATE_BRICKS)
                || state.is(Blocks.POLISHED_BLACKSTONE_BRICKS)
                || state.is(Blocks.QUARTZ_BRICKS)
                || state.is(Blocks.BOOKSHELF)
                || state.is(Blocks.CRAFTING_TABLE)
                || state.is(Blocks.CARTOGRAPHY_TABLE)
                || state.is(Blocks.FLETCHING_TABLE)
                || state.is(Blocks.SMITHING_TABLE)
                || state.is(Blocks.LOOM)
                || state.is(Blocks.STONECUTTER)
                || state.is(Blocks.GRINDSTONE)
                || state.is(Blocks.SCAFFOLDING)
                || state.is(Blocks.REDSTONE_BLOCK)
                || state.is(Blocks.REDSTONE_LAMP)
                || state.is(Blocks.PISTON)
                || state.is(Blocks.STICKY_PISTON)
                || state.is(Blocks.OBSERVER)
                || state.is(Blocks.NOTE_BLOCK)
                || state.is(Blocks.TNT)
                || state.is(Blocks.GLOWSTONE)
                || state.is(Blocks.SEA_LANTERN)
                || state.is(Blocks.HAY_BLOCK)
                || state.is(Blocks.FARMLAND)) {
            return true;
        }

        // 注册名兜底（覆盖全部 16 色混凝土、精加工石材、去皮/加工木材与常见建筑模组方块）
        ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
        if (key != null) {
            String path = key.getPath();
            if (path.contains("concrete")
                    || path.contains("brick")
                    || path.contains("planks")
                    || path.contains("terracotta")
                    || path.contains("glazed")
                    || path.contains("stripped_")
                    || path.endsWith("_wood")
                    || path.contains("polished_")
                    || path.contains("chiseled_")
                    || path.contains("cut_")
                    || path.contains("smooth_")
                    || path.contains("quartz")
                    || path.contains("purpur")
                    || path.contains("lantern")
                    || path.contains("torch")
                    || path.contains("glass")
                    || path.contains("carpet")
                    || path.contains("wool")
                    || path.contains("bookshelf")
                    || path.contains("redstone")
                    || path.contains("piston")
                    || path.contains("rail")
                    || path.contains("lamp")
                    || path.contains("copper")
                    || path.contains("anvil")
                    || path.contains("furnace")
                    || path.contains("chest")
                    || path.contains("barrel")
                    || path.contains("sign")
                    || path.contains("bed")
                    || path.contains("banner")
                    || path.contains("table")
                    || path.contains("stair")
                    || path.contains("slab")
                    || path.contains("wall")
                    || path.contains("fence")
                    || path.contains("door")
                    || path.contains("gate")) {
                return true;
            }
        }

        return false;
    }
}
