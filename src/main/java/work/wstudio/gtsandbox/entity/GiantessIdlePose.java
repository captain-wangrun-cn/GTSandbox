package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;

/** 站姿配重角（度），由服务端骨架和画廊共用；不移动脚底、骨盆或注视目标。 */
record GiantessIdlePose(float torsoPitch, float torsoRoll, float armPitch, float armSpread, float elbowBend) {
    private static final GiantessIdlePose NEUTRAL = new GiantessIdlePose(0, 0, 0, 0, 0);
    private static final float LIGHT_CYCLE_TICKS = 88.0F;
    private static final float HEAVY_CYCLE_TICKS = 148.0F;
    private static final float MAX_SWAY_SCALE = 11.0F;

    static float cycleTicks(float mass) {
        return Mth.lerp(mass, LIGHT_CYCLE_TICKS, HEAVY_CYCLE_TICKS);
    }

    static GiantessIdlePose sample(double cycles, float scale, float weight) {
        if (weight <= 0.0F) {
            return NEUTRAL;
        }
        // 超大体型下限制手掌扫过的世界距离，避免静站时仅靠换气就横扫周围方块。
        float gain = weight * Math.min(1.0F, MAX_SWAY_SCALE / scale);
        double phase = cycles * (2.0D * Math.PI);
        // 吸气约占四成，呼气较长；肩臂稍晚跟随，两次换气完成一次左右配重。
        double breathPhase = phase + 0.32D * (1.0D - Math.cos(phase));
        float lift = -(float) Math.cos(breathPhase) * gain;
        float follow = -(float) Math.cos(breathPhase - 0.45D) * gain;
        float sway = (float) Math.sin(phase * 0.5D) * gain;
        return new GiantessIdlePose(1.05F * lift - 0.4F * gain, 0.85F * sway,
                -1.3F * follow - 1.5F * gain, 1.25F * gain + 0.55F * follow, 3.0F * gain + 1.4F * follow);
    }
}
