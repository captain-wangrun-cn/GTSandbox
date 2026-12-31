package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;

/** 与地形无关的动作节拍。距离按腿长归一化，世界与画廊分别提供支撑面。 */
final class GiantessMotion {
    static final float WALK_CLEARANCE = 0.205F;
    static final float WALK_REACH = 0.34F;
    static final float WALK_LEAN = -4.5F;
    private static final float KNEE_PEAK = 0.43F;
    private static final float HEEL_PEAK = 0.32F;

    private GiantessMotion() {
    }

    static float ease(float t, float start, float end) {
        float u = Mth.clamp((t - start) / (end - start), 0.0F, 1.0F);
        return u * u * (3.0F - 2.0F * u);
    }

    static float beat(float t, float start, float peak, float hold, float end) {
        return ease(t, start, peak) * (1.0F - ease(t, hold, end));
    }

    static float walkLift(float t) {
        // 先收膝，再送小腿；最后一段只余落跟，不把整条腿匀速摆成钟摆。
        return 0.76F * beat(t, 0.0F, KNEE_PEAK, 0.49F, 0.93F)
                + 0.24F * beat(t, 0.0F, 0.26F, 0.72F, 1.0F);
    }

    static float walkTravel(float t) {
        return 0.35F * ease(t, 0.0F, 1.0F) + 0.65F * ease(t, 0.09F, 0.91F);
    }

    static float runStance(float style) {
        return Mth.PI * Mth.lerp(style, 0.88F, 0.76F);
    }

    record Foot(float z, float lift, float ground, float pitch) {
    }

    static Foot runFoot(float theta, float stance, float style) {
        float front = Mth.lerp(style, 0.30F, 0.42F);
        float back = Mth.lerp(style, 0.36F, 0.48F);
        if (theta < stance) {
            float support = theta / stance;
            float push = ease(support, 0.76F, 1.0F);
            return new Foot(Mth.lerp(support, -front, back), push * 0.065F,
                    1.0F - 0.55F * push, -8.0F * push);
        }
        float t = (theta - stance) / (Mth.TWO_PI - stance);
        float heel = Mth.lerp(style, 0.33F, 0.46F);
        float lift = t < HEEL_PEAK ? Mth.lerp(ease(t, 0, HEEL_PEAK), 0.065F, heel)
                : heel * (1.0F - ease(t, HEEL_PEAK, 1.0F));
        float travel = ease(t, 0.02F, 0.90F);
        float extend = ease(t, 0.50F, 1.0F);
        float ground = 0.45F - 0.20F * ease(t, 0, HEEL_PEAK) + 0.75F * extend;
        return new Foot(Mth.lerp(travel, back, -front), lift, ground, Mth.lerp(extend, -8.0F, 0.0F));
    }

    static float runLoad(float theta) {
        return beat(theta % Mth.PI / Mth.PI, 0.0F, 0.24F, 0.32F, 0.78F);
    }

    static float runLean(float style) {
        return Mth.lerp(style, -7.0F, -14.0F);
    }

    record Arm(float pitch, float spread, float elbow) {
    }

    static Arm arm(float forward, float flatness, float mass, float running, float style) {
        float drive = Math.max(0.0F, forward);
        float trail = Math.max(0.0F, -forward);
        float sweep = Mth.lerp(flatness, 16.0F, 23.0F) * (1.0F - 0.19F * mass);
        // 肘先向后打开，再随前摆收拢；奔跑时上臂后摆更深，前臂不过度折回脸前。
        float pitch = Mth.lerp(running, sweep * forward - 4.0F,
                -9.0F + drive * (34.0F + style * 10.0F) - trail * (32.0F + style * 13.0F));
        float bend = Mth.lerp(running, 11.0F + drive * 20.0F - trail * 4.0F,
                61.0F + 8.0F * style + 17.0F * drive - 21.0F * trail);
        return new Arm(pitch, Mth.lerp(running, 5.0F, 9.0F) + 4.0F * trail, bend);
    }
}
