package work.wstudio.gtsandboxadult.pose;

import com.google.gson.JsonArray;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;

import java.util.List;

/**
 * 第一组 GTS 成人展示动作包（纯骨架与可选细节骨驱动，不依赖抓握系统）：
 * <ol>
 *   <li>{@value #CLIP_BREAST_CRADLE}：双臂捧胸轻晃（双肘自然外展、双掌精准托于胸下并联动 {@code BREAST} 弹性抬落）；</li>
 *   <li>{@value #CLIP_SOLE_WORSHIP}：坐姿翘足展掌（臀部真实贴地、双臂后撑、双腿交替高抬展掌与勾绷脚背）；</li>
 *   <li>{@value #CLIP_MOUND_TEASE}：M字坐姿轻拨展示（臀部贴地、大开M字腿、双手落向腿根轻拨并联动 {@code VULVA} 柔和开合）。</li>
 * </ol>
 */
public final class Group1ActionClips {

    public static final String CLIP_BREAST_CRADLE = "ext:gtsandbox_adult/breast_cradle";
    public static final String CLIP_SOLE_WORSHIP = "ext:gtsandbox_adult/sole_worship";
    public static final String CLIP_MOUND_TEASE = "ext:gtsandbox_adult/mound_tease";

    /** 坐姿统一贴地骨盆下压量（按实际 visualScale≈0.95 计算，使 DownBody 臀底精确落到 Y≈0.35px 实贴草地）。 */
    private static final float SIT_PELVIS_OFFSET_PX = -14.6F;

    private Group1ActionClips() {
    }

    /** 构建第一组全部动作片段。 */
    public static List<ActionClip> createAll() {
        return List.of(
                buildBreastCradleClip(),
                buildSoleWorshipClip(),
                buildMoundTeaseClip()
        );
    }

    /**
     * 1. 双臂捧胸轻晃（80 ticks / 4.0s 循环）：
     * 站姿与坐姿均可自然兼容（不强行压低骨盆高度）；
     * 双肘微外展避免穿胸、前臂大角度内收上折使双掌精准落于双乳正下方轻托，随呼吸节律轻柔左右摇晃并联动 {@code BREAST} 弹性起伏。
     */
    private static ActionClip buildBreastCradleClip() {
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvisRot(-3.0F, 0.0F, 0.0F)
                .torso(-5.0F, 0.0F, 0.0F)
                .head(14.0F, 0.0F, 6.0F)
                .leftArm(-10.0F, 62.0F, -10.0F, 126.0F)
                .rightArm(-10.0F, -62.0F, 10.0F, 126.0F)
                .leftHand(18.0F, -16.0F, 14.0F)
                .rightHand(18.0F, 16.0F, -14.0F)
                .breast(8.0F, 0.0F, 0.0F)
                .build();

        // 向左轻晃 + 吸气托举
        PoseKeyframe swayLeft = AdultPoseFrames.keyframe(20, "smoothstep")
                .pelvisRot(-4.0F, -7.0F, 4.5F)
                .torso(-7.0F, 9.0F, -5.0F)
                .head(18.0F, -8.0F, 14.0F)
                .leftArm(-8.0F, 66.0F, -8.0F, 130.0F)
                .rightArm(-11.0F, -60.0F, 11.0F, 124.0F)
                .leftHand(24.0F, -18.0F, 18.0F)
                .rightHand(16.0F, 14.0F, -12.0F)
                .breast(16.0F, 3.5F, -7.0F)
                .build();

        // 中位呼气轻落
        PoseKeyframe midDrop = AdultPoseFrames.keyframe(40, "smoothstep")
                .pelvisRot(-2.5F, 0.0F, 0.0F)
                .torso(-4.5F, 0.0F, 0.0F)
                .head(12.0F, 0.0F, -4.0F)
                .leftArm(-12.0F, 60.0F, -11.0F, 122.0F)
                .rightArm(-12.0F, -60.0F, 11.0F, 122.0F)
                .leftHand(14.0F, -14.0F, 12.0F)
                .rightHand(14.0F, 14.0F, -12.0F)
                .breast(5.0F, 0.0F, 0.0F)
                .build();

        // 向右轻晃 + 吸气托举
        PoseKeyframe swayRight = AdultPoseFrames.keyframe(60, "smoothstep")
                .pelvisRot(-4.0F, 7.0F, -4.5F)
                .torso(-7.0F, -9.0F, 5.0F)
                .head(18.0F, 8.0F, -14.0F)
                .leftArm(-11.0F, 60.0F, -11.0F, 124.0F)
                .rightArm(-8.0F, -66.0F, 8.0F, 130.0F)
                .leftHand(16.0F, -14.0F, 12.0F)
                .rightHand(24.0F, 18.0F, -18.0F)
                .breast(16.0F, -3.5F, 7.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(80, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_BREAST_CRADLE,
                ActionClip.CURRENT_VERSION,
                "双臂捧胸轻晃",
                80,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                false,
                10,
                12,
                List.of(start, swayLeft, midDrop, swayRight, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 2. 坐姿翘足展掌（96 ticks / 4.8s 循环）：
     * 臀部真实贴地（pelvisOffsetY = -11.9px）、双臂后撑稳住重心，
     * 双腿前伸交替抬高至视线正前方并配合脚踝展掌（足底正对玩家）与轻绷脚背，清晰展示光脚足底线条。
     */
    private static ActionClip buildSoleWorshipClip() {
        // 初始贴地坐姿：双臂后撑草地，双腿前伸微展掌
        PoseKeyframe start = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(14.0F, 0.0F, 0.0F, 0.0F, SIT_PELVIS_OFFSET_PX, 0.5F)
                .torso(12.0F, 0.0F, 0.0F)
                .head(20.0F, 0.0F, 8.0F)
                .leftArm(-32.0F, -12.0F, -18.0F, 16.0F)
                .rightArm(-32.0F, 12.0F, 18.0F, 16.0F)
                .leftHand(-42.0F, 0.0F, -6.0F)
                .rightHand(-42.0F, 0.0F, 6.0F)
                .leftLeg(90.0F, -12.0F, -14.0F, -12.0F)
                .rightLeg(88.0F, 12.0F, 14.0F, -14.0F)
                .leftFoot(-18.0F, -8.0F, 6.0F)
                .rightFoot(-14.0F, 8.0F, -6.0F)
                .breast(4.0F, 0.0F, 0.0F)
                .build();

        // 右脚高抬展掌（足底正对前方）+ 左腿贴地轻放
        PoseKeyframe rightPresent = AdultPoseFrames.keyframe(24, "smoothstep")
                .pelvis(16.0F, -6.0F, 3.0F, 0.25F, SIT_PELVIS_OFFSET_PX, 0.7F)
                .torso(14.0F, 8.0F, -4.0F)
                .head(24.0F, -10.0F, 14.0F)
                .leftArm(-40.0F, -12.0F, -18.0F, 12.0F)
                .rightArm(-36.0F, 10.0F, 15.0F, 8.0F)
                .leftHand(-44.0F, 0.0F, -8.0F)
                .rightHand(-40.0F, 0.0F, 6.0F)
                .leftLeg(82.0F, -14.0F, -16.0F, -16.0F)
                .rightLeg(98.0F, 8.0F, 10.0F, -8.0F)
                .leftFoot(8.0F, -8.0F, 6.0F)
                .rightFoot(-36.0F, 10.0F, -12.0F)
                .breast(7.5F, -2.0F, 3.0F)
                .build();

        // 右脚轻绷脚背再微晃，形成生动足部节奏
        PoseKeyframe rightFlex = AdultPoseFrames.keyframe(42, "smoothstep")
                .pelvis(15.0F, -4.0F, 2.0F, 0.15F, SIT_PELVIS_OFFSET_PX, 0.6F)
                .torso(13.0F, 6.0F, -3.0F)
                .head(22.0F, -6.0F, 10.0F)
                .leftArm(-39.0F, -11.0F, -17.0F, 11.0F)
                .rightArm(-37.0F, 10.0F, 16.0F, 9.0F)
                .leftHand(-43.0F, 0.0F, -7.0F)
                .rightHand(-41.0F, 0.0F, 7.0F)
                .leftLeg(82.0F, -13.0F, -15.0F, -16.0F)
                .rightLeg(94.0F, 12.0F, 13.0F, -12.0F)
                .leftFoot(4.0F, -8.0F, 5.0F)
                .rightFoot(20.0F, 6.0F, 10.0F)
                .breast(5.0F, -1.0F, 2.0F)
                .build();

        // 切换左脚高抬展掌，双足对称展示
        PoseKeyframe leftPresent = AdultPoseFrames.keyframe(70, "smoothstep")
                .pelvis(16.0F, 6.0F, -3.0F, -0.25F, SIT_PELVIS_OFFSET_PX, 0.7F)
                .torso(14.0F, -8.0F, 4.0F)
                .head(24.0F, 10.0F, -14.0F)
                .leftArm(-36.0F, -10.0F, -15.0F, 8.0F)
                .rightArm(-40.0F, 12.0F, 18.0F, 12.0F)
                .leftHand(-40.0F, 0.0F, -6.0F)
                .rightHand(-44.0F, 0.0F, 8.0F)
                .leftLeg(98.0F, -8.0F, -10.0F, -8.0F)
                .rightLeg(82.0F, 14.0F, 16.0F, -16.0F)
                .leftFoot(-36.0F, -10.0F, 12.0F)
                .rightFoot(8.0F, 8.0F, -6.0F)
                .breast(7.5F, 2.0F, -3.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(96, "smoothstep", start.bones());

        return new ActionClip(
                CLIP_SOLE_WORSHIP,
                ActionClip.CURRENT_VERSION,
                "坐姿翘足展掌",
                96,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                12,
                14,
                List.of(start, rightPresent, rightFlex, leftPresent, end),
                new JsonArray(),
                new JsonArray()
        );
    }

    /**
     * 3. M字坐姿轻拨展示（100 ticks / 5.0s 循环）：
     * 臀部真实贴地（pelvisOffsetY = -11.9px）、双腿舒展大开屈膝呈清晰 M 字坐姿，
     * 上身微前倾低头注视，双手自然向下探至腿根两侧轻拨并同步驱动
     * {@code VULVA} / {@code VULVA_LEFT} / {@code VULVA_RIGHT} 闭合 → 柔和撑开 → 微颤保持 → 复原闭合。
     */
    private static ActionClip buildMoundTeaseClip() {
        // 闭合起势：贴地M字坐姿就位，双手自然垂落腿根两侧，双瓣闭合
        PoseKeyframe closed = AdultPoseFrames.keyframe(0, "smoothstep")
                .pelvis(14.0F, 0.0F, 0.0F, 0.0F, SIT_PELVIS_OFFSET_PX, 0.4F)
                .torso(-8.0F, 0.0F, 0.0F)
                .head(20.0F, 0.0F, 6.0F)
                .leftArm(14.0F, 22.0F, 14.0F, 18.0F)
                .rightArm(14.0F, -22.0F, -14.0F, 18.0F)
                .leftHand(14.0F, -10.0F, 12.0F)
                .rightHand(14.0F, 10.0F, -12.0F)
                .leftLeg(96.0F, -26.0F, -40.0F, -82.0F)
                .rightLeg(96.0F, 26.0F, 40.0F, -82.0F)
                .leftFoot(14.0F, -14.0F, 10.0F)
                .rightFoot(14.0F, 14.0F, -10.0F)
                .breast(4.0F, 0.0F, 0.0F)
                .vulva(2.0F, 0.0F, 0.0F, 0.0F)
                .build();

        // 轻拨展开：双腿进一步外展敞开，双手向小馒头两侧轻拨，双瓣柔和分开至 36°
        PoseKeyframe openPeak = AdultPoseFrames.keyframe(32, "smoothstep")
                .pelvis(17.0F, 0.0F, 0.0F, 0.0F, SIT_PELVIS_OFFSET_PX, 0.55F)
                .torso(-10.0F, 0.0F, 0.0F)
                .head(24.0F, -6.0F, 12.0F)
                .leftArm(16.0F, 26.0F, 16.0F, 22.0F)
                .rightArm(16.0F, -26.0F, -16.0F, 22.0F)
                .leftHand(22.0F, -16.0F, 18.0F)
                .rightHand(22.0F, 16.0F, -18.0F)
                .leftLeg(98.0F, -30.0F, -46.0F, -86.0F)
                .rightLeg(98.0F, 30.0F, 46.0F, -86.0F)
                .leftFoot(18.0F, -16.0F, 14.0F)
                .rightFoot(18.0F, 16.0F, -14.0F)
                .breast(9.0F, 0.0F, 2.0F)
                .vulva(8.0F, 0.0F, 0.0F, 36.0F)
                .build();

        // 保持微颤吸气：胸腹轻抬，开合角微增至 40°
        PoseKeyframe openHold = AdultPoseFrames.keyframe(58, "smoothstep")
                .pelvis(18.5F, 0.0F, 1.5F, 0.0F, SIT_PELVIS_OFFSET_PX, 0.6F)
                .torso(-9.0F, 2.0F, -2.0F)
                .head(22.0F, 6.0F, -10.0F)
                .leftArm(17.0F, 27.0F, 17.0F, 24.0F)
                .rightArm(17.0F, -27.0F, -17.0F, 24.0F)
                .leftHand(24.0F, -18.0F, 20.0F)
                .rightHand(24.0F, 18.0F, -20.0F)
                .leftLeg(99.0F, -31.0F, -48.0F, -87.0F)
                .rightLeg(99.0F, 31.0F, 48.0F, -87.0F)
                .leftFoot(20.0F, -16.0F, 14.0F)
                .rightFoot(20.0F, 16.0F, -14.0F)
                .breast(11.5F, 0.0F, -2.0F)
                .vulva(9.5F, 0.0F, 0.0F, 40.0F)
                .build();

        // 羞涩轻收：缓缓合拢回落
        PoseKeyframe closing = AdultPoseFrames.keyframe(82, "ease_out")
                .pelvis(15.5F, 0.0F, 0.0F, 0.0F, SIT_PELVIS_OFFSET_PX, 0.45F)
                .torso(-8.5F, 0.0F, 0.0F)
                .head(21.0F, 0.0F, 4.0F)
                .leftArm(15.0F, 23.0F, 14.5F, 19.0F)
                .rightArm(15.0F, -23.0F, -14.5F, 19.0F)
                .leftHand(16.0F, -12.0F, 14.0F)
                .rightHand(16.0F, 12.0F, -14.0F)
                .leftLeg(97.0F, -27.0F, -42.0F, -84.0F)
                .rightLeg(97.0F, 27.0F, 42.0F, -84.0F)
                .leftFoot(15.0F, -14.0F, 11.0F)
                .rightFoot(15.0F, 14.0F, -11.0F)
                .breast(6.0F, 0.0F, 0.0F)
                .vulva(4.0F, 0.0F, 0.0F, 12.0F)
                .build();

        PoseKeyframe end = new PoseKeyframe(100, "smoothstep", closed.bones());

        return new ActionClip(
                CLIP_MOUND_TEASE,
                ActionClip.CURRENT_VERSION,
                "M字坐姿轻拨展示",
                100,
                true,
                ActionClip.BlendMode.OVERRIDE,
                true,
                true,
                12,
                14,
                List.of(closed, openPeak, openHold, closing, end),
                new JsonArray(),
                new JsonArray()
        );
    }
}
