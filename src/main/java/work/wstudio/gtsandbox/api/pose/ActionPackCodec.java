package work.wstudio.gtsandbox.api.pose;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 动作包 JSON 编解码器（{@code version = 1}，双端安全）。
 */
public final class ActionPackCodec {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private ActionPackCodec() {
    }

    /** 将 {@link ActionClip} 序列化为格式化 JSON 字符串。 */
    public static String toJson(ActionClip clip) {
        JsonObject root = new JsonObject();
        root.addProperty("id", clip.id());
        root.addProperty("version", ActionClip.CURRENT_VERSION);
        root.addProperty("displayName", clip.displayName());
        root.addProperty("durationTicks", clip.durationTicks());
        root.addProperty("loop", clip.loop());
        root.addProperty("blendMode", clip.blendMode().serializedName());
        root.addProperty("suppressLookAt", clip.suppressLookAt());
        root.addProperty("freezeMovement", clip.freezeMovement());
        root.addProperty("transitionInTicks", clip.transitionInTicks());
        root.addProperty("transitionOutTicks", clip.transitionOutTicks());

        JsonArray keyframesArray = new JsonArray();
        for (PoseKeyframe kf : clip.keyframes()) {
            JsonObject kfObj = new JsonObject();
            kfObj.addProperty("tick", kf.tick());
            kfObj.addProperty("easing", kf.easing());
            JsonObject bonesObj = new JsonObject();
            for (Map.Entry<GiantessBoneSlot, PoseBoneFrame> entry : kf.bones().entrySet()) {
                PoseBoneFrame frame = entry.getValue();
                JsonObject boneObj = new JsonObject();
                if (frame.hasRot()) {
                    JsonArray rotArr = new JsonArray();
                    rotArr.add(frame.rotX());
                    rotArr.add(frame.rotY());
                    rotArr.add(frame.rotZ());
                    boneObj.add("rot", rotArr);
                }
                if (frame.hasOffset()) {
                    JsonArray offArr = new JsonArray();
                    offArr.add(frame.offsetX());
                    offArr.add(frame.offsetY());
                    offArr.add(frame.offsetZ());
                    boneObj.add("offset", offArr);
                }
                boneObj.addProperty("weight", frame.weight());
                bonesObj.add(entry.getKey().canonicalName(), boneObj);
            }
            kfObj.add("bones", bonesObj);
            keyframesArray.add(kfObj);
        }
        root.add("keyframes", keyframesArray);
        root.add("events", clip.events().deepCopy());
        root.add("triggers", clip.triggers().deepCopy());
        return GSON.toJson(root);
    }

    /** 将 JSON 字符串反序列化为 {@link ActionClip}；失败返回 {@code null} 并记录警告日志。 */
    @Nullable
    public static ActionClip fromJson(@Nullable String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();
            int version = getInt(root, "version", ActionClip.CURRENT_VERSION);
            if (version != ActionClip.CURRENT_VERSION) {
                LOGGER.warn("[GTSandbox][Pose] 不支持的动作包版本: {} (期望 {})", version, ActionClip.CURRENT_VERSION);
                return null;
            }

            String id = getString(root, "id", "local:unnamed_pose");
            String displayName = getString(root, "displayName", "");
            int durationTicks = Math.max(0, getInt(root, "durationTicks", 0));
            boolean loop = getBoolean(root, "loop", false);
            ActionClip.BlendMode blendMode = ActionClip.BlendMode.fromString(
                    getString(root, "blendMode", "override"));
            boolean suppressLookAt = getBoolean(root, "suppressLookAt", false);
            boolean freezeMovement = getBoolean(root, "freezeMovement", false);
            int transitionInTicks = getInt(root, "transitionInTicks", 6);
            int transitionOutTicks = getInt(root, "transitionOutTicks", 6);

            List<PoseKeyframe> keyframes = new ArrayList<>();
            if (root.has("keyframes") && root.get("keyframes").isJsonArray()) {
                for (JsonElement kfElem : root.getAsJsonArray("keyframes")) {
                    if (!kfElem.isJsonObject()) {
                        continue;
                    }
                    PoseKeyframe kf = parseKeyframe(kfElem.getAsJsonObject(), durationTicks);
                    if (kf != null) {
                        keyframes.add(kf);
                    }
                }
            }
            if (keyframes.isEmpty()) {
                LOGGER.warn("[GTSandbox][Pose] 动作包 {} 缺少有效 keyframes", id);
                return null;
            }

            JsonArray events = root.has("events") && root.get("events").isJsonArray()
                    ? root.getAsJsonArray("events")
                    : new JsonArray();
            JsonArray triggers = root.has("triggers") && root.get("triggers").isJsonArray()
                    ? root.getAsJsonArray("triggers")
                    : new JsonArray();

            return new ActionClip(
                    id, version, displayName, durationTicks, loop, blendMode,
                    suppressLookAt, freezeMovement, transitionInTicks, transitionOutTicks,
                    keyframes, events, triggers
            );
        } catch (Exception ex) {
            LOGGER.warn("[GTSandbox][Pose] 解析动作包 JSON 失败: {}", ex.getMessage());
            return null;
        }
    }

    @Nullable
    private static PoseKeyframe parseKeyframe(JsonObject kfObj, int durationTicks) {
        int rawTick = getInt(kfObj, "tick", 0);
        int tick = durationTicks > 0 ? Math.max(0, Math.min(durationTicks, rawTick)) : 0;
        String easing = getString(kfObj, "easing", "smoothstep");

        EnumMap<GiantessBoneSlot, PoseBoneFrame> bones = new EnumMap<>(GiantessBoneSlot.class);
        if (kfObj.has("bones") && kfObj.get("bones").isJsonObject()) {
            JsonObject bonesObj = kfObj.getAsJsonObject("bones");
            for (Map.Entry<String, JsonElement> entry : bonesObj.entrySet()) {
                GiantessBoneSlot slot = GiantessBoneSlot.fromCanonicalName(entry.getKey());
                if (slot == null || !entry.getValue().isJsonObject()) {
                    continue;
                }
                PoseBoneFrame frame = parseBoneFrame(entry.getValue().getAsJsonObject());
                bones.put(slot, frame);
            }
        }
        return new PoseKeyframe(tick, easing, bones);
    }

    private static PoseBoneFrame parseBoneFrame(JsonObject obj) {
        boolean hasRot = obj.has("rot") && obj.get("rot").isJsonArray();
        float rx = 0.0F;
        float ry = 0.0F;
        float rz = 0.0F;
        if (hasRot) {
            JsonArray arr = obj.getAsJsonArray("rot");
            rx = getFloat(arr, 0);
            ry = getFloat(arr, 1);
            rz = getFloat(arr, 2);
        }

        boolean hasOffset = obj.has("offset") && obj.get("offset").isJsonArray();
        float ox = 0.0F;
        float oy = 0.0F;
        float oz = 0.0F;
        if (hasOffset) {
            JsonArray arr = obj.getAsJsonArray("offset");
            ox = getFloat(arr, 0);
            oy = getFloat(arr, 1);
            oz = getFloat(arr, 2);
        }

        float weight = getFloat(obj, "weight", 1.0F);
        return new PoseBoneFrame(rx, ry, rz, ox, oy, oz, weight, hasRot, hasOffset).clamped();
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString() : fallback;
    }

    private static int getInt(JsonObject obj, String key, int fallback) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsInt() : fallback;
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean fallback) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsBoolean() : fallback;
    }

    private static float getFloat(JsonObject obj, String key, float fallback) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsFloat() : fallback;
    }

    private static float getFloat(JsonArray arr, int index) {
        if (index < 0 || index >= arr.size() || !arr.get(index).isJsonPrimitive()) {
            return 0.0F;
        }
        return arr.get(index).getAsFloat();
    }
}
