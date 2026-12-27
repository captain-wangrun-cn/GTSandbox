package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 纯物理重心驱动 + 真实地形采样 IK 的生活姿态控制器（零硬编码死动画！）：
 * <ul>
 *   <li>{@link #POSTURE_STANDING}：站立（由步态/攀岩/奔跑接管）</li>
 *   <li>{@link #POSTURE_SITTING}：坐下（自动识别平地屈膝坐 vs 悬崖/高台边缘垂腿悠闲荡脚，双手 2-Bone IK 真实撑住台面维持重心！）</li>
 *   <li>{@link #POSTURE_KNEELING}：单膝跪地·俯身温柔观察（单膝真实贴地、另一脚前踩形成三角重心、单手撑地或搭膝、上半身柔顺前倾贴近地面玩家）</li>
 *   <li>{@link #POSTURE_LYING}：趴下休息（双肘/前臂 2-Bone IK 真实撑地托胸抬首，双小腿在身后悠闲交替轻晃）</li>
 *   <li>{@link #POSTURE_CURL_SLEEP}：猫咪蜷缩侧卧睡觉（柔和弓背侧卧、双腿向侧前方优雅蜷缩、双臂环抱护胸枕头、客户端自动安详闭眼）</li>
 * </ul>
 * 所有目标角全部进入实体统一二阶弹簧惯性 {@code JointInertia} 与满帧客户端插值，任意姿态间自然平滑过渡，
 * 且 12 块真·3D 旋转 OBB 100% 同步变形，玩家可自由走上坐姿大腿、单膝斜坡或趴姿后背！
 */
public final class GiantessPostureController {

    public static final int POSTURE_STANDING = 0;
    public static final int POSTURE_SITTING = 1;
    public static final int POSTURE_KNEELING = 2;
    public static final int POSTURE_LYING = 3;
    public static final int POSTURE_CURL_SLEEP = 4;
    public static final int POSTURE_COUNT = 5;

    public record PosturePose(
            float pelvisOffsetPx,
            float pelvisShiftXPx,
            float torsoPitchDeg,
            float torsoRollDeg,
            float leftLegUpX, float leftLegUpY, float leftLegUpZ, float leftLegLowX,
            float rightLegUpX, float rightLegUpY, float rightLegUpZ, float rightLegLowX,
            float leftArmIkWeight, float leftArmUpX, float leftArmUpY, float leftArmUpZ, float leftArmLowX,
            float rightArmIkWeight, float rightArmUpX, float rightArmUpY, float rightArmUpZ, float rightArmLowX,
            float headWatchWeight, float headWatchPitchDeg, float headWatchYawDeg,
            boolean eyesClosed
    ) {
    }

    private int postureTicks = 0;
    private int lastPosture = POSTURE_STANDING;
    private float smoothedPelvisPx = 0.0F;
    private float smoothedShiftXPx = 0.0F;
    private boolean cliffEdgeSitting = false;

    public static String getDisplayName(int posture) {
        return switch (Mth.clamp(posture, POSTURE_STANDING, POSTURE_CURL_SLEEP)) {
            case POSTURE_SITTING -> "坐下";
            case POSTURE_KNEELING -> "单膝俯身";
            case POSTURE_LYING -> "趴下休息";
            case POSTURE_CURL_SLEEP -> "蜷缩猫睡";
            default -> "站立";
        };
    }

    public void reset() {
        this.postureTicks = 0;
        this.lastPosture = POSTURE_STANDING;
        this.cliffEdgeSitting = false;
    }

    /**
     * 基于当前实体位置、脚下真实方块高度与重心平衡原则，实时解算目标生活姿态。
     */
    public PosturePose tick(GiantessDummyEntity entity, int posture, boolean rightArmBusyWithGrab, boolean playerOnHead) {
        if (posture != this.lastPosture) {
            this.postureTicks = 0;
            this.lastPosture = posture;
            this.cliffEdgeSitting = false;
        }
        this.postureTicks++;

        return switch (posture) {
            case POSTURE_SITTING -> computeSittingPose(entity, rightArmBusyWithGrab, playerOnHead);
            case POSTURE_KNEELING -> computeKneelingObservePose(entity, rightArmBusyWithGrab, playerOnHead);
            case POSTURE_LYING -> computeLyingRestPose(entity, rightArmBusyWithGrab, playerOnHead);
            case POSTURE_CURL_SLEEP -> computeCurlSleepPose(entity, rightArmBusyWithGrab);
            default -> new PosturePose(
                    0, 0, 0, 0,
                    0, 0, 0, 0,
                    0, 0, 0, 0,
                    0, 0, 0, -3, 8,
                    0, 0, 0, 3, 8,
                    0, 0, 0,
                    false
            );
        };
    }

    /**
     * 1. 坐下姿态：自动感知前方是否有悬崖/屋顶/高台落差！
     * - 悬崖边：大腿水平前伸出崖沿、小腿自然下垂轻柔荡脚，双手 2-Bone IK 真实撑在身侧台面上稳住重心；
     * - 平地：臀部落草地、双腿微八字自然屈膝踩实地面，双手向后侧真实撑地平衡重心。
     */
    private PosturePose computeSittingPose(GiantessDummyEntity entity, boolean rightArmBusy, boolean playerOnHead) {
        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D;
        double baseY = entity.getY();

        // 每 10 tick 检测一次前方是否为空旷崖边（高于下方地面 >= 0.25 * scale）
        if (this.postureTicks == 1 || this.postureTicks % 10 == 0) {
            Vec3 frontProbe = GiantessKinematics.modelPxToWorld(entity, 0.0D, 0.0D, -7.8D);
            double frontY = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), frontProbe.x, frontProbe.z, baseY, scale);
            this.cliffEdgeSitting = (baseY - frontY) >= Math.max(1.8D, scale * 0.24D);
        }

        float targetPelvisPx = this.cliffEdgeSitting ? -10.2F : -9.8F;
        this.smoothedPelvisPx = Mth.lerp(0.18F, this.smoothedPelvisPx, targetPelvisPx);
        this.smoothedShiftXPx = Mth.lerp(0.18F, this.smoothedShiftXPx, 0.0F);
        double pelvisPivotY = 12.0D + this.smoothedPelvisPx;

        // 缓慢自然呼吸微动
        float breath = Mth.sin(this.postureTicks * 0.055F);
        float torsoPitch = this.cliffEdgeSitting ? (-6.5F + breath * 1.1F) : (7.5F + breath * 1.0F);
        float torsoRoll = breath * 0.6F;

        float lLegUpX, lLegUpY, lLegUpZ, lLegLowX;
        float rLegUpX, rLegUpY, rLegUpZ, rLegLowX;

        if (this.cliffEdgeSitting) {
            // 悬崖边垂腿坐 + 轻柔异相悠闲荡脚
            float swayL = Mth.sin(this.postureTicks * 0.085F) * 11.0F;
            float swayR = Mth.sin(this.postureTicks * 0.085F + 2.4F) * 11.0F;
            lLegUpX = 86.0F;
            lLegUpY = -5.0F;
            lLegUpZ = -4.5F;
            lLegLowX = Mth.clamp(-84.0F + swayL, -108.0F, -56.0F);

            rLegUpX = 86.0F;
            rLegUpY = 5.0F;
            rLegUpZ = 4.5F;
            rLegLowX = Mth.clamp(-84.0F + swayR, -108.0F, -56.0F);
        } else {
            // 平地优雅屈膝坐姿：左右脚掌真实贴合脚下地面方块高度
            Vec3 lFootWorld = sampleGroundedModelPoint(entity, 3.2D, -7.8D, baseY, scale);
            Vec3 rFootWorld = sampleGroundedModelPoint(entity, -3.2D, -7.2D, baseY, scale);
            Vec3 lFootPx = GiantessKinematics.worldToModelPx(entity, lFootWorld);
            Vec3 rFootPx = GiantessKinematics.worldToModelPx(entity, rFootWorld);

            GiantessKinematics.LegIKResult lIK = GiantessKinematics.solveLeg2BoneIK(
                    new Vec3(2.0D, pelvisPivotY, 0.0D),
                    new Vec3(lFootPx.x, Math.max(lFootPx.y, 0.0D), lFootPx.z),
                    6.0D, 6.0D, true, -10.0F);
            GiantessKinematics.LegIKResult rIK = GiantessKinematics.solveLeg2BoneIK(
                    new Vec3(-2.0D, pelvisPivotY, 0.0D),
                    new Vec3(rFootPx.x, Math.max(rFootPx.y, 0.0D), rFootPx.z),
                    6.0D, 6.0D, false, 10.0F);

            lLegUpX = lIK.upperRotXDeg();
            lLegUpY = lIK.upperRotYDeg();
            lLegUpZ = lIK.upperRotZDeg();
            lLegLowX = lIK.lowerRotXDeg();

            rLegUpX = rIK.upperRotXDeg();
            rLegUpY = rIK.upperRotYDeg();
            rLegUpZ = rIK.upperRotZDeg();
            rLegLowX = rIK.lowerRotXDeg();
        }

        // 双手 2-Bone Arm IK 真实撑在身侧/略后方的真实台面方块上（用重心三角形支撑上半身！）
        double handZPx = this.cliffEdgeSitting ? -1.4D : 2.6D;
        GiantessKinematics.ArmIKResult leftArmIK = solveGroundedSupportHand(
                entity, true, 6.4D, handZPx, baseY, scale, this.smoothedPelvisPx, torsoPitch, torsoRoll);
        GiantessKinematics.ArmIKResult rightArmIK = rightArmBusy
                ? GiantessKinematics.ArmIKResult.ZERO
                : solveGroundedSupportHand(entity, false, -6.4D, handZPx, baseY, scale, this.smoothedPelvisPx, torsoPitch, torsoRoll);

        float watchW = playerOnHead ? 0.0F : (this.cliffEdgeSitting ? 0.35F : 0.0F);
        float watchPitch = this.cliffEdgeSitting ? 14.0F : 0.0F;

        return new PosturePose(
                this.smoothedPelvisPx, this.smoothedShiftXPx,
                torsoPitch, torsoRoll,
                lLegUpX, lLegUpY, lLegUpZ, lLegLowX,
                rLegUpX, rLegUpY, rLegUpZ, rLegLowX,
                1.0F, leftArmIK.upperRotXDeg(), leftArmIK.upperRotYDeg(), -7.0F, leftArmIK.lowerRotXDeg(),
                rightArmBusy ? 0.0F : 1.0F, rightArmIK.upperRotXDeg(), rightArmIK.upperRotYDeg(), 7.0F, rightArmIK.lowerRotXDeg(),
                watchW, watchPitch, 0.0F,
                false
        );
    }

    /**
     * 2. 单膝跪地·俯身温柔观察姿态：
     * - 右膝稳跪真实地面，左脚踏在身前形成宽阔三角重心；
     * - 上半身温柔前倾靠近地面（头部高度降到约一半身高，极适合近距离端详玩家）；
     * - 左手自然搭在左膝附近/撑地保持平衡，右手闲置时轻撑前方地面（抓取时释放给右臂 IK）。
     */
    private PosturePose computeKneelingObservePose(GiantessDummyEntity entity, boolean rightArmBusy, boolean playerOnHead) {
        float scale = entity.getGiantessScale();
        double baseY = entity.getY();

        this.smoothedPelvisPx = Mth.lerp(0.18F, this.smoothedPelvisPx, -5.8F);
        this.smoothedShiftXPx = Mth.lerp(0.18F, this.smoothedShiftXPx, 0.35F);
        double pelvisPivotY = 12.0D + this.smoothedPelvisPx;

        float breath = Mth.sin(this.postureTicks * 0.06F);
        float torsoPitch = -26.0F + breath * 1.2F;
        float torsoRoll = 2.5F;

        // 左腿前踩立膝支撑（真实贴地），右腿后折单膝跪地
        Vec3 lFootWorld = sampleGroundedModelPoint(entity, 3.0D, -5.2D, baseY, scale);
        Vec3 lFootPx = GiantessKinematics.worldToModelPx(entity, lFootWorld);
        GiantessKinematics.LegIKResult lIK = GiantessKinematics.solveLeg2BoneIK(
                new Vec3(2.0D + this.smoothedShiftXPx, pelvisPivotY, 0.0D),
                new Vec3(lFootPx.x, Math.max(lFootPx.y, 0.0D), lFootPx.z),
                6.0D, 6.0D, true, -8.0F);

        // 右腿膝盖着地、小腿自然向后平放地面
        float rLegUpX = -6.0F;
        float rLegUpY = 6.0F;
        float rLegUpZ = 5.0F;
        float rLegLowX = -96.0F;

        // 左手轻搭在立起的左膝上方/侧面，右手若未抓取则柔和撑在前方地面形成稳定三角重心
        Vec3 leftKneeTopPx = new Vec3(3.4D, 7.6D, -4.4D);
        Vec3 leftTargetInTorso = GiantessKinematics.inverseRotateAroundPelvis(
                new Vec3(leftKneeTopPx.x - this.smoothedShiftXPx, leftKneeTopPx.y, leftKneeTopPx.z),
                pelvisPivotY, torsoPitch, torsoRoll);
        GiantessKinematics.ArmIKResult leftArmIK = GiantessKinematics.solveArm2BoneIK(
                new Vec3(5.5D, 23.0D + this.smoothedPelvisPx, 0.0D), leftTargetInTorso, 5.0D, 6.0D);

        GiantessKinematics.ArmIKResult rightArmIK = rightArmBusy
                ? GiantessKinematics.ArmIKResult.ZERO
                : solveGroundedSupportHand(entity, false, -5.2D, -7.2D, baseY, scale, this.smoothedPelvisPx, torsoPitch, torsoRoll);

        return new PosturePose(
                this.smoothedPelvisPx, this.smoothedShiftXPx,
                torsoPitch, torsoRoll,
                lIK.upperRotXDeg(), lIK.upperRotYDeg(), lIK.upperRotZDeg(), lIK.lowerRotXDeg(),
                rLegUpX, rLegUpY, rLegUpZ, rLegLowX,
                1.0F, leftArmIK.upperRotXDeg(), leftArmIK.upperRotYDeg(), -5.0F, leftArmIK.lowerRotXDeg(),
                rightArmBusy ? 0.0F : 1.0F, rightArmIK.upperRotXDeg(), rightArmIK.upperRotYDeg(), 5.0F, rightArmIK.lowerRotXDeg(),
                0.0F, 0.0F, 0.0F,
                false
        );
    }

    /**
     * 3. 趴下休息姿态：
     * - 臀腹稳落地面，躯干平伏向前微昂胸（-74°），双前臂通过 2-Bone IK 真实撑在胸前地面托起上身；
     * - 双小腿在身后悠闲交替轻晃，整个背部形成宽阔平缓的可行走大斜面！
     */
    private PosturePose computeLyingRestPose(GiantessDummyEntity entity, boolean rightArmBusy, boolean playerOnHead) {
        float scale = entity.getGiantessScale();
        double baseY = entity.getY();

        this.smoothedPelvisPx = Mth.lerp(0.16F, this.smoothedPelvisPx, -9.4F);
        this.smoothedShiftXPx = Mth.lerp(0.16F, this.smoothedShiftXPx, 0.0F);

        float breath = Mth.sin(this.postureTicks * 0.05F);
        float torsoPitch = -74.0F + breath * 1.4F;
        float torsoRoll = 0.0F;

        // 双大腿向后平贴地面，两只小腿向天悠闲交替轻摆（经典二次元惬意趴姿）
        float kickL = Mth.sin(this.postureTicks * 0.075F) * 16.0F;
        float kickR = Mth.sin(this.postureTicks * 0.075F + 2.6F) * 16.0F;
        float lLegUpX = -78.0F;
        float lLegUpY = -4.0F;
        float lLegUpZ = -6.0F;
        float lLegLowX = Mth.clamp(-58.0F + kickL, -92.0F, -24.0F);

        float rLegUpX = -78.0F;
        float rLegUpY = 4.0F;
        float rLegUpZ = 6.0F;
        float rLegLowX = Mth.clamp(-58.0F + kickR, -92.0F, -24.0F);

        // 双臂撑地托起胸口，保持头颈自然抬起观察前方（绝不把脸埋进泥土！）
        GiantessKinematics.ArmIKResult leftArmIK = solveGroundedSupportHand(
                entity, true, 4.8D, -12.5D, baseY, scale, this.smoothedPelvisPx, torsoPitch, torsoRoll);
        GiantessKinematics.ArmIKResult rightArmIK = rightArmBusy
                ? GiantessKinematics.ArmIKResult.ZERO
                : solveGroundedSupportHand(entity, false, -4.8D, -12.5D, baseY, scale, this.smoothedPelvisPx, torsoPitch, torsoRoll);

        // 趴下时头部相对大幅前倾的躯干自然抬起平视前方（playerOnHead 时同样稳住不乱晃）
        float watchW = playerOnHead ? 0.55F : 0.45F;
        float watchPitch = -48.0F; // 抵消躯干 -74° 前倾，让视线舒服平视前方！

        return new PosturePose(
                this.smoothedPelvisPx, this.smoothedShiftXPx,
                torsoPitch, torsoRoll,
                lLegUpX, lLegUpY, lLegUpZ, lLegLowX,
                rLegUpX, rLegUpY, rLegUpZ, rLegLowX,
                1.0F, leftArmIK.upperRotXDeg(), leftArmIK.upperRotYDeg(), -6.0F, leftArmIK.lowerRotXDeg(),
                rightArmBusy ? 0.0F : 1.0F, rightArmIK.upperRotXDeg(), rightArmIK.upperRotYDeg(), 6.0F, rightArmIK.lowerRotXDeg(),
                watchW, watchPitch, 0.0F,
                false
        );
    }

    /**
     * 4. 猫咪蜷缩侧卧睡觉姿态：
     * - 侧卧着地、脊柱柔和弓背蜷缩、双腿并拢向侧前方深屈膝贴近胸腹、双臂温柔曲肘抱在胸前/枕在颊侧，
     * - 配合极慢深呼吸起伏与安详闭眼（eyesClosed = true）！
     */
    private PosturePose computeCurlSleepPose(GiantessDummyEntity entity, boolean rightArmBusy) {
        this.smoothedPelvisPx = Mth.lerp(0.14F, this.smoothedPelvisPx, -9.8F);
        this.smoothedShiftXPx = Mth.lerp(0.14F, this.smoothedShiftXPx, 0.4F);

        // 深沉舒缓的睡眠呼吸节奏
        float sleepBreath = Mth.sin(this.postureTicks * 0.038F);
        float torsoPitch = -56.0F + sleepBreath * 1.8F;
        float torsoRoll = 52.0F + sleepBreath * 0.8F;

        // 像小猫一样双腿优雅并拢向侧前方蜷缩收紧
        float lLegUpX = 96.0F + sleepBreath * 1.2F;
        float lLegUpY = -18.0F;
        float lLegUpZ = -24.0F;
        float lLegLowX = -118.0F;

        float rLegUpX = 88.0F + sleepBreath * 1.2F;
        float rLegUpY = -14.0F;
        float rLegUpZ = 2.0F;
        float rLegLowX = -112.0F;

        // 双臂柔和环抱于胸前与脸颊旁当枕头
        float lArmUpX = 64.0F;
        float lArmUpY = 26.0F;
        float lArmUpZ = -8.0F;
        float lArmLowX = 104.0F;

        float rArmUpX = 52.0F;
        float rArmUpY = -28.0F;
        float rArmUpZ = 6.0F;
        float rArmLowX = 96.0F;

        return new PosturePose(
                this.smoothedPelvisPx, this.smoothedShiftXPx,
                torsoPitch, torsoRoll,
                lLegUpX, lLegUpY, lLegUpZ, lLegLowX,
                rLegUpX, rLegUpY, rLegUpZ, rLegLowX,
                1.0F, lArmUpX, lArmUpY, lArmUpZ, lArmLowX,
                rightArmBusy ? 0.0F : 1.0F, rArmUpX, rArmUpY, rArmUpZ, rArmLowX,
                0.85F, 18.0F, 14.0F,
                true
        );
    }

    private static Vec3 sampleGroundedModelPoint(GiantessDummyEntity entity, double pxX, double pxZ,
                                                 double refY, float scale) {
        Vec3 world = GiantessKinematics.modelPxToWorld(entity, pxX, 0.0D, pxZ);
        double gy = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), world.x, world.z, refY, scale);
        double clampedY = Mth.clamp(gy, refY - scale * 0.25D, refY + scale * 0.30D);
        return new Vec3(world.x, clampedY, world.z);
    }

    private static GiantessKinematics.ArmIKResult solveGroundedSupportHand(
            GiantessDummyEntity entity, boolean isLeft,
            double handPxX, double handPxZ,
            double refY, float scale,
            float pelvisPx, float torsoPitch, float torsoRoll) {
        Vec3 handWorld = sampleGroundedModelPoint(entity, handPxX, handPxZ, refY, scale);
        Vec3 handPxRaw = GiantessKinematics.worldToModelPx(entity, handWorld);
        // 掌心略抬 0.8px 紧贴草面不埋地
        Vec3 handPx = new Vec3(handPxRaw.x, Math.max(0.6D, handPxRaw.y + 0.8D), handPxRaw.z);
        double pelvisPivotY = 12.0D + pelvisPx;
        Vec3 targetInTorso = GiantessKinematics.inverseRotateAroundPelvis(handPx, pelvisPivotY, torsoPitch, torsoRoll);
        double shoulderX = isLeft ? 5.5D : -5.5D;
        return GiantessKinematics.solveArm2BoneIK(
                new Vec3(shoulderX, 23.0D + pelvisPx, 0.0D),
                targetInTorso, 5.0D, 6.0D);
    }
}
