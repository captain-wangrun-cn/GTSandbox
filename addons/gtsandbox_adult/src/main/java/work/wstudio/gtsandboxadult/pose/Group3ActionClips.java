package work.wstudio.gtsandboxadult.pose;

import com.google.gson.JsonArray;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;

import java.util.List;

/**
 * 第三组 GTS 成人进阶展示与抚摸动作包（四肢塌腰、开腿跪坐自抚、侧卧抬腿、站姿俯身翘臀，纯骨架 + 细节骨驱动）：
 * <ol>
 *   <li>{@value #CLIP_ALL_FOURS_ARCH}：四肢着地塌腰翘臀（双膝与双掌实贴草地、塌腰挺臀左右轻晃并联动 {@code BREAST}/{@code VULVA}）；</li>
 *   <li>{@value #CLIP_KNEEL_MASTURBATE}：开腿跪坐自抚（W 字开膝跪坐后仰、左手下探轻抚小馒头、右手轻揉胸口并随呼吸节奏微颤）；</li>
 *   <li>{@value #CLIP_SIDE_LYING_TEASE}：侧卧抬腿轻抚展示（右侧卧肘撑草地、上方左腿高抬大开、左手轻拨花瓣与呼吸开合）；</li>
 *   <li>{@value #CLIP_STANDING_BEND_OVER}：站姿俯身扶膝翘臀（双脚稳立、大幅前屈双手扶膝、回头微望并左右轻晃翘臀）。</li>
 * </ol>
 */
public final class Group3ActionClips {

    public static final String CLIP_ALL_FOURS_ARCH = "ext:gtsandbox_adult/all_fours_arch";
    public static final String CLIP_KNEEL_MASTURBATE = "ext:gtsandbox_adult/kneel_masturbate";
    public static final String CLIP_SIDE_LYING_TEASE = "ext:gtsandbox_adult/side_lying_tease";
    public static final String CLIP_STANDING_BEND_OVER = "ext:gtsandbox_adult/standing_bend_over";

    /** 四肢着地贴地骨盆下压量（visualScale≈0.95 下双膝 Y≈1.3px、双掌 Y≈1.1px 实贴草地）。 */
    private static final float ALL_FOURS_PELVIS_OFFSET_PX = -8.8F;
    /** W 字开腿跪坐贴地骨盆下压量（双膝与脚背均贴地）。 */
    private static final float WIDE_KNEEL_PELVIS_OFFSET_PX = -9.6F;
    /** 侧卧贴地骨盆下压量（右侧胯部与右肘实贴草地）。 */
    private static final float SIDE_LYING_PELVIS_OFFSET_PX = -14.0F;
    /** 站姿俯身贴地微调量（双脚脚掌实贴草地）。 */
    private static final float BEND_STAND_PELVIS_OFFSET_PX = -1.3F;

    private Group3ActionClips() {
    }

    /** 构建第三组全部动作片段。 */
    public static List<ActionClip> createAll() {
        return List.of(
                buildAllFoursArchClip(),
                buildKneelMasturbateClip(),
                buildSideLyingTeaseClip(),
                buildStandingBendOverClip()
        );
    }

    /**
     * 1. 四肢着地塌腰翘臀（88 ticks / 4.4s 循环）：
     * 双膝与双掌实贴草地，腰背下塌、臀部高翘，随呼吸节律左右轻摆翘臀并压低胸口，
     * 同步驱动 {@code BREAST} 重力垂晃与 {@code VULVA} 柔和呼吸开合。
     */
    private static ActionClip buildAllFoursArchClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-68.0F, 0.0F, 0.0F, 0.0F, ALL_FOURS_PELVIS_OFFSET_PX, 0.0F)
                .torso(-22.0F, 0.0F, 0.0F)
                .head(-38.0F, 0.0F, 6.0F)
                .leftArm(88.0F, 6.0F, -12.0F, 8.0F)
                .rightArm(88.0F, -6.0F, 12.0F, 8.0F)
                .leftHand(-34.0F, 0.0F, -6.0F)
                .rightHand(-34.0F, 0.0F, 6.0F)
                .leftLeg(64.0F, -8.0F, -8.0F, -94.0F)
                .rightLeg(64.0F, 8.0F, 8.0F, -94.0F)
                .leftFoot(-22.0F, 0.0F, 0.0F)
                .rightFoot(-22.0F, 0.0F, 0.0F)
                .breast(10.0F, 0.0F, 0.0F)
                .vulva(4.0F, 0.0F, 0.0F, 8.0F)
                .build();

        // 塌腰压胸 + 翘臀左摆 + 羞涩回眸
        PoseKeyframe swayLeft = AdultPoseFrames.keyframe(22, "smoothstep")
                .pelvis(-60.0F, -7.0F, 7.0F, 0.35F, ALL_FOURS_PELVIS_OFFSET_PX - 0.1F, -0.3F)
                .torso(-34.0F, 9.0F, -6.0F)
                .head(-32.0F, -18.0F, 12.0F)
                .leftArm(98.0F, 8.0F, -14.0F, 26.0F)
                .rightArm(94.0F, -6.0F, 12.0F, 20.0F)
                .leftHand(-38.0F, 0.0F, -8.0F)
                .rightHand(-36.0F, 0.0F, 6.0F)
                .leftLeg(58.0F, -10.0F, -10.0F, -94.0F)
                .rightLeg(58.0F, 8.0F, 8.0F, -92.0F)
                .leftFoot(-24.0F, 0.0F, 0.0F)
                .rightFoot(-20.0F, 0.0F, 0.0F)
                .breast(18.0F, 3.0F, -8.0F)
                .vulva(10.0F, 0.0F, 3.0F, 28.0F)
                .build();

        // 呼吸微起回中
        PoseKeyframe mid = AdultPoseFrames.keyframe(44, "smoothstep")
                .pelvis(-66.0F, 0.0F, 0.0F, 0.0F, ALL_FOURS_PELVIS_OFFSET_PX + 0.1F, 0.15F)
                .torso(-24.0F, 0.0F, 0.0F)
                .head(-36.0F, 0.0F, -4.0F)
                .leftArm(90.0F, 6.0F, -12.0F, 10.0F)
                .rightArm(90.0F, -6.0F, 12.0F, 10.0F)
                .leftHand(-34.0F, 0.0F, -6.0F)
                .rightHand(-34.0F, 0.0F, 6.0F)
                .leftLeg(62.0F, -8.0F, -8.0F, -94.0F)
                .rightLeg(62.0F, 8.0F, 8.0F, -94.0F)
                .leftFoot(-22.0F, 0.0F, 0.0F)
                .rightFoot(-22.0F, 0.0F, 0.0F)
                .breast(12.0F, 0.0F, 0.0F)
                .vulva(6.0F, 0.0F, 0.0F, 14.0F)
                .build();

        // 塌腰压胸 + 翘臀右摆 + 羞涩回眸
        PoseKeyframe swayRight = AdultPoseFrames.keyframe(66, "smoothstep")
                .pelvis(-60.0F, 7.0F, -7.0F, -0.35F, ALL_FOURS_PELVIS_OFFSET_PX - 0.1F, -0.3F)
                .torso(-34.0F, -9.0F, 6.0F)
                .head(-32.0F, 18.0F, -12.0F)
                .leftArm(94.0F, 6.0F, -12.0F, 20.0F)
                .rightArm(98.0F, -8.0F, 14.0F, 26.0F)
                .leftHand(-36.0F, 0.0F, -6.0F)
                .rightHand(-38.0F, 0.0F, 8.0F)
                .leftLeg(58.0F, -8.0F, -8.0F, -92.0F)
                .rightLeg(58.0F, 10.0F, 10.0F, -94.0F)
                .leftFoot(-20.0F, 0.0F, 0.0F)
                .rightFoot(-24.0F, 0.0F, 0.0F)
                .breast(18.0F, -3.0F, 8.0F)
                .vulva(10.0F, 0.0F, -3.0F, 32.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(88, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_ALL_FOURS_ARCH,
                ActionClip.CURRENT_VERSION,
                "四肢着地塌腰翘臀",
                88,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                14,
                16,
                List.of(start, swayLeft, mid, swayRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 2. 开腿跪坐自抚（96 ticks / 4.8s 循环）：
     * 双膝大开呈 W 字跪坐于草地、上身微仰，左手下探精确落于小馒头前轻柔画圈抚摸，
     * 右手顺势托揉右胸并联动 {@code BREAST} 与 {@code VULVA} 的细腻律动开合。
     */
    private static ActionClip buildKneelMasturbateClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(24.0F, 0.0F, 0.0F, 0.0F, WIDE_KNEEL_PELVIS_OFFSET_PX, 0.0F)
                .torso(12.0F, 0.0F, 0.0F)
                .head(20.0F, 4.0F, 8.0F)
                .leftArm(-16.0F, 30.0F, 24.0F, 26.0F)
                .rightArm(-8.0F, -56.0F, 12.0F, 124.0F)
                .leftHand(16.0F, -10.0F, 10.0F)
                .rightHand(20.0F, 14.0F, -14.0F)
                .leftLeg(28.0F, -20.0F, -22.0F, -130.0F)
                .rightLeg(28.0F, 20.0F, 22.0F, -130.0F)
                .leftFoot(-30.0F, 0.0F, 0.0F)
                .rightFoot(-30.0F, 0.0F, 0.0F)
                .breast(4.0F, 0.0F, 0.0F)
                .vulva(4.0F, 0.0F, 0.0F, 14.0F)
                .build();

        // 轻抚上推 + 吸气挺腰 + 右手轻捏胸口
        PoseKeyframe strokeUp = AdultPoseFrames.keyframe(24, "smoothstep")
                .pelvis(28.0F, -4.0F, 3.0F, 0.12F, WIDE_KNEEL_PELVIS_OFFSET_PX, -0.25F)
                .torso(16.0F, 5.0F, -4.0F)
                .head(14.0F, -8.0F, 14.0F)
                .leftArm(-12.0F, 34.0F, 26.0F, 31.0F)
                .rightArm(-5.0F, -61.0F, 10.0F, 128.0F)
                .leftHand(26.0F, -14.0F, 14.0F)
                .rightHand(28.0F, 18.0F, -18.0F)
                .leftLeg(30.0F, -23.0F, -25.0F, -132.0F)
                .rightLeg(30.0F, 23.0F, 25.0F, -132.0F)
                .leftFoot(-32.0F, 0.0F, 0.0F)
                .rightFoot(-32.0F, 0.0F, 0.0F)
                .breast(12.0F, -4.0F, 6.0F)
                .vulva(9.0F, 0.0F, 2.0F, 34.0F)
                .build();

        // 微颤高潮吸气停顿
        PoseKeyframe shiverPeak = AdultPoseFrames.keyframe(52, "smoothstep")
                .pelvis(30.0F, 4.0F, -3.0F, -0.12F, WIDE_KNEEL_PELVIS_OFFSET_PX, -0.35F)
                .torso(18.0F, -5.0F, 4.0F)
                .head(10.0F, 10.0F, -12.0F)
                .leftArm(-14.0F, 33.0F, 25.0F, 28.0F)
                .rightArm(-6.0F, -59.0F, 11.0F, 126.0F)
                .leftHand(22.0F, -8.0F, 16.0F)
                .rightHand(24.0F, 16.0F, -16.0F)
                .leftLeg(31.0F, -24.0F, -26.0F, -132.0F)
                .rightLeg(31.0F, 24.0F, 26.0F, -132.0F)
                .leftFoot(-34.0F, 0.0F, 0.0F)
                .rightFoot(-34.0F, 0.0F, 0.0F)
                .breast(15.0F, -2.0F, 8.0F)
                .vulva(12.0F, 0.0F, -2.0F, 40.0F)
                .build();

        // 呼气放松回落
        PoseKeyframe exhale = AdultPoseFrames.keyframe(76, "ease_out")
                .pelvis(25.0F, 0.0F, 0.0F, 0.0F, WIDE_KNEEL_PELVIS_OFFSET_PX, -0.1F)
                .torso(13.0F, 0.0F, 0.0F)
                .head(19.0F, 2.0F, 4.0F)
                .leftArm(-16.0F, 31.0F, 24.0F, 26.0F)
                .rightArm(-8.0F, -57.0F, 12.0F, 124.0F)
                .leftHand(17.0F, -10.0F, 10.0F)
                .rightHand(20.0F, 14.0F, -14.0F)
                .leftLeg(28.0F, -21.0F, -23.0F, -130.0F)
                .rightLeg(28.0F, 21.0F, 23.0F, -130.0F)
                .leftFoot(-30.0F, 0.0F, 0.0F)
                .rightFoot(-30.0F, 0.0F, 0.0F)
                .breast(6.0F, 0.0F, 2.0F)
                .vulva(6.0F, 0.0F, 0.0F, 18.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(96, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_KNEEL_MASTURBATE,
                ActionClip.CURRENT_VERSION,
                "开腿跪坐自抚",
                96,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                14,
                16,
                List.of(start, strokeUp, shiverPeak, exhale, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 3. 侧卧抬腿轻抚展示（100 ticks / 5.0s 循环）：
     * 右侧卧于草地、右肘稳撑地面托起上身，下方右腿舒展轻弯，上方左腿高抬大开露出秘处，
     * 左手顺腿根下探轻拨并配合 {@code VULVA} 完成柔和呼吸开合。
     */
    private static ActionClip buildSideLyingTeaseClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(0.0F, 0.0F, -82.0F, 0.0F, SIDE_LYING_PELVIS_OFFSET_PX, 0.0F)
                .torso(0.0F, 0.0F, 22.0F)
                .head(8.0F, 14.0F, 28.0F)
                .leftArm(-14.0F, 34.0F, 26.0F, 24.0F)
                .rightArm(14.0F, 16.0F, 48.0F, 96.0F)
                .leftHand(14.0F, -8.0F, 12.0F)
                .rightHand(-12.0F, 8.0F, -10.0F)
                .leftLeg(50.0F, -20.0F, -28.0F, -84.0F)
                .rightLeg(22.0F, 4.0F, -8.0F, -42.0F)
                .leftFoot(-16.0F, -6.0F, 6.0F)
                .rightFoot(-12.0F, 0.0F, 0.0F)
                .breast(4.0F, 0.0F, -10.0F)
                .vulva(3.0F, 0.0F, 0.0F, 8.0F)
                .build();

        // 上腿高抬敞开 + 左手轻拨 + 花瓣柔和撑开至 34°
        PoseKeyframe openPeak = AdultPoseFrames.keyframe(34, "smoothstep")
                .pelvis(4.0F, -4.0F, -80.0F, 0.0F, SIDE_LYING_PELVIS_OFFSET_PX, 0.0F)
                .torso(-4.0F, 6.0F, 24.0F)
                .head(12.0F, 18.0F, 32.0F)
                .leftArm(-11.0F, 38.0F, 28.0F, 28.0F)
                .rightArm(14.0F, 16.0F, 48.0F, 96.0F)
                .leftHand(24.0F, -12.0F, 16.0F)
                .rightHand(-12.0F, 8.0F, -10.0F)
                .leftLeg(58.0F, -26.0F, -38.0F, -92.0F)
                .rightLeg(24.0F, 4.0F, -8.0F, -46.0F)
                .leftFoot(10.0F, -10.0F, 10.0F)
                .rightFoot(-14.0F, 0.0F, 0.0F)
                .breast(8.0F, 2.0F, -12.0F)
                .vulva(9.0F, 0.0F, 0.0F, 34.0F)
                .build();

        // 保持微颤：绷直脚背、开合增至 38°
        PoseKeyframe openHold = AdultPoseFrames.keyframe(62, "smoothstep")
                .pelvis(6.0F, -2.0F, -79.0F, 0.0F, SIDE_LYING_PELVIS_OFFSET_PX, 0.0F)
                .torso(-2.0F, 4.0F, 25.0F)
                .head(6.0F, 12.0F, 26.0F)
                .leftArm(-13.0F, 36.0F, 27.0F, 26.0F)
                .rightArm(14.0F, 16.0F, 48.0F, 96.0F)
                .leftHand(20.0F, -10.0F, 14.0F)
                .rightHand(-12.0F, 8.0F, -10.0F)
                .leftLeg(60.0F, -28.0F, -40.0F, -94.0F)
                .rightLeg(23.0F, 4.0F, -8.0F, -44.0F)
                .leftFoot(-22.0F, -8.0F, 8.0F)
                .rightFoot(-12.0F, 0.0F, 0.0F)
                .breast(10.0F, 0.0F, -11.0F)
                .vulva(11.0F, 0.0F, 0.0F, 38.0F)
                .build();

        // 呼气缓收
        PoseKeyframe closing = AdultPoseFrames.keyframe(84, "ease_out")
                .pelvis(1.0F, 0.0F, -81.0F, 0.0F, SIDE_LYING_PELVIS_OFFSET_PX, 0.0F)
                .torso(-1.0F, 1.0F, 22.5F)
                .head(8.0F, 14.0F, 28.0F)
                .leftArm(-14.0F, 35.0F, 26.0F, 24.0F)
                .rightArm(14.0F, 16.0F, 48.0F, 96.0F)
                .leftHand(15.0F, -8.0F, 12.0F)
                .rightHand(-12.0F, 8.0F, -10.0F)
                .leftLeg(52.0F, -21.0F, -30.0F, -86.0F)
                .rightLeg(22.0F, 4.0F, -8.0F, -42.0F)
                .leftFoot(-16.0F, -6.0F, 6.0F)
                .rightFoot(-12.0F, 0.0F, 0.0F)
                .breast(5.0F, 0.0F, -10.0F)
                .vulva(4.0F, 0.0F, 0.0F, 12.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(100, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_SIDE_LYING_TEASE,
                ActionClip.CURRENT_VERSION,
                "侧卧抬腿轻抚展示",
                100,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                14,
                16,
                List.of(start, openPeak, openHold, closing, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 4. 站姿俯身扶膝翘臀（84 ticks / 4.2s 循环）：
     * 双脚微开稳立草地，上身大幅前屈约 74°、双手自然扶于大腿与膝盖上侧，
     * 翘臀随呼吸左右轻晃并联动双乳垂晃与回头含羞张望。
     */
    private static ActionClip buildStandingBendOverClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-38.0F, 0.0F, 0.0F, 0.0F, BEND_STAND_PELVIS_OFFSET_PX, 0.0F)
                .torso(-36.0F, 0.0F, 0.0F)
                .head(-42.0F, 0.0F, 6.0F)
                .leftArm(40.0F, 8.0F, 12.0F, 12.0F)
                .rightArm(40.0F, -8.0F, -12.0F, 12.0F)
                .leftHand(-16.0F, -6.0F, 8.0F)
                .rightHand(-16.0F, 6.0F, -8.0F)
                .leftLeg(40.0F, -6.0F, -10.0F, -28.0F)
                .rightLeg(40.0F, 6.0F, 10.0F, -28.0F)
                .leftFoot(-12.0F, 0.0F, 0.0F)
                .rightFoot(-12.0F, 0.0F, 0.0F)
                .breast(14.0F, 0.0F, 0.0F)
                .vulva(4.0F, 0.0F, 0.0F, 6.0F)
                .build();

        // 翘臀左摆 + 左肩回头张望
        PoseKeyframe swayLeft = AdultPoseFrames.keyframe(21, "smoothstep")
                .pelvis(-42.0F, -9.0F, 8.0F, 0.4F, BEND_STAND_PELVIS_OFFSET_PX - 0.1F, -0.2F)
                .torso(-38.0F, 11.0F, -6.0F)
                .head(-38.0F, -26.0F, 12.0F)
                .leftArm(44.0F, 10.0F, 14.0F, 14.0F)
                .rightArm(38.0F, -6.0F, -10.0F, 10.0F)
                .leftHand(-18.0F, -8.0F, 10.0F)
                .rightHand(-14.0F, 6.0F, -6.0F)
                .leftLeg(44.0F, -8.0F, -12.0F, -30.0F)
                .rightLeg(38.0F, 6.0F, 9.0F, -26.0F)
                .leftFoot(-14.0F, 0.0F, 0.0F)
                .rightFoot(-10.0F, 0.0F, 0.0F)
                .breast(20.0F, 4.0F, -10.0F)
                .vulva(8.0F, 0.0F, 3.0F, 22.0F)
                .build();

        // 呼吸微起回中
        PoseKeyframe mid = AdultPoseFrames.keyframe(42, "smoothstep")
                .pelvis(-36.0F, 0.0F, 0.0F, 0.0F, BEND_STAND_PELVIS_OFFSET_PX + 0.1F, 0.1F)
                .torso(-34.0F, 0.0F, 0.0F)
                .head(-40.0F, 0.0F, -4.0F)
                .leftArm(38.0F, 8.0F, 11.0F, 11.0F)
                .rightArm(38.0F, -8.0F, -11.0F, 11.0F)
                .leftHand(-15.0F, -6.0F, 8.0F)
                .rightHand(-15.0F, 6.0F, -8.0F)
                .leftLeg(38.0F, -6.0F, -10.0F, -27.0F)
                .rightLeg(38.0F, 6.0F, 10.0F, -27.0F)
                .leftFoot(-11.0F, 0.0F, 0.0F)
                .rightFoot(-11.0F, 0.0F, 0.0F)
                .breast(12.0F, 0.0F, 0.0F)
                .vulva(5.0F, 0.0F, 0.0F, 10.0F)
                .build();

        // 翘臀右摆 + 右肩回头张望
        PoseKeyframe swayRight = AdultPoseFrames.keyframe(63, "smoothstep")
                .pelvis(-42.0F, 9.0F, -8.0F, -0.4F, BEND_STAND_PELVIS_OFFSET_PX - 0.1F, -0.2F)
                .torso(-38.0F, -11.0F, 6.0F)
                .head(-38.0F, 26.0F, -12.0F)
                .leftArm(38.0F, 6.0F, 10.0F, 10.0F)
                .rightArm(44.0F, -10.0F, -14.0F, 14.0F)
                .leftHand(-14.0F, -6.0F, 6.0F)
                .rightHand(-18.0F, 8.0F, -10.0F)
                .leftLeg(38.0F, -6.0F, -9.0F, -26.0F)
                .rightLeg(44.0F, 8.0F, 12.0F, -30.0F)
                .leftFoot(-10.0F, 0.0F, 0.0F)
                .rightFoot(-14.0F, 0.0F, 0.0F)
                .breast(20.0F, -4.0F, 10.0F)
                .vulva(8.0F, 0.0F, -3.0F, 24.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(84, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_STANDING_BEND_OVER,
                ActionClip.CURRENT_VERSION,
                "站姿俯身扶膝翘臀",
                84,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                12,
                14,
                List.of(start, swayLeft, mid, swayRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }
}
