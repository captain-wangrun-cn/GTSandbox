package work.wstudio.gtsandbox.client.model;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.cache.object.GeoVertex;
import software.bernie.geckolib.core.animatable.model.CoreGeoBone;
import software.bernie.geckolib.core.animation.Animation;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.core.state.BoneSnapshot;
import software.bernie.geckolib.model.GeoModel;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.entity.GiantessClientPoseSmoother;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessKinematics;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 巨大娘统一 GeckoLib 模型驱动器：
 * <ul>
 *   <li>无缝支持内置体素白模、内置秦弦精模，以及 {@code data/gtsandbox/models/} 热加载的任意外置模型包；</li>
 *   <li>通过 {@link SkeletonRigProfile} 自动重映射 14 根核心 IK 骨与 11 根次级物理骨；</li>
 *   <li>对单段四肢外置模型自动启用「等效 2-Bone IK 弦角折叠补偿」，对无独立骨盆/非嵌套兄弟骨自动启用偏移补偿，
 *       确保视觉动作与 12 块 3D OBB 碰撞箱和抓取锚点严格对齐。</li>
 * </ul>
 */
public class GiantessDummyModel extends GeoModel<GiantessDummyEntity> {

    private static final ResourceLocation DUMMY_MODEL_RES =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "geo/giantess_dummy.geo.json");
    private static final ResourceLocation DUMMY_TEXTURE_RES =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "textures/entity/giantess_dummy.png");
    private static final ResourceLocation DUMMY_ANIMATION_RES =
            ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "animations/giantess_dummy.animation.json");

    private static final Logger LOGGER = LogUtils.getLogger();

    // 通用灵动眼神参数（默认兜底值；实际运行时会按模型眼白/虹膜/瞳孔真实方块尺寸自动测算安全滑动边界）
    private static final EyeTrackBounds DEFAULT_EYE_BOUNDS = new EyeTrackBounds(
            0.24F, 0.02F, 0.015F,
            0.14F, 0.08F, 0.10F,
            0.05F
    );

    private record EyeTrackBounds(
            float irisMaxX,
            float irisMaxUpY,
            float irisMaxDownY,
            float pupilMaxX,
            float pupilMaxUpY,
            float pupilMaxDownY,
            float closedEyelidScaleY
    ) {
    }

    private static final float EYE_TRACK_MAX_YAW_DEG = 32.0F;
    private static final float EYE_TRACK_MAX_PITCH_DEG = 28.0F;
    private static final float EYE_FOV_YAW_DEG = 98.0F;
    private static final float EYE_FOV_PITCH_DEG = 88.0F;
    private static final float EYE_SMOOTH_ALPHA = 0.24F;

    @Nullable
    private BakedGeoModel activeBakedModel;
    private final Set<String> loggedExternalModelIds = new HashSet<>();
    private final Map<UUID, Long> lastRigSyncTimeMs = new HashMap<>();
    private final Map<UUID, float[]> eyeOffsetState = new HashMap<>();
    private final Map<BakedGeoModel, EyeTrackBounds> eyeBoundsCache = new WeakHashMap<>();

    private static String resolveModelId(@Nullable GiantessDummyEntity animatable) {
        return animatable != null
                ? GiantessModelCatalog.normalizeModelId(animatable.getModelPreset())
                : GiantessModelCatalog.DEFAULT_MODEL_ID;
    }

    private static boolean useBuiltinDummy(String modelId) {
        return GiantessModelCatalog.MODEL_DUMMY.equals(modelId);
    }

    /**
     * 获取当前实体所使用模型的 32px OBB 几何对齐参数（供渲染器施加脚底贴地与身高归一化）。
     */
    public ModelAlignmentMetrics getAlignment(@Nullable GiantessDummyEntity animatable) {
        String modelId = resolveModelId(animatable);
        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
        return provider != null ? provider.getAlignment(modelId) : ModelAlignmentMetrics.IDENTITY;
    }

    /**
     * 获取当前实体所使用模型的骨架映射画像（供渲染器识别右手前臂/手掌骨骼以执行近距视野防遮挡半透明）。
     */
    public SkeletonRigProfile getRigProfile(@Nullable GiantessDummyEntity animatable) {
        return this.resolveRigProfile(animatable);
    }

    private SkeletonRigProfile resolveRigProfile(@Nullable GiantessDummyEntity animatable) {
        String modelId = resolveModelId(animatable);
        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
        return provider != null ? provider.getRigProfile(modelId) : SkeletonRigProfile.NATIVE_PROFILE;
    }

    @Override
    public ResourceLocation getModelResource(GiantessDummyEntity animatable) {
        String modelId = resolveModelId(animatable);
        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
        if (provider != null) {
            return provider.getModelResource(animatable, modelId);
        }
        // 未安装或缺失的模型包/扩展包统一回退至核心兜底白模（dummy），绝不崩溃或紫黑块
        return DUMMY_MODEL_RES;
    }

    @Override
    public ResourceLocation getTextureResource(GiantessDummyEntity animatable) {
        String modelId = resolveModelId(animatable);
        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
        if (provider != null) {
            return provider.getTextureResource(animatable, modelId);
        }
        return DUMMY_TEXTURE_RES;
    }

    @Override
    public ResourceLocation getAnimationResource(GiantessDummyEntity animatable) {
        String modelId = resolveModelId(animatable);
        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
        if (provider != null) {
            return provider.getAnimationResource(animatable, modelId);
        }
        return DUMMY_ANIMATION_RES;
    }

    @Override
    public BakedGeoModel getBakedModel(ResourceLocation location) {
        BakedGeoModel external = GiantessRenderRegistry.getInstance().resolveBakedModelByLocation(location);
        BakedGeoModel resolved = external != null ? external : super.getBakedModel(location);
        // 统一追踪当前激活模型，避免外置模型切回内置模型时跳过 AnimationProcessor.setActiveModel
        if (resolved != this.activeBakedModel) {
            this.getAnimationProcessor().setActiveModel(resolved);
            this.activeBakedModel = resolved;
        }
        return resolved;
    }

    @Override
    public Animation getAnimation(GiantessDummyEntity animatable, String name) {
        String modelId = resolveModelId(animatable);
        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
        if (provider != null) {
            Animation externalAnim = provider.resolveAnimation(animatable, modelId, name);
            if (externalAnim != null) {
                return externalAnim;
            }
        }
        return super.getAnimation(animatable, name);
    }

    @Override
    public void applyMolangQueries(GiantessDummyEntity animatable, double animTime) {
        // GeckoLib 4 在 preAnimationSetup 中调用此钩子；到 setCustomAnimations 时眨眼和发丝已求值。
        // 共享模型的次级骨必须在关键帧之前清除上一实体的睡眠闭眼和物理偏移。
        this.resetMappedBones(this.resolveRigProfile(animatable), false);
        this.resetSingleBoneToInitialSnapshot("LeftEyelid");
        this.resetSingleBoneToInitialSnapshot("RightEyelid");
        this.resetSingleBoneToInitialSnapshot("LeftEyesBase");
        this.resetSingleBoneToInitialSnapshot("RightEyesBase");
        this.resetSingleBoneToInitialSnapshot("LeftEyebrow");
        this.resetSingleBoneToInitialSnapshot("RightEyebrow");
        this.resetSingleBoneToInitialSnapshot("LeftPupil");
        this.resetSingleBoneToInitialSnapshot("RightPupil");
        this.resetSingleBoneToInitialSnapshot("LeftEar");
        this.resetSingleBoneToInitialSnapshot("RightEar");
        this.resetSingleBoneToInitialSnapshot("Tail1");
        this.resetSingleBoneToInitialSnapshot("Tail2");
        this.resetSingleBoneToInitialSnapshot("Tail3");
        super.applyMolangQueries(animatable, animTime);
    }

    @Override
    public void setCustomAnimations(GiantessDummyEntity animatable, long instanceId,
                                    AnimationState<GiantessDummyEntity> animationState) {
        super.setCustomAnimations(animatable, instanceId, animationState);
        SkeletonRigProfile rig = this.resolveRigProfile(animatable);
        // 核心骨与脚掌只接受同步姿态，不能再叠加资源里的骨盆起伏或手臂旋转。
        this.resetMappedBones(rig, true);

        // 驱动客户端原生满帧平滑器（partialTick 内插 + 帧率无关解析临界阻尼微滤 + 满帧发丝/裙摆次级物理）
        GiantessClientPoseSmoother s = animatable.getClientPoseSmoother();
        s.advanceToRenderFrame(animatable, animationState.getPartialTick());

        String modelId = resolveModelId(animatable);
        boolean isExternalModel = (rig != SkeletonRigProfile.NATIVE_PROFILE);
        boolean preserveRestPose = isExternalModel;
        ModelAlignmentMetrics align = rig.getAlignment();

        if (isExternalModel && this.loggedExternalModelIds.add(modelId)) {
            LOGGER.info("[GTSandbox][Model] 激活外置模型渲染: {} | {}", modelId, rig.getShortSummary());
        }

        // 若当前实体的同步 OBB 解剖比例尚未与本地已加载的外置模型比例一致（例如旧存档或热重载后），
        // 自动补同步一次至服务端，使 12 块 3D OBB 与 2-Bone IK 立刻严丝合缝贴合当前模型轮廓！
        // 客户端模型画廊预览替身不驻留于服务端，严禁发送同步包。
        if (isExternalModel && !animatable.isClientPreviewDummy()) {
            GiantessRigProportions desiredProps = rig.getProportions();
            if (!desiredProps.approxEquals(animatable.getRigProportions())) {
                long nowMs = System.currentTimeMillis();
                long prevMs = this.lastRigSyncTimeMs.getOrDefault(animatable.getUUID(), 0L);
                if (nowMs - prevMs >= 1000L) {
                    this.lastRigSyncTimeMs.put(animatable.getUUID(), nowMs);
                    ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SSyncModelRigPacket(
                            animatable.getUUID(), modelId, desiredProps));
                }
            }
        }

        float torsoPitchDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_PITCH);
        float torsoRollDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_ROLL);
        // 外置模型与内置高精模型经渲染器施加 visualScale 缩放，因此局部像素级骨盆位移需按 1 / visualScale 逆缩放，
        // 保证最终世界空间中的下蹲、坐姿和重心侧移与 12 块 3D OBB 保持 100% 像素级同高！
        // 注：待机呼吸由胸腔/躯干动画与次级物理表达，绝不对骨盆（连带双腿）叠加垂直正弦漂移，确保站立时双脚牢牢贴地。
        float invVisualScale = align.visualScale() > 0.05F ? (1.0F / align.visualScale()) : 1.0F;
        float pelvisShiftX = s.get(GiantessClientPoseSmoother.CH_PELVIS_SHIFT_X) * invVisualScale;
        float pelvisOffsetY = s.get(GiantessClientPoseSmoother.CH_PELVIS_OFFSET) * invVisualScale;
        float pelvisShiftZ = s.get(GiantessClientPoseSmoother.CH_PELVIS_SHIFT_Z) * invVisualScale;
        float pelvisPitchDeg = s.get(GiantessClientPoseSmoother.CH_PELVIS_PITCH);
        float pelvisYawDeg = s.get(GiantessClientPoseSmoother.CH_PELVIS_YAW);
        float pelvisRollDeg = s.get(GiantessClientPoseSmoother.CH_PELVIS_ROLL);
        float torsoYawDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_YAW);
        float headExtraRollDeg = s.get(GiantessClientPoseSmoother.CH_HEAD_ROLL);

        // 1. 头部注视（高精度 32-bit 浮点朝向 + 满帧平滑，彻底消除原版 1.4° 旋转包量化锯齿）与低头看路平滑融合
        float renderedHeadRelYawDeg = s.get(GiantessClientPoseSmoother.CH_HEAD_REL_YAW);
        float renderedHeadPitchDeg = s.get(GiantessClientPoseSmoother.CH_HEAD_PITCH);
        CoreGeoBone head = this.getSlotBone(rig, GiantessBoneSlot.HEAD);
        if (head != null) {
            float basePitchDeg = -s.get(GiantessClientPoseSmoother.CH_HEAD_PITCH);
            float baseYawDeg = -s.get(GiantessClientPoseSmoother.CH_HEAD_REL_YAW);

            float watchW = animatable.getGrabState() == GiantessDummyEntity.GRAB_IDLE
                    ? s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_WEIGHT) : 0.0F;
            float watchPitchDeg = Mth.clamp(
                    -s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_PITCH) - torsoPitchDeg * 0.45F,
                    -62.0F, 52.0F);
            float watchYawDeg = s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_YAW);

            float finalHeadPitch = Mth.lerp(watchW, basePitchDeg, watchPitchDeg);
            float finalHeadYaw = Mth.lerp(watchW, baseYawDeg, watchYawDeg);
            float finalHeadRoll = -torsoRollDeg * 0.45F + headExtraRollDeg;

            // 记录真实渲染头朝向（MC 约定：右偏为 +yaw，低头为 +pitch），供眼神追踪严格对齐
            renderedHeadRelYawDeg = -finalHeadYaw;
            renderedHeadPitchDeg = -finalHeadPitch;

            // 若外置模型的 head 未嵌套在 torso 下，叠加躯干俯仰与侧倾，避免俯身/坐下时头部悬空脱节
            if (!rig.isHeadParentedToTorso()) {
                finalHeadPitch += torsoPitchDeg * 0.65F;
                finalHeadRoll += torsoRollDeg * 0.65F;
                applyUnparentedUpperBodyOffset(head, torsoPitchDeg, torsoRollDeg, 12.0F);
            }

            setBoneRotationDeg(head, finalHeadPitch, finalHeadYaw, finalHeadRoll, preserveRestPose);
        }

        // 1.5 猫咪蜷缩睡眠态温柔闭眼；睁眼时驱动虹膜/高光/瞳孔与眉眼自然联动看人
        if (animatable.areEyesClosed()) {
            this.applyClosedEyesPose(rig, modelId);
            this.eyeOffsetState.remove(animatable.getUUID());
            s.setGazeEngagement(0.0F, 0.0F);
        } else {
            float worldHeadRelYawDeg = renderedHeadRelYawDeg + torsoYawDeg + pelvisYawDeg;
            float worldHeadPitchDeg = renderedHeadPitchDeg - torsoPitchDeg - pelvisPitchDeg;
            this.applyEyeTrackingPose(animatable, s, modelId,
                    worldHeadRelYawDeg, worldHeadPitchDeg, animationState.getPartialTick());
        }

        // 2. 骨盆高度跟随 + 重心侧移 + 躯干惯性平衡俯仰/侧倾（支持无独立骨盆与非嵌套双腿外置模型）
        CoreGeoBone root = this.getSlotBone(rig, GiantessBoneSlot.ROOT);
        CoreGeoBone pelvis = this.getSlotBone(rig, GiantessBoneSlot.PELVIS);
        CoreGeoBone torso = this.getSlotBone(rig, GiantessBoneSlot.TORSO);
        CoreGeoBone leftLegUpper = this.getSlotBone(rig, GiantessBoneSlot.LEFT_LEG_UPPER);
        CoreGeoBone rightLegUpper = this.getSlotBone(rig, GiantessBoneSlot.RIGHT_LEG_UPPER);
        CoreGeoBone leftArmUpper = this.getSlotBone(rig, GiantessBoneSlot.LEFT_ARM_UPPER);
        CoreGeoBone rightArmUpper = this.getSlotBone(rig, GiantessBoneSlot.RIGHT_ARM_UPPER);

        if (pelvis != null) {
            addBoneTranslation(pelvis, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            if (pelvisPitchDeg != 0.0F || pelvisYawDeg != 0.0F || pelvisRollDeg != 0.0F) {
                pelvis.setRotX(pelvis.getRotX() + pelvisPitchDeg * Mth.DEG_TO_RAD);
                pelvis.setRotY(pelvis.getRotY() - pelvisYawDeg * Mth.DEG_TO_RAD);
                pelvis.setRotZ(pelvis.getRotZ() + pelvisRollDeg * Mth.DEG_TO_RAD);
            }
            if (torso != null && !rig.isTorsoParentedToPelvis()) {
                addBoneTranslation(torso, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            if (!rig.areLegsParentedToPelvis()) {
                addBoneTranslation(leftLegUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
                addBoneTranslation(rightLegUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            if (head != null && !rig.isHeadParentedToTorso()) {
                addBoneTranslation(head, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            if (!rig.isLeftArmParentedToTorso()) {
                addBoneTranslation(leftArmUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            if (!rig.isRightArmParentedToTorso()) {
                addBoneTranslation(rightArmUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
        } else if (root != null) {
            // 无独立 pelvis 骨但有 root 骨：由 root 整体承接重心起伏与侧移，全身协调不撕裂
            addBoneTranslation(root, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
        } else {
            // 既无 pelvis 也无 root（典型平级 Steve / 旧版 TLM 骨架）：同步施加到全部顶层肢体与躯干
            addBoneTranslation(torso, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            if (!rig.isHeadParentedToTorso()) {
                addBoneTranslation(head, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            if (!rig.isLeftArmParentedToTorso()) {
                addBoneTranslation(leftArmUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            if (!rig.isRightArmParentedToTorso()) {
                addBoneTranslation(rightArmUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            }
            addBoneTranslation(leftLegUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
            addBoneTranslation(rightLegUpper, pelvisShiftX, pelvisOffsetY, pelvisShiftZ);
        }

        if (torso != null) {
            torso.setRotX(torso.getRotX() + torsoPitchDeg * Mth.DEG_TO_RAD);
            torso.setRotY(torso.getRotY() - torsoYawDeg * Mth.DEG_TO_RAD);
            torso.setRotZ(torso.getRotZ() + torsoRollDeg * Mth.DEG_TO_RAD);
        }

        // 3. 双腿 3D 2-Bone Leg IK（满帧平滑，严格使用绝对 IK 角度，与 14 块 OBB 0.00° 误差同构）
        float lLegX = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_X);
        float lLegY = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_Y);
        float lLegZ = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_Z);
        float lLegLowX = s.get(GiantessClientPoseSmoother.CH_L_LEG_LOW_X);

        float rLegX = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_X);
        float rLegY = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_Y);
        float rLegZ = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_Z);
        float rLegLowX = s.get(GiantessClientPoseSmoother.CH_R_LEG_LOW_X);

        CoreGeoBone leftLegLower = this.getSlotBone(rig, GiantessBoneSlot.LEFT_LEG_LOWER);
        if (leftLegUpper != null) {
            float appliedLeftLegX = (leftLegLower != null)
                    ? lLegX
                    : computeSingleSegmentPitchDeg(lLegX, lLegLowX, align.legUpperLenPx(), align.legLowerLenPx());
            setBoneRotationDeg(leftLegUpper, appliedLeftLegX, -lLegY, lLegZ, false);
        }
        if (leftLegLower != null) {
            setBoneRotationDeg(leftLegLower, lLegLowX, 0.0F, 0.0F, false);
        }

        CoreGeoBone rightLegLower = this.getSlotBone(rig, GiantessBoneSlot.RIGHT_LEG_LOWER);
        if (rightLegUpper != null) {
            float appliedRightLegX = (rightLegLower != null)
                    ? rLegX
                    : computeSingleSegmentPitchDeg(rLegX, rLegLowX, align.legUpperLenPx(), align.legLowerLenPx());
            setBoneRotationDeg(rightLegUpper, appliedRightLegX, -rLegY, rLegZ, false);
        }
        if (rightLegLower != null) {
            setBoneRotationDeg(rightLegLower, rLegLowX, 0.0F, 0.0F, false);
        }

        // 3.2 踝关节水平贴地补偿（仅当模型存在独立脚掌子骨且嵌套于小腿下时启用；无独立脚骨的内置模型安全跳过）
        CoreGeoBone leftFoot = this.getSlotBone(rig, GiantessBoneSlot.LEFT_FOOT);
        if (leftFoot != null && leftLegLower != null && rig.isLeftFootParentedToLegLower()) {
            float lGroundW = s.get(GiantessClientPoseSmoother.CH_L_FOOT_GROUND_W);
            float lSwingPitch = s.get(GiantessClientPoseSmoother.CH_L_FOOT_SWING_PITCH);
            float lActionPitch = s.get(GiantessClientPoseSmoother.CH_L_FOOT_ACTION_PITCH);
            float lFootYaw = s.get(GiantessClientPoseSmoother.CH_L_FOOT_YAW);
            float lFootRoll = s.get(GiantessClientPoseSmoother.CH_L_FOOT_ROLL);
            GiantessKinematics.FootAnkleResult leftAnkle = GiantessKinematics.computeAnkleCompensation(
                    lLegX, lLegY, lLegZ, lLegLowX, lGroundW, lSwingPitch);
            setBoneRotationDeg(leftFoot, leftAnkle.rotXDeg() + lActionPitch, -lFootYaw, leftAnkle.rotZDeg() + lFootRoll,
                    preserveRestPose);
        }
        CoreGeoBone rightFoot = this.getSlotBone(rig, GiantessBoneSlot.RIGHT_FOOT);
        if (rightFoot != null && rightLegLower != null && rig.isRightFootParentedToLegLower()) {
            float rGroundW = s.get(GiantessClientPoseSmoother.CH_R_FOOT_GROUND_W);
            float rSwingPitch = s.get(GiantessClientPoseSmoother.CH_R_FOOT_SWING_PITCH);
            float rActionPitch = s.get(GiantessClientPoseSmoother.CH_R_FOOT_ACTION_PITCH);
            float rFootYaw = s.get(GiantessClientPoseSmoother.CH_R_FOOT_YAW);
            float rFootRoll = s.get(GiantessClientPoseSmoother.CH_R_FOOT_ROLL);
            GiantessKinematics.FootAnkleResult rightAnkle = GiantessKinematics.computeAnkleCompensation(
                    rLegX, rLegY, rLegZ, rLegLowX, rGroundW, rSwingPitch);
            setBoneRotationDeg(rightFoot, rightAnkle.rotXDeg() + rActionPitch, -rFootYaw, rightAnkle.rotZDeg() + rFootRoll,
                    preserveRestPose);
        }

        // 3.5 分片百褶裙：满帧大腿顶起防穿模 + 轻柔空气次级微摆（始终基于 getInitialSnapshot 绝对赋值，绝不累加飞舞！）
        float skPitch = s.getSkirtPitchDeg();
        float skRoll = s.getSkirtRollDeg();
        CoreGeoBone skirtFront = this.getSlotBone(rig, GiantessBoneSlot.SKIRT_FRONT);
        if (skirtFront != null) {
            float maxForwardLeg = Math.max(0.0F, Math.max(lLegX, rLegX));
            float liftFront = Mth.clamp((maxForwardLeg - 10.0F) * 0.72F, 0.0F, 66.0F);
            float frontAir = Math.max(0.0F, skPitch * 0.45F);
            skirtFront.setRotX(skirtFront.getInitialSnapshot().getRotX() + (liftFront + frontAir) * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtBack = this.getSlotBone(rig, GiantessBoneSlot.SKIRT_BACK);
        if (skirtBack != null) {
            float maxBackLeg = Math.max(0.0F, Math.max(-lLegX, -rLegX));
            float liftBack = Mth.clamp((maxBackLeg - 10.0F) * 0.58F, 0.0F, 32.0F);
            float backAir = Math.min(0.0F, skPitch);
            skirtBack.setRotX(skirtBack.getInitialSnapshot().getRotX() + (-liftBack + backAir) * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtLeft = this.getSlotBone(rig, GiantessBoneSlot.SKIRT_LEFT);
        if (skirtLeft != null) {
            float liftLeft = lLegZ < -6.0F ? Mth.clamp((lLegZ + 6.0F) * 0.55F, -24.0F, 0.0F) : 0.0F;
            float leftAir = Math.min(0.0F, skRoll * 0.75F);
            skirtLeft.setRotZ(skirtLeft.getInitialSnapshot().getRotZ() + (liftLeft + leftAir) * Mth.DEG_TO_RAD);
        }
        CoreGeoBone skirtRight = this.getSlotBone(rig, GiantessBoneSlot.SKIRT_RIGHT);
        if (skirtRight != null) {
            float liftRight = rLegZ > 6.0F ? Mth.clamp((rLegZ - 6.0F) * 0.55F, 0.0F, 24.0F) : 0.0F;
            float rightAir = Math.max(0.0F, skRoll * 0.75F);
            skirtRight.setRotZ(skirtRight.getInitialSnapshot().getRotZ() + (liftRight + rightAir) * Mth.DEG_TO_RAD);
        }

        // 3.6 动漫模型发丝/高马尾/呆毛满帧次级弹性物理（外置模型若含对应骨骼同样自动享受满帧发丝物理）
        CoreGeoBone ponytail = this.getSlotBone(rig, GiantessBoneSlot.HAIR_PONYTAIL);
        if (ponytail != null) {
            ponytail.setRotX(ponytail.getRotX() + s.getPonytailPitchDeg() * Mth.DEG_TO_RAD);
            ponytail.setRotZ(ponytail.getRotZ() + s.getPonytailRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone ahoge = this.getSlotBone(rig, GiantessBoneSlot.AHOGE);
        if (ahoge != null) {
            ahoge.setRotX(ahoge.getRotX() + s.getAhogePitchDeg() * Mth.DEG_TO_RAD);
            ahoge.setRotZ(ahoge.getRotZ() + s.getAhogeRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairBack = this.getSlotBone(rig, GiantessBoneSlot.HAIR_BACK);
        if (hairBack != null) {
            hairBack.setRotX(hairBack.getRotX() + s.getBackHairPitchDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairSideL = this.getSlotBone(rig, GiantessBoneSlot.HAIR_SIDE_LEFT);
        if (hairSideL != null) {
            hairSideL.setRotZ(hairSideL.getRotZ() + s.getSideHairRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairSideR = this.getSlotBone(rig, GiantessBoneSlot.HAIR_SIDE_RIGHT);
        if (hairSideR != null) {
            hairSideR.setRotZ(hairSideR.getRotZ() + s.getSideHairRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone hairBangs = this.getSlotBone(rig, GiantessBoneSlot.HAIR_BANGS);
        if (hairBangs != null) {
            hairBangs.setRotX(hairBangs.getRotX() + s.getBangsPitchDeg() * Mth.DEG_TO_RAD);
        }

        // 3.7 沙林等带耳尾模型的 3 节灵动鼠尾与双耳满帧次级弹性物理（缺骨模型静默跳过）
        this.applyProceduralTailAndEars(s);

        // 4. 双臂满帧平滑输出（不叠加 Blockbench 静态 A-Pose 外展角，确保视觉手臂与 OBB/抓取锚点 0.00° 误差贴合！）
        float lArmUpX = s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_X);
        float lArmUpY = s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_Y);
        float lArmUpZ = s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_Z);
        float lArmLowX = s.get(GiantessClientPoseSmoother.CH_L_ARM_LOW_X);

        CoreGeoBone leftArmLower = this.getSlotBone(rig, GiantessBoneSlot.LEFT_ARM_LOWER);
        if (leftArmUpper != null) {
            float appliedLeftArmX = (leftArmLower != null)
                    ? lArmUpX
                    : computeSingleSegmentPitchDeg(lArmUpX, lArmLowX, align.armUpperLenPx(), align.armLowerLenPx());
            float appliedLeftArmZ = lArmUpZ;
            if (!rig.isLeftArmParentedToTorso()) {
                appliedLeftArmX += torsoPitchDeg;
                appliedLeftArmZ += torsoRollDeg;
                applyUnparentedUpperBodyOffset(leftArmUpper, torsoPitchDeg, torsoRollDeg, 11.0F);
            }
            setBoneRotationDeg(leftArmUpper, appliedLeftArmX, -lArmUpY, appliedLeftArmZ, false);
        }
        if (leftArmLower != null) {
            setBoneRotationDeg(leftArmLower, lArmLowX, 0.0F, 0.0F, false);
        }

        float rArmUpX = s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_X);
        float rArmUpY = s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_Y);
        float rArmUpZ = s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_Z);
        float rArmLowX = s.get(GiantessClientPoseSmoother.CH_R_ARM_LOW_X);

        CoreGeoBone rightArmLower = this.getSlotBone(rig, GiantessBoneSlot.RIGHT_ARM_LOWER);
        if (rightArmUpper != null) {
            float appliedRightArmX = (rightArmLower != null)
                    ? rArmUpX
                    : computeSingleSegmentPitchDeg(rArmUpX, rArmLowX, align.armUpperLenPx(), align.armLowerLenPx());
            float appliedRightArmZ = rArmUpZ;
            if (!rig.isRightArmParentedToTorso()) {
                appliedRightArmX += torsoPitchDeg;
                appliedRightArmZ += torsoRollDeg;
                applyUnparentedUpperBodyOffset(rightArmUpper, torsoPitchDeg, torsoRollDeg, 11.0F);
            }
            setBoneRotationDeg(rightArmUpper, appliedRightArmX, -rArmUpY, appliedRightArmZ, false);
        }
        if (rightArmLower != null) {
            setBoneRotationDeg(rightArmLower, rArmLowX, 0.0F, 0.0F, false);
        }

        // 4.2 可选手腕精细旋转（缺骨模型静默跳过）
        CoreGeoBone leftHand = this.getSlotBone(rig, GiantessBoneSlot.LEFT_HAND);
        if (leftHand != null) {
            float lHandX = s.get(GiantessClientPoseSmoother.CH_L_HAND_X);
            float lHandY = s.get(GiantessClientPoseSmoother.CH_L_HAND_Y);
            float lHandZ = s.get(GiantessClientPoseSmoother.CH_L_HAND_Z);
            setBoneRotationDeg(leftHand, lHandX, -lHandY, lHandZ, preserveRestPose);
        }
        CoreGeoBone rightHand = this.getSlotBone(rig, GiantessBoneSlot.RIGHT_HAND);
        if (rightHand != null) {
            float rHandX = s.get(GiantessClientPoseSmoother.CH_R_HAND_X);
            float rHandY = s.get(GiantessClientPoseSmoother.CH_R_HAND_Y);
            float rHandZ = s.get(GiantessClientPoseSmoother.CH_R_HAND_Z);
            setBoneRotationDeg(rightHand, rHandX, -rHandY, rHandZ, preserveRestPose);
        }

        // 4.3 可选扩展细节骨驱动（缺骨模型静默跳过）
        CoreGeoBone breast = this.getSlotBone(rig, GiantessBoneSlot.BREAST);
        if (breast != null) {
            float bX = s.get(GiantessClientPoseSmoother.CH_BREAST_X);
            float bY = s.get(GiantessClientPoseSmoother.CH_BREAST_Y);
            float bZ = s.get(GiantessClientPoseSmoother.CH_BREAST_Z);
            setBoneRotationDeg(breast, bX, -bY, bZ, preserveRestPose);
        }
        CoreGeoBone vulva = this.getSlotBone(rig, GiantessBoneSlot.VULVA);
        if (vulva != null) {
            float vX = s.get(GiantessClientPoseSmoother.CH_VULVA_X);
            float vY = s.get(GiantessClientPoseSmoother.CH_VULVA_Y);
            float vZ = s.get(GiantessClientPoseSmoother.CH_VULVA_Z);
            setBoneRotationDeg(vulva, vX, -vY, vZ, preserveRestPose);
        }
        CoreGeoBone vulvaLeft = this.getSlotBone(rig, GiantessBoneSlot.VULVA_LEFT);
        if (vulvaLeft != null) {
            float vlZ = s.get(GiantessClientPoseSmoother.CH_VULVA_LEFT_Z);
            setBoneRotationDeg(vulvaLeft, 0.0F, 0.0F, vlZ, preserveRestPose);
        }
        CoreGeoBone vulvaRight = this.getSlotBone(rig, GiantessBoneSlot.VULVA_RIGHT);
        if (vulvaRight != null) {
            float vrZ = s.get(GiantessClientPoseSmoother.CH_VULVA_RIGHT_Z);
            setBoneRotationDeg(vulvaRight, 0.0F, 0.0F, vrZ, preserveRestPose);
        }
    }

    /**
     * 灵动眼神追踪（虹膜 {@code LeftEyesBase}/{@code RightEyesBase} + 视差瞳孔 {@code LeftPupil}/{@code RightPupil} + 眉眼微联动）：
     * <ul>
     *   <li>严格校正 GeckoLib 右手系 X 轴方向（+X = 角色右侧，-X = 角色左侧），彻底确保眼神真实看向玩家而非反向偏离；</li>
     *   <li>基于真实头部 OBB 双眼世界坐标与当前渲染头姿（含看路/坐卧高度），无论站立、坐下还是趴卧都能精准锁定玩家视线；</li>
     *   <li>带动整块虹膜与高光在眼白框内安全滑动，并叠加瞳孔视差与细微眼神微扫视/闲时环顾，避免死板凝视。</li>
     * </ul>
     */
    private void applyEyeTrackingPose(
            GiantessDummyEntity animatable,
            GiantessClientPoseSmoother smoother,
            String modelId,
            float renderedHeadRelYawDeg,
            float renderedHeadPitchDeg,
            float partialTick
    ) {
        CoreGeoBone leftIris = this.getAnimationProcessor().getBone("LeftEyesBase");
        CoreGeoBone rightIris = this.getAnimationProcessor().getBone("RightEyesBase");
        CoreGeoBone leftPupil = this.getAnimationProcessor().getBone("LeftPupil");
        CoreGeoBone rightPupil = this.getAnimationProcessor().getBone("RightPupil");
        if (leftIris == null && rightIris == null && leftPupil == null && rightPupil == null) {
            smoother.setGazeEngagement(0.0F, 0.0F);
            return;
        }

        EyeTrackBounds bounds = this.resolveEyeTrackBounds(leftIris, leftPupil);
        float irisMaxX = bounds.irisMaxX();
        float irisMaxUpY = bounds.irisMaxUpY();
        float irisMaxDownY = bounds.irisMaxDownY();
        float pupilMaxX = bounds.pupilMaxX();
        float pupilMaxUpY = bounds.pupilMaxUpY();
        float pupilMaxDownY = bounds.pupilMaxDownY();

        float t = smoother.getSecondaryTimeSec() + (animatable.getId() & 0xFF) * 0.37F;
        float desiredNormX = 0.0F;
        float desiredNormY = 0.0F;
        boolean matchedTarget = false;

        if (!animatable.isClientPreviewDummy()) {
            Entity focus = this.resolveEyeFocusTarget(animatable);
            if (focus != null) {
                Vec3 eyePos = resolveLiveEyePosition(animatable, smoother, partialTick);
                Vec3 targetPos = focus.getEyePosition(partialTick);
                double dx = targetPos.x - eyePos.x;
                double dy = targetPos.y - eyePos.y;
                double dz = targetPos.z - eyePos.z;
                double horiz = Math.hypot(dx, dz);
                if (horiz > 1.0E-4D || Math.abs(dy) > 1.0E-4D) {
                    float targetYawDeg = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
                    float targetPitchDeg = (float) (-(Mth.atan2(dy, horiz) * Mth.RAD_TO_DEG));
                    float bodyYawDeg = Mth.rotLerp(partialTick, animatable.yBodyRotO, animatable.yBodyRot);
                    float headYawDeg = Mth.wrapDegrees(bodyYawDeg + renderedHeadRelYawDeg);

                    float relYawDeg = Mth.wrapDegrees(targetYawDeg - headYawDeg);
                    float relPitchDeg = targetPitchDeg - renderedHeadPitchDeg;
                    if (Math.abs(relYawDeg) <= EYE_FOV_YAW_DEG && Math.abs(relPitchDeg) <= EYE_FOV_PITCH_DEG) {
                        // Blockbench/GeckoLib 模型空间：+X 为角色左侧（LeftEyesBase > 0），-X 为角色右侧；
                        // MC 偏航约定：relYawDeg > 0 表示目标在角色右侧，故水平虹膜偏移需取反，-Y 为下方（对应 relPitchDeg > 0）
                        desiredNormX = -Mth.clamp(relYawDeg / EYE_TRACK_MAX_YAW_DEG, -1.0F, 1.0F);
                        desiredNormY = -Mth.clamp(relPitchDeg / EYE_TRACK_MAX_PITCH_DEG, -1.0F, 1.0F);

                        // 极细微自然微扫视（micro-saccade），让锁定注视时依然像活生生的眼神
                        float microX = Mth.sin(t * 1.9F) * 0.032F + Mth.sin(t * 4.3F) * 0.014F;
                        float microY = Mth.sin(t * 1.4F + 1.1F) * 0.025F;
                        desiredNormX = Mth.clamp(desiredNormX + microX, -1.0F, 1.0F);
                        desiredNormY = Mth.clamp(desiredNormY + microY, -1.0F, 1.0F);
                        matchedTarget = true;
                    }
                }
            }
        }

        if (!matchedTarget) {
            // 闲时灵动环顾：平滑“眼神先行” + 周期性自然左右轻瞥（停留 -> 轻瞥 -> 回望），绝不死盯正前方
            float leadX = -Mth.clamp(renderedHeadRelYawDeg / 65.0F, -0.45F, 0.45F);
            float leadY = -Mth.clamp(renderedHeadPitchDeg / 55.0F, -0.40F, 0.40F);

            float glanceSlot = (float) Math.floor(t / 2.8F);
            float slotPhase = (t / 2.8F) - glanceSlot;
            float glanceEnv = slotPhase < 0.55F ? 1.0F : 0.0F;
            float pseudoH = Mth.sin(glanceSlot * 12.9898F + 78.233F) * 43758.5453F;
            float pseudoV = Mth.sin(glanceSlot * 93.9898F + 19.19F) * 24634.6345F;
            float randX = ((pseudoH - (float) Math.floor(pseudoH)) * 2.0F - 1.0F) * 0.62F;
            float randY = ((pseudoV - (float) Math.floor(pseudoV)) * 2.0F - 1.0F) * 0.36F;

            desiredNormX = Mth.clamp(leadX + randX * glanceEnv, -0.82F, 0.82F);
            desiredNormY = Mth.clamp(leadY + randY * glanceEnv, -0.60F, 0.60F);
        }

        float[] state = this.eyeOffsetState.computeIfAbsent(animatable.getUUID(), id -> new float[]{0.0F, 0.0F});
        float smoothAlpha = matchedTarget ? EYE_SMOOTH_ALPHA : 0.14F;
        state[0] = Mth.lerp(smoothAlpha, state[0], desiredNormX);
        state[1] = Mth.lerp(smoothAlpha, state[1], desiredNormY);

        float normX = state[0];
        float normY = state[1];

        // 驱动虹膜整块平滑滑动（含高光）+ 瞳孔二次视差微移
        float irisDx = normX * irisMaxX;
        float irisDy = normY >= 0.0F ? (normY * irisMaxUpY) : (normY * irisMaxDownY);
        float pupilDx = normX * pupilMaxX;
        float pupilDy = normY >= 0.0F ? (normY * pupilMaxUpY) : (normY * pupilMaxDownY);

        applyEyeBoneOffset(leftIris, irisDx, irisDy);
        applyEyeBoneOffset(rightIris, irisDx, irisDy);
        applyEyeBoneOffset(leftPupil, pupilDx, pupilDy);
        applyEyeBoneOffset(rightPupil, pupilDx, pupilDy);

        // 眉眼微表情联动：仰视微抬眉，低头注视玩家时眉眼柔和微垂（叠加在当前关键帧之上，不破坏眨眼）
        float browDy = normY >= 0.0F ? (normY * 0.10F) : (normY * 0.08F);
        if (Math.abs(browDy) > 0.002F) {
            CoreGeoBone leftEyebrow = this.getAnimationProcessor().getBone("LeftEyebrow");
            CoreGeoBone rightEyebrow = this.getAnimationProcessor().getBone("RightEyebrow");
            if (leftEyebrow != null) {
                leftEyebrow.setPosY(leftEyebrow.getPosY() + browDy);
            }
            if (rightEyebrow != null) {
                rightEyebrow.setPosY(rightEyebrow.getPosY() + browDy);
            }
        }
        if (normY < -0.25F) {
            // 俯视玩家时上眼睑轻柔微垂最多 7%，眼神更温柔自然（正在眨眼时绝不干扰）
            float lidSoftMul = 1.0F + (normY + 0.25F) * 0.095F;
            CoreGeoBone leftEyelid = this.getAnimationProcessor().getBone("LeftEyelid");
            CoreGeoBone rightEyelid = this.getAnimationProcessor().getBone("RightEyelid");
            if (leftEyelid != null && leftEyelid.getScaleY() > 0.85F) {
                leftEyelid.setScaleY(leftEyelid.getScaleY() * lidSoftMul);
            }
            if (rightEyelid != null && rightEyelid.getScaleY() > 0.85F) {
                rightEyelid.setScaleY(rightEyelid.getScaleY() * lidSoftMul);
            }
        }

        // 将注视专注度反馈给次级物理引擎，驱动鼠耳微竖与尾巴欢快律动（-normX 还原为正值偏右）
        smoother.setGazeEngagement(matchedTarget ? 1.0F : 0.0F, -normX);
    }

    /**
     * 通用驱动带 3 节兽尾（{@code Tail1}/{@code Tail2}/{@code Tail3}）与双耳（{@code LeftEar}/{@code RightEar}）骨骼的模型。
     */
    private void applyProceduralTailAndEars(GiantessClientPoseSmoother s) {
        CoreGeoBone tail1 = this.getAnimationProcessor().getBone("Tail1");
        if (tail1 != null && tail1.getInitialSnapshot() != null) {
            BoneSnapshot init = tail1.getInitialSnapshot();
            tail1.setRotX(init.getRotX() + s.getTail1PitchDeg() * Mth.DEG_TO_RAD);
            tail1.setRotY(init.getRotY() + s.getTail1YawDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone tail2 = this.getAnimationProcessor().getBone("Tail2");
        if (tail2 != null && tail2.getInitialSnapshot() != null) {
            BoneSnapshot init = tail2.getInitialSnapshot();
            tail2.setRotX(init.getRotX() + s.getTail2PitchDeg() * Mth.DEG_TO_RAD);
            tail2.setRotY(init.getRotY() + s.getTail2YawDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone tail3 = this.getAnimationProcessor().getBone("Tail3");
        if (tail3 != null && tail3.getInitialSnapshot() != null) {
            BoneSnapshot init = tail3.getInitialSnapshot();
            tail3.setRotX(init.getRotX() + s.getTail3PitchDeg() * Mth.DEG_TO_RAD);
            tail3.setRotY(init.getRotY() + s.getTail3YawDeg() * Mth.DEG_TO_RAD);
            tail3.setRotZ(init.getRotZ() + s.getTail3RollDeg() * Mth.DEG_TO_RAD);
        }

        CoreGeoBone leftEar = this.getAnimationProcessor().getBone("LeftEar");
        if (leftEar != null && leftEar.getInitialSnapshot() != null) {
            BoneSnapshot init = leftEar.getInitialSnapshot();
            leftEar.setRotX(init.getRotX() + s.getEarLeftPitchDeg() * Mth.DEG_TO_RAD);
            leftEar.setRotZ(init.getRotZ() + s.getEarLeftRollDeg() * Mth.DEG_TO_RAD);
        }
        CoreGeoBone rightEar = this.getAnimationProcessor().getBone("RightEar");
        if (rightEar != null && rightEar.getInitialSnapshot() != null) {
            BoneSnapshot init = rightEar.getInitialSnapshot();
            rightEar.setRotX(init.getRotX() + s.getEarRightPitchDeg() * Mth.DEG_TO_RAD);
            rightEar.setRotZ(init.getRotZ() + s.getEarRightRollDeg() * Mth.DEG_TO_RAD);
        }
    }

    private static Vec3 resolveLiveEyePosition(
            GiantessDummyEntity animatable,
            GiantessClientPoseSmoother smoother,
            float partialTick
    ) {
        GiantessObbRig obbRig = animatable.getObbRig();
        if (obbRig.isInitialized()) {
            var currBoxes = obbRig.getCurrentBoxes();
            var prevBoxes = obbRig.getPreviousBoxes();
            for (int i = 0; i < currBoxes.size(); i++) {
                OrientedBox curr = currBoxes.get(i);
                if ("head".equals(curr.partId) || curr.region == OrientedBox.BodyRegion.HEAD) {
                    OrientedBox prev = (prevBoxes.size() == currBoxes.size()
                            && prevBoxes.get(i).partId.equals(curr.partId)) ? prevBoxes.get(i) : curr;
                    Vec3 headCenter = prev.center.lerp(curr.center, partialTick);
                    Vec3 fwd = prev.axisZ.scale(-1.0D).lerp(curr.axisZ.scale(-1.0D), partialTick);
                    Vec3 up = prev.axisY.lerp(curr.axisY, partialTick);
                    return headCenter
                            .add(fwd.scale(curr.hz * 0.90D))
                            .add(up.scale(curr.hy * 0.08D));
                }
            }
        }
        // 回退路径：按当前骨盆起伏补偿双眼高度，保证坐姿/单膝/趴卧时高度依然贴近真实头位
        double pelvisShiftBlocks = smoother.get(GiantessClientPoseSmoother.CH_PELVIS_OFFSET)
                / 16.0D * animatable.getGiantessScale();
        return animatable.getEyePosition(partialTick).add(0.0D, pelvisShiftBlocks, 0.0D);
    }

    @Nullable
    private Entity resolveEyeFocusTarget(GiantessDummyEntity animatable) {
        Entity grabbed = animatable.getGrabbedEntity();
        if (grabbed != null && grabbed.isAlive()) {
            return grabbed;
        }
        Minecraft mc = Minecraft.getInstance();
        Player localPlayer = mc.player;
        if (localPlayer == null || !localPlayer.isAlive() || localPlayer.isSpectator()) {
            return null;
        }
        double maxDist = Math.max(28.0D, animatable.getGiantessScale() * 7.0D);
        if (localPlayer.distanceToSqr(animatable) > maxDist * maxDist) {
            return null;
        }
        return localPlayer;
    }

    private static void applyEyeBoneOffset(@Nullable CoreGeoBone bone, float dx, float dy) {
        if (bone == null) {
            return;
        }
        BoneSnapshot init = bone.getInitialSnapshot();
        if (init == null) {
            return;
        }
        bone.setPosX(init.getOffsetX() + dx);
        bone.setPosY(init.getOffsetY() + dy);
    }

    /**
     * 按当前已烘焙模型的眼白（{@code LeftEyelid}）、虹膜（{@code LeftEyesBase}）与瞳孔（{@code LeftPupil}）
     * 真实方块包围盒自动测算安全滑动行程，无需针对任何特定角色 ID 硬编码参数。
     */
    private EyeTrackBounds resolveEyeTrackBounds(@Nullable CoreGeoBone leftIris, @Nullable CoreGeoBone leftPupil) {
        BakedGeoModel model = this.activeBakedModel;
        if (model == null) {
            return DEFAULT_EYE_BOUNDS;
        }
        EyeTrackBounds cached = this.eyeBoundsCache.get(model);
        if (cached != null) {
            return cached;
        }

        CoreGeoBone leftEyelid = this.getAnimationProcessor().getBone("LeftEyelid");
        float[] scleraBox = measureBoneBoundsPx(leftEyelid);
        float[] irisBox = measureBoneBoundsPx(leftIris);
        float[] pupilBox = measureBoneBoundsPx(leftPupil);

        float irisMaxX = DEFAULT_EYE_BOUNDS.irisMaxX();
        float irisMaxUpY = DEFAULT_EYE_BOUNDS.irisMaxUpY();
        float irisMaxDownY = DEFAULT_EYE_BOUNDS.irisMaxDownY();
        float pupilMaxX = DEFAULT_EYE_BOUNDS.pupilMaxX();
        float pupilMaxUpY = DEFAULT_EYE_BOUNDS.pupilMaxUpY();
        float pupilMaxDownY = DEFAULT_EYE_BOUNDS.pupilMaxDownY();
        float closedScaleY = DEFAULT_EYE_BOUNDS.closedEyelidScaleY();

        if (scleraBox != null) {
            float scleraHeight = scleraBox[3] - scleraBox[2];
            closedScaleY = scleraHeight >= 1.85F ? 0.0F : 0.05F;
            if (irisBox != null) {
                float marginX = Math.min(irisBox[0] - scleraBox[0], scleraBox[1] - irisBox[1]);
                float marginUp = scleraBox[3] - irisBox[3];
                float marginDown = irisBox[2] - scleraBox[2];
                if (marginX > 0.04F) {
                    irisMaxX = Mth.clamp(marginX * 0.88F, 0.14F, 0.40F);
                }
                if (marginUp > 0.005F) {
                    irisMaxUpY = Mth.clamp(marginUp * 0.72F, 0.015F, 0.12F);
                }
                if (marginDown > 0.005F) {
                    irisMaxDownY = Mth.clamp(marginDown * 0.72F, 0.012F, 0.10F);
                }
            }
        }
        if (irisBox != null && pupilBox != null) {
            float pMarginX = Math.min(pupilBox[0] - irisBox[0], irisBox[1] - pupilBox[1]);
            float pMarginUp = irisBox[3] - pupilBox[3];
            float pMarginDown = pupilBox[2] - irisBox[2];
            if (pMarginX > 0.04F) {
                pupilMaxX = Mth.clamp(pMarginX * 0.42F, 0.08F, 0.22F);
            }
            if (pMarginUp > 0.02F) {
                pupilMaxUpY = Mth.clamp(pMarginUp * 0.56F, 0.06F, 0.28F);
            }
            if (pMarginDown > 0.02F) {
                pupilMaxDownY = Mth.clamp(pMarginDown * 0.58F, 0.08F, 0.30F);
            }
        }

        EyeTrackBounds computed = new EyeTrackBounds(
                irisMaxX, irisMaxUpY, irisMaxDownY,
                pupilMaxX, pupilMaxUpY, pupilMaxDownY,
                closedScaleY
        );
        this.eyeBoundsCache.put(model, computed);
        return computed;
    }

    @Nullable
    private static float[] measureBoneBoundsPx(@Nullable CoreGeoBone coreBone) {
        if (!(coreBone instanceof GeoBone geoBone) || geoBone.getCubes().isEmpty()) {
            return null;
        }
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        boolean any = false;
        for (GeoCube cube : geoBone.getCubes()) {
            if (cube == null || cube.quads() == null) {
                continue;
            }
            for (GeoQuad quad : cube.quads()) {
                if (quad == null || quad.vertices() == null) {
                    continue;
                }
                for (GeoVertex v : quad.vertices()) {
                    if (v == null || v.position() == null) {
                        continue;
                    }
                    float xPx = v.position().x() * 16.0F;
                    float yPx = v.position().y() * 16.0F;
                    if (xPx < minX) minX = xPx;
                    if (xPx > maxX) maxX = xPx;
                    if (yPx < minY) minY = yPx;
                    if (yPx > maxY) maxY = yPx;
                    any = true;
                }
            }
        }
        return any ? new float[]{minX, maxX, minY, maxY} : null;
    }

    /**
     * 睡眠态温柔闭眼：
     * - 优先识别双侧缩放式眼睑（如二次元精模的 {@code LeftEyelid}/{@code RightEyelid}），
     *   按眼眶高度自动将其纵向压扁至闭合线并轻降眉毛，避免误前推 {@code Eyelid} 父骨导致眼球凸出；
     * - 否则回退为单片闭眼贴片逻辑（如内置秦弦的 {@code eyelids}）。
     */
    private void applyClosedEyesPose(SkeletonRigProfile rig, String modelId) {
        CoreGeoBone leftEyelid = this.getAnimationProcessor().getBone("LeftEyelid");
        CoreGeoBone rightEyelid = this.getAnimationProcessor().getBone("RightEyelid");
        if (leftEyelid != null || rightEyelid != null) {
            EyeTrackBounds bounds = this.resolveEyeTrackBounds(
                    this.getAnimationProcessor().getBone("LeftEyesBase"),
                    this.getAnimationProcessor().getBone("LeftPupil")
            );
            float closedScaleY = bounds.closedEyelidScaleY();
            if (leftEyelid != null) {
                leftEyelid.setScaleY(closedScaleY);
            }
            if (rightEyelid != null) {
                rightEyelid.setScaleY(closedScaleY);
            }
            CoreGeoBone leftEyebrow = this.getAnimationProcessor().getBone("LeftEyebrow");
            if (leftEyebrow != null && leftEyebrow.getInitialSnapshot() != null) {
                leftEyebrow.setPosY(leftEyebrow.getInitialSnapshot().getOffsetY() - 0.35F);
            }
            CoreGeoBone rightEyebrow = this.getAnimationProcessor().getBone("RightEyebrow");
            if (rightEyebrow != null && rightEyebrow.getInitialSnapshot() != null) {
                rightEyebrow.setPosY(rightEyebrow.getInitialSnapshot().getOffsetY() - 0.35F);
            }
            return;
        }
        CoreGeoBone eyelids = this.getSlotBone(rig, GiantessBoneSlot.EYELIDS);
        if (eyelids != null && eyelids.getInitialSnapshot() != null) {
            eyelids.setPosZ(eyelids.getInitialSnapshot().getOffsetZ() - 0.22F);
            eyelids.setScaleY(1.0F);
        }
    }

    @Nullable
    private CoreGeoBone getSlotBone(SkeletonRigProfile rig, GiantessBoneSlot slot) {
        String boneName = rig.getBoneName(slot);
        if (boneName == null) {
            return null;
        }
        return this.getAnimationProcessor().getBone(boneName);
    }

    private void resetMappedBones(SkeletonRigProfile rig, boolean syncedPose) {
        for (var entry : rig.getSlotMappings().entrySet()) {
            GiantessBoneSlot slot = entry.getKey();
            boolean synced = slot.isCore() || slot == GiantessBoneSlot.LEFT_FOOT || slot == GiantessBoneSlot.RIGHT_FOOT;
            if (synced == syncedPose) {
                this.resetSingleBoneToInitialSnapshot(entry.getValue());
            }
        }
    }

    private void resetSingleBoneToInitialSnapshot(String boneName) {
        CoreGeoBone bone = this.getAnimationProcessor().getBone(boneName);
        if (bone == null) {
            return;
        }
        BoneSnapshot init = bone.getInitialSnapshot();
        if (init == null) {
            return;
        }
        bone.setPosX(init.getOffsetX());
        bone.setPosY(init.getOffsetY());
        bone.setPosZ(init.getOffsetZ());
        bone.setRotX(init.getRotX());
        bone.setRotY(init.getRotY());
        bone.setRotZ(init.getRotZ());
        bone.setScaleX(init.getScaleX());
        bone.setScaleY(init.getScaleY());
        bone.setScaleZ(init.getScaleZ());
    }

    /**
     * 对单段肢体（无肘/膝二级骨骼的经典 Bedrock/TLM 模型）计算等效 2-Bone IK 弦角：
     * 使末端手掌/脚掌朝向与双段 IK 解算出的真实末端方向保持数学一致。
     */
    private static float computeSingleSegmentPitchDeg(
            float upperRotXDeg,
            float lowerRotXDeg,
            float upperLenPx,
            float lowerLenPx
    ) {
        if (Math.abs(lowerRotXDeg) < 1.0E-3F) {
            return upperRotXDeg;
        }
        float lowerRad = lowerRotXDeg * Mth.DEG_TO_RAD;
        float chordOffsetDeg = (float) (Math.atan2(
                lowerLenPx * Math.sin(lowerRad),
                upperLenPx + lowerLenPx * Math.cos(lowerRad)
        ) * Mth.RAD_TO_DEG);
        return upperRotXDeg + chordOffsetDeg;
    }

    /**
     * 写入骨骼旋转（外置模型在初始静息快照之上叠加，避免破坏 Blockbench 默认肩/裙角度）。
     */
    private static void setBoneRotationDeg(
            CoreGeoBone bone,
            float rotXDeg,
            float rotYDeg,
            float rotZDeg,
            boolean preserveRestPose
    ) {
        if (preserveRestPose) {
            BoneSnapshot init = bone.getInitialSnapshot();
            bone.setRotX(init.getRotX() + rotXDeg * Mth.DEG_TO_RAD);
            bone.setRotY(init.getRotY() + rotYDeg * Mth.DEG_TO_RAD);
            bone.setRotZ(init.getRotZ() + rotZDeg * Mth.DEG_TO_RAD);
        } else {
            bone.setRotX(rotXDeg * Mth.DEG_TO_RAD);
            bone.setRotY(rotYDeg * Mth.DEG_TO_RAD);
            bone.setRotZ(rotZDeg * Mth.DEG_TO_RAD);
        }
    }

    private static void addBoneTranslation(@Nullable CoreGeoBone bone, float dxPx, float dyPx, float dzPx) {
        if (bone == null) {
            return;
        }
        if (dxPx != 0.0F) {
            bone.setPosX(bone.getPosX() + dxPx);
        }
        if (dyPx != 0.0F) {
            bone.setPosY(bone.getPosY() + dyPx);
        }
        if (dzPx != 0.0F) {
            bone.setPosZ(bone.getPosZ() + dzPx);
        }
    }

    /**
     * 当外置模型的头部/手臂未嵌套在 torso 下时，按躯干绕骨盆（Y=12px）的俯仰/侧倾估算刚体位移，
     * 防止俯身抓取或坐姿前倾时头臂原地悬空。
     */
    private static void applyUnparentedUpperBodyOffset(
            CoreGeoBone bone,
            float torsoPitchDeg,
            float torsoRollDeg,
            float leverArmPx
    ) {
        if (Math.abs(torsoPitchDeg) < 0.05F && Math.abs(torsoRollDeg) < 0.05F) {
            return;
        }
        float pitchRad = torsoPitchDeg * Mth.DEG_TO_RAD;
        float rollRad = torsoRollDeg * Mth.DEG_TO_RAD;
        float dz = (float) (Math.sin(pitchRad) * leverArmPx);
        float dy = (float) ((Math.cos(pitchRad) * Math.cos(rollRad) - 1.0D) * leverArmPx);
        float dx = (float) (-Math.sin(rollRad) * leverArmPx);
        bone.setPosX(bone.getPosX() + dx);
        bone.setPosY(bone.getPosY() + dy);
        bone.setPosZ(bone.getPosZ() + dz);
    }
}
