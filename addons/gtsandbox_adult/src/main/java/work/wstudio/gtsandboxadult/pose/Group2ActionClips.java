package work.wstudio.gtsandboxadult.pose;

import com.google.gson.JsonArray;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;

import java.util.List;

/**
 * 第二组 GTS 成人展示与贴近互动动作包（跪姿、趴姿、仰卧、正坐夹蹭，纯骨架 + 细节骨驱动）：
 * <ol>
 *   <li>{@value #CLIP_BREAST_PRESS}：跪姿前倾双乳贴近（双膝实贴草地、上身前倾托胸轻压并联动 {@code BREAST} 弹性挤压）；</li>
 *   <li>{@value #CLIP_PRONE_ARCH}：趴姿撑肘翘臀轻晃（腹部贴地、双前臂撑地挺胸、双小腿在身后交替轻晃）；</li>
 *   <li>{@value #CLIP_SUPINE_SPREAD}：仰卧抬腿大开展示（背部平贴草地、双臂舒展、双腿大开高抬并联动 {@code VULVA} 柔和开合）；</li>
 *   <li>{@value #CLIP_THIGH_SANDWICH}：正坐并腿夹蹭（跪坐脚跟、双腿并拢内夹并配合骨盆轻柔左右磨蹭）。</li>
 * </ol>
 */
public final class Group2ActionClips {

    public static final String CLIP_BREAST_PRESS = "ext:gtsandbox_adult/breast_press";
    public static final String CLIP_PRONE_ARCH = "ext:gtsandbox_adult/prone_arch";
    public static final String CLIP_SUPINE_SPREAD = "ext:gtsandbox_adult/supine_spread";
    public static final String CLIP_THIGH_SANDWICH = "ext:gtsandbox_adult/thigh_sandwich";

    /** 跪姿贴地骨盆下压量（visualScale≈0.95 下双膝落于 Y≈1.6px 实贴草地）。 */
    private static final float KNEEL_PELVIS_OFFSET_PX = -6.4F;
    /** 趴姿贴地骨盆下压量（腹臀实贴草地、胸口撑起）。 */
    private static final float PRONE_PELVIS_OFFSET_PX = -16.0F;
    /** 仰卧贴地骨盆下压量（肩背与臀部实贴草地 Y≈0.35px）。 */
    private static final float SUPINE_PELVIS_OFFSET_PX = -16.6F;
    /** 正坐跪坐贴地骨盆下压量（双膝与脚背均实贴草地）。 */
    private static final float SEIZA_PELVIS_OFFSET_PX = -9.5F;

    private Group2ActionClips() {
    }

    /** 构建第二组全部动作片段。 */
    public static List<ActionClip> createAll() {
        return List.of(
                buildBreastPressClip(),
                buildProneArchClip(),
                buildSupineSpreadClip(),
                buildThighSandwichClip()
        );
    }

    /**
     * 1. 跪姿前倾双乳贴近（84 ticks / 4.2s 循环）：
     * 双膝稳跪草地、小腿自然向后平放，上身大幅温柔前倾将胸口贴近地面玩家视线高度，
     * 双臂自外侧收拢轻捧胸底，配合呼吸节律前后轻压与左右微晃。
     */
    private static ActionClip buildBreastPressClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-12.0F, 0.0F, 0.0F, 0.0F, KNEEL_PELVIS_OFFSET_PX, -0.4F)
                .torso(-28.0F, 0.0F, 0.0F)
                .head(20.0F, 0.0F, 6.0F)
                .leftArm(-12.0F, 62.0F, -10.0F, 126.0F)
                .rightArm(-12.0F, -62.0F, 10.0F, 126.0F)
                .leftHand(18.0F, -16.0F, 14.0F)
                .rightHand(18.0F, 16.0F, -14.0F)
                .leftLeg(8.0F, -10.0F, -10.0F, -96.0F)
                .rightLeg(8.0F, 10.0F, 10.0F, -96.0F)
                .leftFoot(-26.0F, 0.0F, 0.0F)
                .rightFoot(-26.0F, 0.0F, 0.0F)
                .breast(10.0F, 0.0F, 0.0F)
                .build();

        // 轻压贴近 + 向左微倾
        PoseKeyframe pressLeft = AdultPoseFrames.keyframe(21, "smoothstep")
                .pelvis(-14.0F, -5.0F, 3.0F, 0.15F, KNEEL_PELVIS_OFFSET_PX - 0.15F, -0.9F)
                .torso(-34.0F, 7.0F, -4.0F)
                .head(26.0F, -8.0F, 12.0F)
                .leftArm(-9.0F, 66.0F, -8.0F, 130.0F)
                .rightArm(-13.0F, -60.0F, 11.0F, 124.0F)
                .leftHand(24.0F, -18.0F, 18.0F)
                .rightHand(18.0F, 16.0F, -14.0F)
                .leftLeg(10.0F, -10.0F, -10.0F, -98.0F)
                .rightLeg(10.0F, 10.0F, 10.0F, -98.0F)
                .leftFoot(-28.0F, 0.0F, 0.0F)
                .rightFoot(-28.0F, 0.0F, 0.0F)
                .breast(20.0F, 4.0F, -7.0F)
                .build();

        // 呼吸微回弹
        PoseKeyframe release = AdultPoseFrames.keyframe(42, "smoothstep")
                .pelvis(-11.0F, 0.0F, 0.0F, 0.0F, KNEEL_PELVIS_OFFSET_PX, -0.3F)
                .torso(-25.0F, 0.0F, 0.0F)
                .head(18.0F, 0.0F, -4.0F)
                .leftArm(-14.0F, 59.0F, -11.0F, 122.0F)
                .rightArm(-14.0F, -59.0F, 11.0F, 122.0F)
                .leftHand(14.0F, -14.0F, 12.0F)
                .rightHand(14.0F, 14.0F, -12.0F)
                .leftLeg(7.0F, -10.0F, -10.0F, -95.0F)
                .rightLeg(7.0F, 10.0F, 10.0F, -95.0F)
                .leftFoot(-24.0F, 0.0F, 0.0F)
                .rightFoot(-24.0F, 0.0F, 0.0F)
                .breast(7.0F, 0.0F, 0.0F)
                .build();

        // 轻压贴近 + 向右微倾
        PoseKeyframe pressRight = AdultPoseFrames.keyframe(63, "smoothstep")
                .pelvis(-14.0F, 5.0F, -3.0F, -0.15F, KNEEL_PELVIS_OFFSET_PX - 0.15F, -0.9F)
                .torso(-34.0F, -7.0F, 4.0F)
                .head(26.0F, 8.0F, -12.0F)
                .leftArm(-13.0F, 60.0F, -11.0F, 124.0F)
                .rightArm(-9.0F, -66.0F, 8.0F, 130.0F)
                .leftHand(18.0F, -16.0F, 14.0F)
                .rightHand(24.0F, 18.0F, -18.0F)
                .leftLeg(10.0F, -10.0F, -10.0F, -98.0F)
                .rightLeg(10.0F, 10.0F, 10.0F, -98.0F)
                .leftFoot(-28.0F, 0.0F, 0.0F)
                .rightFoot(-28.0F, 0.0F, 0.0F)
                .breast(20.0F, -4.0F, 7.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(84, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_BREAST_PRESS,
                ActionClip.CURRENT_VERSION,
                "跪姿前倾双乳贴近",
                84,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                12,
                14,
                List.of(start, pressLeft, release, pressRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 2. 趴姿撑肘翘臀轻晃（96 ticks / 4.8s 循环）：
     * 腹部与大腿平伏草地，双前臂稳稳撑地托起上胸微弓背，头部抬起注视前方地面，
     * 双小腿在身后悠闲交替抬起晃动脚丫，腰臀随晃脚节奏轻柔摆动。
     */
    private static ActionClip buildProneArchClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(-78.0F, 0.0F, 0.0F, 0.0F, PRONE_PELVIS_OFFSET_PX, 0.0F)
                .torso(34.0F, 0.0F, 0.0F)
                .head(-34.0F, 0.0F, 6.0F)
                .leftArm(46.0F, 12.0F, -10.0F, 82.0F)
                .rightArm(46.0F, -12.0F, 10.0F, 82.0F)
                .leftHand(-28.0F, 0.0F, -6.0F)
                .rightHand(-28.0F, 0.0F, 6.0F)
                .leftLeg(-12.0F, -6.0F, -8.0F, -78.0F)
                .rightLeg(-12.0F, 6.0F, 8.0F, -62.0F)
                .leftFoot(-18.0F, 0.0F, 4.0F)
                .rightFoot(-8.0F, 0.0F, -4.0F)
                .breast(-6.0F, 0.0F, 0.0F)
                .build();

        // 左小腿高勾晃脚 + 翘臀微向左扭
        PoseKeyframe kickLeft = AdultPoseFrames.keyframe(24, "smoothstep")
                .pelvis(-80.0F, -5.0F, 4.5F, 0.2F, PRONE_PELVIS_OFFSET_PX, 0.0F)
                .torso(38.0F, 6.0F, -4.0F)
                .head(-38.0F, -8.0F, 12.0F)
                .leftArm(48.0F, 14.0F, -11.0F, 84.0F)
                .rightArm(44.0F, -10.0F, 9.0F, 80.0F)
                .leftHand(-30.0F, 0.0F, -8.0F)
                .rightHand(-26.0F, 0.0F, 6.0F)
                .leftLeg(-10.0F, -8.0F, -10.0F, -104.0F)
                .rightLeg(-14.0F, 6.0F, 8.0F, -46.0F)
                .leftFoot(14.0F, -6.0F, 8.0F)
                .rightFoot(-22.0F, 4.0F, -6.0F)
                .breast(-2.0F, 2.0F, -4.0F)
                .build();

        // 中位呼气舒展
        PoseKeyframe mid = AdultPoseFrames.keyframe(48, "smoothstep")
                .pelvis(-77.0F, 0.0F, 0.0F, 0.0F, PRONE_PELVIS_OFFSET_PX, 0.0F)
                .torso(32.0F, 0.0F, 0.0F)
                .head(-32.0F, 0.0F, -4.0F)
                .leftArm(46.0F, 12.0F, -10.0F, 82.0F)
                .rightArm(46.0F, -12.0F, 10.0F, 82.0F)
                .leftHand(-28.0F, 0.0F, -6.0F)
                .rightHand(-28.0F, 0.0F, 6.0F)
                .leftLeg(-12.0F, -6.0F, -8.0F, -64.0F)
                .rightLeg(-12.0F, 6.0F, 8.0F, -78.0F)
                .leftFoot(-10.0F, 0.0F, 4.0F)
                .rightFoot(-18.0F, 0.0F, -4.0F)
                .breast(-7.0F, 0.0F, 0.0F)
                .build();

        // 右小腿高勾晃脚 + 翘臀微向右扭
        PoseKeyframe kickRight = AdultPoseFrames.keyframe(72, "smoothstep")
                .pelvis(-80.0F, 5.0F, -4.5F, -0.2F, PRONE_PELVIS_OFFSET_PX, 0.0F)
                .torso(38.0F, -6.0F, 4.0F)
                .head(-38.0F, 8.0F, -12.0F)
                .leftArm(44.0F, 10.0F, -9.0F, 80.0F)
                .rightArm(48.0F, -14.0F, 11.0F, 84.0F)
                .leftHand(-26.0F, 0.0F, -6.0F)
                .rightHand(-30.0F, 0.0F, 8.0F)
                .leftLeg(-14.0F, -6.0F, -8.0F, -46.0F)
                .rightLeg(-10.0F, 8.0F, 10.0F, -104.0F)
                .leftFoot(-22.0F, -4.0F, 6.0F)
                .rightFoot(14.0F, 6.0F, -8.0F)
                .breast(-2.0F, -2.0F, 4.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(96, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_PRONE_ARCH,
                ActionClip.CURRENT_VERSION,
                "趴姿撑肘翘臀轻晃",
                96,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                14,
                16,
                List.of(start, kickLeft, mid, kickRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 3. 仰卧抬腿大开展示（104 ticks / 5.2s 循环）：
     * 肩背与臀部平贴草地，双臂慵懒向肩外侧舒展，双腿抬起大开呈敞开 M/V 字，
     * 同步驱动 {@code VULVA} / {@code VULVA_LEFT} / {@code VULVA_RIGHT} 柔和呼吸开合循环。
     */
    private static ActionClip buildSupineSpreadClip() {
        PoseKeyframe closed = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(82.0F, 0.0F, 0.0F, 0.0F, SUPINE_PELVIS_OFFSET_PX, 0.0F)
                .torso(4.0F, 0.0F, 0.0F)
                .head(16.0F, 0.0F, 6.0F)
                .leftArm(-10.0F, -12.0F, -32.0F, 34.0F)
                .rightArm(-10.0F, 12.0F, 32.0F, 34.0F)
                .leftHand(10.0F, -8.0F, -12.0F)
                .rightHand(10.0F, 8.0F, 12.0F)
                .leftLeg(34.0F, -24.0F, -36.0F, -72.0F)
                .rightLeg(34.0F, 24.0F, 36.0F, -72.0F)
                .leftFoot(-14.0F, -10.0F, 8.0F)
                .rightFoot(-14.0F, 10.0F, -8.0F)
                .breast(-6.0F, 0.0F, 0.0F)
                .vulva(3.0F, 0.0F, 0.0F, 0.0F)
                .build();

        // 吸气弓腰 + 双腿进一步大开 + 双瓣柔和撑开至 36°
        PoseKeyframe openPeak = AdultPoseFrames.keyframe(34, "smoothstep")
                .pelvis(85.0F, 0.0F, 0.0F, 0.0F, SUPINE_PELVIS_OFFSET_PX, 0.0F)
                .torso(0.0F, 0.0F, 0.0F)
                .head(22.0F, -8.0F, 12.0F)
                .leftArm(-14.0F, -16.0F, -38.0F, 40.0F)
                .rightArm(-14.0F, 16.0F, 38.0F, 40.0F)
                .leftHand(16.0F, -12.0F, -16.0F)
                .rightHand(16.0F, 12.0F, 16.0F)
                .leftLeg(42.0F, -32.0F, -46.0F, -78.0F)
                .rightLeg(42.0F, 32.0F, 46.0F, -78.0F)
                .leftFoot(-22.0F, -14.0F, 12.0F)
                .rightFoot(-22.0F, 14.0F, -12.0F)
                .breast(4.0F, 0.0F, 3.0F)
                .vulva(9.0F, 0.0F, 0.0F, 36.0F)
                .build();

        // 保持微颤：脚背轻绷，开合角微增至 42°
        PoseKeyframe openHold = AdultPoseFrames.keyframe(62, "smoothstep")
                .pelvis(86.0F, 0.0F, 2.0F, 0.0F, SUPINE_PELVIS_OFFSET_PX, 0.0F)
                .torso(-1.5F, 2.0F, -2.0F)
                .head(20.0F, 8.0F, -10.0F)
                .leftArm(-14.0F, -16.0F, -38.0F, 42.0F)
                .rightArm(-14.0F, 16.0F, 38.0F, 42.0F)
                .leftHand(18.0F, -14.0F, -18.0F)
                .rightHand(18.0F, 14.0F, 18.0F)
                .leftLeg(44.0F, -34.0F, -48.0F, -82.0F)
                .rightLeg(44.0F, 34.0F, 48.0F, -82.0F)
                .leftFoot(14.0F, -12.0F, 10.0F)
                .rightFoot(14.0F, 12.0F, -10.0F)
                .breast(6.0F, 0.0F, -3.0F)
                .vulva(11.0F, 0.0F, 0.0F, 42.0F)
                .build();

        // 呼气回落收拢
        PoseKeyframe closing = AdultPoseFrames.keyframe(86, "ease_out")
                .pelvis(83.0F, 0.0F, 0.0F, 0.0F, SUPINE_PELVIS_OFFSET_PX, 0.0F)
                .torso(3.0F, 0.0F, 0.0F)
                .head(17.0F, 0.0F, 4.0F)
                .leftArm(-11.0F, -13.0F, -34.0F, 36.0F)
                .rightArm(-11.0F, 13.0F, 34.0F, 36.0F)
                .leftHand(12.0F, -9.0F, -13.0F)
                .rightHand(12.0F, 9.0F, 13.0F)
                .leftLeg(36.0F, -26.0F, -38.0F, -74.0F)
                .rightLeg(36.0F, 26.0F, 38.0F, -74.0F)
                .leftFoot(-12.0F, -10.0F, 8.0F)
                .rightFoot(-12.0F, 10.0F, -8.0F)
                .breast(-3.0F, 0.0F, 0.0F)
                .vulva(5.0F, 0.0F, 0.0F, 12.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(104, "smoothstep", closed.bones());

        return new ActionClip(
                CLIP_SUPINE_SPREAD,
                ActionClip.CURRENT_VERSION,
                "仰卧抬腿大开展示",
                104,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                14,
                16,
                List.of(closed, openPeak, openHold, closing, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 4. 正坐并腿夹蹭（88 ticks / 4.4s 循环）：
     * 乖巧跪坐于脚跟（正坐贴地），双腿内收紧并、双手轻按大腿前侧，
     * 随呼吸节律做细腻的骨盆前后磨蹭与双腿交替微夹紧动作。
     */
    private static ActionClip buildThighSandwichClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(10.0F, 0.0F, 0.0F, 0.0F, SEIZA_PELVIS_OFFSET_PX, 0.0F)
                .torso(6.0F, 0.0F, 0.0F)
                .head(18.0F, 0.0F, 6.0F)
                .leftArm(18.0F, 16.0F, 12.0F, 24.0F)
                .rightArm(18.0F, -16.0F, -12.0F, 24.0F)
                .leftHand(14.0F, -8.0F, 8.0F)
                .rightHand(14.0F, 8.0F, -8.0F)
                .leftLeg(42.0F, 4.0F, 4.0F, -138.0F)
                .rightLeg(42.0F, -4.0F, -4.0F, -138.0F)
                .leftFoot(-34.0F, 0.0F, 0.0F)
                .rightFoot(-34.0F, 0.0F, 0.0F)
                .breast(4.0F, 0.0F, 0.0F)
                .vulva(2.0F, 0.0F, 0.0F, 0.0F)
                .build();

        // 左夹磨蹭 + 羞涩吸气微前压
        PoseKeyframe grindLeft = AdultPoseFrames.keyframe(22, "smoothstep")
                .pelvis(6.0F, -6.0F, 5.0F, 0.2F, SEIZA_PELVIS_OFFSET_PX - 0.15F, -0.45F)
                .torso(2.0F, 8.0F, -5.0F)
                .head(24.0F, -10.0F, 14.0F)
                .leftArm(22.0F, 20.0F, 15.0F, 28.0F)
                .rightArm(16.0F, -14.0F, -10.0F, 22.0F)
                .leftHand(20.0F, -12.0F, 12.0F)
                .rightHand(12.0F, 8.0F, -6.0F)
                .leftLeg(45.0F, 7.0F, 8.0F, -140.0F)
                .rightLeg(40.0F, -6.0F, -7.0F, -136.0F)
                .leftFoot(-36.0F, 0.0F, 0.0F)
                .rightFoot(-32.0F, 0.0F, 0.0F)
                .breast(10.0F, 3.0F, -5.0F)
                .vulva(6.0F, 0.0F, 3.0F, 12.0F)
                .build();

        // 回中微挺腰
        PoseKeyframe mid = AdultPoseFrames.keyframe(44, "smoothstep")
                .pelvis(12.0F, 0.0F, 0.0F, 0.0F, SEIZA_PELVIS_OFFSET_PX + 0.1F, 0.2F)
                .torso(8.0F, 0.0F, 0.0F)
                .head(16.0F, 0.0F, -4.0F)
                .leftArm(16.0F, 14.0F, 10.0F, 22.0F)
                .rightArm(16.0F, -14.0F, -10.0F, 22.0F)
                .leftHand(12.0F, -8.0F, 6.0F)
                .rightHand(12.0F, 8.0F, -6.0F)
                .leftLeg(41.0F, 3.0F, 3.0F, -137.0F)
                .rightLeg(41.0F, -3.0F, -3.0F, -137.0F)
                .leftFoot(-34.0F, 0.0F, 0.0F)
                .rightFoot(-34.0F, 0.0F, 0.0F)
                .breast(3.0F, 0.0F, 0.0F)
                .vulva(1.0F, 0.0F, 0.0F, 4.0F)
                .build();

        // 右夹磨蹭 + 羞涩吸气微前压
        PoseKeyframe grindRight = AdultPoseFrames.keyframe(66, "smoothstep")
                .pelvis(6.0F, 6.0F, -5.0F, -0.2F, SEIZA_PELVIS_OFFSET_PX - 0.15F, -0.45F)
                .torso(2.0F, -8.0F, 5.0F)
                .head(24.0F, 10.0F, -14.0F)
                .leftArm(16.0F, 14.0F, 10.0F, 22.0F)
                .rightArm(22.0F, -20.0F, -15.0F, 28.0F)
                .leftHand(12.0F, -8.0F, 6.0F)
                .rightHand(20.0F, 12.0F, -12.0F)
                .leftLeg(40.0F, 6.0F, 7.0F, -136.0F)
                .rightLeg(45.0F, -7.0F, -8.0F, -140.0F)
                .leftFoot(-32.0F, 0.0F, 0.0F)
                .rightFoot(-36.0F, 0.0F, 0.0F)
                .breast(10.0F, -3.0F, 5.0F)
                .vulva(6.0F, 0.0F, -3.0F, 12.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(88, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_THIGH_SANDWICH,
                ActionClip.CURRENT_VERSION,
                "正坐并腿夹蹭",
                88,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                12,
                14,
                List.of(start, grindLeft, mid, grindRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }
}
