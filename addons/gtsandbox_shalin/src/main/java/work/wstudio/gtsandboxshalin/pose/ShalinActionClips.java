package work.wstudio.gtsandboxshalin.pose;

import com.google.gson.JsonArray;
import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;

import java.util.List;

/**
 * 沙林专属反应动作库（{@code ext:gtsandbox_shalin/*}）：
 * <p>全部片段为非循环短反应动作，带有柔和的淡入淡出过渡并严格遵守解剖限位；
 * 同时会出现在 Pose Studio 中，既可被 {@code ShalinReactionController} 自动触发，也可供玩家手动试播。</p>
 */
public final class ShalinActionClips {

    /** 重逢 / 蹲起打招呼：欢快挥手致意 */
    public static final String CLIP_HAPPY_GREET = "ext:gtsandbox_shalin/happy_greet";

    /** 手持甜食 / 近距离好奇端详：微俯身歪头手托下巴 */
    public static final String CLIP_CURIOUS_PEEK = "ext:gtsandbox_shalin/curious_peek";

    /** 收到甜食投喂：双手捧胸开心轻晃点头 */
    public static final String CLIP_SNACK_DELIGHT = "ext:gtsandbox_shalin/snack_delight";

    /** 脚下突然出现玩家：受惊后仰微抬双臂急停平衡 */
    public static final String CLIP_UNDERFOOT_STARTLE = "ext:gtsandbox_shalin/underfoot_startle";

    /** 视野丢失主人：抬手遮眉左右张望寻找 */
    public static final String CLIP_SEARCH_LOOKAROUND = "ext:gtsandbox_shalin/search_lookaround";

    private ShalinActionClips() {
    }

    public static List<ActionClip> createAll() {
        return List.of(
                buildHappyGreetClip(),
                buildCuriousPeekClip(),
                buildSnackDelightClip(),
                buildUnderfootStartleClip(),
                buildSearchLookaroundClip()
        );
    }

    public static boolean isShalinClipId(String clipId) {
        return clipId != null && clipId.startsWith("ext:gtsandbox_shalin/");
    }

    /**
     * 1. 开心挥手招呼（52 ticks / 2.6s）：右臂高举轻快摆手两次，左肩轻收，头部配合轻歪。
     */
    private static ActionClip buildHappyGreetClip() {
        PoseKeyframe raise = ShalinPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-2.0F, -4.0F, 2.0F, 0.2F, -0.3F, 0.0F)
                .torso(-4.0F, 6.0F, -3.0F)
                .head(8.0F, -4.0F, 10.0F)
                .rightArm(132.0F, -10.0F, 22.0F, 52.0F)
                .rightHand(6.0F, 0.0F, -14.0F)
                .leftArm(16.0F, 14.0F, -10.0F, 44.0F)
                .leftHand(8.0F, -8.0F, 6.0F)
                .build();

        PoseKeyframe waveOut1 = ShalinPoseFrames.keyframe(13, "smoothstep")
                .pelvis(-3.0F, -6.0F, 3.5F, 0.35F, -0.5F, 0.0F)
                .torso(-6.0F, 8.0F, -5.0F)
                .head(10.0F, -5.0F, 14.0F)
                .rightArm(144.0F, -14.0F, 36.0F, 34.0F)
                .rightHand(10.0F, 4.0F, -24.0F)
                .leftArm(20.0F, 18.0F, -12.0F, 52.0F)
                .leftHand(10.0F, -10.0F, 8.0F)
                .build();

        PoseKeyframe waveIn = ShalinPoseFrames.keyframe(26, "smoothstep")
                .pelvis(-2.0F, -3.0F, -2.0F, -0.25F, -0.25F, 0.0F)
                .torso(-5.0F, 4.0F, 4.0F)
                .head(9.0F, 3.0F, -10.0F)
                .rightArm(138.0F, -4.0F, 12.0F, 72.0F)
                .rightHand(8.0F, -6.0F, 18.0F)
                .leftArm(18.0F, 14.0F, -8.0F, 46.0F)
                .leftHand(8.0F, -6.0F, 6.0F)
                .build();

        PoseKeyframe waveOut2 = ShalinPoseFrames.keyframe(39, "smoothstep")
                .pelvis(-3.0F, -5.0F, 3.0F, 0.3F, -0.45F, 0.0F)
                .torso(-6.0F, 7.0F, -4.5F)
                .head(10.0F, -4.0F, 12.0F)
                .rightArm(142.0F, -12.0F, 34.0F, 36.0F)
                .rightHand(10.0F, 4.0F, -22.0F)
                .leftArm(18.0F, 16.0F, -10.0F, 48.0F)
                .leftHand(8.0F, -8.0F, 6.0F)
                .build();

        PoseKeyframe settle = ShalinPoseFrames.keyframe(52, "ease_out")
                .pelvis(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F)
                .torso(-2.0F, 0.0F, 0.0F)
                .head(6.0F, 0.0F, 3.0F)
                .rightArm(24.0F, -4.0F, 6.0F, 26.0F)
                .rightHand(0.0F, 0.0F, 0.0F)
                .leftArm(10.0F, 6.0F, -4.0F, 20.0F)
                .leftHand(0.0F, 0.0F, 0.0F)
                .build();

        return new ActionClip(
                CLIP_HAPPY_GREET,
                ActionClip.CURRENT_VERSION,
                "沙林·开心挥手招呼",
                52,
                false,
                ActionClip.BlendMode.OVERRIDE,
                false,
                false,
                7,
                10,
                List.of(raise, waveOut1, waveIn, waveOut2, settle),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 2. 俯身歪头好奇端详（62 ticks / 3.1s）：上半身前倾凑近，单手托腮歪头打量玩家手里的甜食。
     */
    private static ActionClip buildCuriousPeekClip() {
        PoseKeyframe leanIn = ShalinPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-6.0F, -6.0F, 4.0F, 0.4F, -0.9F, -0.3F)
                .torso(-14.0F, 10.0F, -4.0F)
                .head(18.0F, -8.0F, 18.0F)
                .leftArm(44.0F, 20.0F, -12.0F, 82.0F)
                .leftHand(14.0F, -12.0F, 14.0F)
                .rightArm(16.0F, -12.0F, 12.0F, 38.0F)
                .rightHand(-6.0F, 8.0F, -8.0F)
                .build();

        PoseKeyframe peekDeep = ShalinPoseFrames.keyframe(24, "smoothstep")
                .pelvis(-9.0F, -9.0F, 6.0F, 0.65F, -1.35F, -0.55F)
                .torso(-20.0F, 14.0F, -6.0F)
                .head(24.0F, -10.0F, 24.0F)
                .leftArm(52.0F, 24.0F, -14.0F, 94.0F)
                .leftHand(18.0F, -14.0F, 18.0F)
                .rightArm(12.0F, -16.0F, 16.0F, 42.0F)
                .rightHand(-10.0F, 10.0F, -10.0F)
                .build();

        PoseKeyframe tiltOther = ShalinPoseFrames.keyframe(46, "smoothstep")
                .pelvis(-7.0F, 6.0F, -4.0F, -0.45F, -1.1F, -0.4F)
                .torso(-17.0F, -10.0F, 4.0F)
                .head(22.0F, 8.0F, -18.0F)
                .leftArm(28.0F, 16.0F, -10.0F, 58.0F)
                .leftHand(10.0F, -8.0F, 8.0F)
                .rightArm(46.0F, -20.0F, 12.0F, 84.0F)
                .rightHand(14.0F, 12.0F, -14.0F)
                .build();

        PoseKeyframe recover = ShalinPoseFrames.keyframe(62, "ease_out")
                .pelvis(-2.0F, 0.0F, 0.0F, 0.0F, -0.2F, 0.0F)
                .torso(-4.0F, 0.0F, 0.0F)
                .head(10.0F, 0.0F, 0.0F)
                .leftArm(12.0F, 6.0F, -4.0F, 22.0F)
                .leftHand(0.0F, 0.0F, 0.0F)
                .rightArm(12.0F, -6.0F, 4.0F, 22.0F)
                .rightHand(0.0F, 0.0F, 0.0F)
                .build();

        return new ActionClip(
                CLIP_CURIOUS_PEEK,
                ActionClip.CURRENT_VERSION,
                "沙林·俯身好奇端详",
                62,
                false,
                ActionClip.BlendMode.OVERRIDE,
                false,
                false,
                9,
                12,
                List.of(leanIn, peekDeep, tiltOther, recover),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 3. 收到甜食开心轻晃（50 ticks / 2.5s）：双手轻捧胸前，左右欢快微晃并开心点头。
     */
    private static ActionClip buildSnackDelightClip() {
        PoseKeyframe clasp = ShalinPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-4.0F, 0.0F, 0.0F, 0.0F, -0.8F, 0.0F)
                .torso(-6.0F, 0.0F, 0.0F)
                .head(14.0F, 0.0F, 6.0F)
                .leftArm(52.0F, 26.0F, -10.0F, 88.0F)
                .leftHand(14.0F, -14.0F, 12.0F)
                .rightArm(52.0F, -26.0F, 10.0F, 88.0F)
                .rightHand(14.0F, 14.0F, -12.0F)
                .build();

        PoseKeyframe swayLeft = ShalinPoseFrames.keyframe(14, "smoothstep")
                .pelvis(-2.0F, -6.0F, 6.0F, 0.6F, -0.25F, 0.0F)
                .torso(-4.0F, 6.0F, -7.0F)
                .head(6.0F, -4.0F, 14.0F)
                .leftArm(58.0F, 28.0F, -12.0F, 94.0F)
                .leftHand(18.0F, -16.0F, 14.0F)
                .rightArm(56.0F, -26.0F, 10.0F, 92.0F)
                .rightHand(18.0F, 16.0F, -14.0F)
                .build();

        PoseKeyframe nodDip = ShalinPoseFrames.keyframe(26, "smoothstep")
                .pelvis(-6.0F, 0.0F, 0.0F, 0.0F, -1.05F, -0.15F)
                .torso(-10.0F, 0.0F, 0.0F)
                .head(20.0F, 0.0F, -4.0F)
                .leftArm(54.0F, 26.0F, -10.0F, 90.0F)
                .leftHand(16.0F, -14.0F, 12.0F)
                .rightArm(54.0F, -26.0F, 10.0F, 90.0F)
                .rightHand(16.0F, 14.0F, -12.0F)
                .build();

        PoseKeyframe swayRight = ShalinPoseFrames.keyframe(38, "smoothstep")
                .pelvis(-2.0F, 6.0F, -6.0F, -0.6F, -0.25F, 0.0F)
                .torso(-4.0F, -6.0F, 7.0F)
                .head(8.0F, 4.0F, -14.0F)
                .leftArm(56.0F, 26.0F, -10.0F, 92.0F)
                .leftHand(16.0F, -14.0F, 12.0F)
                .rightArm(58.0F, -28.0F, 12.0F, 94.0F)
                .rightHand(16.0F, 14.0F, -12.0F)
                .build();

        PoseKeyframe end = ShalinPoseFrames.keyframe(50, "ease_out")
                .pelvis(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F)
                .torso(-2.0F, 0.0F, 0.0F)
                .head(8.0F, 0.0F, 0.0F)
                .leftArm(14.0F, 8.0F, -4.0F, 24.0F)
                .leftHand(0.0F, 0.0F, 0.0F)
                .rightArm(14.0F, -8.0F, 4.0F, 24.0F)
                .rightHand(0.0F, 0.0F, 0.0F)
                .build();

        return new ActionClip(
                CLIP_SNACK_DELIGHT,
                ActionClip.CURRENT_VERSION,
                "沙林·甜食开心轻晃",
                50,
                false,
                ActionClip.BlendMode.OVERRIDE,
                false,
                false,
                6,
                10,
                List.of(clasp, swayLeft, nodDip, swayRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 4. 脚下惊吓急停（42 ticks / 2.1s，短暂冻结移动防踩踏）：受惊微后仰，双臂张开保持平衡并低头看脚下。
     */
    private static ActionClip buildUnderfootStartleClip() {
        PoseKeyframe gasp = ShalinPoseFrames.keyframe(0, "ease_out")
                .pelvis(6.0F, 0.0F, 0.0F, 0.0F, -0.75F, 0.4F)
                .torso(10.0F, 0.0F, 0.0F)
                .head(28.0F, 0.0F, 6.0F)
                .leftArm(36.0F, -18.0F, -44.0F, 52.0F)
                .leftHand(-16.0F, 12.0F, -12.0F)
                .rightArm(36.0F, 18.0F, 44.0F, 52.0F)
                .rightHand(-16.0F, -12.0F, 12.0F)
                .build();

        PoseKeyframe holdCareful = ShalinPoseFrames.keyframe(18, "smoothstep")
                .pelvis(4.0F, 0.0F, -2.0F, 0.0F, -0.6F, 0.35F)
                .torso(4.0F, 0.0F, 2.0F)
                .head(34.0F, 0.0F, -5.0F)
                .leftArm(28.0F, -14.0F, -36.0F, 44.0F)
                .leftHand(-12.0F, 8.0F, -10.0F)
                .rightArm(28.0F, 14.0F, 36.0F, 44.0F)
                .rightHand(-12.0F, -8.0F, 10.0F)
                .build();

        PoseKeyframe calm = ShalinPoseFrames.keyframe(42, "ease_out")
                .pelvis(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F)
                .torso(-4.0F, 0.0F, 0.0F)
                .head(24.0F, 0.0F, 0.0F)
                .leftArm(12.0F, 0.0F, -8.0F, 20.0F)
                .leftHand(0.0F, 0.0F, 0.0F)
                .rightArm(12.0F, 0.0F, 8.0F, 20.0F)
                .rightHand(0.0F, 0.0F, 0.0F)
                .build();

        return new ActionClip(
                CLIP_UNDERFOOT_STARTLE,
                ActionClip.CURRENT_VERSION,
                "沙林·脚下惊吓急停",
                42,
                false,
                ActionClip.BlendMode.OVERRIDE,
                true,
                false,
                4,
                10,
                List.of(gasp, holdCareful, calm),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 5. 找不到人东张西望（68 ticks / 3.4s）：右手微抬遮眉，躯干与头部先向左再向右张望搜寻。
     */
    private static ActionClip buildSearchLookaroundClip() {
        PoseKeyframe lookLeft = ShalinPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-3.0F, -8.0F, 2.0F, 0.25F, -0.4F, -0.15F)
                .torso(-8.0F, -14.0F, -3.0F)
                .head(14.0F, -28.0F, 8.0F)
                .rightArm(112.0F, 18.0F, 10.0F, 104.0F)
                .rightHand(16.0F, -12.0F, -14.0F)
                .leftArm(16.0F, 10.0F, -10.0F, 34.0F)
                .build();

        PoseKeyframe holdLeft = ShalinPoseFrames.keyframe(22, "smoothstep")
                .pelvis(-4.0F, -10.0F, 2.5F, 0.35F, -0.5F, -0.2F)
                .torso(-10.0F, -18.0F, -4.0F)
                .head(18.0F, -34.0F, 10.0F)
                .rightArm(116.0F, 20.0F, 12.0F, 108.0F)
                .rightHand(18.0F, -14.0F, -16.0F)
                .leftArm(18.0F, 12.0F, -12.0F, 38.0F)
                .build();

        PoseKeyframe lookRight = ShalinPoseFrames.keyframe(48, "smoothstep")
                .pelvis(-4.0F, 10.0F, -2.5F, -0.35F, -0.5F, -0.2F)
                .torso(-10.0F, 18.0F, 4.0F)
                .head(18.0F, 32.0F, -10.0F)
                .rightArm(112.0F, 12.0F, 14.0F, 104.0F)
                .rightHand(16.0F, -10.0F, -12.0F)
                .leftArm(20.0F, 12.0F, -14.0F, 42.0F)
                .build();

        PoseKeyframe end = ShalinPoseFrames.keyframe(68, "ease_out")
                .pelvis(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F)
                .torso(-2.0F, 0.0F, 0.0F)
                .head(6.0F, 0.0F, 0.0F)
                .rightArm(14.0F, -4.0F, 4.0F, 22.0F)
                .rightHand(0.0F, 0.0F, 0.0F)
                .leftArm(10.0F, 4.0F, -4.0F, 18.0F)
                .build();

        return new ActionClip(
                CLIP_SEARCH_LOOKAROUND,
                ActionClip.CURRENT_VERSION,
                "沙林·找不到人东张西望",
                68,
                false,
                ActionClip.BlendMode.OVERRIDE,
                false,
                true,
                8,
                12,
                List.of(lookLeft, holdLeft, lookRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }
}
