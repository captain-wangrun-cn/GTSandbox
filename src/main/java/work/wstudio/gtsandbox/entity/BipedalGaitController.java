package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 重心主导双腿（Body-First CoM Stabilization）+ 双脚独立落点搜索 + 真实脚掌桥接步态控制器：
 *
 * 1. 路线同高优先落点搜索：沿台阶/高低落差断面行走时，优先在预定重心高度所在的同层台面上落脚，
 *    不会毫无必要地把一只脚总往低处沟里踩；且采用 5 点真实脚掌面积桥接窄裂隙；
 * 2. 真人级稳态重心（Compliant Knee Absorption）：当确实需要一只脚踩高处、一只脚踩低处跨断面行走时，
 *    骨盆稳态锚定在双脚轨道的低侧稳态基准上（Math.min(steadyCruisePelvis, stanceLimit)），
 *    高侧腿主动屈膝吸收高度差，换脚时上半身与头部完全不跟着上蹿下跳；
 * 3. 双手撑地脱困攀爬腿部姿态（computeClimbingPose）：深坑爬升时双膝自然屈膝蹬壁，绝不畸形折叠。
 */
public class BipedalGaitController {

    // 独立落脚点候选偏移（模型局部 px：左脚在 +X 侧，右脚取对称 -X）
    // 包含内收贴边位（沿台阶/断崖边走时可稳踩同高台面）与外展宽位（崎岖坡面分腿受力）
    private static final double[][] LEFT_FOOTHOLD_OFFSETS_PX = {
            { 2.2D,  0.0D},  // 标准站位
            { 1.35D, 0.0D},  // 内收贴边站位（顺着台阶断面行走时保持同高不踏空）
            { 1.55D,-1.8D},  // 内收前落点
            { 3.8D,  0.0D},  // 外展宽站位（山地斜坡分腿稳固支撑）
            { 3.3D, -2.0D},  // 外前落点
            { 2.0D, -2.2D},  // 正前落点
            { 4.4D,  1.2D},  // 宽外后落点
            { 1.8D,  1.8D}   // 内后保守落点
    };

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

        /**
         * 返回本脚当前在真实地面上的连续轨道高度（绝不包含悬空抬脚弧线），用于稳定计算全身重心。
         */
        public double getContinuousGroundY() {
            if (!this.isStepping()) {
                return this.currentWorldPos.y;
            }
            float t = this.stepProgress;
            float smooth = t * t * (3.0F - 2.0F * t);
            return Mth.lerp(smooth, this.stepStartPos.y, this.stepTargetPos.y);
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
    private float landingDipPx = 0.0F;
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

        // 1. 严格互斥交替迈步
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

        // 2. 推进摆动脚轨迹并捕获落地事件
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

        if (landedPos != null) {
            this.landingDipPx = -0.20F;
        }
        this.landingDipPx = Mth.lerp(0.18F, this.landingDipPx, 0.0F);

        // 3. 真人级稳态重心（重心主导腿，而非双腿轮流拖拽重心上下颠簸！）：
        //    - 取左右双脚连续地面轨道的较低值作为稳态巡航基准（steadyCruisePelvisPx）；
        //    - 再与当前着地支撑脚的欧氏可达上限取 min；
        //    - 顺着台阶/高低断面行走时，踩高处那只脚由膝盖自然弯曲吸收落差，上半身始终平稳滑行，绝不一步一高一低！
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        double leftGroundPxY = (this.leftFoot.getContinuousGroundY() - entity.getY()) / unit;
        double rightGroundPxY = (this.rightFoot.getContinuousGroundY() - entity.getY()) / unit;
        double lowerTrackPxY = Math.min(leftGroundPxY, rightGroundPxY);
        double steadyCruisePelvisPx = lowerTrackPxY - 0.22D;

        double leftStanceLimit = computeStancePelvisPx(leftFootPx, 2.0D);
        double rightStanceLimit = computeStancePelvisPx(rightFootPx, -2.0D);
        double stanceLimitPx;
        if (this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            stanceLimitPx = rightStanceLimit;
        } else if (this.rightFoot.isStepping() && !this.leftFoot.isStepping()) {
            stanceLimitPx = leftStanceLimit;
        } else {
            stanceLimitPx = Math.min(leftStanceLimit, rightStanceLimit);
        }

        double rawTargetPelvis = Math.min(steadyCruisePelvisPx, stanceLimitPx) + this.landingDipPx;
        float targetPelvisPx = (float) Mth.clamp(rawTargetPelvis, -5.5D, 3.0D);
        this.smoothedPelvisOffsetPx = Mth.lerp(0.14F, this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 4. 3D 2-Bone Leg IK（含外展分腿 rotZ 与深屈膝吸收落差）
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
     * 双手撑地爬出深坑/海沟时的程序化下肢蹬爬姿态：
     * 双膝自然弯曲并随攀爬进度交替提膝上台，彻底杜绝陷入坑内时双腿向上畸形折叠！
     */
    public GaitPose computeClimbingPose(float hoistProgress, float climbTicks) {
        float phase = climbTicks * 0.22F;
        // 攀爬前半程双腿垂弯蹬壁，后半程左膝率先上提跨上台沿、右腿发力蹬伸
        float leftDrive = Mth.clamp(hoistProgress * 1.4F, 0.0F, 1.0F);
        float leftUpperX = Mth.lerp(leftDrive, 18.0F + Mth.sin(phase) * 10.0F, 58.0F);
        float leftLowerX = Mth.lerp(leftDrive, -38.0F - Math.max(0.0F, Mth.sin(phase)) * 18.0F, -86.0F);

        float rightUpperX = Mth.lerp(leftDrive, 14.0F - Mth.sin(phase) * 10.0F, 24.0F);
        float rightLowerX = Mth.lerp(leftDrive, -32.0F - Math.max(0.0F, -Mth.sin(phase)) * 18.0F, -48.0F);

        this.smoothedPelvisOffsetPx = Mth.lerp(0.20F, this.smoothedPelvisOffsetPx, -0.6F);
        this.smoothedArmSwing = Mth.lerp(0.25F, this.smoothedArmSwing, 0.0F);

        return new GaitPose(
                this.smoothedPelvisOffsetPx,
                leftUpperX, -10.0F, leftLowerX,
                rightUpperX, 10.0F, rightLowerX,
                0.0F,
                null
        );
    }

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
        this.smoothedPelvisOffsetPx = -0.22F;
        this.landingDipPx = 0.0F;
    }

    /**
     * 路线同高优先 + 脚掌桥接落点搜索：
     * - 使用 sampleFootSurfaceY 按真实脚掌面积采样，轻松桥接窄裂隙与海沟；
     * - 强偏好与当前预定行走路线高度（entity.getY()）及另一只脚高度一致的稳固台面，
     *   顺着台阶/断崖边走时自然收脚贴边走，不再盲目一脚高一脚低。
     */
    private static Vec3 findBestFoothold(GiantessDummyEntity entity, boolean isLeft,
                                         Vec3 leadOffset, @Nullable Vec3 otherFootWorld, float scale) {
        Level level = entity.level();
        double signX = isLeft ? 1.0D : -1.0D;
        double legMaxComfortDiff = scale * 0.40D;
        double minFootSeparation = Math.max(0.85D, scale * 0.16D);
        double probeRadius = Math.max(0.8D, scale * 0.08D);
        double heightScaleNorm = Math.max(1.0D, scale * 0.14D);

        Vec3 bestPos = null;
        double bestScore = -1.0E9D;

        for (int i = 0; i < LEFT_FOOTHOLD_OFFSETS_PX.length; i++) {
            double pxX = LEFT_FOOTHOLD_OFFSETS_PX[i][0] * signX;
            double pxZ = LEFT_FOOTHOLD_OFFSETS_PX[i][1];

            Vec3 candAnchor = GiantessKinematics.modelPxToWorld(entity, pxX, 0.0D, pxZ).add(leadOffset);
            double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z, entity.getY(), scale);
            Vec3 candPos = new Vec3(candAnchor.x, groundY, candAnchor.z);

            double yN = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z - probeRadius, groundY, scale);
            double yS = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z + probeRadius, groundY, scale);
            double yE = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x + probeRadius, candAnchor.z, groundY, scale);
            double yW = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x - probeRadius, candAnchor.z, groundY, scale);
            double roughness = Math.abs(yN - groundY) + Math.abs(yS - groundY)
                    + Math.abs(yE - groundY) + Math.abs(yW - groundY);

            double score = 100.0D - roughness * (7.5D / Math.max(1.0D, scale * 0.1D));

            // 强激励：落脚点高度贴合预定路线高度，减少无谓的高低跨步耗能
            double heightDelta = Math.abs(groundY - entity.getY());
            if (heightDelta > legMaxComfortDiff) {
                score -= 60.0D + (heightDelta - legMaxComfortDiff) * 28.0D;
            } else {
                score -= (heightDelta / heightScaleNorm) * 14.0D;
            }

            // 适度激励两脚高度协调（如果同侧有同高稳固面，优先踩同高面；若整侧都是坡面，仍允许自然分腿）
            if (otherFootWorld != null) {
                double footLevelDiff = Math.abs(groundY - otherFootWorld.y);
                score -= (footLevelDiff / heightScaleNorm) * 6.5D;

                double sep = horizontalDist(candPos, otherFootWorld);
                if (sep < minFootSeparation) {
                    score -= (minFootSeparation - sep) * 42.0D;
                }
            }

            double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(level, candAnchor.x, candAnchor.z, groundY);
            score -= Math.min(waterDepth, 12.0D) * 1.2D;

            // 平地偏好自然标准站宽（i == 0）；崎岖坡面允许并轻微鼓励适度分腿稳住重心
            if (roughness < 0.45D && heightDelta < scale * 0.08D) {
                score -= Math.abs(Math.abs(pxX) - 2.2D) * 2.4D + Math.abs(pxZ) * 0.8D;
            } else {
                score += (Math.abs(pxX) - 2.0D) * 1.6D;
            }

            if (score > bestScore) {
                bestScore = score;
                bestPos = candPos;
            }
        }

        if (bestPos == null) {
            Vec3 fallback = GiantessKinematics.modelPxToWorld(entity, 2.2D * signX, 0.0D, 0.0D).add(leadOffset);
            double gy = GiantessMacroLocomotion.sampleFootSurfaceY(level, fallback.x, fallback.z, entity.getY(), scale);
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
