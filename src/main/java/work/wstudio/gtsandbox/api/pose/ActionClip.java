package work.wstudio.gtsandbox.api.pose;

import com.google.gson.JsonArray;

import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 标准动作包 / 静态摆姿片段定义（{@code version = 1}，双端安全）。
 * <p>
 * 当 {@code durationTicks == 0} 时视为静态单帧摆姿；{@code events} 与 {@code triggers} 本期仅解析保留结构，不执行回调。
 */
public record ActionClip(
        String id,
        int version,
        String displayName,
        int durationTicks,
        boolean loop,
        BlendMode blendMode,
        boolean suppressLookAt,
        boolean freezeMovement,
        int transitionInTicks,
        int transitionOutTicks,
        List<PoseKeyframe> keyframes,
        JsonArray events,
        JsonArray triggers
) {
    /** 当前动作包 JSON 规范版本号。 */
    public static final int CURRENT_VERSION = 1;
    /** 动作包 ID 最大长度（对齐 {@code MAX_MODEL_ID_LENGTH}）。 */
    public static final int MAX_ID_LENGTH = 96;

    /** 动作混合模式。 */
    public enum BlendMode {
        OVERRIDE("override"),
        ADDITIVE("additive");

        private final String serializedName;

        BlendMode(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return this.serializedName;
        }

        public static BlendMode fromString(String raw) {
            if (raw != null && "additive".equalsIgnoreCase(raw.trim())) {
                return ADDITIVE;
            }
            return OVERRIDE;
        }
    }

    public ActionClip {
        id = normalizeId(id);
        version = CURRENT_VERSION;
        displayName = (displayName == null || displayName.isBlank()) ? fallbackDisplayName(id) : displayName.trim();
        durationTicks = Math.max(0, durationTicks);
        blendMode = blendMode == null ? BlendMode.OVERRIDE : blendMode;
        transitionInTicks = Math.max(0, Math.min(200, transitionInTicks));
        transitionOutTicks = Math.max(0, Math.min(200, transitionOutTicks));
        List<PoseKeyframe> sorted = new ArrayList<>();
        if (keyframes != null) {
            sorted.addAll(keyframes);
        }
        sorted.sort(Comparator.comparingInt(PoseKeyframe::tick));
        keyframes = List.copyOf(sorted);
        events = events == null ? new JsonArray() : events.deepCopy();
        triggers = triggers == null ? new JsonArray() : triggers.deepCopy();
    }

    /** 是否为静态单帧摆姿。 */
    public boolean isStaticPose() {
        return this.durationTicks <= 0 || this.keyframes.size() <= 1;
    }

    /**
     * 在给定播放时刻采样目标骨骼帧；若该骨骼在当前片段中未声明则返回 {@code null}。
     */
    public PoseBoneFrame sampleBone(GiantessBoneSlot slot, float playbackTick) {
        if (slot == null || this.keyframes.isEmpty()) {
            return null;
        }
        if (this.keyframes.size() == 1 || this.durationTicks <= 0) {
            return this.keyframes.get(0).bones().get(slot);
        }

        float t = Math.max(0.0F, Math.min(this.durationTicks, playbackTick));
        PoseKeyframe prev = null;
        PoseKeyframe next = null;
        for (PoseKeyframe kf : this.keyframes) {
            PoseBoneFrame frame = kf.bones().get(slot);
            if (frame == null) {
                continue;
            }
            if (kf.tick() <= t) {
                prev = kf;
            } else {
                next = kf;
                break;
            }
        }
        if (prev == null && next == null) {
            return null;
        }
        if (prev == null) {
            return next.bones().get(slot);
        }
        if (next == null) {
            return prev.bones().get(slot);
        }
        int span = next.tick() - prev.tick();
        if (span <= 0) {
            return next.bones().get(slot);
        }
        float rawAlpha = (t - prev.tick()) / (float) span;
        float easedAlpha = PoseKeyframe.applyEasing(prev.easing(), rawAlpha);
        return PoseBoneFrame.lerp(prev.bones().get(slot), next.bones().get(slot), easedAlpha);
    }

    /** 构造只包含单帧静态摆姿的便捷片段。 */
    public static ActionClip singleFrame(
            String id,
            String displayName,
            Map<GiantessBoneSlot, PoseBoneFrame> bones,
            boolean freezeMovement,
            boolean suppressLookAt
    ) {
        return new ActionClip(
                id,
                CURRENT_VERSION,
                displayName,
                0,
                false,
                BlendMode.OVERRIDE,
                suppressLookAt,
                freezeMovement,
                6,
                6,
                List.of(new PoseKeyframe(0, "smoothstep", bones)),
                new JsonArray(),
                new JsonArray()
        );
    }

    /** 归一化动作包命名空间 ID。 */
    public static String normalizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "local:unnamed_pose";
        }
        String trimmed = raw.trim().toLowerCase();
        if (trimmed.length() > MAX_ID_LENGTH) {
            trimmed = trimmed.substring(0, MAX_ID_LENGTH);
        }
        return trimmed;
    }

    private static String fallbackDisplayName(String id) {
        int colon = id.indexOf(':');
        if (colon >= 0 && colon + 1 < id.length()) {
            return id.substring(colon + 1);
        }
        return id;
    }
}
