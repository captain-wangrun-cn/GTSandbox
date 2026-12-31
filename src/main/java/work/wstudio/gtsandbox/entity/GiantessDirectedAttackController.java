package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessRigProportions;

import java.util.UUID;

/**
 * 巨大娘「指哪踩哪 / 连续踩扁 / 俯身掌拍」定点破坏状态机与 3D 2-Bone IK 动作控制器（纯服务端逻辑）。
 * <p>
 * 状态流转：
 * <ol>
 *   <li>{@code PHASE_APPROACH}：通过宏观 A* 与步态引擎走近/追踪目标（支持实时追踪移动中的生物）；</li>
 *   <li>{@code PHASE_ALIGN}：刹车并转身正对目标点；</li>
 *   <li>{@code PHASE_WINDUP}：单腿高抬悬停蓄力（或右臂高举蓄力），低头紧盯目标、双臂配重稳重心；</li>
 *   <li>{@code PHASE_SLAM}：爆发加速踏下/拍砸，触地瞬间派发冲击反馈与分帧破坏；</li>
 *   <li>{@code PHASE_HOLD}：踩实/压手短暂压迫停顿；连踩模式保持同一只脚原地重复高抬猛踩同一目标点直到夷平或击杀目标；</li>
 *   <li>{@code PHASE_RECOVER}：平滑收势回正站姿并无缝交还双脚坐标给步态控制器。</li>
 * </ol>
 */
public final class GiantessDirectedAttackController {

    public static final int MODE_NONE = 0;
    public static final int MODE_STOMP_SINGLE = 1;
    public static final int MODE_STOMP_MULTI = 2;
    public static final int MODE_PALM_SLAM = 3;

    public static final int PHASE_IDLE = 0;
    public static final int PHASE_APPROACH = 1;
    public static final int PHASE_ALIGN = 2;
    public static final int PHASE_WINDUP = 3;
    public static final int PHASE_SLAM = 4;
    public static final int PHASE_HOLD = 5;
    public static final int PHASE_RECOVER = 6;

    private static final int MAX_APPROACH_TICKS = 480;
    private static final int MAX_ALIGN_TICKS = 28;
    private static final int MAX_MULTI_STOMPS_BLOCK = 4;
    private static final int MAX_MULTI_STOMPS_ENTITY = 6;

    /**
     * 定点打击阶段（蓄力 / 下砸 / 压实 / 收势）输出的全身姿态帧。
     */
    public record AttackPose(
            float pelvisOffsetPx,
            float pelvisShiftXPx,
            float torsoPitchDeg,
            float torsoRollDeg,
            float lockedBodyYawDeg,
            float leftLegUpX, float leftLegUpY, float leftLegUpZ, float leftLegLowX,
            float rightLegUpX, float rightLegUpY, float rightLegUpZ, float rightLegLowX,
            float leftArmWalkX, float leftArmWalkZ, float leftArmWalkLowX,
            float rightArmWalkX, float rightArmWalkZ, float rightArmWalkLowX,
            boolean useRightArmIk,
            float rightArmIkWeight,
            float rightArmIkX, float rightArmIkY, float rightArmIkLowX,
            float headWatchWeight,
            float headWatchPitchDeg,
            float headWatchYawDeg,
            float leftFootGroundWeight,
            float rightFootGroundWeight,
            float leftFootSwingPitchDeg,
            float rightFootSwingPitchDeg,
            boolean fastSlamJoints,
            @Nullable Vec3 impactPos,
            boolean impactIsPalm,
            boolean impactIsHeavyCrush,
            double impactSpeed,
            int impactHitIndex,
            float impactPitchFactor,
            @Nullable Entity impactTargetEntity,
            boolean finished,
            Vec3 finalLeftFootWorld,
            Vec3 finalRightFootWorld
    ) {
    }

    private int mode = MODE_NONE;
    private int phase = PHASE_IDLE;
    private int phaseTicks = 0;
    private int totalApproachTicks = 0;

    private Vec3 anchorTargetPos = Vec3.ZERO;
    private Vec3 activeStrikePos = Vec3.ZERO;
    @Nullable
    private UUID targetEntityUuid = null;
    private int targetEntityId = -1;

    private boolean useLeftFoot = false;
    private int completedHits = 0;
    private int maxHits = 1;
    private float lockedYawDeg = 0.0F;
    private boolean hasCustomYaw = false;
    private float customYawDeg = 0.0F;

    private Vec3 leftFootAnchorWorld = Vec3.ZERO;
    private Vec3 rightFootAnchorWorld = Vec3.ZERO;
    private Vec3 strikeFootStartWorld = Vec3.ZERO;
    private Vec3 smoothedPalmWorld = Vec3.ZERO;

    public static String getModeDisplayName(int mode) {
        return switch (mode) {
            case MODE_STOMP_SINGLE -> "定点重踏";
            case MODE_STOMP_MULTI -> "连续踩扁";
            case MODE_PALM_SLAM -> "俯身掌拍";
            default -> "无";
        };
    }

    /** 返回定向袭击模式显示名的本地化键。 */
    public static String getModeTranslationKey(int mode) {
        return switch (mode) {
            case MODE_STOMP_SINGLE -> "gtsandbox.attack.stomp_single";
            case MODE_STOMP_MULTI -> "gtsandbox.attack.stomp_multi";
            case MODE_PALM_SLAM -> "gtsandbox.attack.palm_slam";
            default -> "gtsandbox.attack.none";
        };
    }

    public boolean isActive() {
        return this.mode != MODE_NONE && this.phase != PHASE_IDLE;
    }

    public boolean isApproaching() {
        return this.isActive() && this.phase == PHASE_APPROACH;
    }

    public boolean isOverridingPose() {
        return this.isActive() && this.phase >= PHASE_WINDUP;
    }

    public boolean isInFastSlam() {
        return this.isActive() && this.phase == PHASE_SLAM;
    }

    public int getMode() {
        return this.mode;
    }

    public int getPhase() {
        return this.phase;
    }

    public Vec3 getActiveTargetPos() {
        return this.activeStrikePos;
    }

    @Nullable
    public UUID getTargetEntityUuid() {
        return this.targetEntityUuid;
    }

    public int getTargetEntityId() {
        return this.targetEntityId;
    }

    public boolean hasCustomYaw() {
        return this.hasCustomYaw;
    }

    public float getCustomYawDeg() {
        return this.customYawDeg;
    }

    /**
     * 启动一次新的定点破坏指令（支持方块坐标或实体追踪）。
     */
    public void start(int attackMode, Vec3 targetPos, @Nullable Entity targetEntity) {
        this.start(attackMode, targetPos, targetEntity, false, 0.0F);
    }

    /**
     * 启动一次新的定点破坏指令，可选指定落脚/掌拍的目标朝向角（degrees，匹配 {@code yBodyRot}）。
     */
    public void start(int attackMode, Vec3 targetPos, @Nullable Entity targetEntity,
                      boolean useCustomYaw, float yawDeg) {
        this.mode = Mth.clamp(attackMode, MODE_STOMP_SINGLE, MODE_PALM_SLAM);
        this.phase = PHASE_APPROACH;
        this.phaseTicks = 0;
        this.totalApproachTicks = 0;
        this.anchorTargetPos = targetPos;
        this.activeStrikePos = targetPos;
        this.targetEntityUuid = targetEntity != null ? targetEntity.getUUID() : null;
        this.targetEntityId = targetEntity != null ? targetEntity.getId() : -1;
        this.completedHits = 0;
        this.maxHits = (this.mode == MODE_STOMP_MULTI)
                ? (targetEntity != null ? MAX_MULTI_STOMPS_ENTITY : MAX_MULTI_STOMPS_BLOCK)
                : 1;
        this.useLeftFoot = false;
        this.hasCustomYaw = useCustomYaw && Float.isFinite(yawDeg);
        this.customYawDeg = this.hasCustomYaw ? Mth.wrapDegrees(yawDeg) : 0.0F;
    }

    public void cancel() {
        this.mode = MODE_NONE;
        this.phase = PHASE_IDLE;
        this.phaseTicks = 0;
        this.totalApproachTicks = 0;
        this.targetEntityUuid = null;
        this.targetEntityId = -1;
        this.completedHits = 0;
        this.hasCustomYaw = false;
        this.customYawDeg = 0.0F;
    }

    /**
     * 计算指定自定义朝向时巨娘应当站立的进近坐标（位于落点后方 {@code stopDist} 处）。
     */
    public Vec3 getApproachStandPos(float scale) {
        if (!this.hasCustomYaw) {
            return this.activeStrikePos;
        }
        double stopDist = this.getApproachStopDistance(scale);
        float yawRad = this.customYawDeg * Mth.DEG_TO_RAD;
        double fwdX = -Mth.sin(yawRad);
        double fwdZ = Mth.cos(yawRad);
        return new Vec3(
                this.activeStrikePos.x - fwdX * stopDist,
                this.activeStrikePos.y,
                this.activeStrikePos.z - fwdZ * stopDist
        );
    }

    /**
     * 计算当前模式下的理想停步与最大打击水平半径。
     */
    public double getApproachStopDistance(float scale) {
        if (this.mode == MODE_PALM_SLAM) {
            return Mth.clamp(scale * 0.48D, 1.5D, 180.0D);
        }
        return Mth.clamp(scale * 0.30D, 1.1D, 120.0D);
    }

    public double getStrikeReachDistance(float scale) {
        if (this.mode == MODE_PALM_SLAM) {
            return Mth.clamp(scale * 0.78D, 3.0D, 260.0D);
        }
        return Mth.clamp(scale * 0.56D, 2.5D, 190.0D);
    }

    /**
     * 解析当前追踪的目标实体（若已死亡/跨维/卸载则返回 null）。
     */
    @Nullable
    public Entity resolveTrackedEntity(ServerLevel level) {
        if (this.targetEntityUuid == null) {
            return null;
        }
        Entity ent = level.getEntity(this.targetEntityUuid);
        if (ent != null && ent.isAlive() && !ent.isSpectator()) {
            this.targetEntityId = ent.getId();
            return ent;
        }
        return null;
    }

    /**
     * 每服务端 tick 推进状态机：
     * - 接近与转向对齐阶段返回 {@code null}（由步态控制器平滑驱动正常行走与单腿转髋）；
     * - 蓄力 / 下砸 / 压实 / 收势阶段返回完整 {@link AttackPose} 直接接管骨骼 IK。
     */
    @Nullable
    public AttackPose tick(
            ServerLevel level,
            GiantessDummyEntity entity,
            BipedalGaitController gait
    ) {
        if (!this.isActive()) {
            return null;
        }

        float scale = entity.getGiantessScale();
        Entity tracked = this.resolveTrackedEntity(level);

        // 若锁定了实体但目标已经死亡或彻底消失，直接收势结束
        if (this.targetEntityUuid != null && tracked == null) {
            if (this.phase >= PHASE_WINDUP && this.phase < PHASE_RECOVER) {
                this.enterPhase(PHASE_RECOVER);
            } else {
                this.cancel();
                return null;
            }
        }

        // 实时刷新追踪实体坐标（在接近、对齐与蓄力前半段持续跟瞄移动生物）
        if (tracked != null && (this.phase == PHASE_APPROACH || this.phase == PHASE_ALIGN
                || (this.phase == PHASE_WINDUP && this.phaseTicks <= 7))) {
            double aimY = (this.mode == MODE_PALM_SLAM)
                    ? tracked.getY() + tracked.getBbHeight() * 0.45D
                    : tracked.getY();
            this.anchorTargetPos = new Vec3(tracked.getX(), aimY, tracked.getZ());
            this.activeStrikePos = this.anchorTargetPos;
        }

        double dx = this.activeStrikePos.x - entity.getX();
        double dz = this.activeStrikePos.z - entity.getZ();
        double horizDist = Math.hypot(dx, dz);
        float faceYaw = horizDist > 0.25D
                ? (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F
                : entity.yBodyRot;
        float desiredYaw = this.hasCustomYaw ? this.customYawDeg : faceYaw;
        double strikeReach = this.getStrikeReachDistance(scale);

        this.phaseTicks++;

        // ==================== 阶段 1：走近/追踪目标 ====================
        if (this.phase == PHASE_APPROACH) {
            this.totalApproachTicks++;
            boolean arrived;
            if (this.hasCustomYaw) {
                Vec3 standPos = this.getApproachStandPos(scale);
                double standDist = Math.hypot(standPos.x - entity.getX(), standPos.z - entity.getZ());
                arrived = standDist <= Math.max(1.25D, scale * 0.22D);
            } else {
                arrived = horizDist <= strikeReach;
            }
            boolean stuckCloseEnough = entity.getMacroLocomotion().getStuckTicks() >= 28
                    && horizDist <= strikeReach * 1.45D;
            if (arrived || stuckCloseEnough) {
                this.lockedYawDeg = desiredYaw;
                entity.setDeltaMovement(0.0D, Math.min(entity.getDeltaMovement().y, 0.0D), 0.0D);
                this.enterPhase(PHASE_ALIGN);
            } else if (this.totalApproachTicks >= MAX_APPROACH_TICKS) {
                this.cancel();
            }
            return null;
        }

        // ==================== 阶段 2：停步转身正对目标或自定义踩踏方向 ====================
        if (this.phase == PHASE_ALIGN) {
            // 若移动目标在转向期间跑远，立即重新追击
            if (tracked != null && horizDist > strikeReach * 1.25D) {
                this.enterPhase(PHASE_APPROACH);
                return null;
            }
            this.lockedYawDeg = desiredYaw;
            entity.setDesiredMoveBodyYaw(desiredYaw);
            Vec3 curVel = entity.getDeltaMovement();
            entity.setDeltaMovement(curVel.x * 0.40D, curVel.y, curVel.z * 0.40D);

            // 头部先转过去盯紧目标
            this.aimHeadAtTarget(entity, this.activeStrikePos);

            float yawErr = Math.abs(Mth.wrapDegrees(desiredYaw - entity.yBodyRot));
            if (yawErr <= 24.0F || this.phaseTicks >= MAX_ALIGN_TICKS) {
                this.beginStrikeCycle(entity, gait, tracked, true);
            }
            return null;
        }

        // ==================== 阶段 3 ~ 6：由本控制器直接驱动全身 IK 打击动作 ====================
        Vec3 curVel = entity.getDeltaMovement();
        entity.setDeltaMovement(curVel.x * 0.25D, Math.min(curVel.y, 0.0D), curVel.z * 0.25D);

        if (this.mode == MODE_PALM_SLAM) {
            return this.tickPalmSlamPose(entity, tracked);
        }
        return this.tickFootStompPose(level, entity, gait, tracked);
    }

    private void beginStrikeCycle(
            GiantessDummyEntity entity,
            BipedalGaitController gait,
            @Nullable Entity tracked,
            boolean syncFeetFromGait
    ) {
        if (syncFeetFromGait
                || this.leftFootAnchorWorld.lengthSqr() < 0.01D
                || this.rightFootAnchorWorld.lengthSqr() < 0.01D) {
            this.leftFootAnchorWorld = gait.getLeftFootWorldPos();
            this.rightFootAnchorWorld = gait.getRightFootWorldPos();
            if (this.leftFootAnchorWorld.lengthSqr() < 0.01D || this.rightFootAnchorWorld.lengthSqr() < 0.01D) {
                this.leftFootAnchorWorld = GiantessKinematics.modelPxToWorld(entity, 2.2D, 0.0D, 0.0D);
                this.rightFootAnchorWorld = GiantessKinematics.modelPxToWorld(entity, -2.2D, 0.0D, 0.0D);
            }
        }

        // 选取起脚侧：仅在第一脚时选离目标更近的一只脚，后续连踩始终固定用同一只脚踩同一点
        if (this.completedHits == 0) {
            Vec3 localPx = GiantessKinematics.worldToModelPx(entity, this.anchorTargetPos);
            this.useLeftFoot = localPx.x >= 0.0D;
        }

        this.activeStrikePos = this.computeStrikePointForHit(entity, tracked);
        this.strikeFootStartWorld = this.useLeftFoot ? this.leftFootAnchorWorld : this.rightFootAnchorWorld;
        this.smoothedPalmWorld = entity.getRightGrabAnchorWorld().lengthSqr() > 0.01D
                ? entity.getRightGrabAnchorWorld()
                : GiantessKinematics.modelPxToWorld(entity, -5.5D, 14.0D, -2.0D);
        this.enterPhase(PHASE_WINDUP);
    }

    /**
     * 为当前这一击计算精确落点：
     * - 追踪生物时直指生物当前位置；
     * - 定点重踏/连踩/掌拍统一瞄准选定的同一个目标点（连踩随方块压碎自动刷新地表高度）。
     */
    private Vec3 computeStrikePointForHit(GiantessDummyEntity entity, @Nullable Entity tracked) {
        if (tracked != null) {
            double y = (this.mode == MODE_PALM_SLAM)
                    ? tracked.getY() + tracked.getBbHeight() * 0.45D
                    : tracked.getY();
            return new Vec3(tracked.getX(), y, tracked.getZ());
        }
        if (this.mode == MODE_STOMP_MULTI && this.completedHits > 0) {
            double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                    entity.level(), this.anchorTargetPos.x, this.anchorTargetPos.z,
                    this.anchorTargetPos.y + 3.0D, entity.getGiantessScale());
            return new Vec3(this.anchorTargetPos.x, groundY, this.anchorTargetPos.z);
        }
        return this.anchorTargetPos;
    }

    // ==================== 单脚重踏 / 连续踩扁 3D 2-Bone Leg IK ====================

    private AttackPose tickFootStompPose(
            ServerLevel level,
            GiantessDummyEntity entity,
            BipedalGaitController gait,
            @Nullable Entity tracked
    ) {
        float scale = entity.getGiantessScale();
        GiantessRigProportions rig = entity.getRigProportions();
        double unit = scale / 16.0D;
        float sizeT = Mth.clamp((scale - 8.0F) / 60.0F, 0.0F, 1.0F);

        int windupDur = Math.round(Mth.lerp(sizeT, 12.0F, 18.0F));
        int slamDur = Math.round(Mth.lerp(sizeT, 4.0F, 6.0F));
        int holdDur = (this.mode == MODE_STOMP_MULTI && this.completedHits + 1 < this.maxHits) ? 6 : 11;
        int recoverDur = 7;

        // 将落点钳制到单脚自然可达的前方打击区，允许单脚直踩身体正中选点
        Vec3 rawTargetPx = GiantessKinematics.worldToModelPx(entity, this.activeStrikePos);
        double sideSign = this.useLeftFoot ? 1.0D : -1.0D;
        double clampedTargetX = this.useLeftFoot
                ? Mth.clamp(rawTargetPx.x, -0.6D, 5.8D)
                : Mth.clamp(rawTargetPx.x, -5.8D, 0.6D);
        double clampedTargetZ = Mth.clamp(rawTargetPx.z, -9.8D, 2.2D);
        double clampedTargetY = Mth.clamp(rawTargetPx.y, -2.6D, 4.2D);
        Vec3 strikeLandPx = new Vec3(clampedTargetX, clampedTargetY, clampedTargetZ);
        Vec3 strikeLandWorld = GiantessKinematics.modelPxToWorld(entity, strikeLandPx);

        // 悬停蓄力顶点：在目标正上方高高抬起，带来强烈的压迫感与滞空停顿
        double hoverLiftPx = Math.min(rig.hipY() * 0.62D, 7.6D);
        Vec3 strikeHoverPx = new Vec3(clampedTargetX * 0.92D, Math.max(clampedTargetY + hoverLiftPx, hoverLiftPx), clampedTargetZ * 0.88D);
        Vec3 strikeStartPx = GiantessKinematics.worldToModelPx(entity, this.strikeFootStartWorld);

        Vec3 activeFootPx;
        float pelvisOffsetPx;
        float pelvisShiftXPx;
        float torsoPitchDeg;
        float torsoRollDeg;
        float armSpread;
        boolean fastSlam = false;
        @Nullable Vec3 impactPos = null;
        double impactSpeed = 0.0D;
        int impactHitIndex = Math.max(0, this.completedHits);
        boolean finished = false;

        // 支撑脚向对侧微移承重
        double stanceSideSign = -sideSign;

        if (this.phase == PHASE_WINDUP) {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, windupDur), 0.0F, 1.0F);
            float load = GiantessMotion.ease(t, 0.0F, 0.39F);
            float crouch = GiantessMotion.beat(t, 0, 0.17F, 0.23F, 0.53F);
            float lift = GiantessMotion.ease(t, 0.14F, 0.76F);
            float aim = GiantessMotion.ease(t, 0.28F, 0.87F);
            Vec3 travel = strikeStartPx.lerp(strikeHoverPx, aim);
            activeFootPx = new Vec3(travel.x, Mth.lerp(lift, strikeStartPx.y, strikeHoverPx.y), travel.z);
            pelvisOffsetPx = -0.6F * load - 1.0F * crouch;
            pelvisShiftXPx = (float) (stanceSideSign * 1.65D * load);
            torsoPitchDeg = 10.5F * lift - 7.0F * crouch;
            torsoRollDeg = (float) (stanceSideSign * 7.5D * load);
            armSpread = GiantessMotion.ease(t, 0.09F, 0.64F);

            if (this.phaseTicks >= windupDur) {
                this.enterPhase(PHASE_SLAM);
            }
        } else if (this.phase == PHASE_SLAM) {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, slamDur), 0.0F, 1.0F);
            // 三次方爆发加速下踏：由空中猛然砸向地面
            float slamEase = t * t * t;
            activeFootPx = strikeHoverPx.lerp(strikeLandPx, slamEase);
            pelvisOffsetPx = Mth.lerp(slamEase, -0.6F, -2.4F);
            pelvisShiftXPx = (float) (stanceSideSign * Mth.lerp(slamEase, 1.65D, 0.45D));
            torsoPitchDeg = Mth.lerp(slamEase, 10.5F, -12.5F);
            torsoRollDeg = (float) (stanceSideSign * Mth.lerp(slamEase, 7.5D, -3.0D));
            armSpread = Mth.lerp(slamEase, 1.0F, 0.55F);
            fastSlam = true;

            if (this.phaseTicks >= slamDur) {
                // 精准结算触地世界坐标（以实际落脚点水平坐标为准，避免超距虚空爆炸）
                double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                        level, strikeLandWorld.x, strikeLandWorld.z, this.activeStrikePos.y + 2.0D, scale);
                impactPos = new Vec3(strikeLandWorld.x, groundY, strikeLandWorld.z);
                // 由悬停蓄力抬脚高度与下砸时长估算落脚撞击末速（三次方加速曲线末端瞬时速度 ≈ 3 * 平均速度）
                double dropDistWorld = Math.max(0.5D, strikeHoverPx.subtract(strikeLandPx).length() * unit);
                impactSpeed = Mth.clamp((dropDistWorld / Math.max(1, slamDur)) * 1.85D, 1.35D, 8.5D);
                if (this.useLeftFoot) {
                    this.leftFootAnchorWorld = impactPos;
                } else {
                    this.rightFootAnchorWorld = impactPos;
                }
                this.completedHits++;
                this.enterPhase(PHASE_HOLD);
            }
        } else if (this.phase == PHASE_HOLD) {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, holdDur), 0.0F, 1.0F);
            t = GiantessMotion.ease(t, 0.18F, 1.0F);
            activeFootPx = strikeLandPx;
            pelvisOffsetPx = Mth.lerp(t, -2.4F, -1.1F);
            pelvisShiftXPx = (float) (stanceSideSign * Mth.lerp(t, 0.45D, 0.15D));
            torsoPitchDeg = Mth.lerp(t, -12.5F, -6.5F);
            torsoRollDeg = (float) (stanceSideSign * Mth.lerp(t, -3.0D, 0.0D));
            armSpread = Mth.lerp(t, 0.55F, 0.20F);

            if (this.phaseTicks >= holdDur) {
                if (this.shouldContinueMultiStomp(level, entity, tracked)) {
                    double nextDist = Math.hypot(
                            this.anchorTargetPos.x - entity.getX(),
                            this.anchorTargetPos.z - entity.getZ()
                    );
                    if (tracked != null && nextDist > this.getStrikeReachDistance(scale) * 1.15D) {
                        // 目标实体逃远，先同步双脚并追上去再踩
                        gait.syncFromExternalFeet(this.leftFootAnchorWorld, this.rightFootAnchorWorld, entity.yBodyRot);
                        this.enterPhase(PHASE_APPROACH);
                    } else {
                        this.beginStrikeCycle(entity, gait, tracked, false);
                    }
                } else {
                    this.enterPhase(PHASE_RECOVER);
                }
            }
        } else {
            // PHASE_RECOVER：平滑归位到自然站姿
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, recoverDur), 0.0F, 1.0F);
            float smooth = t * t * (3.0F - 2.0F * t);
            Vec3 naturalFootPx = new Vec3(sideSign * rig.hipX() * 1.08D, 0.0D, 0.0D);
            activeFootPx = strikeLandPx.lerp(naturalFootPx, smooth)
                    .add(0.0D, rig.totalLegLen() * 0.14D * GiantessMotion.walkLift(t), 0.0D);
            pelvisOffsetPx = Mth.lerp(smooth, -1.1F, 0.0F);
            pelvisShiftXPx = (float) (stanceSideSign * (0.15D * (1 - smooth)
                    + 0.78D * BipedalGaitController.walkSupportWeight(t)));
            torsoPitchDeg = Mth.lerp(smooth, -6.5F, 0.0F);
            torsoRollDeg = 0.0F;
            armSpread = Mth.lerp(smooth, 0.20F, 0.0F);
            if (this.phaseTicks >= recoverDur) {
                Vec3 naturalWorld = GiantessKinematics.modelPxToWorld(entity, naturalFootPx);
                if (this.useLeftFoot) {
                    this.leftFootAnchorWorld = naturalWorld;
                } else {
                    this.rightFootAnchorWorld = naturalWorld;
                }
                finished = true;
            }
        }

        // 解算双腿 3D 2-Bone IK（支撑脚钉死在地面，打击脚按轨迹高抬猛踏）
        double hipPivotY = rig.hipY() + pelvisOffsetPx;
        Vec3 stanceWorld = this.useLeftFoot ? this.rightFootAnchorWorld : this.leftFootAnchorWorld;
        Vec3 stancePxRaw = GiantessKinematics.worldToModelPx(entity, stanceWorld);
        Vec3 stancePx = new Vec3(
                stanceSideSign > 0 ? Mth.clamp(stancePxRaw.x, 1.0D, 4.5D) : Mth.clamp(stancePxRaw.x, -4.5D, -1.0D),
                Mth.clamp(stancePxRaw.y, -2.0D, 2.0D),
                Mth.clamp(stancePxRaw.z, -4.0D, 4.0D)
        );

        Vec3 leftFootPx = this.useLeftFoot ? activeFootPx : stancePx;
        Vec3 rightFootPx = this.useLeftFoot ? stancePx : activeFootPx;

        GiantessKinematics.LegIKResult lIK = GiantessKinematics.solveLeg2BoneIK(
                new Vec3(rig.hipX() + pelvisShiftXPx, hipPivotY, rig.hipZ()),
                leftFootPx, rig.legUpperLen(), rig.legLowerLen(), true, 0.0F);
        GiantessKinematics.LegIKResult rIK = GiantessKinematics.solveLeg2BoneIK(
                new Vec3(-rig.hipX() + pelvisShiftXPx, hipPivotY, rig.hipZ()),
                rightFootPx, rig.legUpperLen(), rig.legLowerLen(), false, 0.0F);

        // 双臂自然展臂配重（左/右根据重踏动作产生动态平衡感）
        float leftArmX = (this.useLeftFoot ? -27.0F : 21.0F) * armSpread;
        float leftArmZ = -3.0F - 26.0F * armSpread;
        float leftArmLowX = 8.0F + 22.0F * armSpread;
        float rightArmX = (this.useLeftFoot ? 21.0F : -27.0F) * armSpread;
        float rightArmZ = 3.0F + 26.0F * armSpread;
        float rightArmLowX = 8.0F + 22.0F * armSpread;

        // 头部死盯脚下目标点
        double headDist = Math.max(unit * 4.0D, Math.hypot(
                this.activeStrikePos.x - entity.getX(),
                this.activeStrikePos.z - entity.getZ()));
        double headDy = this.activeStrikePos.y - entity.getEyeY();
        float watchPitch = (float) Mth.clamp(-Math.toDegrees(Math.atan2(headDy, headDist)), 18.0D, 62.0D);

        Vec3 finalLeft = this.leftFootAnchorWorld;
        Vec3 finalRight = this.rightFootAnchorWorld;
        if (finished) {
            this.cancel();
        }

        float strikeGroundW = (this.phase == PHASE_WINDUP) ? 0.35F : 1.0F;
        float strikeSwingPitch = (this.phase == PHASE_WINDUP) ? -10.0F : 0.0F;
        float lFootGroundW = this.useLeftFoot ? strikeGroundW : 1.0F;
        float rFootGroundW = this.useLeftFoot ? 1.0F : strikeGroundW;
        float lFootSwingPitch = this.useLeftFoot ? strikeSwingPitch : 0.0F;
        float rFootSwingPitch = this.useLeftFoot ? 0.0F : strikeSwingPitch;

        return new AttackPose(
                pelvisOffsetPx, pelvisShiftXPx,
                torsoPitchDeg, torsoRollDeg,
                this.lockedYawDeg,
                lIK.upperRotXDeg(), lIK.upperRotYDeg(), lIK.upperRotZDeg(), lIK.lowerRotXDeg(),
                rIK.upperRotXDeg(), rIK.upperRotYDeg(), rIK.upperRotZDeg(), rIK.lowerRotXDeg(),
                leftArmX, leftArmZ, leftArmLowX,
                rightArmX, rightArmZ, rightArmLowX,
                false, 0.0F, 0.0F, 0.0F, 8.0F,
                finished ? 0.0F : 0.95F, watchPitch, 0.0F,
                lFootGroundW, rFootGroundW, lFootSwingPitch, rFootSwingPitch,
                fastSlam,
                impactPos, false, this.mode == MODE_STOMP_MULTI,
                impactSpeed, impactHitIndex, 0.0F, tracked,
                finished, finalLeft, finalRight
        );
    }

    // ==================== 俯身手掌拍砸 2-Bone Arm + Leg IK ====================

    private AttackPose tickPalmSlamPose(GiantessDummyEntity entity, @Nullable Entity tracked) {
        float scale = entity.getGiantessScale();
        GiantessRigProportions rig = entity.getRigProportions();
        float sizeT = Mth.clamp((scale - 8.0F) / 60.0F, 0.0F, 1.0F);

        int windupDur = Math.round(Mth.lerp(sizeT, 12.0F, 17.0F));
        int slamDur = Math.round(Mth.lerp(sizeT, 4.0F, 6.0F));
        int holdDur = 9;
        int recoverDur = 7;

        // 根据目标高度决定俯身深度：砸地面/矮房时大幅弯腰屈膝，砸高墙/树冠时直身猛拍
        double relHeight = Mth.clamp((this.activeStrikePos.y - entity.getY()) / Math.max(1.5D, scale * 2.0D), 0.0D, 1.0D);
        float lowNeed = Mth.clamp((float) ((0.64D - relHeight) / 0.64D), 0.0F, 1.0F);
        float slamTorsoPitch = -14.0F - lowNeed * 42.0F;
        float slamSquatPx = -0.9F - lowNeed * 3.8F;
        float slamTorsoRoll = -4.0F - lowNeed * 4.5F;

        // 将拍砸终点限制在手臂实际可达弧面内，确保视觉手掌与爆炸破坏点严格重合
        Vec3 rawTargetPx = GiantessKinematics.worldToModelPx(entity, this.activeStrikePos);
        double maxReachPx = rig.totalArmLen() + 4.5D;
        Vec3 clampedStrikePx = new Vec3(
                Mth.clamp(rawTargetPx.x, -maxReachPx * 0.72D, 2.5D),
                Mth.clamp(rawTargetPx.y, 0.4D, rig.shoulderY() + rig.totalArmLen() * 0.90D),
                Mth.clamp(rawTargetPx.z, -maxReachPx * 0.95D, -2.0D)
        );
        Vec3 strikeWorld = GiantessKinematics.modelPxToWorld(entity, clampedStrikePx);

        // 蓄力举手高点：右肩上方偏后高高扬起
        Vec3 windupPeakPx = new Vec3(
                -rig.shoulderX() - 2.4D,
                rig.shoulderY() + rig.totalArmLen() * 0.78D,
                1.8D
        );
        Vec3 windupPeakWorld = GiantessKinematics.modelPxToWorld(entity, windupPeakPx);

        float pelvisOffsetPx;
        float pelvisShiftXPx = 0.0F;
        float torsoPitchDeg;
        float torsoRollDeg;
        float armIkWeight = 1.0F;
        float leftArmX;
        float leftArmZ;
        float leftArmLowX;
        Vec3 desiredPalmWorld;
        double palmLerp;
        boolean fastSlam = false;
        @Nullable Vec3 impactPos = null;
        double impactSpeed = 0.0D;
        boolean finished = false;

        if (this.phase == PHASE_WINDUP) {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, windupDur), 0.0F, 1.0F);
            float coil = GiantessMotion.beat(t, 0, 0.19F, 0.25F, 0.60F);
            float raise = GiantessMotion.ease(t, 0.12F, 0.83F);
            float brace = GiantessMotion.ease(t, 0, 0.57F);
            pelvisOffsetPx = -0.8F * brace - 1.15F * coil;
            torsoPitchDeg = 12.0F * raise - 8.0F * coil;
            torsoRollDeg = -8.0F * brace;
            leftArmX = 28.0F * brace;
            leftArmZ = -18.0F * brace;
            leftArmLowX = 18.0F + 24.0F * raise;
            Vec3 ready = GiantessKinematics.modelPxToWorld(entity, -rig.shoulderX() * 1.38D,
                    rig.shoulderY() - rig.armUpperLen(), -rig.armLowerLen());
            desiredPalmWorld = ready.lerp(windupPeakWorld, raise);
            palmLerp = 0.44D;

            if (this.phaseTicks >= windupDur) {
                this.enterPhase(PHASE_SLAM);
            }
        } else if (this.phase == PHASE_SLAM) {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, slamDur), 0.0F, 1.0F);
            float slamEase = t * t * t;
            pelvisOffsetPx = Mth.lerp(slamEase, -0.8F, slamSquatPx);
            torsoPitchDeg = Mth.lerp(slamEase, 12.0F, slamTorsoPitch);
            torsoRollDeg = Mth.lerp(slamEase, -8.0F, slamTorsoRoll);
            leftArmX = Mth.lerp(slamEase, 28.0F, -24.0F);
            leftArmZ = Mth.lerp(slamEase, -18.0F, -22.0F);
            leftArmLowX = Mth.lerp(slamEase, 42.0F, 16.0F);
            // 先划出肩前弧线，再压向命中点；触地帧不让目标滤波拖在半空。
            Vec3 reach = GiantessKinematics.modelPxToWorld(entity, -rig.shoulderX(),
                    rig.shoulderY(), -rig.totalArmLen());
            desiredPalmWorld = windupPeakWorld.lerp(reach, t).lerp(reach.lerp(strikeWorld, t), t);
            palmLerp = 0.72D + 0.28D * t;
            fastSlam = true;

            if (this.phaseTicks >= slamDur) {
                impactPos = strikeWorld;
                double swingDistWorld = Math.max(0.5D, windupPeakWorld.distanceTo(strikeWorld));
                impactSpeed = Mth.clamp((swingDistWorld / Math.max(1, slamDur)) * 1.55D, 1.25D, 7.8D);
                this.completedHits++;
                this.enterPhase(PHASE_HOLD);
            }
        } else if (this.phase == PHASE_HOLD) {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, holdDur), 0.0F, 1.0F);
            t = GiantessMotion.ease(t, 0.25F, 1.0F);
            pelvisOffsetPx = Mth.lerp(t, slamSquatPx, slamSquatPx * 0.72F);
            torsoPitchDeg = Mth.lerp(t, slamTorsoPitch, slamTorsoPitch * 0.80F);
            torsoRollDeg = Mth.lerp(t, slamTorsoRoll, slamTorsoRoll * 0.65F);
            leftArmX = -20.0F;
            leftArmZ = -18.0F;
            leftArmLowX = 16.0F;
            desiredPalmWorld = strikeWorld;
            palmLerp = 0.35D;

            if (this.phaseTicks >= holdDur) {
                this.enterPhase(PHASE_RECOVER);
            }
        } else {
            float t = Mth.clamp((float) this.phaseTicks / Math.max(1, recoverDur), 0.0F, 1.0F);
            float smooth = t * t * (3.0F - 2.0F * t);
            pelvisOffsetPx = Mth.lerp(smooth, slamSquatPx * 0.72F, 0.0F);
            torsoPitchDeg = Mth.lerp(smooth, slamTorsoPitch * 0.80F, 0.0F);
            torsoRollDeg = Mth.lerp(smooth, slamTorsoRoll * 0.65F, 0.0F);
            armIkWeight = 1.0F - smooth;
            leftArmX = Mth.lerp(smooth, -20.0F, 0.0F);
            leftArmZ = Mth.lerp(smooth, -18.0F, -3.0F);
            leftArmLowX = Mth.lerp(smooth, 16.0F, 8.0F);
            Vec3 relaxWorld = GiantessKinematics.modelPxToWorld(entity, -rig.shoulderX(), 12.0D, -2.5D);
            desiredPalmWorld = strikeWorld.lerp(relaxWorld, smooth);
            palmLerp = 0.35D;

            if (this.phaseTicks >= recoverDur) {
                finished = true;
            }
        }

        // 平滑掌心目标并在躯干局部空间精准求解右臂 2-Bone IK
        this.smoothedPalmWorld = this.smoothedPalmWorld.lerp(desiredPalmWorld, palmLerp);
        Vec3 palmPxRaw = GiantessKinematics.worldToModelPx(entity, this.smoothedPalmWorld);
        double pelvisPivotY = rig.torsoPivotY() + pelvisOffsetPx;
        Vec3 palmInTorso = GiantessKinematics.inverseRotateAroundPelvis(
                new Vec3(palmPxRaw.x - pelvisShiftXPx, palmPxRaw.y, palmPxRaw.z),
                pelvisPivotY, torsoPitchDeg, torsoRollDeg);
        GiantessKinematics.ArmIKResult armIK = GiantessKinematics.solveArm2BoneIK(
                new Vec3(-rig.shoulderX(), rig.shoulderY() + pelvisOffsetPx, rig.shoulderZ()),
                palmInTorso, rig.armUpperLen(), rig.armLowerLen(), false);

        // 双脚钉死在地面，屈膝吸收俯身下蹲
        double hipPivotY = rig.hipY() + pelvisOffsetPx;
        Vec3 lFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFootAnchorWorld);
        Vec3 rFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFootAnchorWorld);
        GiantessKinematics.LegIKResult lIK = GiantessKinematics.solveLeg2BoneIK(
                new Vec3(rig.hipX() + pelvisShiftXPx, hipPivotY, rig.hipZ()),
                new Vec3(Mth.clamp(lFootPx.x, 1.0D, 4.5D), Math.max(0.0D, lFootPx.y), Mth.clamp(lFootPx.z, -4.0D, 4.0D)),
                rig.legUpperLen(), rig.legLowerLen(), true, 0.0F);
        GiantessKinematics.LegIKResult rIK = GiantessKinematics.solveLeg2BoneIK(
                new Vec3(-rig.hipX() + pelvisShiftXPx, hipPivotY, rig.hipZ()),
                new Vec3(Mth.clamp(rFootPx.x, -4.5D, -1.0D), Math.max(0.0D, rFootPx.y), Mth.clamp(rFootPx.z, -4.0D, 4.0D)),
                rig.legUpperLen(), rig.legLowerLen(), false, 0.0F);

        double headDist = Math.max(1.0D, Math.hypot(
                this.activeStrikePos.x - entity.getX(),
                this.activeStrikePos.z - entity.getZ()));
        float watchPitch = (float) Mth.clamp(
                -Math.toDegrees(Math.atan2(this.activeStrikePos.y - entity.getEyeY(), headDist)), -25.0D, 62.0D);

        Vec3 finalLeft = this.leftFootAnchorWorld;
        Vec3 finalRight = this.rightFootAnchorWorld;
        if (finished) {
            this.cancel();
        }

        return new AttackPose(
                pelvisOffsetPx, pelvisShiftXPx,
                torsoPitchDeg, torsoRollDeg,
                this.lockedYawDeg,
                lIK.upperRotXDeg(), lIK.upperRotYDeg(), lIK.upperRotZDeg(), lIK.lowerRotXDeg(),
                rIK.upperRotXDeg(), rIK.upperRotYDeg(), rIK.upperRotZDeg(), rIK.lowerRotXDeg(),
                leftArmX, leftArmZ, leftArmLowX,
                0.0F, 3.0F, 8.0F,
                true, armIkWeight, armIK.upperRotXDeg(), armIK.upperRotYDeg(), armIK.lowerRotXDeg(),
                finished ? 0.0F : 0.95F, watchPitch, 0.0F,
                1.0F, 1.0F, 0.0F, 0.0F,
                fastSlam,
                impactPos, true, true,
                impactSpeed, 0, lowNeed, tracked,
                finished, finalLeft, finalRight
        );
    }

    /**
     * 判断连续踩扁是否应继续下一脚：
     * - 追踪生物时持续踩到目标死亡或达到上限；
     * - 拆毁建筑/区域时至少踩 2 脚，若中心区域已夷平则提前收工，否则踩满上限。
     */
    private boolean shouldContinueMultiStomp(ServerLevel level, GiantessDummyEntity entity, @Nullable Entity tracked) {
        if (this.mode != MODE_STOMP_MULTI || this.completedHits >= this.maxHits) {
            return false;
        }
        if (this.targetEntityUuid != null) {
            return tracked != null && tracked.isAlive();
        }
        if (this.completedHits < 2) {
            return true;
        }
        // 检查锚点中心是否还有明显未夷平的立体结构（若已成平地/深坑则提前收工）
        BlockPos center = BlockPos.containing(this.anchorTargetPos);
        for (int dy = 0; dy <= 3; dy++) {
            BlockPos check = center.above(dy);
            if (level.isLoaded(check) && !level.getBlockState(check).isAir()) {
                return true;
            }
        }
        return false;
    }

    private void aimHeadAtTarget(GiantessDummyEntity entity, Vec3 targetPos) {
        double dx = targetPos.x - entity.getX();
        double dz = targetPos.z - entity.getZ();
        double dist = Math.max(1.0D, Math.hypot(dx, dz));
        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        float pitch = (float) Mth.clamp(-Math.toDegrees(Math.atan2(targetPos.y - entity.getEyeY(), dist)), -35.0D, 62.0D);
        entity.yHeadRot = yaw;
        entity.setXRot(pitch);
    }

    private void enterPhase(int nextPhase) {
        this.phase = nextPhase;
        this.phaseTicks = 0;
    }
}
