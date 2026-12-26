package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 双脚独立落点搜索 + 3D 分腿外展 + 零抬脚上弹骨盆力学步态控制器：
 *
 * 1. 左右脚各自在独立候选区域内搜索最佳着力点（Foothold Search），忽略森林树木，
 *    自动让左脚/右脚在山地/坡面上自然分开、各踩各的稳固支撑面；
 * 2. 彻底修复“每次抬脚身体微弹”：骨盆高度严格由【着地支撑脚】的真实欧氏可达腿长决定
 *    （绝不读取悬空摆动脚的高度，且移除正向上弹波），只保留落地瞬间的沉重向下缓冲（Landing Dip）；
 * 3. 结合 3D 2-Bone Leg IK（含髋部外展角 rotZ 与深屈膝 rotX），渲染与碰撞箱严格统一。
 */
public class BipedalGaitController {

    // 独立落脚点候选偏移（模型局部 px：左脚在 +X 侧，右脚取对称 -X）
    private static final double[][] LEFT_FOOTHOLD_OFFSETS_PX = {
            { 2.2D,  0.0D},  // 标准站位
            { 4.0D,  0.0D},  // 向外跨开稳固站位（山地/斜坡最自然的分腿受力）
            { 3.5D, -2.0D},  // 外前落点
            { 2.0D, -2.2D},  // 正前落点
            { 4.6D,  1.2D},  // 宽外后落点
            { 1.8D,  1.8D}   // 内后保守落点
    };

    // 腿总长 = 6 + 6 = 12 px；保留 11.85 px 有效可达半径保证支撑脚稳稳贴地、不拉脱浮空
    private static final double STANCE_LEG_REACH_PX = 11.85D;

    public static final class FootState {
        public Vec3 currentWorldPos = Vec3.ZERO;
        public Vec3 stepStartPos = Vec3.ZERO;
        public Vec3 stepTargetPos = Vec3.ZERO;
        public float stepProgress = 1.0F;
        public boolean initialized = false;

        public boolean isStepping() {
            return this.stepProgress < 1.0F;
        }
    }

    public record GaitPose(
            float pelvisOffsetPx,
            float leftUpperRotX, float leftUpperRotZ, float leftLowerRotX,
            float rightUpperRotX, float rightUpperRotZ, float rightLowerRotX,
            float armSwingFactor,
            @Nullable Vec3 landedFootPos
    ) {
    }

    private final FootState leftFoot = new FootState();
    private final FootState rightFoot = new FootState();
    private float smoothedPelvisOffsetPx = 0.0F;
    private float landingDipPx = 0.0F; // 落地瞬间产生的沉重向下缓冲量（严格 <= 0）
    private float smoothedArmSwing = 0.0F;
    private boolean lastMovedWasLeft = false;
    private float lastScale = -1.0F;

    public GaitPose tick(GiantessDummyEntity entity) {
        float scale = entity.getGiantessScale();

        if (!this.leftFoot.initialized || !this.rightFoot.initialized || Math.abs(scale - this.lastScale) > 0.05F) {
            this.resetToGround(entity);
            this.lastScale = scale;
        }

        // 使用本 tick 真实水平位移（而非被山壁挡住前的期望速度），杜绝被绝壁挡住时原地踏步摆臂
        double actualDx = entity.getX() - entity.xo;
        double actualDz = entity.getZ() - entity.zo;
        Vec3 horizVel = new Vec3(actualDx, 0.0D, actualDz);
        double speed = horizVel.length();
        boolean isMoving = speed > 0.015D;

        double strideThreshold = Math.max(1.1D, scale * 0.40D);
        double leadDistance = isMoving ? Mth.clamp(speed * 13.0D, strideThreshold * 0.42D, strideThreshold * 0.92D) : 0.0D;
        Vec3 leadOffset = isMoving ? horizVel.normalize().scale(leadDistance) : Vec3.ZERO;

        Vec3 bestLeft = findBestFoothold(entity, true, leadOffset, this.rightFoot.currentWorldPos, scale);
        Vec3 bestRight = findBestFoothold(entity, false, leadOffset, this.leftFoot.currentWorldPos, scale);

        double maxTether = Math.max(5.0D, scale * 1.50D);
        if (this.leftFoot.currentWorldPos.distanceTo(bestLeft) > maxTether
                || this.rightFoot.currentWorldPos.distanceTo(bestRight) > maxTether) {
            this.resetToGround(entity);
        }

        // 1. 严格互斥交替迈步（同一时刻最多一只脚离地）
        if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            double leftErr = horizontalDist(this.leftFoot.currentWorldPos, bestLeft);
            double rightErr = horizontalDist(this.rightFoot.currentWorldPos, bestRight);

            double leftVertErr = Math.abs(this.leftFoot.currentWorldPos.y - bestLeft.y);
            double rightVertErr = Math.abs(this.rightFoot.currentWorldPos.y - bestRight.y);
            double vertTrigger = Math.max(0.85D, scale * 0.16D);

            double triggerDist = isMoving ? strideThreshold : Math.max(1.2D, scale * 0.30D);
            boolean leftNeeds = leftErr > triggerDist || leftVertErr > vertTrigger;
            boolean rightNeeds = rightErr > triggerDist || rightVertErr > vertTrigger;

            if (leftNeeds && rightNeeds) {
                if (leftErr > rightErr * 1.15D || !this.lastMovedWasLeft) {
                    this.startStep(this.leftFoot, bestLeft);
                    this.lastMovedWasLeft = true;
                } else {
                    this.startStep(this.rightFoot, bestRight);
                    this.lastMovedWasLeft = false;
                }
            } else if (leftNeeds) {
                this.startStep(this.leftFoot, bestLeft);
                this.lastMovedWasLeft = true;
            } else if (rightNeeds) {
                this.startStep(this.rightFoot, bestRight);
                this.lastMovedWasLeft = false;
            }
        }

        // 2. 推进摆动脚高抬腿轨迹，捕获落地瞬间
        float stepDurationTicks = Mth.clamp(9.0F + scale * 0.28F, 10.0F, 26.0F);
        float stepDelta = 1.0F / stepDurationTicks;
        double baseArcHeight = Math.max(0.9D, scale * 0.24D);

        Vec3 landedPos = null;
        if (this.advanceFoot(this.leftFoot, bestLeft, stepDelta, baseArcHeight, scale)) {
            landedPos = this.leftFoot.currentWorldPos;
        }
        if (this.advanceFoot(this.rightFoot, bestRight, stepDelta, baseArcHeight, scale)) {
            landedPos = this.rightFoot.currentWorldPos;
        }

        // 重脚踩实地面瞬间：骨盆承受惯性极轻微下沉缓冲，绝不产生弹跳感
        if (landedPos != null) {
            this.landingDipPx = -0.22F;
        }
        this.landingDipPx = Mth.lerp(0.18F, this.landingDipPx, 0.0F);

        // 3. 零抬脚上弹骨盆力学：严格根据【着地支撑脚】的真实欧氏可达腿长计算骨盆高度
        //    绝对不读取悬空摆动脚的 Y，也不会在抬脚瞬间把身体向上顶起！
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        double leftStancePelvis = computeStancePelvisPx(leftFootPx, 2.0D);
        double rightStancePelvis = computeStancePelvisPx(rightFootPx, -2.0D);

        double stancePelvisPx;
        if (this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            // 左脚悬空迈步，全身重量完全压在着地的右支撑脚上
            stancePelvisPx = rightStancePelvis;
        } else if (this.rightFoot.isStepping() && !this.leftFoot.isStepping()) {
            // 右脚悬空迈步，全身重量完全压在着地的左支撑脚上
            stancePelvisPx = leftStancePelvis;
        } else {
            // 双脚同时着地：取两者中更低的可达骨盆高，保证低处那只脚稳稳踩实不悬空、高处那只脚自然屈膝
            stancePelvisPx = Math.min(leftStancePelvis, rightStancePelvis);
        }

        float targetPelvisPx = (float) Mth.clamp(stancePelvisPx + this.landingDipPx, -6.5D, 3.5D);
        this.smoothedPelvisOffsetPx = Mth.lerp(0.16F, this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 4. 3D 2-Bone Leg IK（同时解算外展分腿 rotZ 与深屈膝 rotX）
        Vec3 leftHipPx = new Vec3(2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);

        GiantessKinematics.LegIKResult leftIK = GiantessKinematics.solveLeg2BoneIK(leftHipPx, leftFootPx, 6.0D, 6.0D, true);
        GiantessKinematics.LegIKResult rightIK = GiantessKinematics.solveLeg2BoneIK(rightHipPx, rightFootPx, 6.0D, 6.0D, false);

        boolean anyStepping = this.leftFoot.isStepping() || this.rightFoot.isStepping();
        float swingEnable = (isMoving || anyStepping) ? 1.0F : 0.0F;
        float rawArmSwing = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 6.5D), -1.25F, 1.25F) * swingEnable;
        this.smoothedArmSwing = Mth.lerp(0.22F, this.smoothedArmSwing, rawArmSwing);

        return new GaitPose(
                this.smoothedPelvisOffsetPx,
                leftIK.upperRotXDeg(), leftIK.upperRotZDeg(), leftIK.lowerRotXDeg(),
                rightIK.upperRotXDeg(), rightIK.upperRotZDeg(), rightIK.lowerRotXDeg(),
                this.smoothedArmSwing,
                landedPos
        );
    }

    /**
     * 依据单只着地支撑脚的局部坐标，反推出能让该腿稳稳贴合地面（不拉脱悬空）的精确骨盆偏移量（px）。
     * - 脚在髋正下方时约为 -0.15 px；
     * - 大步跨开时随勾股定理自然略微下沉，呈现真实人类的沉稳重心弧线。
     */
    private static double computeStancePelvisPx(Vec3 footPx, double hipX) {
        double dx = footPx.x - hipX;
        double dz = footPx.z;
        double horizSq = dx * dx + dz * dz;
        double maxVertReach = Math.sqrt(Math.max(16.0D, STANCE_LEG_REACH_PX * STANCE_LEG_REACH_PX - horizSq));
        return footPx.y + maxVertReach - 12.0D;
    }

    public void resetToGround(GiantessDummyEntity entity) {
        float scale = entity.getGiantessScale();
        Vec3 leftInit = findBestFoothold(entity, true, Vec3.ZERO, null, scale);
        Vec3 rightInit = findBestFoothold(entity, false, Vec3.ZERO, leftInit, scale);

        this.leftFoot.currentWorldPos = leftInit;
        this.leftFoot.stepStartPos = leftInit;
        this.leftFoot.stepTargetPos = leftInit;
        this.leftFoot.stepProgress = 1.0F;
        this.leftFoot.initialized = true;

        this.rightFoot.currentWorldPos = rightInit;
        this.rightFoot.stepStartPos = rightInit;
        this.rightFoot.stepTargetPos = rightInit;
        this.rightFoot.stepProgress = 1.0F;
        this.rightFoot.initialized = true;
    }

    /**
     * 为左脚或右脚在其专属侧向扇区内独立择优搜索稳固着力点（自动无视树干与树叶，只踩真实地表）。
     */
    private static Vec3 findBestFoothold(GiantessDummyEntity entity, boolean isLeft,
                                         Vec3 leadOffset, @Nullable Vec3 otherFootWorld, float scale) {
        Level level = entity.level();
        double signX = isLeft ? 1.0D : -1.0D;
        double legMaxComfortDiff = scale * 0.42D;
        double minFootSeparation = Math.max(1.0D, scale * 0.22D);
        double probeRadius = Math.max(0.8D, scale * 0.08D);

        Vec3 bestPos = null;
        double bestScore = -1.0E9D;

        for (int i = 0; i < LEFT_FOOTHOLD_OFFSETS_PX.length; i++) {
            double pxX = LEFT_FOOTHOLD_OFFSETS_PX[i][0] * signX;
            double pxZ = LEFT_FOOTHOLD_OFFSETS_PX[i][1];

            Vec3 candAnchor = GiantessKinematics.modelPxToWorld(entity, pxX, 0.0D, pxZ).add(leadOffset);
            double groundY = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x, candAnchor.z, entity.getY(), scale);
            Vec3 candPos = new Vec3(candAnchor.x, groundY, candAnchor.z);

            double yN = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x, candAnchor.z - probeRadius, groundY, scale);
            double yS = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x, candAnchor.z + probeRadius, groundY, scale);
            double yE = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x + probeRadius, candAnchor.z, groundY, scale);
            double yW = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x - probeRadius, candAnchor.z, groundY, scale);
            double roughness = Math.abs(yN - groundY) + Math.abs(yS - groundY)
                    + Math.abs(yE - groundY) + Math.abs(yW - groundY);

            double score = 100.0D - roughness * (8.0D / Math.max(1.0D, scale * 0.1D));

            double heightDelta = Math.abs(groundY - entity.getY());
            if (heightDelta > legMaxComfortDiff) {
                score -= (heightDelta - legMaxComfortDiff) * 25.0D;
            } else {
                score -= heightDelta * 0.8D;
            }

            double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(level, candAnchor.x, candAnchor.z, groundY);
            score -= Math.min(waterDepth, 12.0D) * 1.4D;

            if (roughness < 0.4D && heightDelta < scale * 0.08D) {
                score -= i * 1.8D;
            } else {
                score += (Math.abs(pxX) - 2.0D) * 2.5D;
            }

            if (otherFootWorld != null) {
                double sep = horizontalDist(candPos, otherFootWorld);
                if (sep < minFootSeparation) {
                    score -= (minFootSeparation - sep) * 40.0D;
                }
            }

            if (score > bestScore) {
                bestScore = score;
                bestPos = candPos;
            }
        }

        if (bestPos == null) {
            Vec3 fallback = GiantessKinematics.modelPxToWorld(entity, 2.2D * signX, 0.0D, 0.0D).add(leadOffset);
            double gy = GiantessMacroLocomotion.sampleSolidGroundY(level, fallback.x, fallback.z, entity.getY(), scale);
            return new Vec3(fallback.x, gy, fallback.z);
        }
        return bestPos;
    }

    private void startStep(FootState foot, Vec3 targetPos) {
        foot.stepStartPos = foot.currentWorldPos;
        foot.stepTargetPos = targetPos;
        foot.stepProgress = 0.0F;
    }

    private boolean advanceFoot(FootState foot, Vec3 latestBest, float stepDelta, double baseArcHeight, float scale) {
        if (!foot.isStepping()) {
            return false;
        }
        if (foot.stepProgress < 0.55F) {
            foot.stepTargetPos = foot.stepTargetPos.lerp(latestBest, 0.22D);
        }

        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);
        float t = foot.stepProgress;

        float smoothT = t * t * (3.0F - 2.0F * t);
        double x = Mth.lerp(smoothT, foot.stepStartPos.x, foot.stepTargetPos.x);
        double z = Mth.lerp(smoothT, foot.stepStartPos.z, foot.stepTargetPos.z);

        double linearY = Mth.lerp(smoothT, foot.stepStartPos.y, foot.stepTargetPos.y);
        double peakClearanceY = Math.max(foot.stepStartPos.y, foot.stepTargetPos.y) + baseArcHeight;
        double arcWave = Mth.sin(t * Mth.PI);
        double y = Mth.lerp(arcWave, linearY, Math.min(peakClearanceY, linearY + scale * 0.45D));

        foot.currentWorldPos = new Vec3(x, y, z);

        if (t >= 1.0F) {
            foot.currentWorldPos = foot.stepTargetPos;
            return true;
        }
        return false;
    }

    private static double horizontalDist(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }
}
