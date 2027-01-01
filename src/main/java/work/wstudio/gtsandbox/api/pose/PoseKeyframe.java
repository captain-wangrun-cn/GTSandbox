package work.wstudio.gtsandbox.api.pose;

import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * 动作关键帧定义（双端安全）。
 *
 * @param tick   当前关键帧时刻（单位：game tick，20 ticks = 1 秒）
 * @param easing 到达下一关键帧的插值曲线名称（{@code linear} / {@code smoothstep} / {@code ease_in} / {@code ease_out} / {@code step}）
 * @param bones  该关键帧显式声明的骨骼目标映射
 */
public record PoseKeyframe(
        int tick,
        String easing,
        Map<GiantessBoneSlot, PoseBoneFrame> bones
) {
    public PoseKeyframe {
        int safeTick = Math.max(0, tick);
        String safeEasing = normalizeEasing(easing);
        EnumMap<GiantessBoneSlot, PoseBoneFrame> copy = new EnumMap<>(GiantessBoneSlot.class);
        if (bones != null) {
            for (Map.Entry<GiantessBoneSlot, PoseBoneFrame> entry : bones.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(entry.getKey(), entry.getValue().clamped());
                }
            }
        }
        tick = safeTick;
        easing = safeEasing;
        bones = Collections.unmodifiableMap(copy);
    }

    /** 归一化 easing 名称，未知值回退为 {@code smoothstep}。 */
    public static String normalizeEasing(String raw) {
        if (raw == null || raw.isBlank()) {
            return "smoothstep";
        }
        return switch (raw.trim().toLowerCase()) {
            case "linear" -> "linear";
            case "ease_in", "easein" -> "ease_in";
            case "ease_out", "easeout" -> "ease_out";
            case "step" -> "step";
            default -> "smoothstep";
        };
    }

    /** 计算给定插值曲线下的归一化进度。 */
    public static float applyEasing(String easing, float t) {
        float x = Math.max(0.0F, Math.min(1.0F, t));
        return switch (normalizeEasing(easing)) {
            case "linear" -> x;
            case "ease_in" -> x * x;
            case "ease_out" -> 1.0F - (1.0F - x) * (1.0F - x);
            case "step" -> x >= 1.0F ? 1.0F : 0.0F;
            default -> x * x * (3.0F - 2.0F * x);
        };
    }
}
