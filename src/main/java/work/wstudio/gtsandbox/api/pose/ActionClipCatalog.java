package work.wstudio.gtsandbox.api.pose;

import com.google.gson.JsonArray;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 动作包与静态姿态全局注册表（双端安全，对齐 {@code GiantessModelCatalog}）。
 * 统一管理 {@code builtin:}、{@code local:} 与 {@code ext:} 命名空间动作片段，
 * 并在通用初始化阶段通过 {@link RegisterActionPacksEvent} 收集附属 Mod 注册的扩展动作包。
 */
public final class ActionClipCatalog {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 内置动作命名空间前缀。 */
    public static final String BUILTIN_PREFIX = "builtin:";

    /** 内置动作：无力倒地 / 蜷缩喘息循环动作（生命归零/失能状态专用）。 */
    public static final String CLIP_INCAPACITATED = "builtin:incapacitated";

    /** 内置动作：微笑招手打招呼（展示上肢抬举、手腕摆动与轻柔躯干联动）。 */
    public static final String CLIP_WAVE_HELLO = "builtin:wave_hello";

    /** 内置动作：歪头好奇端详（展示新增 {@code HEAD roll}、{@code TORSO yaw} 与 {@code PELVIS roll/yaw} 扭转自由度）。 */
    public static final String CLIP_CURIOUS_TILT = "builtin:curious_tilt";

    private static final Map<String, ActionClip> CLIPS = new LinkedHashMap<>();
    private static boolean builtinsRegistered = false;
    private static boolean bootstrapped = false;

    private ActionClipCatalog() {
    }

    /**
     * 线程安全且幂等的动作目录初始化入口：
     * <ol>
     *   <li>注册全部 {@code builtin:} 内置动作片段；</li>
     *   <li>通过 {@link GtsandboxAddonRegistry#postRegistrationEvent} 派发 {@link RegisterActionPacksEvent}，
     *       确保在 Forge {@code FMLCommonSetupEvent} 阶段附属 Mod 监听器可可靠收到注册事件。</li>
     * </ol>
     */
    public static synchronized void bootstrap() {
        registerBuiltinsLocked();
        if (bootstrapped) {
            return;
        }
        bootstrapped = true;

        int builtinCount = countBuiltinsLocked();
        int beforeEventCount = CLIPS.size();
        GtsandboxAddonRegistry.postRegistrationEvent(new RegisterActionPacksEvent());
        int addonAddedCount = Math.max(0, CLIPS.size() - beforeEventCount);

        LOGGER.info("[GTSandbox][Pose] 动作包目录初始化完成: 内置={}, 扩展新增={}, 总计={}",
                builtinCount, addonAddedCount, CLIPS.size());
    }

    /** 注册或覆盖一个动作片段（已注册的 {@code builtin:} 内置动作受保护，防止被外部意外覆盖）。 */
    public static synchronized void register(ActionClip clip) {
        if (clip == null) {
            return;
        }
        registerBuiltinsLocked();
        String id = clip.id();
        if (isBuiltinId(id) && CLIPS.containsKey(id)) {
            LOGGER.warn("[GTSandbox][Pose] 忽略与内置动作 ID 冲突的注册请求: {}", id);
            return;
        }
        CLIPS.put(id, clip);
    }

    /** 按 ID 查询动作片段。 */
    @Nullable
    public static synchronized ActionClip get(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        registerBuiltinsLocked();
        return CLIPS.get(ActionClip.normalizeId(id));
    }

    /** 移除指定 ID 的动作片段（常用于本地列表刷新；内置动作受保护不会被移除）。 */
    public static synchronized void remove(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        String normalized = ActionClip.normalizeId(id);
        if (isBuiltinId(normalized)) {
            return;
        }
        CLIPS.remove(normalized);
    }

    /** 返回当前已注册的所有动作片段快照。 */
    public static synchronized Collection<ActionClip> getAll() {
        registerBuiltinsLocked();
        return Collections.unmodifiableList(new ArrayList<>(CLIPS.values()));
    }

    /** 按注册顺序返回全部 {@code builtin:} 内置动作片段快照。 */
    public static synchronized List<ActionClip> getBuiltinClips() {
        registerBuiltinsLocked();
        List<ActionClip> builtins = new ArrayList<>();
        for (ActionClip clip : CLIPS.values()) {
            if (isBuiltinId(clip.id())) {
                builtins.add(clip);
            }
        }
        return Collections.unmodifiableList(builtins);
    }

    /** 判断指定动作 ID 是否属于 {@code builtin:} 内置命名空间。 */
    public static boolean isBuiltinId(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        return ActionClip.normalizeId(id).startsWith(BUILTIN_PREFIX);
    }

    private static void registerBuiltinsLocked() {
        if (builtinsRegistered) {
            return;
        }
        builtinsRegistered = true;
        // 顺序与 Pose Studio 快捷体验一致：歪头端详 -> 微笑招手 -> 无力倒地喘息
        putBuiltinLocked(buildCuriousTiltClip());
        putBuiltinLocked(buildWaveHelloClip());
        putBuiltinLocked(buildIncapacitatedClip());
    }

    private static void putBuiltinLocked(ActionClip clip) {
        CLIPS.put(clip.id(), clip);
    }

    private static int countBuiltinsLocked() {
        int count = 0;
        for (String id : CLIPS.keySet()) {
            if (isBuiltinId(id)) {
                count++;
            }
        }
        return count;
    }

    // ==================== 内置动作构建（全部角度均符合右手系与解剖安全限位） ====================

    /**
     * 1. 歪头好奇端详（{@value #CLIP_CURIOUS_TILT}）：
     * 重点展示 Block 1 新增的 {@code HEAD roll}、{@code TORSO yaw}、{@code PELVIS yaw/roll} 及手腕/脚掌扭转自由度。
     */
    private static ActionClip buildCuriousTiltClip() {
        PoseKeyframe start = curiousFrame(
                0, "smoothstep",
                0.0F, -0.6F, -0.2F, -3.0F, 0.0F, 0.0F,
                -8.0F, 0.0F, 0.0F,
                16.0F, 0.0F, 0.0F,
                12.0F, -4.0F, -4.0F, -24.0F,
                12.0F, 4.0F, 4.0F, -24.0F,
                18.0F, 12.0F, -8.0F, 42.0F,
                18.0F, -12.0F, 8.0F, 42.0F,
                0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F,
                -6.0F, 0.0F, 6.0F, 0.0F
        );
        // 向左倾身歪头，重心压向左髋，躯干轻反向扭转，左手抬近下颌
        PoseKeyframe tiltLeft = curiousFrame(
                22, "smoothstep",
                0.9F, -0.8F, -0.4F, -5.0F, -12.0F, 7.0F,
                -14.0F, 18.0F, -5.0F,
                22.0F, -14.0F, 24.0F,
                16.0F, -10.0F, -7.0F, -28.0F,
                8.0F, 10.0F, 5.0F, -20.0F,
                48.0F, 22.0F, -14.0F, 88.0F,
                10.0F, -16.0F, 16.0F, 38.0F,
                12.0F, -14.0F, 16.0F,
                -10.0F, 12.0F, -12.0F,
                -10.0F, 4.0F, 12.0F, -3.0F
        );
        // 微微更凑近端详并加深歪头角度
        PoseKeyframe holdLeft = curiousFrame(
                38, "smoothstep",
                1.0F, -0.9F, -0.5F, -6.0F, -13.0F, 7.5F,
                -16.0F, 20.0F, -6.0F,
                25.0F, -16.0F, 26.0F,
                17.0F, -10.0F, -7.0F, -30.0F,
                8.0F, 11.0F, 5.0F, -21.0F,
                50.0F, 24.0F, -14.0F, 92.0F,
                11.0F, -16.0F, 17.0F, 40.0F,
                14.0F, -15.0F, 18.0F,
                -10.0F, 12.0F, -12.0F,
                -10.0F, 4.0F, 12.0F, -3.0F
        );
        // 换到右侧好奇打量，展示对称反向的扭转自由度
        PoseKeyframe tiltRight = curiousFrame(
                60, "smoothstep",
                -0.8F, -0.7F, -0.3F, -4.0F, 10.0F, -6.0F,
                -12.0F, -16.0F, 5.0F,
                20.0F, 14.0F, -22.0F,
                9.0F, -10.0F, -5.0F, -22.0F,
                15.0F, 10.0F, 7.0F, -28.0F,
                14.0F, 14.0F, -14.0F, 40.0F,
                42.0F, -20.0F, 14.0F, 78.0F,
                -8.0F, -10.0F, 10.0F,
                14.0F, 12.0F, -16.0F,
                -8.0F, 3.0F, 10.0F, -4.0F
        );
        PoseKeyframe end = new PoseKeyframe(80, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_CURIOUS_TILT,
                ActionClip.CURRENT_VERSION,
                "歪头好奇端详",
                80,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                10,
                12,
                List.of(start, tiltLeft, holdLeft, tiltRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 2. 微笑招手打招呼（{@value #CLIP_WAVE_HELLO}）：
     * 仅驱动骨盆旋转与上半身通道（不强行覆写骨盆高度与双腿），站立与坐姿下均可自然无缝招手。
     */
    private static ActionClip buildWaveHelloClip() {
        PoseKeyframe ready = waveFrame(
                0, "smoothstep",
                -2.0F, -3.0F, -2.0F,
                -5.0F, -3.0F, -2.0F,
                10.0F, 4.0F, -4.0F,
                -6.0F, 6.0F, -9.0F, 22.0F, 4.0F, 0.0F, -5.0F,
                32.0F, 18.0F, 6.0F, 38.0F, 4.0F, 0.0F, 4.0F
        );
        PoseKeyframe waveIn1 = waveFrame(
                14, "smoothstep",
                -3.0F, -6.0F, -3.5F,
                -9.0F, -8.0F, -6.0F,
                15.0F, 7.0F, -12.0F,
                -10.0F, 8.0F, -11.0F, 28.0F, 6.0F, 0.0F, -6.0F,
                114.0F, 44.0F, -28.0F, 62.0F, 8.0F, 8.0F, -18.0F
        );
        PoseKeyframe waveOut1 = waveFrame(
                24, "smoothstep",
                -3.0F, -4.0F, -1.5F,
                -8.0F, -5.0F, -3.0F,
                14.0F, 5.0F, -6.0F,
                -9.0F, 8.0F, -10.0F, 26.0F, 6.0F, 0.0F, -5.0F,
                118.0F, 28.0F, 4.0F, 48.0F, 6.0F, 4.0F, 16.0F
        );
        PoseKeyframe waveIn2 = waveFrame(
                34, "smoothstep",
                -3.0F, -6.5F, -4.0F,
                -10.0F, -9.0F, -6.5F,
                17.0F, 8.0F, -13.0F,
                -11.0F, 8.0F, -12.0F, 29.0F, 6.0F, 0.0F, -6.0F,
                114.0F, 44.0F, -28.0F, 62.0F, 8.0F, 8.0F, -18.0F
        );
        PoseKeyframe waveOut2 = waveFrame(
                44, "smoothstep",
                -3.0F, -4.5F, -2.0F,
                -11.0F, -5.0F, -3.5F,
                21.0F, 6.0F, -7.0F,
                -10.0F, 7.0F, -10.0F, 26.0F, 6.0F, 0.0F, -5.0F,
                116.0F, 30.0F, 2.0F, 50.0F, 6.0F, 4.0F, 14.0F
        );
        PoseKeyframe end = new PoseKeyframe(64, "smoothstep", ready.bones());

        return new ActionClip(
                CLIP_WAVE_HELLO,
                ActionClip.CURRENT_VERSION,
                "微笑招手",
                64,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                false,
                8,
                10,
                List.of(ready, waveIn1, waveOut1, waveIn2, waveOut2, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 3. 无力倒地 / 侧躺喘息循环动作（{@value #CLIP_INCAPACITATED}）：
     * 整副身躯真正侧倒贴合地面（左侧髋/肩/手臂自然压地、双腿无力微蜷前放草面、右臂松弛搭于身前、
     * 头部低垂侧靠、双目闭合并伴随 3.5 秒周期的柔和虚弱胸腹喘息）；
     * 运行时由实体根据当前模型真实 {@code torsoPivotY} 与横截厚度自动校准贴地高度，避免高腿模型浮空。
     */
    private static ActionClip buildIncapacitatedClip() {
        // 呼气谷底：全身泄力侧倒贴地、双肩微沉、头颊低垂
        PoseKeyframe exhaleRest = incapacitatedFrame(
                0, "smoothstep",
                0.0F, -7.70F, 0.0F, -8.0F, 0.0F, 84.0F,
                -10.0F, -6.0F, -4.0F,
                16.0F, -18.0F, -18.0F,
                36.0F, 6.0F, 8.0F, -62.0F,
                52.0F, 18.0F, -8.0F, -84.0F,
                68.0F, 12.0F, -6.0F, 54.0F,
                48.0F, -36.0F, 16.0F, 72.0F
        );
        // 吸气峰值：胸腔与上侧肩背微抬，头部极轻上扬，骨盆稳稳贴地绝不悬浮
        PoseKeyframe inhalePeak = incapacitatedFrame(
                26, "smoothstep",
                0.0F, -7.62F, 0.0F, -7.5F, 0.0F, 83.2F,
                -7.0F, -5.0F, -6.5F,
                13.0F, -16.0F, -16.0F,
                35.5F, 6.0F, 8.0F, -61.5F,
                50.5F, 17.5F, -7.5F, -82.0F,
                66.5F, 12.0F, -6.0F, 52.0F,
                45.5F, -34.5F, 14.5F, 69.0F
        );
        // 吸气后短暂微顿
        PoseKeyframe inhaleHold = incapacitatedFrame(
                38, "ease_in",
                0.0F, -7.65F, 0.0F, -7.7F, 0.0F, 83.5F,
                -8.0F, -5.4F, -5.6F,
                14.2F, -16.8F, -16.8F,
                35.7F, 6.0F, 8.0F, -61.7F,
                51.0F, 17.7F, -7.7F, -82.8F,
                67.0F, 12.0F, -6.0F, 52.8F,
                46.5F, -35.0F, 15.0F, 70.2F
        );
        // 缓缓泄力吐气回落
        PoseKeyframe exhaleDrop = incapacitatedFrame(
                58, "ease_out",
                0.0F, -7.69F, 0.0F, -7.9F, 0.0F, 83.9F,
                -9.6F, -5.9F, -4.3F,
                15.6F, -17.7F, -17.7F,
                36.0F, 6.0F, 8.0F, -62.0F,
                51.8F, 18.0F, -8.0F, -83.8F,
                67.8F, 12.0F, -6.0F, 53.8F,
                47.7F, -35.8F, 15.8F, 71.7F
        );
        PoseKeyframe end = new PoseKeyframe(70, "smoothstep", exhaleRest.bones());

        return new ActionClip(
                CLIP_INCAPACITATED,
                ActionClip.CURRENT_VERSION,
                "无力倒地喘息",
                70,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                14,
                16,
                List.of(exhaleRest, inhalePeak, inhaleHold, exhaleDrop, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    private static PoseKeyframe curiousFrame(
            int tick, String easing,
            float pelOffX, float pelOffY, float pelOffZ, float pelRx, float pelRy, float pelRz,
            float torsoRx, float torsoRy, float torsoRz,
            float headRx, float headRy, float headRz,
            float lLegRx, float lLegRy, float lLegRz, float lLegLowRx,
            float rLegRx, float rLegRy, float rLegRz, float rLegLowRx,
            float lArmRx, float lArmRy, float lArmRz, float lArmLowRx,
            float rArmRx, float rArmRy, float rArmRz, float rArmLowRx,
            float lHandRx, float lHandRy, float lHandRz,
            float rHandRx, float rHandRy, float rHandRz,
            float lFootRy, float lFootRz, float rFootRy, float rFootRz
    ) {
        EnumMap<GiantessBoneSlot, PoseBoneFrame> bones = new EnumMap<>(GiantessBoneSlot.class);
        bones.put(GiantessBoneSlot.PELVIS, pelvisFrame(pelRx, pelRy, pelRz, pelOffX, pelOffY, pelOffZ));
        bones.put(GiantessBoneSlot.TORSO, rotFrame(torsoRx, torsoRy, torsoRz));
        bones.put(GiantessBoneSlot.HEAD, rotFrame(headRx, headRy, headRz));
        bones.put(GiantessBoneSlot.LEFT_LEG_UPPER, rotFrame(lLegRx, lLegRy, lLegRz));
        bones.put(GiantessBoneSlot.LEFT_LEG_LOWER, hingeFrame(lLegLowRx));
        bones.put(GiantessBoneSlot.RIGHT_LEG_UPPER, rotFrame(rLegRx, rLegRy, rLegRz));
        bones.put(GiantessBoneSlot.RIGHT_LEG_LOWER, hingeFrame(rLegLowRx));
        bones.put(GiantessBoneSlot.LEFT_ARM_UPPER, rotFrame(lArmRx, lArmRy, lArmRz));
        bones.put(GiantessBoneSlot.LEFT_ARM_LOWER, hingeFrame(lArmLowRx));
        bones.put(GiantessBoneSlot.RIGHT_ARM_UPPER, rotFrame(rArmRx, rArmRy, rArmRz));
        bones.put(GiantessBoneSlot.RIGHT_ARM_LOWER, hingeFrame(rArmLowRx));
        bones.put(GiantessBoneSlot.LEFT_HAND, rotFrame(lHandRx, lHandRy, lHandRz));
        bones.put(GiantessBoneSlot.RIGHT_HAND, rotFrame(rHandRx, rHandRy, rHandRz));
        bones.put(GiantessBoneSlot.LEFT_FOOT, rotFrame(0.0F, lFootRy, lFootRz));
        bones.put(GiantessBoneSlot.RIGHT_FOOT, rotFrame(0.0F, rFootRy, rFootRz));
        return new PoseKeyframe(tick, easing, bones);
    }

    private static PoseKeyframe waveFrame(
            int tick, String easing,
            float pelRx, float pelRy, float pelRz,
            float torsoRx, float torsoRy, float torsoRz,
            float headRx, float headRy, float headRz,
            float lArmRx, float lArmRy, float lArmRz, float lArmLowRx,
            float lHandRx, float lHandRy, float lHandRz,
            float rArmRx, float rArmRy, float rArmRz, float rArmLowRx,
            float rHandRx, float rHandRy, float rHandRz
    ) {
        EnumMap<GiantessBoneSlot, PoseBoneFrame> bones = new EnumMap<>(GiantessBoneSlot.class);
        // 仅写入骨盆旋转，保持 offset 未声明以兼容站姿/坐姿原生高度
        bones.put(GiantessBoneSlot.PELVIS, rotFrame(pelRx, pelRy, pelRz));
        bones.put(GiantessBoneSlot.TORSO, rotFrame(torsoRx, torsoRy, torsoRz));
        bones.put(GiantessBoneSlot.HEAD, rotFrame(headRx, headRy, headRz));
        bones.put(GiantessBoneSlot.LEFT_ARM_UPPER, rotFrame(lArmRx, lArmRy, lArmRz));
        bones.put(GiantessBoneSlot.LEFT_ARM_LOWER, hingeFrame(lArmLowRx));
        bones.put(GiantessBoneSlot.LEFT_HAND, rotFrame(lHandRx, lHandRy, lHandRz));
        bones.put(GiantessBoneSlot.RIGHT_ARM_UPPER, rotFrame(rArmRx, rArmRy, rArmRz));
        bones.put(GiantessBoneSlot.RIGHT_ARM_LOWER, hingeFrame(rArmLowRx));
        bones.put(GiantessBoneSlot.RIGHT_HAND, rotFrame(rHandRx, rHandRy, rHandRz));
        return new PoseKeyframe(tick, easing, bones);
    }

    private static PoseKeyframe incapacitatedFrame(
            int tick, String easing,
            float pelOffX, float pelOffY, float pelOffZ, float pelRx, float pelRy, float pelRz,
            float torsoRx, float torsoRy, float torsoRz,
            float headRx, float headRy, float headRz,
            float lLegRx, float lLegRy, float lLegRz, float lLegLowRx,
            float rLegRx, float rLegRy, float rLegRz, float rLegLowRx,
            float lArmRx, float lArmRy, float lArmRz, float lArmLowRx,
            float rArmRx, float rArmRy, float rArmRz, float rArmLowRx
    ) {
        EnumMap<GiantessBoneSlot, PoseBoneFrame> bones = new EnumMap<>(GiantessBoneSlot.class);
        bones.put(GiantessBoneSlot.PELVIS, pelvisFrame(pelRx, pelRy, pelRz, pelOffX, pelOffY, pelOffZ));
        bones.put(GiantessBoneSlot.TORSO, rotFrame(torsoRx, torsoRy, torsoRz));
        bones.put(GiantessBoneSlot.HEAD, rotFrame(headRx, headRy, headRz));
        bones.put(GiantessBoneSlot.LEFT_LEG_UPPER, rotFrame(lLegRx, lLegRy, lLegRz));
        bones.put(GiantessBoneSlot.LEFT_LEG_LOWER, hingeFrame(lLegLowRx));
        bones.put(GiantessBoneSlot.RIGHT_LEG_UPPER, rotFrame(rLegRx, rLegRy, rLegRz));
        bones.put(GiantessBoneSlot.RIGHT_LEG_LOWER, hingeFrame(rLegLowRx));
        bones.put(GiantessBoneSlot.LEFT_ARM_UPPER, rotFrame(lArmRx, lArmRy, lArmRz));
        bones.put(GiantessBoneSlot.LEFT_ARM_LOWER, hingeFrame(lArmLowRx));
        bones.put(GiantessBoneSlot.RIGHT_ARM_UPPER, rotFrame(rArmRx, rArmRy, rArmRz));
        bones.put(GiantessBoneSlot.RIGHT_ARM_LOWER, hingeFrame(rArmLowRx));
        bones.put(GiantessBoneSlot.LEFT_HAND, rotFrame(-28.0F, 6.0F, -10.0F));
        bones.put(GiantessBoneSlot.RIGHT_HAND, rotFrame(14.0F, -8.0F, 12.0F));
        bones.put(GiantessBoneSlot.LEFT_FOOT, rotFrame(0.0F, -12.0F, 10.0F));
        bones.put(GiantessBoneSlot.RIGHT_FOOT, rotFrame(0.0F, 14.0F, -8.0F));
        return new PoseKeyframe(tick, easing, bones);
    }

    private static PoseBoneFrame rotFrame(float rx, float ry, float rz) {
        return new PoseBoneFrame(rx, ry, rz, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    private static PoseBoneFrame hingeFrame(float rx) {
        return new PoseBoneFrame(rx, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    private static PoseBoneFrame pelvisFrame(float rx, float ry, float rz, float ox, float oy, float oz) {
        return new PoseBoneFrame(rx, ry, rz, ox, oy, oz, 1.0F, true, true).clamped();
    }
}
