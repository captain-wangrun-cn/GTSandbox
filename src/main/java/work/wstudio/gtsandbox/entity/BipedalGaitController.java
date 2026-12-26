package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 双脚分立程序化行走控制器（强化版：大步幅 + 高抬腿深屈膝 + 陡坡/涉水地形自适应 + 骨盆跟随）：
 *
 * 改进亮点：
 * 1. 落脚点采样复用 GiantessMacroLocomotion.sampleSolidGroundY，直接穿透水面与树叶踩实真实海底/山坡；
 * 2. 步幅扩大至 scale * 0.42（50x 单步跨出 21 格！），彻底告别“身子很大却迈不开腿”的碎步感；
 * 3. 大幅增强迈步与上坡时的抬脚弧高（High-Knee Arc），迈过陡坡时自动抬高越过目标坡顶，屈膝动作干脆有力；
 * 4. 骨盆随双脚高差更充分下沉承重，避免高坡单脚踩空或拉直脱节。
 */
public class BipedalGaitController {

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
            float leftUpperRotX, float leftLowerRotX,
            float rightUpperRotX, float rightLowerRotX,
            float armSwingFactor
    ) {
        public static final GaitPose STANDING = new GaitPose(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
    }

    private final FootState leftFoot = new FootState();
    private final FootState rightFoot = new FootState();
    private float smoothedPelvisOffsetPx = 0.0F;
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

        // 放开步幅：50x 约 20~22 格触发一次大跨步，10x 约 4.2 格，大体型真正迈开长腿！
        double strideThreshold = Math.max(1.1D, scale * 0.42D);
        double leadDistance = isMoving ? Mth.clamp(speed * 13.5D, strideThreshold * 0.45D, strideThreshold * 0.95D) : 0.0D;
        Vec3 leadOffset = isMoving ? horizVel.normalize().scale(leadDistance) : Vec3.ZERO;

        Vec3 leftAnchor = GiantessKinematics.modelPxToWorld(entity, 2.0D, 0.0D, 0.0D).add(leadOffset);
        Vec3 rightAnchor = GiantessKinematics.modelPxToWorld(entity, -2.0D, 0.0D, 0.0D).add(leadOffset);

        Vec3 idealLeft = sampleGround(entity, leftAnchor, scale);
        Vec3 idealRight = sampleGround(entity, rightAnchor, scale);

        // 超大跨度瞬移保护
        double maxTether = Math.max(5.0D, scale * 1.45D);
        if (this.leftFoot.currentWorldPos.distanceTo(idealLeft) > maxTether
                || this.rightFoot.currentWorldPos.distanceTo(idealRight) > maxTether) {
            this.resetToGround(entity);
        }

        // 1. 严格互斥交替迈步
        if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            double leftErr = horizontalDist(this.leftFoot.currentWorldPos, idealLeft);
            double rightErr = horizontalDist(this.rightFoot.currentWorldPos, idealRight);

            // 上坡时若某只脚与地面高度差明显，也提早触发抬脚跨坡
            double leftVertErr = Math.abs(this.leftFoot.currentWorldPos.y - idealLeft.y);
            double rightVertErr = Math.abs(this.rightFoot.currentWorldPos.y - idealRight.y);
            double vertTrigger = Math.max(0.8D, scale * 0.16D);

            double triggerDist = isMoving ? strideThreshold : Math.max(0.55D, scale * 0.16D);
            boolean leftNeeds = leftErr > triggerDist || leftVertErr > vertTrigger;
            boolean rightNeeds = rightErr > triggerDist || rightVertErr > vertTrigger;

            if (leftNeeds && rightNeeds) {
                if (leftErr > rightErr * 1.15D || !this.lastMovedWasLeft) {
                    this.startStep(this.leftFoot, idealLeft);
                    this.lastMovedWasLeft = true;
                } else {
                    this.startStep(this.rightFoot, idealRight);
                    this.lastMovedWasLeft = false;
                }
            } else if (leftNeeds) {
                this.startStep(this.leftFoot, idealLeft);
                this.lastMovedWasLeft = true;
            } else if (rightNeeds) {
                this.startStep(this.rightFoot, idealRight);
                this.lastMovedWasLeft = false;
            }
        }

        // 2. 推进摆动脚的高抬腿抛物线轨迹（体型越大步频越沉稳，弧高越有张力）
        float stepDurationTicks = Mth.clamp(8.0F + scale * 0.24F, 9.0F, 22.0F);
        float stepDelta = 1.0F / stepDurationTicks;
        // 显著提升抬脚弧高（约腿长的 32%），让高抬腿屈膝动作清晰大气！
        double baseArcHeight = Math.max(0.9D, scale * 0.25D);

        this.advanceFoot(this.leftFoot, idealLeft, stepDelta, baseArcHeight, scale);
        this.advanceFoot(this.rightFoot, idealRight, stepDelta, baseArcHeight, scale);

        // 3. 骨盆高度跟随（更充分下沉贴合高低坡，迈步中段重心起伏明显）
        double leftRelY = (this.leftFoot.currentWorldPos.y - entity.getY()) / unit;
        double rightRelY = (this.rightFoot.currentWorldPos.y - entity.getY()) / unit;
        double minFootPx = Math.min(leftRelY, rightRelY);
        double maxFootPx = Math.max(leftRelY, rightRelY);

        double stepLiftWave = 0.0D;
        if (this.leftFoot.isStepping()) {
            stepLiftWave = Mth.sin(this.leftFoot.stepProgress * Mth.PI) * 0.85D;
        } else if (this.rightFoot.isStepping()) {
            stepLiftWave = Mth.sin(this.rightFoot.stepProgress * Mth.PI) * 0.85D;
        }

        // 双脚踩在不同高度坡面时，骨盆允许更大幅度自适应调整 [-6.0, +4.0] px
        float targetPelvisPx = (float) Mth.clamp(minFootPx + (maxFootPx - minFootPx) * 0.25D + stepLiftWave, -6.0D, 4.0D);
        this.smoothedPelvisOffsetPx = Mth.lerp(0.28F, this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 4. 2-Bone Leg IK 精确解算双腿
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        Vec3 leftHipPx = new Vec3(2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);

        GiantessKinematics.LegIKResult leftLegIK = GiantessKinematics.solveLeg2BoneIK(leftHipPx, leftFootPx, 6.0D, 6.0D);
        GiantessKinematics.LegIKResult rightLegIK = GiantessKinematics.solveLeg2BoneIK(rightHipPx, rightFootPx, 6.0D, 6.0D);

        // 更大步幅时自然增加摆臂力度
        float rawArmSwing = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 6.5D), -1.25F, 1.25F);
        this.smoothedArmSwing = Mth.lerp(0.26F, this.smoothedArmSwing, rawArmSwing);

        return new GaitPose(
                this.smoothedPelvisOffsetPx,
                leftLegIK.upperRotXDeg(), leftLegIK.lowerRotXDeg(),
                rightLegIK.upperRotXDeg(), rightLegIK.lowerRotXDeg(),
                this.smoothedArmSwing
        );
    }

    public void resetToGround(GiantessDummyEntity entity) {
        float scale = entity.getGiantessScale();
        Vec3 leftAnchor = GiantessKinematics.modelPxToWorld(entity, 2.0D, 0.0D, 0.0D);
        Vec3 rightAnchor = GiantessKinematics.modelPxToWorld(entity, -2.0D, 0.0D, 0.0D);

        Vec3 leftGround = sampleGround(entity, leftAnchor, scale);
        Vec3 rightGround = sampleGround(entity, rightAnchor, scale);

        this.leftFoot.currentWorldPos = leftGround;
        this.leftFoot.stepStartPos = leftGround;
        this.leftFoot.stepTargetPos = leftGround;
        this.leftFoot.stepProgress = 1.0F;
        this.leftFoot.initialized = true;

        this.rightFoot.currentWorldPos = rightGround;
        this.rightFoot.stepStartPos = rightGround;
        this.rightFoot.stepTargetPos = rightGround;
        this.rightFoot.stepProgress = 1.0F;
        this.rightFoot.initialized = true;
    }

    private void startStep(FootState foot, Vec3 targetPos) {
        foot.stepStartPos = foot.currentWorldPos;
        foot.stepTargetPos = targetPos;
        foot.stepProgress = 0.0F;
    }

    private void advanceFoot(FootState foot, Vec3 latestIdeal, float stepDelta, double baseArcHeight, float scale) {
        if (!foot.isStepping()) {
            return;
        }
        foot.stepTargetPos = foot.stepTargetPos.lerp(latestIdeal, 0.30D);
        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);

        float t = foot.stepProgress;
        float smoothT = t * t * (3.0F - 2.0F * t);

        double x = Mth.lerp(smoothT, foot.stepStartPos.x, foot.stepTargetPos.x);
        double z = Mth.lerp(smoothT, foot.stepStartPos.z, foot.stepTargetPos.z);

        // 上坡时让脚部弧线中段高出起止两点的最高点（再额外抬起），清晰呈现“高抬腿跨上坡面”！
        double linearY = Mth.lerp(smoothT, foot.stepStartPos.y, foot.stepTargetPos.y);
        double peakClearanceY = Math.max(foot.stepStartPos.y, foot.stepTargetPos.y) + baseArcHeight;
        double arcWave = Mth.sin(t * Mth.PI);
        // 限制最大抬脚高度不超过胯部下方（防止脚抬穿进胸口）
        double y = Mth.lerp(arcWave, linearY, Math.min(peakClearanceY, linearY + scale * 0.45D));

        foot.currentWorldPos = new Vec3(x, y, z);
    }

    private static Vec3 sampleGround(GiantessDummyEntity entity, Vec3 anchor, float scale) {
        double groundY = GiantessMacroLocomotion.sampleSolidGroundY(
                entity.level(), anchor.x, anchor.z, entity.getY(), scale);
        return new Vec3(anchor.x, groundY, anchor.z);
    }

    private static double horizontalDist(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }
}
