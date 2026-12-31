package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;

/** 两次呼吸一个循环：换腿承重、循声低头、探身端详、收回视线。手臂量相对自然垂臂。 */
record GiantessIdlePose(float shift, float drop, float torsoPitch, float torsoRoll,
                        float gaze, float yaw, float pitch, float leftFold, float rightFold) {
    private static final GiantessIdlePose NEUTRAL = new GiantessIdlePose(0, 0, 0, 0, 0, 0, 0, 0, 0);
    private static final float LIGHT_CYCLE_TICKS = 98.0F;
    private static final float HEAVY_CYCLE_TICKS = 158.0F;

    static float cycleTicks(float mass) {
        return Mth.lerp(mass, LIGHT_CYCLE_TICKS, HEAVY_CYCLE_TICKS);
    }

    static GiantessIdlePose sample(double cycles, float weight) {
        if (weight <= 0.0F) {
            return NEUTRAL;
        }
        float t = (float) (cycles % 2.0D);
        float side = 1.0F - 2.0F * GiantessMotion.beat(t, 0.56F, 0.94F, 1.57F, 1.97F);
        float gaze = GiantessMotion.beat(t, 0.04F, 0.26F, 0.63F, 0.91F);
        float lean = GiantessMotion.beat(t, 0.14F, 0.39F, 0.56F, 0.86F);
        float scan = GiantessMotion.beat(t, 0.32F, 0.65F, 1.58F, 1.96F);
        float turn = GiantessMotion.beat(t, 1.02F, 1.25F, 1.45F, 1.81F);
        float breath = Mth.sin(Mth.TWO_PI * t);
        float amplitude = weight * (0.62F + 0.38F * (1.0F - side * side));
        return new GiantessIdlePose(side * weight, amplitude + lean * weight,
                (-1.6F - 9.5F * lean + 1.65F * breath) * weight, (-4.1F * side + 1.7F * lean) * weight,
                (gaze + 0.65F * turn) * weight, Mth.lerp(scan, -19.0F, 13.0F) + turn * 9.0F,
                10.0F + 23.0F * gaze, weight * GiantessMotion.beat(t, 0.80F, 1.18F, 1.48F, 1.88F),
                weight * GiantessMotion.beat(t, 0.05F, 0.34F, 0.55F, 0.85F));
    }

    GiantessMotion.Arm relax(GiantessMotion.Arm arm, boolean left) {
        float fold = left ? leftFold : rightFold;
        float counter = left ? rightFold : leftFold;
        return new GiantessMotion.Arm(arm.pitch() - 12.0F * fold + 6.0F * counter,
                arm.spread() + 8.0F * fold + 3.0F * counter, arm.elbow() + 39.0F * fold + 4.0F * counter);
    }
}
