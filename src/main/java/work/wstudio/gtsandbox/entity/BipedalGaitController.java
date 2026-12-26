package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 双脚分立程序化行走控制器（Bipedal Procedural Gait + 地形高度采样 + 骨盆跟随）：
 *
 * 核心原则：
 * 1. 左脚与右脚各自持有真实世界落脚点（Stance Foot），支撑期牢牢钉在地面上不滑步；
 * 2. 两脚严格交替迈步（同一时刻最多一只脚离地），避免浮空或顺拐；
 * 3. 迈步落脚点实时采样真实世界地形顶面高度（支持台阶、斜坡与超大体型跨阶）；
 * 4. 骨盆高度（pelvisOffsetPx）平滑跟随两脚地形高度差与迈步重心起伏，
 *    再用 2-Bone Leg IK 实时解算左右大腿与小腿旋转角，做到视觉渲染与硬碰撞箱 100% 同步！
 */
public class BipedalGaitController {

    public static final class FootState {
        public Vec3 currentWorldPos = Vec3.ZERO;
        public Vec3 stepStartPos = Vec3.ZERO;
        public Vec3 stepTargetPos = Vec3.ZERO;
        public float stepProgress = 1.0F; // 1.0 = 稳稳踩地；[0, 1) = 正在迈步中
        public boolean initialized = false;

        public boolean isStepping() {
            return this.stepProgress < 1.0F;
        }
    }

    public record GaitPose(
            float pelvisOffsetPx,
            float leftUpperRotX, float leftLowerRotX,
            float rightUpperRotX, float rightLowerRotX,
            float armSwingFactor // [-1, 1] 供双臂随双腿反相自然摆动
    ) {
        public static final GaitPose STANDING = new GaitPose(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
    }

    private final FootState leftFoot = new FootState();
    private final FootState rightFoot = new FootState();
    private float smoothedPelvisOffsetPx = 0.0F;
    private float smoothedArmSwing = 0.0F;
    private boolean lastMovedWasLeft = false;
    private float lastScale = -1.0F;

    /**
     * 每 tick 在服务端运行：推进双脚独立状态机并输出下肢 2-Bone IK 姿态。
     */
    public GaitPose tick(GiantessDummyEntity entity) {
        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D; // 1px 对应的世界格数

        // 体型切换或刚生成时重置双脚到当前脚底真实地形表面
        if (!this.leftFoot.initialized || !this.rightFoot.initialized || Math.abs(scale - this.lastScale) > 0.05F) {
            this.resetToGround(entity);
            this.lastScale = scale;
        }

        // 计算理想落脚点（带速度前瞻：行走时理想落脚点自动前移半步，产生自然大步幅）
        Vec3 vel = entity.getDeltaMovement();
        Vec3 horizVel = new Vec3(vel.x, 0.0D, vel.z);
        double speed = horizVel.length();
        boolean isMoving = speed > 0.012D;

        // 步幅与抬脚高度随体型 scale 等比缩放（大体型步子更大、步频更沉稳）
        double strideThreshold = Math.max(0.8D, scale * 0.28D); // 10x -> 2.8 格触发迈步；40x -> 11.2 格
        double leadDistance = isMoving ? Mth.clamp(speed * 11.0D, 0.0D, strideThreshold * 0.85D) : 0.0D;
        Vec3 leadOffset = isMoving ? horizVel.normalize().scale(leadDistance) : Vec3.ZERO;

        Vec3 leftAnchor = GiantessKinematics.modelPxToWorld(entity, 2.0D, 0.0D, 0.0D).add(leadOffset);
        Vec3 rightAnchor = GiantessKinematics.modelPxToWorld(entity, -2.0D, 0.0D, 0.0D).add(leadOffset);

        Vec3 idealLeft = sampleGroundPoint(entity.level(), leftAnchor, entity.getY(), scale);
        Vec3 idealRight = sampleGroundPoint(entity.level(), rightAnchor, entity.getY(), scale);

        // 瞬移或拉扯过远保护（超过腿长 1.5 倍直接重置）
        double maxTether = Math.max(4.0D, scale * 1.15D);
        if (this.leftFoot.currentWorldPos.distanceTo(idealLeft) > maxTether
                || this.rightFoot.currentWorldPos.distanceTo(idealRight) > maxTether) {
            this.resetToGround(entity);
        }

        // 1. 判定是否触发新的迈步（严格互斥：另一只脚必须踩稳，且优先距离偏差更大的那只脚）
        if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            double leftErr = horizontalDist(this.leftFoot.currentWorldPos, idealLeft);
            double rightErr = horizontalDist(this.rightFoot.currentWorldPos, idealRight);

            // 静止停稳后，如果两脚还岔开较远（收脚阈值更小），自动收拢归位站直
            double triggerDist = isMoving ? strideThreshold : Math.max(0.45D, scale * 0.14D);

            boolean leftNeeds = leftErr > triggerDist;
            boolean rightNeeds = rightErr > triggerDist;

            if (leftNeeds && rightNeeds) {
                // 优先交替，若某侧落后明显则让落后脚先迈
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

        // 2. 推进摆动脚的抛物线轨迹（体型越大，单步耗时越沉稳：10x 约 10 tick，40x 约 18 tick）
        float stepDurationTicks = Mth.clamp(7.0F + scale * 0.28F, 8.0F, 24.0F);
        float stepDelta = 1.0F / stepDurationTicks;
        double arcHeight = Math.max(0.6D, scale * 0.16D);

        this.advanceFoot(this.leftFoot, idealLeft, stepDelta, arcHeight);
        this.advanceFoot(this.rightFoot, idealRight, stepDelta, arcHeight);

        // 3. 骨盆高度跟随（低脚拉低骨盆防腿拉脱臼 + 迈步中段重心微抬）
        double leftRelY = (this.leftFoot.currentWorldPos.y - entity.getY()) / unit;
        double rightRelY = (this.rightFoot.currentWorldPos.y - entity.getY()) / unit;
        double minFootPx = Math.min(leftRelY, rightRelY);
        double maxFootPx = Math.max(leftRelY, rightRelY);

        // 双脚高低差时骨盆略微下沉以保证较低那只脚能踩实地面，同时叠加轻微步态起伏
        double stepLiftWave = 0.0D;
        if (this.leftFoot.isStepping()) {
            stepLiftWave = Mth.sin(this.leftFoot.stepProgress * Mth.PI) * 0.55D;
        } else if (this.rightFoot.isStepping()) {
            stepLiftWave = Mth.sin(this.rightFoot.stepProgress * Mth.PI) * 0.55D;
        }

        float targetPelvisPx = (float) Mth.clamp(minFootPx + (maxFootPx - minFootPx) * 0.22D + stepLiftWave, -4.5D, 3.5D);
        this.smoothedPelvisOffsetPx = Mth.lerp(0.28F, this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 4. 将两只脚的真实世界坐标逆变换回模型局部像素坐标，解算下肢 2-Bone Leg IK
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        Vec3 leftHipPx = new Vec3(2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);

        GiantessKinematics.LegIKResult leftLegIK = GiantessKinematics.solveLeg2BoneIK(leftHipPx, leftFootPx, 6.0D, 6.0D);
        GiantessKinematics.LegIKResult rightLegIK = GiantessKinematics.solveLeg2BoneIK(rightHipPx, rightFootPx, 6.0D, 6.0D);

        // 根据左右脚前后差值计算自然反相摆臂系数（左脚在前 -> 右臂前摆）
        float rawArmSwing = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 8.0D), -1.0F, 1.0F);
        this.smoothedArmSwing = Mth.lerp(0.25F, this.smoothedArmSwing, rawArmSwing);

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

        Vec3 leftGround = sampleGroundPoint(entity.level(), leftAnchor, entity.getY(), scale);
        Vec3 rightGround = sampleGroundPoint(entity.level(), rightAnchor, entity.getY(), scale);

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

    private void advanceFoot(FootState foot, Vec3 latestIdeal, float stepDelta, double arcHeight) {
        if (!foot.isStepping()) {
            return;
        }
        // 迈步过程中微微追踪最新落脚点，应对实体转向或变速
        foot.stepTargetPos = foot.stepTargetPos.lerp(latestIdeal, 0.25D);
        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);

        // 平滑缓动曲线（SmoothStep）
        float t = foot.stepProgress;
        float smoothT = t * t * (3.0F - 2.0F * t);

        double x = Mth.lerp(smoothT, foot.stepStartPos.x, foot.stepTargetPos.x);
        double z = Mth.lerp(smoothT, foot.stepStartPos.z, foot.stepTargetPos.z);
        double baseY = Mth.lerp(smoothT, foot.stepStartPos.y, foot.stepTargetPos.y);
        double heightDiff = Math.abs(foot.stepTargetPos.y - foot.stepStartPos.y);
        double lift = Mth.sin(t * Mth.PI) * (arcHeight + heightDiff * 0.35D);

        foot.currentWorldPos = new Vec3(x, baseY + lift, z);
    }

    /**
     * 在给定水平坐标 (x, z) 向下扫描真实固体方块顶面高度，适配不同体型的跨阶高度。
     */
    private static Vec3 sampleGroundPoint(Level level, Vec3 anchor, double entityY, float scale) {
        int bx = Mth.floor(anchor.x);
        int bz = Mth.floor(anchor.z);

        // 上下搜索范围随体型放大（10x 向上扫 4 格、向下扫 5 格；40x 向上扫 12 格、向下扫 14 格）
        int searchUp = Mth.clamp(Mth.ceil(scale * 0.32F), 2, 16);
        int searchDown = Mth.clamp(Mth.ceil(scale * 0.40F), 3, 20);
        int startY = Mth.floor(entityY) + searchUp;
        int minY = Math.max(level.getMinBuildHeight(), Mth.floor(entityY) - searchDown);

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = startY; y >= minY; y--) {
            pos.set(bx, y, bz);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (!shape.isEmpty()) {
                double topY = y + shape.max(net.minecraft.core.Direction.Axis.Y);
                return new Vec3(anchor.x, topY, anchor.z);
            }
        }
        return new Vec3(anchor.x, entityY, anchor.z);
    }

    private static double horizontalDist(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }
}
