package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import work.wstudio.gtsandbox.model.GiantessRigProportions;

import java.util.Arrays;

import static work.wstudio.gtsandbox.entity.GiantessClientPoseSmoother.*;

/** 画廊平地舞台，按动作局部时间采样；不生成世界实体、脚步事件或网络包。 */
final class GiantessShowcase {
    static final double WALK_STEP = 0.91D;
    static final double RUN_STEP = 0.47D;
    static final double WAVE_SECONDS = 5.6D;
    private static final float MASS = BipedalGaitController.massFactor(GiantessDummyEntity.DEFAULT_SCALE);
    private static final float RUN_STYLE = 1.0F;

    private GiantessShowcase() {
    }

    static void sample(float[] pose, int mode, double seconds, GiantessRigProportions rig) {
        Arrays.fill(pose, 0.0F);
        switch (mode) {
            case DEMO_WALK -> walk(pose, rig, seconds);
            case DEMO_RUN -> run(pose, rig, seconds);
            case DEMO_WAVE -> wave(pose, rig, (float) (seconds % WAVE_SECONDS / WAVE_SECONDS));
            case DEMO_SIT -> rest(pose, GiantessPostureController.previewSitting(rig,
                    (float) (seconds * 20.0D % GiantessPostureController.SIT_PERIOD)));
            case DEMO_SLEEP -> rest(pose, GiantessPostureController.previewSleep(rig,
                    (float) (seconds * 20.0D % GiantessPostureController.SLEEP_PERIOD)));
            default -> idle(pose, rig, seconds * 20.0D / GiantessIdlePose.cycleTicks(MASS));
        }
    }

    private static void idle(float[] pose, GiantessRigProportions rig, double cycles) {
        var idle = GiantessIdlePose.sample(cycles, 1.0F);
        stand(pose, rig, idle.shift(), 0.025F + 0.025F * idle.drop());
        pose[CH_TORSO_PITCH] = idle.torsoPitch();
        pose[CH_TORSO_ROLL] = idle.torsoRoll();
        pose[CH_HEAD_PITCH] = 7.0F;
        pose[CH_HEAD_REL_YAW] = 9.0F * idle.shift();
        pose[CH_HEAD_WATCH_WEIGHT] = idle.gaze();
        pose[CH_HEAD_WATCH_YAW] = idle.yaw();
        pose[CH_HEAD_WATCH_PITCH] = idle.pitch();
        var relaxed = GiantessMotion.arm(0, 1, MASS, 0, 0);
        arm(pose, true, idle.relax(relaxed, true));
        arm(pose, false, idle.relax(relaxed, false));
    }

    private static void wave(float[] pose, GiantessRigProportions rig, float t) {
        float spot = GiantessMotion.beat(t, 0, 0.13F, 0.80F, 1);
        float lean = GiantessMotion.beat(t, 0.05F, 0.24F, 0.71F, 0.96F);
        float raise = GiantessMotion.beat(t, 0.12F, 0.32F, 0.67F, 0.87F);
        float fold = GiantessMotion.beat(t, 0.08F, 0.23F, 0.75F, 0.91F);
        float sweep = Mth.sin((t - 0.29F) * Mth.TWO_PI * 6.0F) * GiantessMotion.beat(t, 0.27F, 0.35F, 0.60F, 0.72F);
        float nod = GiantessMotion.beat(t, 0.68F, 0.76F, 0.77F, 0.87F);
        stand(pose, rig, 0.9F * lean, 0.03F + 0.055F * lean);
        pose[CH_TORSO_PITCH] = -2.0F - 11.0F * lean - 4.0F * nod;
        pose[CH_TORSO_ROLL] = -6.0F * raise + 1.7F * sweep;
        pose[CH_HEAD_PITCH] = 5.0F + 18.0F * spot + 9.0F * nod;
        pose[CH_HEAD_REL_YAW] = 14.0F * spot - 7.0F * raise;
        arm(pose, true, new GiantessMotion.Arm(-4.0F - 9.0F * lean, 6.0F + 5.0F * lean, 12.0F + 19.0F * lean));
        arm(pose, false, new GiantessMotion.Arm(-4.0F + 120.0F * raise, 6.0F - 23.0F * raise + 21.0F * sweep,
                12.0F + 57.0F * fold - 12.0F * raise + 8.0F * sweep));
        pose[CH_R_ARM_UP_Y] = 38.0F * fold + 10.0F * sweep;
    }

    private static void stand(float[] pose, GiantessRigProportions rig, float shift, float drop) {
        pose[CH_PELVIS_SHIFT_X] = shift * Math.min(rig.hipX() * 0.58F, (float) rig.totalLegLen() * 0.10F);
        pose[CH_PELVIS_OFFSET] = -drop * (float) rig.totalLegLen();
        var planted = new GiantessMotion.Foot(0, 0, 1, 0);
        leg(pose, rig, true, planted);
        leg(pose, rig, false, planted);
    }

    private static void walk(float[] pose, GiantessRigProportions rig, double seconds) {
        double steps = seconds / WALK_STEP % 2.0D;
        boolean supportLeft = steps < 1;
        float side = supportLeft ? 1 : -1;
        float p = (float) (steps % 1.0D);
        float support = side * BipedalGaitController.walkSupportWeight(p);
        float load = GiantessMotion.beat(p, 0, 0.12F, 0.17F, 0.44F);
        float stride = side * Mth.cos(p * Mth.PI);
        float reach = GiantessMotion.WALK_REACH;
        float[] ankle = BipedalGaitController.walkAnkle(p);
        var planted = new GiantessMotion.Foot(reach * (2 * p - 1), 0, 1, 0);
        // 支撑脚相对身体匀速后移。另一脚在同一条虚拟地面上跨过两倍步距。
        float z = reach * (1 + 2 * p - 4 * GiantessMotion.walkTravel(p));
        var free = new GiantessMotion.Foot(z, GiantessMotion.WALK_CLEARANCE * GiantessMotion.walkLift(p),
                ankle[0], ankle[1]);
        float drop = 0.025F + 0.068F * stride * stride + 0.037F * load;
        pose[CH_PELVIS_SHIFT_X] = support * rig.hipX() * 0.46F;
        pose[CH_TORSO_PITCH] = GiantessMotion.WALK_LEAN - 3.6F * load;
        pose[CH_TORSO_ROLL] = -support * 4.3F;
        pose[CH_HEAD_PITCH] = 11.0F - 3.0F * load;
        pose[CH_HEAD_REL_YAW] = -stride * 6.0F;
        stride(pose, rig, supportLeft ? planted : free, supportLeft ? free : planted, drop, stride, 0);
    }

    private static void run(float[] pose, GiantessRigProportions rig, double seconds) {
        float theta = (float) ((seconds / RUN_STEP % 2.0D) * Math.PI);
        float stance = GiantessMotion.runStance(RUN_STYLE);
        var left = GiantessMotion.runFoot(theta, stance, RUN_STYLE);
        var right = GiantessMotion.runFoot((theta + Mth.PI) % Mth.TWO_PI, stance, RUN_STYLE);
        float load = GiantessMotion.runLoad(theta);
        float drive = Mth.cos(theta);
        pose[CH_PELVIS_SHIFT_X] = rig.hipX() * 0.30F * Mth.cos(theta - 0.85F);
        pose[CH_TORSO_PITCH] = GiantessMotion.runLean(RUN_STYLE) - 4.0F * load;
        pose[CH_TORSO_ROLL] = -5.0F * Mth.cos(theta - 0.42F);
        pose[CH_HEAD_PITCH] = -8.0F - 3.0F * load;
        pose[CH_HEAD_REL_YAW] = -drive * 4.0F;
        stride(pose, rig, left, right, 0.109F + 0.058F * load, drive, 1);
    }

    private static void stride(float[] pose, GiantessRigProportions rig, GiantessMotion.Foot left,
                               GiantessMotion.Foot right, float drop, float drive, float running) {
        float length = (float) rig.totalLegLen();
        float side = Math.abs(pose[CH_PELVIS_SHIFT_X]) / length + 0.035F;
        float minDrop = Math.max(reachDrop(left, side), reachDrop(right, side));
        pose[CH_PELVIS_OFFSET] = -length * Math.max(drop, minDrop);
        leg(pose, rig, true, left);
        leg(pose, rig, false, right);
        arm(pose, true, GiantessMotion.arm(-drive, 1, MASS, running, RUN_STYLE));
        arm(pose, false, GiantessMotion.arm(drive, 1, MASS, running, RUN_STYLE));
    }

    private static float reachDrop(GiantessMotion.Foot foot, float side) {
        // 抬起的后脚已经缩短了所需腿长，不能再按落地腿的伸展极限把髋压低一次。
        return 1.0F - foot.lift() - Mth.sqrt(Math.max(0.1F, 0.98F - foot.z() * foot.z() - side * side));
    }

    private static void leg(float[] pose, GiantessRigProportions rig, boolean left, GiantessMotion.Foot foot) {
        double length = rig.totalLegLen();
        double spread = (left ? 1 : -1) * length * 0.035D;
        Vec3 target = new Vec3(spread - pose[CH_PELVIS_SHIFT_X],
                length * (foot.lift() - 1.0D) - pose[CH_PELVIS_OFFSET], foot.z() * length);
        var leg = GiantessKinematics.solveLeg2BoneIK(Vec3.ZERO, target, rig.legUpperLen(), rig.legLowerLen(), left);
        pose[left ? CH_L_LEG_UP_X : CH_R_LEG_UP_X] = leg.upperRotXDeg();
        pose[left ? CH_L_LEG_UP_Z : CH_R_LEG_UP_Z] = leg.upperRotZDeg();
        pose[left ? CH_L_LEG_LOW_X : CH_R_LEG_LOW_X] = leg.lowerRotXDeg();
        pose[left ? CH_L_FOOT_GROUND_W : CH_R_FOOT_GROUND_W] = foot.ground();
        pose[left ? CH_L_FOOT_SWING_PITCH : CH_R_FOOT_SWING_PITCH] = foot.pitch();
    }

    private static void arm(float[] pose, boolean left, GiantessMotion.Arm arm) {
        pose[left ? CH_L_ARM_UP_X : CH_R_ARM_UP_X] = arm.pitch();
        pose[left ? CH_L_ARM_UP_Z : CH_R_ARM_UP_Z] = left ? -arm.spread() : arm.spread();
        pose[left ? CH_L_ARM_LOW_X : CH_R_ARM_LOW_X] = arm.elbow();
    }

    private static void rest(float[] pose, GiantessPostureController.PosturePose p) {
        pose[CH_PELVIS_OFFSET] = p.pelvisOffsetPx();
        pose[CH_PELVIS_SHIFT_X] = p.pelvisShiftXPx();
        pose[CH_TORSO_PITCH] = p.torsoPitchDeg();
        pose[CH_TORSO_ROLL] = p.torsoRollDeg();
        pose[CH_HEAD_WATCH_WEIGHT] = p.headWatchWeight();
        pose[CH_HEAD_WATCH_PITCH] = p.headWatchPitchDeg();
        pose[CH_HEAD_WATCH_YAW] = p.headWatchYawDeg();
        pose[CH_L_LEG_UP_X] = p.leftLegUpX();
        pose[CH_L_LEG_UP_Y] = p.leftLegUpY();
        pose[CH_L_LEG_UP_Z] = p.leftLegUpZ();
        pose[CH_L_LEG_LOW_X] = p.leftLegLowX();
        pose[CH_R_LEG_UP_X] = p.rightLegUpX();
        pose[CH_R_LEG_UP_Y] = p.rightLegUpY();
        pose[CH_R_LEG_UP_Z] = p.rightLegUpZ();
        pose[CH_R_LEG_LOW_X] = p.rightLegLowX();
        pose[CH_L_ARM_UP_X] = p.leftArmUpX();
        pose[CH_L_ARM_UP_Y] = p.leftArmUpY();
        pose[CH_L_ARM_LOW_X] = p.leftArmLowX();
        pose[CH_R_ARM_UP_X] = p.rightArmUpX();
        pose[CH_R_ARM_UP_Y] = p.rightArmUpY();
        pose[CH_R_ARM_LOW_X] = p.rightArmLowX();
        pose[CH_L_FOOT_GROUND_W] = p.leftFootGroundWeight();
        pose[CH_R_FOOT_GROUND_W] = p.rightFootGroundWeight();
        pose[CH_L_FOOT_SWING_PITCH] = p.leftFootSwingPitchDeg();
        pose[CH_R_FOOT_SWING_PITCH] = p.rightFootSwingPitchDeg();
    }
}
