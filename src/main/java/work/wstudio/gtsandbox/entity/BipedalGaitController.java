package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 双脚独立落点搜索 + 3D 分腿外展 + 落地重量缓冲步态控制器：
 *
 * 1. 左右脚各自在独立候选区域内搜索最佳着力点（Foothold Search）：
 *    综合考量落脚处局部平坦度、地形高度舒适度、与另一只脚的支撑站距，
 *    自动让左脚/右脚在高低起伏或山地岩石上自然分开、各踩各的稳固着力点；
 * 2. 结合 3D 2-Bone Leg IK（含髋部外展角 rotZ），清晰呈现双腿分开踩在不同高度坡面的着力姿态；
 * 3. 落地瞬间触发千吨重量的骨盆微沉缓冲（Landing Dip）与落点回调（驱动低音脚步声 + 尘土粒子）；
 * 4. 输出双脚综合支撑面高度（supportGroundY），供主实体做零弹跳的沉重质心抬升。
 */
public class BipedalGaitController {

    // 独立落脚点候选偏移（模型局部 px：宽距外侧 + 略偏前/后，让每只脚主动寻找平坦好踩的着力面）
    // 左脚在 +X 侧，右脚取对称 -X
    private static final double[][] LEFT_FOOTHOLD_OFFSETS_PX = {
            { 2.2D,  0.0D},  // 标准站位
            { 4.0D,  0.0D},  // 向外跨开稳固站位（山地/斜坡最自然的分腿受力）
            { 3.5D, -2.0D},  // 外前落点
            { 2.0D, -2.2D},  // 正前落点
            { 4.6D,  1.2D},  // 宽外后落点
            { 1.8D,  1.8D}   // 内后保守落点
    };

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
            double supportGroundY,
            @Nullable Vec3 landedFootPos
    ) {
    }

    private final FootState leftFoot = new FootState();
    private final FootState rightFoot = new FootState();
    private float smoothedPelvisOffsetPx = 0.0F;
    private float landingDipPx = 0.0F; // 落地瞬间产生的沉重下沉缓冲量（负值）
    private float smoothedArmSwing = 0.0F;
    private boolean lastMovedWasLeft = false;
    private float lastScale = -1.0F;

    public GaitPose tick(GiantessDummyEntity entity) {
        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D;

        if (!this.leftFoot.initialized || !this.rightFoot.initialized || Math.abs(scale - this.lastScale) > 0.05F) {
            this.resetToGround(entity);
            this.lastScale = scale;
        }

        Vec3 vel = entity.getDeltaMovement();
        Vec3 horizVel = new Vec3(vel.x, 0.0D, vel.z);
        double speed = horizVel.length();
        boolean isMoving = speed > 0.018D;

        // 步幅与前瞻距离按体型缩放
        double strideThreshold = Math.max(1.1D, scale * 0.40D);
        double leadDistance = isMoving ? Mth.clamp(speed * 13.0D, strideThreshold * 0.42D, strideThreshold * 0.92D) : 0.0D;
        Vec3 leadOffset = isMoving ? horizVel.normalize().scale(leadDistance) : Vec3.ZERO;

        // 分别为左脚、右脚独立搜索各自区域内的最佳着力点（允许双腿自然分开各踩各的支撑面！）
        Vec3 bestLeft = findBestFoothold(entity, true, leadOffset, this.rightFoot.currentWorldPos, scale);
        Vec3 bestRight = findBestFoothold(entity, false, leadOffset, this.leftFoot.currentWorldPos, scale);

        // 瞬移或拉扯超限保护
        double maxTether = Math.max(5.0D, scale * 1.50D);
        if (this.leftFoot.currentWorldPos.distanceTo(bestLeft) > maxTether
                || this.rightFoot.currentWorldPos.distanceTo(bestRight) > maxTether) {
            this.resetToGround(entity);
        }

        // 1. 严格互斥交替迈步（同一时刻最多一只脚离地，保证另一只脚稳稳吃住千吨重量）
        if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            double leftErr = horizontalDist(this.leftFoot.currentWorldPos, bestLeft);
            double rightErr = horizontalDist(this.rightFoot.currentWorldPos, bestRight);

            double leftVertErr = Math.abs(this.leftFoot.currentWorldPos.y - bestLeft.y);
            double rightVertErr = Math.abs(this.rightFoot.currentWorldPos.y - bestRight.y);
            double vertTrigger = Math.max(0.85D, scale * 0.16D);

            // 站立静止时保留更宽松的容忍度，允许她在斜坡上保持自然岔开的双脚着力站姿，不乱挪脚！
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

        // 2. 推进摆动脚高抬腿轨迹，并捕获重脚落地瞬间事件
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

        // 巨脚重重踏实地面瞬间：触发骨盆沉重微沉（Landing Dip），再阻尼回弹
        if (landedPos != null) {
            this.landingDipPx = -1.15F;
        }
        this.landingDipPx = Mth.lerp(0.22F, this.landingDipPx, 0.0F);

        // 3. 计算双脚综合支撑面高度（供主实体零弹跳沉重抬升使用）
        double leftSupportY = this.leftFoot.isStepping() ? this.leftFoot.stepTargetPos.y : this.leftFoot.currentWorldPos.y;
        double rightSupportY = this.rightFoot.isStepping() ? this.rightFoot.stepTargetPos.y : this.rightFoot.currentWorldPos.y;
        double supportGroundY = Math.min(leftSupportY, rightSupportY) * 0.45D
                + Math.max(leftSupportY, rightSupportY) * 0.55D;

        // 4. 骨盆高度跟随 + 迈步重心波 + 落地顿挫缓冲
        double leftRelY = (this.leftFoot.currentWorldPos.y - entity.getY()) / unit;
        double rightRelY = (this.rightFoot.currentWorldPos.y - entity.getY()) / unit;
        double minFootPx = Math.min(leftRelY, rightRelY);
        double maxFootPx = Math.max(leftRelY, rightRelY);

        double stepLiftWave = 0.0D;
        if (this.leftFoot.isStepping()) {
            stepLiftWave = Mth.sin(this.leftFoot.stepProgress * Mth.PI) * 0.70D;
        } else if (this.rightFoot.isStepping()) {
            stepLiftWave = Mth.sin(this.rightFoot.stepProgress * Mth.PI) * 0.70D;
        }

        float targetPelvisPx = (float) Mth.clamp(
                minFootPx + (maxFootPx - minFootPx) * 0.28D + stepLiftWave + this.landingDipPx,
                -6.5D, 4.0D);
        this.smoothedPelvisOffsetPx = Mth.lerp(0.24F, this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 5. 3D 2-Bone Leg IK（同时解算外展分腿 rotZ 与屈膝 rotX！）
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        Vec3 leftHipPx = new Vec3(2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);

        GiantessKinematics.LegIKResult leftIK = GiantessKinematics.solveLeg2BoneIK(leftHipPx, leftFootPx, 6.0D, 6.0D, true);
        GiantessKinematics.LegIKResult rightIK = GiantessKinematics.solveLeg2BoneIK(rightHipPx, rightFootPx, 6.0D, 6.0D, false);

        // 仅在移动或迈步时产生自然反相摆臂，站立静止停稳后手臂自然垂落身侧
        boolean anyStepping = this.leftFoot.isStepping() || this.rightFoot.isStepping();
        float swingEnable = (isMoving || anyStepping) ? 1.0F : 0.0F;
        float rawArmSwing = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 6.5D), -1.25F, 1.25F) * swingEnable;
        this.smoothedArmSwing = Mth.lerp(0.22F, this.smoothedArmSwing, rawArmSwing);

        return new GaitPose(
                this.smoothedPelvisOffsetPx,
                leftIK.upperRotXDeg(), leftIK.upperRotZDeg(), leftIK.lowerRotXDeg(),
                rightIK.upperRotXDeg(), rightIK.upperRotZDeg(), rightIK.lowerRotXDeg(),
                this.smoothedArmSwing,
                supportGroundY,
                landedPos
        );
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
     * 为左脚或右脚在其专属侧向扇区内独立择优搜索稳固着力点：
     * - 平地时偏好自然稍宽站姿；
     * - 崎岖山地/高台/岸边时主动向外或前后寻找平坦、高度舒适、与另一只脚拉开支撑距的岩石/地面着力！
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

            // 1. 评估落脚点局部平坦度（采样周围 4 点高度方差，越平越好踩稳）
            double yN = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x, candAnchor.z - probeRadius, groundY, scale);
            double yS = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x, candAnchor.z + probeRadius, groundY, scale);
            double yE = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x + probeRadius, candAnchor.z, groundY, scale);
            double yW = GiantessMacroLocomotion.sampleSolidGroundY(level, candAnchor.x - probeRadius, candAnchor.z, groundY, scale);
            double roughness = Math.abs(yN - groundY) + Math.abs(yS - groundY)
                    + Math.abs(yE - groundY) + Math.abs(yW - groundY);

            double score = 100.0D - roughness * (8.0D / Math.max(1.0D, scale * 0.1D));

            // 2. 高度舒适度（避免选到高出胯部或深渊底部的极端点）
            double heightDelta = Math.abs(groundY - entity.getY());
            if (heightDelta > legMaxComfortDiff) {
                score -= (heightDelta - legMaxComfortDiff) * 25.0D;
            } else {
                // 在崎岖地形上允许并轻微鼓励踩上坚实的台阶/高台着力
                score -= heightDelta * 0.8D;
            }

            // 3. 避开过深积水，优先选择干爽岩石/沙滩着力（水深仅轻扣分，不会阻碍涉水）
            double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(level, candAnchor.x, candAnchor.z, groundY);
            score -= Math.min(waterDepth, 12.0D) * 1.4D;

            // 4. 地形崎岖时鼓励外侧宽站距分腿着力；平地时略微偏好自然站位（i == 0）
            if (roughness < 0.4D && heightDelta < scale * 0.08D) {
                score -= i * 1.8D;
            } else {
                // 崎岖地形：适度奖励外展分腿（pxX 更大的宽站位）获得更稳的三角形支撑！
                score += (Math.abs(pxX) - 2.0D) * 2.5D;
            }

            // 5. 与另一只脚保持健康间距，绝不两脚挤在一起重叠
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

    /**
     * @return 如果本 tick 刚好完成落地，返回 true
     */
    private boolean advanceFoot(FootState foot, Vec3 latestBest, float stepDelta, double baseArcHeight, float scale) {
        if (!foot.isStepping()) {
            return false;
        }
        // 前半程微调落脚目标以适应实体转向，后半程锁定落点确保“啪”一声踩实不漂移！
        if (foot.stepProgress < 0.55F) {
            foot.stepTargetPos = foot.stepTargetPos.lerp(latestBest, 0.22D);
        }

        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);
        float t = foot.stepProgress;

        // 重力加速落脚曲线：前半程柔和抬腿，后半程略带重力沉稳压落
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
