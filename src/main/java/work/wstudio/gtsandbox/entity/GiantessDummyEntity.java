package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.item.GiantessSpawnEggItem;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.GiantessRegistrySavedData;
import work.wstudio.gtsandbox.world.GiantessStompFeedback;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * 巨大娘核心躯体实体（超巨体型运动引擎版）：
 * - 动态超大体型适配：scale ∈ [1.5, 500.0]（3 格 ～ 1000 格破云泰坦高），永不远距刷没，等比免摔伤
 * - 宏观粗网格寻路与区块级高速采样引擎（GiantessMacroLocomotion + ColossalTerrainSampler）：浅海视若平地，自动跨高坡/绕绝壁
 * - 真实头骨视锥视觉与落脚点实体避让（GiantessVisionSystem + FootstepSafetyAvoidance）
 * - 全身 12 块真·3D 旋转 OBB 刚体统一引擎（碰撞、站立防抖携带、箭矢/准星受击与 F3+B 唯一真相源）
 * - 双脚分立高抬腿深屈膝步态（BipedalGaitController + 2-Bone Leg IK + 骨盆跟随）
 * - 右臂 2-Bone Arm IK 避障、抓取与温柔放肩状态机
 */
public class GiantessDummyEntity extends PathfinderMob implements GeoEntity {

    public static final float DEFAULT_SCALE = 10.0F;
    public static final float MIN_SCALE = 1.5F;
    public static final float MAX_SCALE = ColossalTerrainSampler.MAX_COLOSSAL_SCALE;

    public static final float DEFAULT_FOOTSTEP_SOUND_SCALE = 1.0F;
    public static final float MIN_FOOTSTEP_SOUND_SCALE = 0.0F;
    public static final float MAX_FOOTSTEP_SOUND_SCALE = 5.0F;

    public static final String MODEL_DUMMY = "dummy";
    public static final String MODEL_ANIME = "anime";
    public static final String DEFAULT_MODEL_PRESET = MODEL_DUMMY;
    public static final String[] MODEL_PRESETS = {MODEL_DUMMY, MODEL_ANIME};

    // 步伐模式：日常默认 AUTO（平缓中远距自动触发 B 类轻快直立跑），A 类压迫感大步跑仅由指令触发！
    public static final int PACE_AUTO = 0;
    public static final int PACE_WALK = 1;
    public static final int PACE_JOG = 2;
    public static final int PACE_STRIDE_RUN = 3;
    public static final int PACE_COUNT = 4;

    public static final int GRAB_IDLE = 0;
    public static final int GRAB_REACHING = 1;
    public static final int GRAB_HOLDING = 2;
    public static final int GRAB_PLACING = 3;
    public static final int GRAB_PLACING_SHOULDER = 4;
    public static final int GRAB_WALK_AND_PLACE = 5;
    public static final int GRAB_WINDUP_THROW = 6;

    /** 投掷摔落伤害全局开关（可通过 Config 或控制终端面板实时切换） */
    public static volatile boolean enableThrowFallDamage = true;

    public static final int POSTURE_STANDING = GiantessPostureController.POSTURE_STANDING;
    public static final int POSTURE_SITTING = GiantessPostureController.POSTURE_SITTING;
    public static final int POSTURE_KNEELING = GiantessPostureController.POSTURE_KNEELING;
    public static final int POSTURE_LYING = GiantessPostureController.POSTURE_LYING;
    public static final int POSTURE_CURL_SLEEP = GiantessPostureController.POSTURE_CURL_SLEEP;
    public static final int POSTURE_COUNT = GiantessPostureController.POSTURE_COUNT;

    public static final int CLIMB_NONE = GiantessClimbController.STAGE_NONE;
    public static final int CLIMB_BRACE = GiantessClimbController.STAGE_ACTIVE_CLIMB;
    public static final int CLIMB_HOIST = GiantessClimbController.STAGE_ACTIVE_CLIMB;
    public static final int CLIMB_RECOVER = GiantessClimbController.STAGE_EXITING_TOP;

    private static final EntityDataAccessor<Float> DATA_SCALE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<String> DATA_MODEL_PRESET =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<CompoundTag> DATA_RIG_PROPORTIONS =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Integer> DATA_PACE_MODE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_POSTURE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_EYES_CLOSED =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> DATA_GRAB_STATE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_GRABBED_ID =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_CLIMB_STATE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Float> DATA_TORSO_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_TORSO_ROLL =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_PELVIS_SHIFT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_BALANCE_ARM_LEVEL =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_HEAD_WATCH_WEIGHT =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_HEAD_WATCH_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_HEAD_WATCH_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    private static final EntityDataAccessor<Float> DATA_LEFT_IK_WEIGHT =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_IK_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_IK_UPPER_ROT_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_IK_UPPER_ROT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_IK_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    private static final EntityDataAccessor<Float> DATA_IK_WEIGHT =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    private static final EntityDataAccessor<Float> DATA_PELVIS_OFFSET_PX =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_UPPER_ROT_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_UPPER_ROT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_UPPER_ROT_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_UPPER_ROT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ARM_SWING =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_BODY_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_HEAD_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_HEAD_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_HAS_GOTO_TARGET =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_GOTO_TARGET_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_GOTO_TARGET_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_GOTO_TARGET_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_GOTO_IS_RUSH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> DATA_DIRECTED_ATTACK_MODE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Float> DATA_DIRECTED_TARGET_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_DIRECTED_TARGET_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_DIRECTED_TARGET_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_DIRECTED_TARGET_ENTITY_ID =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);

    private static final int COMMAND_IDLE_HOLD_TICKS = 400;     // 指令过来后暂缓自主漫步/乱看 20 秒

    private static final RawAnimation IDLE_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.idle");

    private final AnimatableInstanceCache animCache = GeckoLibUtil.createInstanceCache(this);
    private final BipedalGaitController gaitController = new BipedalGaitController();
    private final GiantessMacroLocomotion macroLocomotion = new GiantessMacroLocomotion();
    private final GiantessClimbController climbController = new GiantessClimbController();
    private final GiantessPostureController postureController = new GiantessPostureController();
    private final GiantessDirectedAttackController directedAttackController = new GiantessDirectedAttackController();
    private final GiantessObbRig obbRig = new GiantessObbRig();
    private GiantessRigProportions cachedRigProportions = GiantessRigProportions.STANDARD;
    private GiantessObbCollisionManager.OccupancyInfo lastOccupancy = GiantessObbCollisionManager.OccupancyInfo.EMPTY;
    @Nullable
    private GiantessClientPoseSmoother clientPoseSmoother = null;
    private boolean clientBodyYawInitialized = false;

    // 服务端状态机与导航目标
    private int grabStateTicks = 0;
    private int grabSubPhase = 0;
    private int throwWindupTicks = 0;
    private float lockedGrabBodyYaw = 0.0F;
    private boolean pendingPlaceOnShoulder = false;
    private float grabTorsoPitchDeg = 0.0F;
    private float grabTorsoRollDeg = 0.0F;
    private float grabPelvisSquatPx = 0.0F;
    @Nullable
    private Vec3 grabDestinationWorld = null;
    @Nullable
    private UUID thrownSafeUuid = null;
    private int thrownSafeTicks = 0;
    @Nullable
    private Vec3 thrownTargetLanding = null;    // 预计落点（与真实弹道同源）
    private boolean thrownFallArmed = false;    // 进入落点平面范围且开始下降后置为 true
    private double thrownStartFallY = 0.0D;     // 开始计摔伤时的玩家高度
    private double thrownPrevY = 0.0D;          // 上一 tick 服务端记录的玩家 Y（不依赖失真的 ServerPlayer.deltaMovement）
    @Nullable
    private Vec3 smoothedIkTargetWorld = null;
    private Vec3 rightGrabAnchorWorld = Vec3.ZERO;
    private Vec3 rightPalmHoldAnchorWorld = Vec3.ZERO;
    private float appliedScale = -1.0F;
    private float footstepSoundScale = DEFAULT_FOOTSTEP_SOUND_SCALE;
    private boolean postureSettleImpactPending = false;
    private int bodySweepForceTicks = 0;
    @Nullable
    private UUID ownerUuid = null;
    @Nullable
    private UUID followPlayerUuid = null;
    @Nullable
    private String followPlayerName = null;
    @Nullable
    private Vec3 commandGotoTarget = null;
    // 一次性远程奔袭指令（A 类压迫感大步跑，抵达目标或停止后自动回归日常步伐）
    private boolean oneShotRushActive = false;
    // 指令过来后的静候倒计时（20 秒内暂缓随机漫步与随机张望）
    private int commandIdleHoldTicks = 0;
    // 日常漫步偶发轻快小跑标记（仅在 PACE_AUTO 下触发 B 类直立跑）
    private boolean wanderJogging = false;

    // 攀岩式四肢交替攀登冷却
    private int climbCooldownTicks = 0;

    // 真实头骨视锥视觉系统（梯台扇面视野 + LOS 遮挡 + 短期记忆 + 好奇主动 LookAt）
    private final GiantessVisionSystem visionSystem = new GiantessVisionSystem();

    public GiantessVisionSystem getVisionSystem() {
        return this.visionSystem;
    }

    // 统一二阶弹簧阻尼关节惯性执行器（消除任何滞空/落地/攀爬/避障/转身时的瞬移飞舞！）
    private static final class JointInertia {
        float value = 0.0F;
        float velocity = 0.0F;

        float step(float target, float stiffness, float damping, float maxDegPerTick) {
            float force = (target - this.value) * stiffness;
            this.velocity = (this.velocity + force) * damping;
            this.velocity = Mth.clamp(this.velocity, -maxDegPerTick, maxDegPerTick);
            this.value += this.velocity;
            return this.value;
        }

        /**
         * 适用于 [-180, 180] 循环朝向角（身体转身 / 头部转头）的惯性平滑推进。
         */
        float stepAngle(float targetDeg, float stiffness, float damping, float maxDegPerTick) {
            float delta = Mth.wrapDegrees(targetDeg - this.value);
            float force = delta * stiffness;
            this.velocity = (this.velocity + force) * damping;
            this.velocity = Mth.clamp(this.velocity, -maxDegPerTick, maxDegPerTick);
            this.value = Mth.wrapDegrees(this.value + this.velocity);
            return this.value;
        }

        void snap(float angle) {
            this.value = angle;
            this.velocity = 0.0F;
        }
    }

    // 身体与头部重型转身惯性状态
    private final JointInertia jBodyYaw = new JointInertia();
    private final JointInertia jHeadYaw = new JointInertia();
    private final JointInertia jHeadPitch = new JointInertia();
    private boolean rotInertiaInitialized = false;
    private boolean hasDesiredMoveYaw = false;
    private float desiredMoveBodyYaw = 0.0F;

    private final JointInertia jTorsoPitch = new JointInertia();
    private final JointInertia jTorsoRoll = new JointInertia();
    private final JointInertia jLeftLegUpX = new JointInertia();
    private final JointInertia jLeftLegUpY = new JointInertia();
    private final JointInertia jLeftLegUpZ = new JointInertia();
    private final JointInertia jLeftLegLowX = new JointInertia();
    private final JointInertia jRightLegUpX = new JointInertia();
    private final JointInertia jRightLegUpY = new JointInertia();
    private final JointInertia jRightLegUpZ = new JointInertia();
    private final JointInertia jRightLegLowX = new JointInertia();
    private final JointInertia jLeftArmUpX = new JointInertia();
    private final JointInertia jLeftArmUpY = new JointInertia();
    private final JointInertia jLeftArmUpZ = new JointInertia();
    private final JointInertia jLeftArmLowX = new JointInertia();
    private final JointInertia jRightArmUpX = new JointInertia();
    private final JointInertia jRightArmUpY = new JointInertia();
    private final JointInertia jRightArmUpZ = new JointInertia();
    private final JointInertia jRightArmLowX = new JointInertia();

    // 每 tick 汇聚后的期望姿态目标（由攀爬 / 步态 / 抓取 / 手臂防穿模共同写入，最后统一过关节惯性）
    private float desiredTorsoPitch = 0.0F;
    private float desiredTorsoRoll = 0.0F;
    private float desiredLeftArmIkWeight = 0.0F;
    private float desiredLeftArmIkX = 0.0F;
    private float desiredLeftArmIkY = 0.0F;
    private float desiredLeftArmIkLowX = 8.0F;
    private float desiredRightArmIkWeight = 0.0F;
    private float desiredRightArmIkX = 0.0F;
    private float desiredRightArmIkY = 0.0F;
    private float desiredRightArmIkLowX = 8.0F;
    private float desiredLeftArmWalkX = 0.0F;
    private float desiredLeftArmWalkZ = -3.0F;
    private float desiredLeftArmWalkLowX = 8.0F;
    private float desiredRightArmWalkX = 0.0F;
    private float desiredRightArmWalkZ = 3.0F;
    private float desiredRightArmWalkLowX = 8.0F;
    private float desiredLeftLegUpX = 0.0F;
    private float desiredLeftLegUpY = 0.0F;
    private float desiredLeftLegUpZ = 0.0F;
    private float desiredLeftLegLowX = 0.0F;
    private float desiredRightLegUpX = 0.0F;
    private float desiredRightLegUpY = 0.0F;
    private float desiredRightLegUpZ = 0.0F;
    private float desiredRightLegLowX = 0.0F;
    private float gaitAllowedBodyYaw = 0.0F;
    private boolean hasGaitAllowedBodyYaw = false;

    public GiantessDummyEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        // 确保永不自然刷没
        this.setPersistenceRequired();
        this.applyScaleParams(DEFAULT_SCALE);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_SCALE, DEFAULT_SCALE);
        this.entityData.define(DATA_MODEL_PRESET, DEFAULT_MODEL_PRESET);
        this.entityData.define(DATA_RIG_PROPORTIONS, new CompoundTag());
        this.entityData.define(DATA_PACE_MODE, PACE_AUTO);
        this.entityData.define(DATA_POSTURE, POSTURE_STANDING);
        this.entityData.define(DATA_EYES_CLOSED, false);
        this.entityData.define(DATA_GRAB_STATE, GRAB_IDLE);
        this.entityData.define(DATA_GRABBED_ID, -1);
        this.entityData.define(DATA_CLIMB_STATE, CLIMB_NONE);
        this.entityData.define(DATA_TORSO_PITCH, 0.0F);
        this.entityData.define(DATA_TORSO_ROLL, 0.0F);
        this.entityData.define(DATA_PELVIS_SHIFT_X, 0.0F);
        this.entityData.define(DATA_BALANCE_ARM_LEVEL, 0.0F);
        this.entityData.define(DATA_HEAD_WATCH_WEIGHT, 0.0F);
        this.entityData.define(DATA_HEAD_WATCH_PITCH, 0.0F);
        this.entityData.define(DATA_HEAD_WATCH_YAW, 0.0F);
        this.entityData.define(DATA_LEFT_IK_WEIGHT, 0.0F);
        this.entityData.define(DATA_LEFT_IK_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_LEFT_IK_UPPER_ROT_Y, 0.0F);
        this.entityData.define(DATA_LEFT_IK_UPPER_ROT_Z, -3.0F);
        this.entityData.define(DATA_LEFT_IK_LOWER_ROT_X, 8.0F);
        this.entityData.define(DATA_IK_WEIGHT, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_Y, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_Z, 3.0F);
        this.entityData.define(DATA_IK_LOWER_ROT_X, 8.0F);
        this.entityData.define(DATA_PELVIS_OFFSET_PX, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_UPPER_ROT_Y, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_UPPER_ROT_Z, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_LOWER_ROT_X, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_UPPER_ROT_Y, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_UPPER_ROT_Z, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_LOWER_ROT_X, 0.0F);
        this.entityData.define(DATA_ARM_SWING, 0.0F);
        this.entityData.define(DATA_BODY_YAW, Float.NaN);
        this.entityData.define(DATA_HEAD_YAW, Float.NaN);
        this.entityData.define(DATA_HEAD_PITCH, Float.NaN);
        this.entityData.define(DATA_HAS_GOTO_TARGET, false);
        this.entityData.define(DATA_GOTO_TARGET_X, 0.0F);
        this.entityData.define(DATA_GOTO_TARGET_Y, 0.0F);
        this.entityData.define(DATA_GOTO_TARGET_Z, 0.0F);
        this.entityData.define(DATA_GOTO_IS_RUSH, false);
        this.entityData.define(DATA_DIRECTED_ATTACK_MODE, GiantessDirectedAttackController.MODE_NONE);
        this.entityData.define(DATA_DIRECTED_TARGET_X, 0.0F);
        this.entityData.define(DATA_DIRECTED_TARGET_Y, 0.0F);
        this.entityData.define(DATA_DIRECTED_TARGET_Z, 0.0F);
        this.entityData.define(DATA_DIRECTED_TARGET_ENTITY_ID, -1);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_SCALE.equals(key)) {
            this.applyScaleParams(this.getGiantessScale());
        } else if (DATA_POSTURE.equals(key)) {
            this.refreshDimensions();
        } else if (DATA_MODEL_PRESET.equals(key) && this.level().isClientSide) {
            AnimatableManager<?> manager = this.animCache.getManagerForId(this.getId());
            if (manager != null) {
                manager.getAnimationControllers().values().forEach(AnimationController::forceAnimationReset);
            }
        } else if (DATA_RIG_PROPORTIONS.equals(key)) {
            this.cachedRigProportions = GiantessRigProportions.fromNbt(this.entityData.get(DATA_RIG_PROPORTIONS));
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putFloat("GiantessScale", this.getGiantessScale());
        tag.putFloat("FootstepSoundScale", this.footstepSoundScale);
        tag.putString("ModelPreset", this.getModelPreset());
        tag.put("RigProportions", this.cachedRigProportions.toNbt());
        tag.putInt("PaceMode", this.getPaceMode());
        tag.putInt("Posture", this.getPosture());
        if (this.ownerUuid != null) {
            tag.putUUID("OwnerUUID", this.ownerUuid);
        }
        if (this.followPlayerUuid != null) {
            tag.putUUID("FollowPlayerUUID", this.followPlayerUuid);
        }
        if (this.followPlayerName != null && !this.followPlayerName.isBlank()) {
            tag.putString("FollowPlayerName", this.followPlayerName);
        }
        if (this.commandGotoTarget != null) {
            tag.putDouble("CommandGotoX", this.commandGotoTarget.x);
            tag.putDouble("CommandGotoY", this.commandGotoTarget.y);
            tag.putDouble("CommandGotoZ", this.commandGotoTarget.z);
            tag.putBoolean("CommandGotoIsRush", this.oneShotRushActive);
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("GiantessScale")) {
            this.setGiantessScale(tag.getFloat("GiantessScale"));
        }
        if (tag.contains("FootstepSoundScale")) {
            this.setFootstepSoundScale(tag.getFloat("FootstepSoundScale"));
        }
        if (tag.contains("ModelPreset")) {
            this.setModelPreset(tag.getString("ModelPreset"));
        }
        if (tag.contains("RigProportions", 10)) {
            this.setRigProportions(GiantessRigProportions.fromNbt(tag.getCompound("RigProportions")));
        }
        if (tag.contains("PaceMode")) {
            this.setPaceMode(tag.getInt("PaceMode"));
        }
        if (tag.contains("Posture")) {
            this.setPosture(tag.getInt("Posture"));
        }
        if (tag.hasUUID("OwnerUUID")) {
            this.ownerUuid = tag.getUUID("OwnerUUID");
        } else {
            this.ownerUuid = null;
        }
        if (tag.hasUUID("FollowPlayerUUID")) {
            this.followPlayerUuid = tag.getUUID("FollowPlayerUUID");
        } else {
            this.followPlayerUuid = null;
        }
        if (tag.contains("FollowPlayerName", Tag.TAG_STRING)) {
            String savedName = tag.getString("FollowPlayerName");
            this.followPlayerName = savedName.isBlank() ? null : savedName;
        } else {
            this.followPlayerName = null;
        }
        if (tag.contains("CommandGotoX") && tag.contains("CommandGotoY") && tag.contains("CommandGotoZ")) {
            this.commandGotoTarget = new Vec3(
                    tag.getDouble("CommandGotoX"),
                    tag.getDouble("CommandGotoY"),
                    tag.getDouble("CommandGotoZ")
            );
            this.oneShotRushActive = tag.getBoolean("CommandGotoIsRush");
            this.syncGotoTargetData(this.commandGotoTarget, this.oneShotRushActive);
        } else {
            this.clearCommandGotoTarget();
        }
    }

    @Override
    @Nullable
    public SpawnGroupData finalizeSpawn(
            ServerLevelAccessor level,
            DifficultyInstance difficulty,
            MobSpawnType reason,
            @Nullable SpawnGroupData spawnData,
            @Nullable CompoundTag dataTag
    ) {
        UUID pendingOwner = GiantessSpawnEggItem.consumePendingOwner();
        if (pendingOwner != null && this.ownerUuid == null) {
            this.ownerUuid = pendingOwner;
        }
        return super.finalizeSpawn(level, difficulty, reason, spawnData, dataTag);
    }

    @Nullable
    public UUID getOwnerUuid() {
        return this.ownerUuid;
    }

    public void setOwnerUuid(@Nullable UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    public boolean hasOwner() {
        return this.ownerUuid != null;
    }

    public boolean isOwner(@Nullable Entity entity) {
        return this.ownerUuid != null && entity != null && this.ownerUuid.equals(entity.getUUID());
    }

    public void assignOwnerIfAbsent(@Nullable Player player) {
        if (this.ownerUuid == null && player != null) {
            this.ownerUuid = player.getUUID();
        }
    }

    /**
     * 彻底禁止 128 格远距自然刷没（PathfinderMob 默认为 true，会导致超巨型实体在远处直接被删）。
     */
    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }

    @Override
    public boolean requiresCustomPersistence() {
        return true;
    }

    /**
     * 按体型等比放大安全免摔伤高度（10x 安全 15 格，50x 安全 75 格，告别迈个台阶就掉血）。
     */
    @Override
    protected int calculateFallDamage(float fallDistance, float damageMultiplier) {
        float safeFallHeight = Math.max(3.0F, this.getGiantessScale() * 1.5F);
        if (fallDistance <= safeFallHeight) {
            return 0;
        }
        float effectiveFall = (fallDistance - safeFallHeight) / Math.max(1.0F, this.getGiantessScale() * 0.25F);
        return super.calculateFallDamage(effectiveFall + 3.0F, damageMultiplier);
    }

    /**
     * 陆地与浅海统一交由 GiantessMacroLocomotion.moveGiantOverTerrain 执行：
     * - 自动忽略树干/树叶等自然植被（不卡树、不破坏方块）；
     * - 仅在深海淹过腰部（scale * 0.85）时启用原版深水浮游逻辑；
     * - 彻底消除小坡单帧弹跳与刚性碰撞箱卡滞。
     */
    @Override
    public void travel(Vec3 travelVector) {
        // 正在攀岩时由攀爬控制器精确接管位置
        if (this.getClimbState() != CLIMB_NONE) {
            this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
            this.calculateEntityAnimation(false);
            return;
        }
        // 处于坐下/单膝/趴下/猫睡等静态生活姿态时，保持水平静止；若悬在半空则自然受重力落回地面绝不浮空！
        if (this.getPosture() != POSTURE_STANDING) {
            if (!this.level().isClientSide) {
                float scale = this.getGiantessScale();
                double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                        this.level(), this.getX(), this.getZ(), this.getY(), scale);
                double curY = this.getY();
                if (curY > groundY + 0.08D) {
                    double vy = Math.max(this.getDeltaMovement().y - 0.08D, -Math.max(0.45D, scale * 0.04D));
                    double nextY = Math.max(groundY, curY + vy);
                    double dropStep = curY - nextY;
                    if (dropStep > 0.0D) {
                        this.fallDistance += (float) dropStep;
                    }
                    this.setPos(this.getX(), nextY, this.getZ());
                    boolean landed = nextY <= groundY + 0.02D;
                    this.setOnGround(landed);
                    this.setDeltaMovement(0.0D, landed ? 0.0D : vy, 0.0D);
                    if (landed && this.fallDistance > 3.0F) {
                        float landingFall = this.fallDistance;
                        this.causeFallDamage(landingFall, 1.0F, this.level().damageSources().fall());
                        this.onHeavyGroundLanding(landingFall);
                        this.fallDistance = 0.0F;
                    }
                } else {
                    if (curY < groundY - 0.02D && groundY - curY <= Math.max(1.5D, scale * 0.12D)) {
                        this.setPos(this.getX(), groundY, this.getZ());
                    }
                    this.setOnGround(true);
                    this.setDeltaMovement(0.0D, 0.0D, 0.0D);
                    this.fallDistance = 0.0F;
                }
            } else {
                this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
            }
            this.calculateEntityAnimation(false);
            return;
        }
        float scale = this.getGiantessScale();
        boolean deepWater = this.isInWater() && this.getFluidHeight(FluidTags.WATER) >= scale * 0.85D;

        if (!deepWater) {
            if (!this.level().isClientSide) {
                this.macroLocomotion.moveGiantOverTerrain(this);
            }
            return;
        }
        super.travel(travelVector);
    }

    public void setFootstepSoundScale(float multiplier) {
        this.footstepSoundScale = Mth.clamp(multiplier, MIN_FOOTSTEP_SOUND_SCALE, MAX_FOOTSTEP_SOUND_SCALE);
    }

    public float getFootstepSoundScale() {
        return this.footstepSoundScale;
    }

    /**
     * 返回当前体型与音量倍率下的脚步声有效传播半径（单位：格，兼容 500x 破云泰坦级次线性远距衰减）。
     */
    public float getFootstepHearingRadiusBlocks() {
        if (this.footstepSoundScale <= 0.001F) {
            return 0.0F;
        }
        return ColossalTerrainSampler.getFootstepAudibleRange(this.getGiantessScale()) * this.footstepSoundScale;
    }

    public void setGiantessScale(float scale) {
        float clamped = Mth.clamp(scale, MIN_SCALE, MAX_SCALE);
        this.entityData.set(DATA_SCALE, clamped);
        this.applyScaleParams(clamped);
    }

    public float getGiantessScale() {
        return this.entityData.get(DATA_SCALE);
    }

    public static String normalizeModelPreset(@Nullable String preset) {
        return GiantessModelCatalog.normalizeModelId(preset);
    }

    public static String getModelPresetDisplayName(@Nullable String preset) {
        return GiantessModelCatalog.getDisplayName(preset);
    }

    public static String getModelPresetByIndex(int index) {
        return GiantessModelCatalog.getModelIdByIndex(index);
    }

    public String getModelPreset() {
        return normalizeModelPreset(this.entityData.get(DATA_MODEL_PRESET));
    }

    public void setModelPreset(@Nullable String preset) {
        String normalized = normalizeModelPreset(preset);
        this.entityData.set(DATA_MODEL_PRESET, normalized);
        if (GiantessModelCatalog.isBuiltin(normalized)) {
            this.setRigProportions(GiantessRigProportions.STANDARD);
        }
    }

    public GiantessRigProportions getRigProportions() {
        return this.cachedRigProportions;
    }

    public void setRigProportions(@Nullable GiantessRigProportions proportions) {
        GiantessRigProportions safe = proportions != null ? proportions.clamped() : GiantessRigProportions.STANDARD;
        this.cachedRigProportions = safe;
        this.entityData.set(DATA_RIG_PROPORTIONS, safe.toNbt());
    }

    public int getPaceMode() {
        return Mth.clamp(this.entityData.get(DATA_PACE_MODE), PACE_AUTO, PACE_STRIDE_RUN);
    }

    public void setPaceMode(int mode) {
        int clamped = Mth.clamp(mode, PACE_AUTO, PACE_STRIDE_RUN);
        this.entityData.set(DATA_PACE_MODE, clamped);
        if (clamped != PACE_STRIDE_RUN) {
            this.oneShotRushActive = false;
        }
    }

    /**
     * 返回当前移动指令下实际请求执行的步伐模式：
     * 若正处于一次性远程奔袭任务（/gtsandbox rush 或面板「奔袭准星」），临时生效 A 类压迫感大步跑。
     */
    public int getActiveCommandPaceMode() {
        return this.oneShotRushActive ? PACE_STRIDE_RUN : this.getPaceMode();
    }

    public boolean isOneShotRushActive() {
        return this.oneShotRushActive;
    }

    public boolean isWanderJogging() {
        return this.wanderJogging;
    }

    public static String getPaceModeDisplayName(int mode) {
        return switch (Mth.clamp(mode, PACE_AUTO, PACE_STRIDE_RUN)) {
            case PACE_WALK -> "步行";
            case PACE_JOG -> "日常跑(B)";
            case PACE_STRIDE_RUN -> "压迫大步(A)";
            default -> "自动(B)";
        };
    }

    public int getPosture() {
        return Mth.clamp(this.entityData.get(DATA_POSTURE), POSTURE_STANDING, POSTURE_CURL_SLEEP);
    }

    public void setPosture(int posture) {
        int clamped = Mth.clamp(posture, POSTURE_STANDING, POSTURE_CURL_SLEEP);
        int prev = this.getPosture();
        this.entityData.set(DATA_POSTURE, clamped);
        if (clamped != prev) {
            this.refreshDimensions();
        }
        if (clamped != POSTURE_STANDING) {
            this.stopCurrentPathAndActions();
            if (this.climbController.isClimbing()) {
                this.finishMantleClimb();
            }
            if (clamped != prev && !this.level().isClientSide) {
                this.postureSettleImpactPending = true;
                this.bodySweepForceTicks = 18;
            }
        } else if (prev != POSTURE_STANDING && !this.level().isClientSide) {
            this.entityData.set(DATA_EYES_CLOSED, false);
            this.postureController.reset();
            this.gaitController.resetToGround(this);
            this.postureSettleImpactPending = false;
            this.bodySweepForceTicks = 14;
        }
    }

    public boolean areEyesClosed() {
        return this.entityData.get(DATA_EYES_CLOSED);
    }

    public GiantessObbRig getObbRig() {
        return this.obbRig;
    }

    public boolean hasPlayerOnHead() {
        return this.lastOccupancy.playerOnHead();
    }

    public boolean hasPlayerOnShoulder() {
        return this.lastOccupancy.playerOnShoulder();
    }

    /**
     * 判断当前是否应抑制主动转头盯人：
     * 玩家站在头顶/肩上、正在攀爬她的身体，或已经贴近她脸部/头顶上方时，稳住头部避免近距剧烈甩头夹人进头部。
     */
    public boolean isHeadLookSuppressed() {
        if (this.hasPlayerOnHead() || this.hasPlayerOnShoulder()) {
            return true;
        }
        if (!this.obbRig.isInitialized()) {
            return false;
        }
        float scale = this.getGiantessScale();
        AABB checkArea = this.obbRig.getTotalBroadPhase().inflate(Math.max(1.8D, scale * 0.22D));
        List<Player> players = this.level().getEntitiesOfClass(Player.class, checkArea,
                p -> p.isAlive() && !p.isSpectator());
        if (players.isEmpty()) {
            return false;
        }
        OrientedBox headBox = this.findHeadObb();
        double headSafeRadSq = Math.pow(Math.max(1.8D, scale * 0.34D), 2.0D);
        for (Player p : players) {
            if (BodyClimbStateRegistry.isClimbing(p)) {
                return true;
            }
            if (headBox != null) {
                double dx = p.getX() - headBox.center.x;
                double dz = p.getZ() - headBox.center.z;
                if (dx * dx + dz * dz <= headSafeRadSq && p.getY() >= headBox.broadPhase.minY - 1.2D) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable
    private OrientedBox findHeadObb() {
        for (OrientedBox b : this.obbRig.getCurrentBoxes()) {
            if (b.region == OrientedBox.BodyRegion.HEAD) {
                return b;
            }
        }
        return null;
    }

    public static String getPostureDisplayName(int posture) {
        return GiantessPostureController.getDisplayName(posture);
    }

    private void applyScaleParams(float scale) {
        if (Math.abs(scale - this.appliedScale) < 1.0E-3F) {
            return;
        }
        this.appliedScale = scale;

        // 将原版 1 帧瞬移式 maxUpStep 限制在 1.0F，彻底杜绝“唰地弹起又落下”；
        // 大高差跨坡完全交由 GiantessMacroLocomotion 做零超调沉重阻尼抬升！
        this.setMaxUpStep(1.0F);

        this.refreshDimensions();

        if (!this.level().isClientSide) {
            AttributeInstance followAttr = this.getAttribute(Attributes.FOLLOW_RANGE);
            if (followAttr != null) {
                followAttr.setBaseValue(Math.min(4096.0D, Math.max(128.0D, scale * 8.0D)));
            }
        }
    }

    private float getPostureHeightMultiplier() {
        return switch (this.getPosture()) {
            case POSTURE_SITTING -> 1.32F;
            case POSTURE_KNEELING -> 1.42F;
            case POSTURE_LYING -> 0.58F;
            case POSTURE_CURL_SLEEP -> 0.68F;
            default -> 2.00F;
        };
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        float scale = this.getGiantessScale();
        // 内部主实体索引尺寸随生活姿态自适应并安全限幅（避免 100x~500x 下原版每 tick 流体/方块遍历扫数万格拖垮 TPS），
        // 所有精确物理碰撞、站立携带、箭矢/交互受击、眼高与视锥渲染已由 3D 旋转 OBB 与专门覆写方法接管！
        float width = Mth.clamp(scale * 0.24F, 0.8F, 4.0F);
        float height = Mth.clamp(scale * this.getPostureHeightMultiplier(), 0.8F, 32.0F);
        return EntityDimensions.scalable(width, height);
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 500.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.30D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 256.0D);
    }

    // ==================== 步态与 IK 同步访问器 ====================

    public int getGrabState() {
        return this.entityData.get(DATA_GRAB_STATE);
    }

    public int getClimbState() {
        return this.entityData.get(DATA_CLIMB_STATE);
    }

    public float getTorsoPitchDeg() {
        return this.entityData.get(DATA_TORSO_PITCH);
    }

    public float getTorsoRollDeg() {
        return this.entityData.get(DATA_TORSO_ROLL);
    }

    public float getPelvisShiftXPx() {
        return this.entityData.get(DATA_PELVIS_SHIFT_X);
    }

    public float getBalanceArmLevel() {
        return this.entityData.get(DATA_BALANCE_ARM_LEVEL);
    }

    public float getHeadWatchWeight() {
        return this.entityData.get(DATA_HEAD_WATCH_WEIGHT);
    }

    public float getHeadWatchPitchDeg() {
        return this.entityData.get(DATA_HEAD_WATCH_PITCH);
    }

    public float getHeadWatchYawDeg() {
        return this.entityData.get(DATA_HEAD_WATCH_YAW);
    }

    public float getLeftArmIkWeight() {
        return this.entityData.get(DATA_LEFT_IK_WEIGHT);
    }

    public float getLeftArmIkUpperRotX() {
        return this.entityData.get(DATA_LEFT_IK_UPPER_ROT_X);
    }

    public float getLeftArmIkUpperRotY() {
        return this.entityData.get(DATA_LEFT_IK_UPPER_ROT_Y);
    }

    public float getLeftArmUpperRotZ() {
        return this.entityData.get(DATA_LEFT_IK_UPPER_ROT_Z);
    }

    public float getLeftArmIkLowerRotX() {
        return this.entityData.get(DATA_LEFT_IK_LOWER_ROT_X);
    }

    public float getRightArmIkWeight() {
        return this.entityData.get(DATA_IK_WEIGHT);
    }

    public float getRightArmIkUpperRotX() {
        return this.entityData.get(DATA_IK_UPPER_ROT_X);
    }

    public float getRightArmIkUpperRotY() {
        return this.entityData.get(DATA_IK_UPPER_ROT_Y);
    }

    public float getRightArmUpperRotZ() {
        return this.entityData.get(DATA_IK_UPPER_ROT_Z);
    }

    public float getRightArmIkLowerRotX() {
        return this.entityData.get(DATA_IK_LOWER_ROT_X);
    }

    public float getPelvisOffsetPx() {
        return this.entityData.get(DATA_PELVIS_OFFSET_PX);
    }

    public float getLeftLegUpperRotX() {
        return this.entityData.get(DATA_LEFT_LEG_UPPER_ROT_X);
    }

    public float getLeftLegUpperRotY() {
        return this.entityData.get(DATA_LEFT_LEG_UPPER_ROT_Y);
    }

    public float getLeftLegUpperRotZ() {
        return this.entityData.get(DATA_LEFT_LEG_UPPER_ROT_Z);
    }

    public float getLeftLegLowerRotX() {
        return this.entityData.get(DATA_LEFT_LEG_LOWER_ROT_X);
    }

    public float getRightLegUpperRotX() {
        return this.entityData.get(DATA_RIGHT_LEG_UPPER_ROT_X);
    }

    public float getRightLegUpperRotY() {
        return this.entityData.get(DATA_RIGHT_LEG_UPPER_ROT_Y);
    }

    public float getRightLegUpperRotZ() {
        return this.entityData.get(DATA_RIGHT_LEG_UPPER_ROT_Z);
    }

    public float getRightLegLowerRotX() {
        return this.entityData.get(DATA_RIGHT_LEG_LOWER_ROT_X);
    }

    public float getArmSwingFactor() {
        return this.entityData.get(DATA_ARM_SWING);
    }

    public float getSyncedBodyYawDeg() {
        return this.entityData.get(DATA_BODY_YAW);
    }

    public float getSyncedHeadYawDeg() {
        return this.entityData.get(DATA_HEAD_YAW);
    }

    public float getSyncedHeadPitchDeg() {
        return this.entityData.get(DATA_HEAD_PITCH);
    }

    public GiantessClientPoseSmoother getClientPoseSmoother() {
        if (this.clientPoseSmoother == null) {
            this.clientPoseSmoother = new GiantessClientPoseSmoother();
        }
        return this.clientPoseSmoother;
    }

    @Nullable
    public Entity getGrabbedEntity() {
        int id = this.entityData.get(DATA_GRABBED_ID);
        return id >= 0 ? this.level().getEntity(id) : null;
    }

    public GiantessMacroLocomotion getMacroLocomotion() {
        return this.macroLocomotion;
    }

    // ==================== 导航、跟随与抓取控制 API ====================

    private void clearFollowTarget() {
        this.followPlayerUuid = null;
        this.followPlayerName = null;
    }

    public boolean toggleFollowPlayer(Player player) {
        this.assignOwnerIfAbsent(player);
        this.clearCommandGotoTarget();
        this.cancelDirectedAttack();
        boolean alreadyFollowingThisPlayer = this.isFollowingPlayer()
                && ((this.followPlayerUuid != null && this.followPlayerUuid.equals(player.getUUID()))
                        || (this.followPlayerName != null
                                && this.followPlayerName.equalsIgnoreCase(player.getGameProfile().getName()))
                        || this.getFollowPlayer() == player);
        if (alreadyFollowingThisPlayer) {
            this.clearFollowTarget();
            GiantessRegistrySavedData.recordIfServer(this);
            return false;
        }
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        this.followPlayerUuid = player.getUUID();
        this.followPlayerName = player.getGameProfile().getName();
        GiantessRegistrySavedData.recordIfServer(this);
        return true;
    }

    public void setCommandGotoTarget(Vec3 target) {
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        this.cancelDirectedAttack();
        this.oneShotRushActive = false;
        this.wanderJogging = false;
        this.commandIdleHoldTicks = COMMAND_IDLE_HOLD_TICKS;
        this.commandGotoTarget = target;
        this.syncGotoTargetData(target, false);
        this.macroLocomotion.clearMacroPath();
        GiantessRegistrySavedData.recordIfServer(this);
    }

    /**
     * 远程迁徙/奔袭指令（A 类压迫感大步跑）：全力大步奔向目标点，抵达后自动恢复日常步伐模式。
     */
    public void setCommandRushTarget(Vec3 target) {
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        this.cancelDirectedAttack();
        this.oneShotRushActive = true;
        this.wanderJogging = false;
        this.commandIdleHoldTicks = COMMAND_IDLE_HOLD_TICKS;
        this.commandGotoTarget = target;
        this.syncGotoTargetData(target, true);
        this.macroLocomotion.clearMacroPath();
        GiantessRegistrySavedData.recordIfServer(this);
    }

    /**
     * 下达「指哪踩哪 / 连续踩扁 / 俯身掌拍」定点破坏指令（支持方块坐标与生物追踪）。
     */
    public void startDirectedAttack(int attackMode, Vec3 targetPos, @Nullable Entity targetEntity) {
        if (this.level().isClientSide || targetPos == null) {
            return;
        }
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        if (this.climbController.isClimbing()) {
            this.finishMantleClimb();
        }
        if (this.getGrabState() != GRAB_IDLE) {
            this.releaseImmediately(false);
        }
        this.clearCommandGotoTarget();
        this.wanderJogging = false;
        this.commandIdleHoldTicks = COMMAND_IDLE_HOLD_TICKS;
        this.macroLocomotion.clearMacroPath();
        this.directedAttackController.start(attackMode, targetPos, targetEntity);
        this.syncDirectedAttackData();
        GiantessRegistrySavedData.recordIfServer(this);
    }

    public void cancelDirectedAttack() {
        if (this.directedAttackController.isActive()) {
            this.directedAttackController.cancel();
        }
        if (!this.level().isClientSide) {
            this.syncDirectedAttackData();
        }
    }

    private void syncDirectedAttackData() {
        if (!this.directedAttackController.isActive()) {
            this.entityData.set(DATA_DIRECTED_ATTACK_MODE, GiantessDirectedAttackController.MODE_NONE);
            this.entityData.set(DATA_DIRECTED_TARGET_ENTITY_ID, -1);
            return;
        }
        Vec3 pos = this.directedAttackController.getActiveTargetPos();
        this.entityData.set(DATA_DIRECTED_ATTACK_MODE, this.directedAttackController.getMode());
        this.entityData.set(DATA_DIRECTED_TARGET_X, (float) pos.x);
        this.entityData.set(DATA_DIRECTED_TARGET_Y, (float) pos.y);
        this.entityData.set(DATA_DIRECTED_TARGET_Z, (float) pos.z);
        this.entityData.set(DATA_DIRECTED_TARGET_ENTITY_ID, this.directedAttackController.getTargetEntityId());
    }

    public int getDirectedAttackMode() {
        return this.entityData.get(DATA_DIRECTED_ATTACK_MODE);
    }

    public boolean isDirectedAttackActive() {
        return this.getDirectedAttackMode() != GiantessDirectedAttackController.MODE_NONE;
    }

    @Nullable
    public Vec3 getSyncedDirectedTarget() {
        if (!this.isDirectedAttackActive()) {
            return null;
        }
        return new Vec3(
                this.entityData.get(DATA_DIRECTED_TARGET_X),
                this.entityData.get(DATA_DIRECTED_TARGET_Y),
                this.entityData.get(DATA_DIRECTED_TARGET_Z)
        );
    }

    public int getSyncedDirectedTargetEntityId() {
        return this.entityData.get(DATA_DIRECTED_TARGET_ENTITY_ID);
    }

    public boolean isDirectedAttackTarget(@Nullable Entity entity) {
        if (entity == null || !this.directedAttackController.isActive()) {
            return false;
        }
        UUID tracked = this.directedAttackController.getTargetEntityUuid();
        return tracked != null && tracked.equals(entity.getUUID());
    }

    private void syncGotoTargetData(@Nullable Vec3 target, boolean isRush) {
        if (target == null) {
            this.entityData.set(DATA_HAS_GOTO_TARGET, false);
            this.entityData.set(DATA_GOTO_IS_RUSH, false);
        } else {
            this.entityData.set(DATA_GOTO_TARGET_X, (float) target.x);
            this.entityData.set(DATA_GOTO_TARGET_Y, (float) target.y);
            this.entityData.set(DATA_GOTO_TARGET_Z, (float) target.z);
            this.entityData.set(DATA_GOTO_IS_RUSH, isRush);
            this.entityData.set(DATA_HAS_GOTO_TARGET, true);
        }
    }

    private void clearCommandGotoTarget() {
        this.commandGotoTarget = null;
        this.oneShotRushActive = false;
        this.syncGotoTargetData(null, false);
    }

    @Nullable
    public Vec3 getSyncedGotoTarget() {
        if (!this.entityData.get(DATA_HAS_GOTO_TARGET)) {
            return null;
        }
        return new Vec3(
                this.entityData.get(DATA_GOTO_TARGET_X),
                this.entityData.get(DATA_GOTO_TARGET_Y),
                this.entityData.get(DATA_GOTO_TARGET_Z)
        );
    }

    public boolean isSyncedGotoRush() {
        return this.entityData.get(DATA_GOTO_IS_RUSH);
    }

    public void setDesiredMoveBodyYaw(float yaw) {
        this.desiredMoveBodyYaw = yaw;
        this.hasDesiredMoveYaw = true;
    }

    public boolean isHoldingForPivotStep() {
        return this.gaitController.isHoldingForPivotStep();
    }

    public void stopMovement() {
        this.clearFollowTarget();
        this.stopCurrentPathAndActions();
        GiantessRegistrySavedData.recordIfServer(this);
    }

    private void stopCurrentPathAndActions() {
        this.clearCommandGotoTarget();
        this.cancelDirectedAttack();
        this.wanderJogging = false;
        this.hasDesiredMoveYaw = false;
        this.macroLocomotion.clearMacroPath();
        this.macroLocomotion.decayMomentumWhenIdle();
        // 若正在攀爬：先停止推进意图；脚下靠近地面（非悬空峭壁）时直接平稳退出回到站立
        this.climbController.stopActiveClimbIntent();
        if (this.climbController.isClimbing()) {
            double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                    this.level(), this.getX(), this.getZ(), this.getY(), this.getGiantessScale());
            double safeClearance = Math.max(2.0D, this.getGiantessScale() * 0.25D);
            if (this.onGround() || (this.getY() - groundY) <= safeClearance) {
                this.finishMantleClimb();
            }
        }
        this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
    }

    public boolean isFollowingPlayer() {
        return this.followPlayerUuid != null
                || (this.followPlayerName != null && !this.followPlayerName.isBlank());
    }

    public boolean hasGotoTarget() {
        return this.commandGotoTarget != null;
    }

    /**
     * 安全传送至指定世界坐标（自动贴地、清空攀爬状态并重置双脚落点，保留既有跟随状态）。
     */
    public void teleportSafelyTo(double x, double y, double z) {
        this.stopCurrentPathAndActions();
        if (this.climbController.isClimbing()) {
            this.finishMantleClimb();
        }
        double safeY = GiantessMacroLocomotion.sampleFootSurfaceY(this.level(), x, z, y + 2.0D, this.getGiantessScale());
        this.teleportTo(x, safeY, z);
        this.fallDistance = 0.0F;
        this.setOnGround(true);
        this.jBodyYaw.snap(this.yBodyRot);
        this.jHeadYaw.snap(this.yHeadRot);
        this.jHeadPitch.snap(this.getXRot());
        this.macroLocomotion.resetStuckAndGround(safeY);
        this.gaitController.resetToGround(this);
    }

    /**
     * 尝试触发双手撑地爬出深坑/高台脱困动作。
     *
     * @return 是否成功找到附近可撑手攀爬的实心高地台沿并进入脱困流程
     */
    public boolean tryStartMantleClimb(float preferredYaw) {
        return this.tryStartMantleClimb(preferredYaw, true);
    }

    public boolean tryStartMantleClimb(float preferredYaw, boolean manualTrigger) {
        if (this.level().isClientSide || this.climbController.isClimbing() || this.getGrabState() != GRAB_IDLE) {
            return false;
        }
        boolean started = this.climbController.tryStartClimb(
                this, preferredYaw, manualTrigger,
                this.gaitController.getLeftFootWorldPos(),
                this.gaitController.getRightFootWorldPos());
        if (!started) {
            return false;
        }
        this.entityData.set(DATA_CLIMB_STATE, this.climbController.getStage());
        this.setDeltaMovement(Vec3.ZERO);
        return true;
    }

    @Nullable
    public Player getFollowPlayer() {
        if (!this.isFollowingPlayer()) {
            return null;
        }
        // 1. 优先按 UUID 精准查找
        if (this.followPlayerUuid != null) {
            Player byUuid = this.level().getPlayerByUUID(this.followPlayerUuid);
            if (byUuid != null) {
                this.followPlayerName = byUuid.getGameProfile().getName();
                return byUuid;
            }
        }
        // 2. 兼容离线/在线 UUID 变化：按玩家名回退并自动刷新 UUID
        if (this.followPlayerName != null && !this.followPlayerName.isBlank()) {
            for (Player candidate : this.level().players()) {
                if (this.followPlayerName.equalsIgnoreCase(candidate.getGameProfile().getName())) {
                    this.followPlayerUuid = candidate.getUUID();
                    GiantessRegistrySavedData.recordIfServer(this);
                    return candidate;
                }
            }
        }
        // 3. 兼容单人本地/开发环境重启后随机开发用户名导致的 UUID 变更（仅限未开放局域网的纯单人世界）
        if (this.level() instanceof ServerLevel serverLevel
                && serverLevel.getServer().isSingleplayer()
                && !serverLevel.getServer().isPublished()
                && serverLevel.players().size() == 1) {
            ServerPlayer soloPlayer = serverLevel.players().get(0);
            this.followPlayerUuid = soloPlayer.getUUID();
            this.followPlayerName = soloPlayer.getGameProfile().getName();
            GiantessRegistrySavedData.recordIfServer(this);
            return soloPlayer;
        }
        return null;
    }

    public void startGrabbing(Entity target) {
        if (this.level().isClientSide || target == null || !target.isAlive()) {
            return;
        }
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        // 抓取前强制退出攀岩态，避免 tickGrabSystemServer 因 climbState != CLIMB_NONE 永远提前返回而卡死
        if (this.climbController.isClimbing()) {
            this.finishMantleClimb();
        }
        this.cancelDirectedAttack();
        this.clearCommandGotoTarget();
        this.pendingPlaceOnShoulder = false;
        this.grabDestinationWorld = null;
        this.grabSubPhase = 0;
        this.entityData.set(DATA_GRABBED_ID, target.getId());
        this.entityData.set(DATA_GRAB_STATE, GRAB_REACHING);
        this.grabStateTicks = 0;
        this.smoothedIkTargetWorld = this.rightGrabAnchorWorld.lengthSqr() > 0.01D
                ? this.rightGrabAnchorWorld
                : GiantessKinematics.modelPxToWorld(this, -5.5D, 12.0D, 0.0D);
        this.setDeltaMovement(0.0D, this.getDeltaMovement().y, 0.0D);
    }

    /**
     * 玩家在掌心中通过【双击右键 + 滚轮切换 + 视角长按确认】下达「走过去温柔放到指定地点」指令。
     */
    public void startWalkAndPlaceAt(Vec3 destination) {
        if (this.level().isClientSide || destination == null) {
            return;
        }
        if (this.getGrabState() != GRAB_HOLDING || this.getGrabbedEntity() == null) {
            return;
        }
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        // 走去放下前强制退出攀岩态，避免 tickGrabSystemServer 与 GiantessGrabMoveGoal 被永久阻塞
        if (this.climbController.isClimbing()) {
            this.finishMantleClimb();
        }
        this.cancelDirectedAttack();
        this.clearCommandGotoTarget();
        this.pendingPlaceOnShoulder = false;
        this.grabDestinationWorld = destination;
        this.grabSubPhase = 0;
        this.grabStateTicks = 0;
        this.macroLocomotion.clearMacroPath();
        this.entityData.set(DATA_GRAB_STATE, GRAB_WALK_AND_PLACE);
    }

    /**
     * 玩家在掌心中通过【双击右键 + 滚轮切换 + 视角长按确认】下达「蓄力丢向指定地点」指令。
     */
    public void startWindupThrowTo(Vec3 destination) {
        if (this.level().isClientSide || destination == null) {
            return;
        }
        if (this.getGrabState() != GRAB_HOLDING || this.getGrabbedEntity() == null) {
            return;
        }
        this.pendingPlaceOnShoulder = false;
        this.grabDestinationWorld = destination;
        this.grabSubPhase = 0;
        this.grabStateTicks = 0;
        this.throwWindupTicks = 0;
        this.entityData.set(DATA_GRAB_STATE, GRAB_WINDUP_THROW);
    }

    /**
     * 精确 MC 玩家/生物空气阻力弹道解算（LivingEntity.travel 真实衰减：水平 0.91/tick，垂直 (vy-0.08)*0.98/tick）：
     * 双端共用同一公式，确保客户端预测金橙抛物线与服务端实际抛出落点 100% 吻合且飞得出去！
     */
    public static Vec3 computeBallisticThrowVelocity(Vec3 start, Vec3 target, float scale) {
        double dx = target.x - start.x;
        double dy = target.y - start.y;
        double dz = target.z - start.z;
        double horizDist = Math.hypot(dx, dz);

        // 根据水平距离自适应飞行时间（18 ~ 54 ticks）
        double flightTicks = Mth.clamp(16.0D + horizDist * 0.44D, 18.0D, 54.0D);
        // 关键：MC 玩家空中水平阻力为 0.91（几何级数和上限 ~11.11，远小于箭矢的 0.99！）
        double horizDragFactor = (1.0D - Math.pow(0.91D, flightTicks)) / 0.09D;
        double vertDragFactor = 50.0D * (1.0D - Math.pow(0.98D, flightTicks));

        double vx = dx / Math.max(1.0D, horizDragFactor);
        double vz = dz / Math.max(1.0D, horizDragFactor);
        double vy = (dy + 3.92D * (flightTicks - vertDragFactor)) / Math.max(1.0D, vertDragFactor);

        vy = Mth.clamp(vy, Math.max(0.55D, 0.36D + scale * 0.010D), 2.85D);
        double horizSpeed = Math.hypot(vx, vz);
        double maxHorizSpeed = Mth.clamp(5.4D + scale * 0.085D, 5.5D, 9.2D);
        if (horizSpeed > maxHorizSpeed && horizSpeed > 1.0E-5D) {
            double k = maxHorizSpeed / horizSpeed;
            vx *= k;
            vz *= k;
        }
        return new Vec3(vx, vy, vz);
    }

    public Vec3 getRightGrabAnchorWorld() {
        return this.rightGrabAnchorWorld;
    }

    /**
     * 温柔将玩家放到左肩上并释放全部束缚（非骑乘，玩家可在肩上 100% 自由活动或自行走下）：
     * - 若当前已握在掌心，直接进入温柔放肩动作；
     * - 若尚未抓取，自动先伸手轻柔接起玩家再顺势送往左肩！
     */
    public void startPlacingOnShoulder(@Nullable Entity targetIfNotHeld) {
        if (this.level().isClientSide) {
            return;
        }
        int st = this.getGrabState();
        if (st == GRAB_HOLDING || st == GRAB_PLACING) {
            this.pendingPlaceOnShoulder = false;
            this.grabSubPhase = 0;
            this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING_SHOULDER);
            this.grabStateTicks = 0;
        } else if (st == GRAB_REACHING) {
            this.pendingPlaceOnShoulder = true;
        } else if (targetIfNotHeld != null && targetIfNotHeld.isAlive()) {
            this.startGrabbing(targetIfNotHeld);
            this.pendingPlaceOnShoulder = true;
        }
    }

    public void startPlacingDown() {
        if (this.level().isClientSide) {
            return;
        }
        this.pendingPlaceOnShoulder = false;
        this.grabDestinationWorld = null;
        this.grabSubPhase = 0;
        int st = this.getGrabState();
        if (st == GRAB_HOLDING || st == GRAB_REACHING
                || st == GRAB_PLACING_SHOULDER || st == GRAB_WALK_AND_PLACE) {
            this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING);
            this.grabStateTicks = 0;
        }
    }

    public void releaseImmediately(boolean withThrow) {
        if (this.level().isClientSide) {
            return;
        }
        this.pendingPlaceOnShoulder = false;
        this.grabDestinationWorld = null;
        this.grabSubPhase = 0;
        Entity grabbed = this.getGrabbedEntity();
        this.entityData.set(DATA_GRABBED_ID, -1);
        this.entityData.set(DATA_GRAB_STATE, GRAB_IDLE);
        this.grabStateTicks = 0;
        this.throwWindupTicks = 0;
        if (grabbed != null && withThrow) {
            float power = Mth.clamp(2.6F + this.getGiantessScale() * 0.08F, 2.8F, 5.8F);
            Vec3 look = Vec3.directionFromRotation(0.0F, this.yBodyRot).normalize();
            Vec3 launchAnchor = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.rightPalmHoldAnchorWorld
                    : this.rightGrabAnchorWorld;
            Vec3 launchPos = launchAnchor.add(look.scale(1.25D)).add(0.0D, 0.35D, 0.0D);
            Vec3 launchVel = new Vec3(look.x * power, Math.min(1.85D, 0.95D + this.getGiantessScale() * 0.022D), look.z * power);
            this.launchEntityWithThrowGrace(grabbed, launchPos, launchVel, null);
        } else if (grabbed != null) {
            grabbed.setDeltaMovement(Vec3.ZERO);
            grabbed.hurtMarked = true;
            grabbed.fallDistance = 0.0F;
        }
    }

    /**
     * 安全抛射玩家/实体：清理手掌自身 OBB 碰撞豁免期 + 直推客户端权威初速度包，
     * 并记录预计落点用于进入落点平面范围后的摔落伤害结算。
     */
    private void launchEntityWithThrowGrace(Entity target, Vec3 launchPos, Vec3 launchVel,
                                            @Nullable Vec3 predictedLanding) {
        if (target instanceof Player p && p.getAbilities().flying) {
            p.getAbilities().flying = false;
            p.onUpdateAbilities();
        }
        GiantessObbCollisionManager.grantThrowGrace(target, this.getId(), 750L);
        target.setPos(launchPos.x, launchPos.y, launchPos.z);
        target.setDeltaMovement(launchVel);
        target.hurtMarked = true;
        target.fallDistance = 0.0F;
        this.thrownSafeUuid = target.getUUID();
        this.thrownSafeTicks = 200;
        this.thrownFallArmed = false;
        this.thrownStartFallY = 0.0D;
        this.thrownPrevY = launchPos.y;
        this.thrownTargetLanding = predictedLanding != null
                ? predictedLanding
                : predictThrowLanding(this.level(), launchPos, launchVel, target);
        if (target instanceof ServerPlayer sp) {
            ModNetwork.sendThrowLaunchTo(sp, this.getId(), launchPos, launchVel);
        }
    }

    /**
     * 按原版玩家空中阻力模拟弹道轨迹，求解预计落点坐标（与客户端预览同源）。
     */
    private static Vec3 predictThrowLanding(Level level, Vec3 start, Vec3 vel, Entity entity) {
        Vec3 simPos = start;
        Vec3 simVel = vel;
        for (int step = 0; step < 200; step++) {
            Vec3 nextPos = simPos.add(simVel);
            simVel = new Vec3(simVel.x * 0.91D, (simVel.y - 0.08D) * 0.98D, simVel.z * 0.91D);
            if (step >= 3) {
                BlockHitResult hit = level.clip(new ClipContext(
                        simPos, nextPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
                if (hit.getType() == HitResult.Type.BLOCK) {
                    return hit.getLocation();
                }
            }
            simPos = nextPos;
        }
        return simPos;
    }

    private void clearThrownTracking() {
        this.thrownSafeTicks = 0;
        this.thrownSafeUuid = null;
        this.thrownTargetLanding = null;
        this.thrownFallArmed = false;
        this.thrownStartFallY = 0.0D;
        this.thrownPrevY = 0.0D;
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        if (held.getItem() instanceof GiantessControllerItem) {
            if (!this.level().isClientSide && player instanceof ServerPlayer serverPlayer) {
                GiantessControllerItem.handleInteractWithGiantess(serverPlayer, held, this);
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        // 副手持有控制终端时放行给 OFF_HAND 分支处理绑定/打开面板
        if (player.getOffhandItem().getItem() instanceof GiantessControllerItem) {
            return InteractionResult.PASS;
        }
        int state = this.getGrabState();
        if (player == this.getGrabbedEntity() && state == GRAB_HOLDING) {
            // 玩家被握在掌心时，右键双击由客户端 GiantessHoldAimController 接管（切换放到/丢向并视角瞄准），
            // 避免单击就立刻把玩家放下！
            return InteractionResult.PASS;
        }
        if (!this.level().isClientSide) {
            this.assignOwnerIfAbsent(player);
            if (state == GRAB_IDLE) {
                this.startGrabbing(player);
            }
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide);
    }

    @Override
    protected void registerGoals() {
        // 仅在深海淹过腰部时浮水，浅海绝不乱蹦跶
        this.goalSelector.addGoal(0, new GiantessDeepWaterFloatGoal(this));
        this.goalSelector.addGoal(1, new GiantessGrabMoveGoal(this));
        this.goalSelector.addGoal(1, new GiantessDirectedAttackGoal(this));
        this.goalSelector.addGoal(1, new GiantessGotoGoal(this));
        this.goalSelector.addGoal(2, new GiantessFollowPlayerGoal(this));
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 160.0F, 1.0F) {
            @Override
            public boolean canUse() {
                return !GiantessVisionSystem.enabled
                        && GiantessDummyEntity.this.getGrabState() == GRAB_IDLE
                        && GiantessDummyEntity.this.getClimbState() == CLIMB_NONE
                        && GiantessDummyEntity.this.getPosture() != POSTURE_CURL_SLEEP
                        && !GiantessDummyEntity.this.isHeadLookSuppressed()
                        && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !GiantessVisionSystem.enabled
                        && GiantessDummyEntity.this.getGrabState() == GRAB_IDLE
                        && GiantessDummyEntity.this.getClimbState() == CLIMB_NONE
                        && GiantessDummyEntity.this.getPosture() != POSTURE_CURL_SLEEP
                        && !GiantessDummyEntity.this.isHeadLookSuppressed()
                        && super.canContinueToUse();
            }
        });
        // 全面替换为大体型宏观漫步，彻底告别原版小生物寻路卡死
        this.goalSelector.addGoal(4, new GiantessMacroWanderGoal(this));
        this.goalSelector.addGoal(5, new RandomLookAroundGoal(this) {
            @Override
            public boolean canUse() {
                return !GiantessVisionSystem.enabled
                        && GiantessDummyEntity.this.getGrabState() == GRAB_IDLE
                        && GiantessDummyEntity.this.getClimbState() == CLIMB_NONE
                        && GiantessDummyEntity.this.getPosture() != POSTURE_CURL_SLEEP
                        && GiantessDummyEntity.this.commandIdleHoldTicks <= 0
                        && !GiantessDummyEntity.this.isHeadLookSuppressed()
                        && super.canUse();
            }
        });
    }

    @Override
    protected float getStandingEyeHeight(Pose pose, EntityDimensions dimensions) {
        // 始终返回按真实体型缩放的视觉眼高（不受主碰撞箱限幅影响），保证注视俯仰与抓取瞄准精准对齐头部
        float visualHeight = Math.max(0.8F, this.getGiantessScale() * this.getPostureHeightMultiplier());
        return visualHeight * 0.85F;
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int lerpSteps, boolean teleport) {
        double distSq = (x - this.getX()) * (x - this.getX())
                + (y - this.getY()) * (y - this.getY())
                + (z - this.getZ()) * (z - this.getZ());
        float scale = this.getGiantessScale();
        if (teleport || distSq > (double) (scale * scale * 4.0F)) {
            super.lerpTo(x, y, z, yRot, xRot, 1, true);
            if (this.level().isClientSide && this.clientPoseSmoother != null) {
                this.clientPoseSmoother.snapToEntity(this);
            }
            this.clientBodyYawInitialized = false;
            return;
        }
        // 配合 updateInterval(1)，将客户端位置缓冲收紧至 2 tick（约 50ms），既防抖又与骨骼和 OBB 刚体紧贴同步
        super.lerpTo(x, y, z, yRot, xRot, Math.min(lerpSteps, 2), false);
    }

    @Override
    protected float tickHeadTurn(float yRot, float animStep) {
        // 彻底接管身体朝向：服务端完全由单腿转髋惯性系统主导，客户端直接锁齐高精度 32-bit 浮点同步角，
        // 彻底消灭原版 tickHeadTurn 偷扭身体与 1-byte (1.4°) 旋转包量化锯齿！
        if (this.level().isClientSide) {
            float syncedYaw = this.getSyncedBodyYawDeg();
            if (!Float.isNaN(syncedYaw)) {
                if (!this.clientBodyYawInitialized) {
                    this.yBodyRot = syncedYaw;
                    this.yBodyRotO = syncedYaw;
                    this.clientBodyYawInitialized = true;
                } else {
                    float diff = Mth.wrapDegrees(syncedYaw - this.yBodyRot);
                    this.yBodyRot += diff * 0.72F;
                }
            }
        }
        return animStep;
    }

    @Override
    public void aiStep() {
        this.hasDesiredMoveYaw = false;
        this.hasGaitAllowedBodyYaw = false;
        super.aiStep();
        if (!this.level().isClientSide) {
            // 还原上一帧真实惯性身体朝向，防止原版 LivingEntity.tickHeadTurn 在脚没迈步前偷扭身体！
            if (this.rotInertiaInitialized) {
                this.yBodyRot = this.jBodyYaw.value;
            }
            if (!this.hasDesiredMoveYaw) {
                this.macroLocomotion.decayMomentumWhenIdle();
            }
            if (this.commandIdleHoldTicks > 0 && this.commandGotoTarget == null) {
                this.commandIdleHoldTicks--;
            }
            this.tickClimbAndGaitServer();
            this.tickGrabSystemServer();
            this.applyVisionLookControlServer();
            this.applyHeavyTurningInertiaServer();
            this.applyUnifiedJointInertiaServer();
        } else {
            this.getClientPoseSmoother().sampleClientTick(this);
        }
        this.updateAllSolidParts();
        if (!this.level().isClientSide) {
            this.tickFullBodyDestructionServer();
            this.visionSystem.tick(this);
            // 低频刷新按维度持久化花名册（第 1 tick 或每 1 秒一次），确保走远卸载区块后终端仍能找到她
            if (this.tickCount == 1 || (this.tickCount % 20) == 0) {
                GiantessRegistrySavedData.recordIfServer(this);
            }
        }
        this.syncGrabbedEntityPosition();
    }

    /**
     * 真实视觉系统接管主动转头注视（替代旧全图雷达锁人）：
     * - 看见脚下风险目标、主人、余光移动实体、丢失主人张望或视野内兴趣方块时自然平滑转头；
     * - 抓取、攀岩、睡眠或头顶有人时自动礼让，绝不乱甩头掀人。
     */
    private void applyVisionLookControlServer() {
        if (!GiantessVisionSystem.enabled) {
            return;
        }
        if (this.getGrabState() != GRAB_IDLE
                || this.getClimbState() != CLIMB_NONE
                || this.isDirectedAttackActive()
                || this.getPosture() == POSTURE_CURL_SLEEP
                || this.isHeadLookSuppressed()) {
            return;
        }
        GiantessVisionSystem.VisionLookTarget look = this.visionSystem.getSuggestedLookTarget();
        if (look == null) {
            return;
        }
        boolean idleScan = look.reason() == GiantessVisionSystem.LookTargetReason.HORIZON_SCAN
                || look.reason() == GiantessVisionSystem.LookTargetReason.POI;
        if (idleScan && this.commandIdleHoldTicks > 0) {
            return;
        }
        float speed = Math.max(1.5F, this.getHeadRotSpeed() * look.turnSpeedMul());
        this.getLookControl().setLookAt(
                look.worldPos().x, look.worldPos().y, look.worldPos().z, speed, speed);
    }

    /**
     * 计算本 tick 期望身体目标朝向（未经过脚部转髋许可前的原始意图朝向）。
     */
    private float computeRawTargetBodyYaw() {
        int grabState = this.getGrabState();
        if (grabState == GRAB_HOLDING || grabState == GRAB_PLACING || grabState == GRAB_PLACING_SHOULDER) {
            return this.lockedGrabBodyYaw;
        }
        if (grabState == GRAB_WALK_AND_PLACE && this.grabSubPhase == 1) {
            return this.lockedGrabBodyYaw;
        }
        if (grabState == GRAB_WINDUP_THROW && this.grabSubPhase == 1) {
            return this.lockedGrabBodyYaw;
        }
        if (this.climbController.isClimbing()) {
            return this.climbController.getClimbYaw();
        }
        if (this.hasDesiredMoveYaw) {
            return this.desiredMoveBodyYaw;
        }
        float curBody = this.rotInertiaInitialized ? this.jBodyYaw.value : this.yBodyRot;
        float headLead = Mth.wrapDegrees(this.yHeadRot - curBody);
        if (Math.abs(headLead) > 42.0F) {
            return Mth.wrapDegrees(this.yHeadRot - Math.signum(headLead) * 24.0F);
        }
        return curBody;
    }

    /**
     * 巨型实体专属「重型转头 + 单腿转髋许可转身惯性系统」：
     * - 头部先沉稳转向观察目标；
     * - 身体朝向严格服从 BipedalGaitController 发布的 gaitAllowedBodyYaw（领路脚先转髋迈步踩实，再把整个身子平稳带过去！）。
     */
    private void applyHeavyTurningInertiaServer() {
        if (!this.rotInertiaInitialized) {
            this.jBodyYaw.snap(this.yBodyRot);
            this.jHeadYaw.snap(this.yHeadRot);
            this.jHeadPitch.snap(this.getXRot());
            this.entityData.set(DATA_BODY_YAW, this.yBodyRot);
            this.entityData.set(DATA_HEAD_YAW, this.yHeadRot);
            this.entityData.set(DATA_HEAD_PITCH, this.getXRot());
            this.rotInertiaInitialized = true;
            return;
        }

        float scale = this.getGiantessScale();
        float sizeT = Mth.clamp((scale - 6.0F) / 48.0F, 0.0F, 1.0F);
        float maxHeadYawDeg = Mth.lerp(sizeT, 6.5F, 2.7F);
        float maxHeadPitchDeg = Mth.lerp(sizeT, 5.2F, 2.2F);
        float maxBodyYawDeg = Mth.lerp(sizeT, 5.4F, 2.2F);
        float turnStiffness = Mth.lerp(sizeT, 0.18F, 0.095F);
        float turnDamping = Mth.lerp(sizeT, 0.62F, 0.70F);
        // 领路脚踩实开始带转躯干时，略微增强跟转驱动力，让身子利落跟上同时把另一条腿顺势带转过去
        if (this.gaitController.isPivotBodySwinging()) {
            maxBodyYawDeg *= 1.42F;
            turnStiffness *= 1.28F;
        }

        int grabState = this.getGrabState();
        float targetHeadYaw = this.yHeadRot;
        float targetHeadPitch = this.getXRot();
        float targetBodyYaw;

        // 头顶/肩上/正攀爬上半身触觉保护：稳住头部避免突然大幅扭头或仰头把玩家夹进头颅内部！
        if (this.hasPlayerOnHead() && grabState == GRAB_IDLE) {
            // 玩家已在头顶：就地稳住当前朝向并极其平缓地微回正俯仰，绝不突然回甩头！
            targetHeadYaw = this.jHeadYaw.value;
            targetHeadPitch = Mth.clamp(this.jHeadPitch.value, -10.0F, 12.0F);
            maxHeadYawDeg *= 0.22F;
            maxHeadPitchDeg *= 0.22F;
        } else if (this.isHeadLookSuppressed() && grabState == GRAB_IDLE) {
            // 玩家正在攀爬脸颊/肩头或紧贴面部近距离：稳住头部防止近距 180° 剧烈甩头穿模
            targetHeadYaw = this.jHeadYaw.value;
            targetHeadPitch = Mth.clamp(this.jHeadPitch.value, -14.0F, 14.0F);
            maxHeadYawDeg *= 0.30F;
            maxHeadPitchDeg *= 0.30F;
        }

        if (grabState == GRAB_HOLDING || grabState == GRAB_PLACING || grabState == GRAB_PLACING_SHOULDER
                || (grabState == GRAB_WALK_AND_PLACE && this.grabSubPhase == 1)) {
            targetBodyYaw = this.lockedGrabBodyYaw;
            targetHeadYaw = this.lockedGrabBodyYaw;
        } else if (grabState == GRAB_WINDUP_THROW) {
            targetBodyYaw = this.lockedGrabBodyYaw;
            targetHeadYaw = this.lockedGrabBodyYaw;
            maxBodyYawDeg *= 1.85F;
            turnStiffness *= 1.45F;
        } else if (this.getPosture() != POSTURE_STANDING) {
            targetBodyYaw = this.jBodyYaw.value;
            if (this.getPosture() == POSTURE_CURL_SLEEP) {
                targetHeadYaw = targetBodyYaw;
                targetHeadPitch = 12.0F;
            }
        } else if (this.climbController.isClimbing()) {
            targetBodyYaw = this.climbController.getClimbYaw();
            targetHeadYaw = targetBodyYaw;
        } else if (this.hasGaitAllowedBodyYaw) {
            targetBodyYaw = this.gaitAllowedBodyYaw;
        } else {
            targetBodyYaw = this.computeRawTargetBodyYaw();
        }

        float smoothBodyYaw = this.jBodyYaw.stepAngle(targetBodyYaw, turnStiffness, turnDamping, maxBodyYawDeg);
        float smoothHeadYaw = this.jHeadYaw.stepAngle(targetHeadYaw, turnStiffness * 1.25F, turnDamping, maxHeadYawDeg);
        float relHead = Mth.clamp(Mth.wrapDegrees(smoothHeadYaw - smoothBodyYaw), -72.0F, 72.0F);
        smoothHeadYaw = Mth.wrapDegrees(smoothBodyYaw + relHead);
        this.jHeadYaw.value = smoothHeadYaw;

        float smoothHeadPitch = this.jHeadPitch.step(Mth.clamp(targetHeadPitch, -45.0F, 65.0F),
                turnStiffness * 1.2F, turnDamping, maxHeadPitchDeg);

        this.yBodyRot = smoothBodyYaw;
        this.setYRot(smoothBodyYaw);
        this.yHeadRot = smoothHeadYaw;
        this.setXRot(smoothHeadPitch);

        this.entityData.set(DATA_BODY_YAW, smoothBodyYaw);
        this.entityData.set(DATA_HEAD_YAW, smoothHeadYaw);
        this.entityData.set(DATA_HEAD_PITCH, smoothHeadPitch);
    }

    /**
     * 统一调度「四肢交替攀岩控制器」与「单腿转髋步态控制器」：
     * - 面对真正高陡山壁/深坑时自动切入攀岩（手抓稳 -> 抬高腿踩实 -> 拉起重心 -> 另一条腿接上 -> 换手循环）；
     * - 平地/缓坡行走与原地转向由步态控制器接管，实现先转髋踩实再带身。
     */
    private void tickClimbAndGaitServer() {
        if (this.climbCooldownTicks > 0) {
            this.climbCooldownTicks--;
        }

        // ==================== 静态生活姿态（坐下/单膝俯身/趴下/猫咪蜷缩睡觉） ====================
        int posture = this.getPosture();
        if (posture != POSTURE_STANDING) {
            boolean rightArmBusy = this.getGrabState() != GRAB_IDLE;
            GiantessPostureController.PosturePose pp = this.postureController.tick(
                    this, posture, rightArmBusy, this.hasPlayerOnHead());

            this.entityData.set(DATA_PELVIS_OFFSET_PX, pp.pelvisOffsetPx());
            this.entityData.set(DATA_PELVIS_SHIFT_X, pp.pelvisShiftXPx());
            this.entityData.set(DATA_EYES_CLOSED, pp.eyesClosed());

            this.desiredTorsoPitch = pp.torsoPitchDeg();
            this.desiredTorsoRoll = pp.torsoRollDeg();

            this.desiredLeftLegUpX = pp.leftLegUpX();
            this.desiredLeftLegUpY = pp.leftLegUpY();
            this.desiredLeftLegUpZ = pp.leftLegUpZ();
            this.desiredLeftLegLowX = pp.leftLegLowX();
            this.desiredRightLegUpX = pp.rightLegUpX();
            this.desiredRightLegUpY = pp.rightLegUpY();
            this.desiredRightLegUpZ = pp.rightLegUpZ();
            this.desiredRightLegLowX = pp.rightLegLowX();

            this.desiredLeftArmIkWeight = pp.leftArmIkWeight();
            this.desiredLeftArmIkX = pp.leftArmUpX();
            this.desiredLeftArmIkY = pp.leftArmUpY();
            this.desiredLeftArmWalkZ = pp.leftArmUpZ();
            this.desiredLeftArmIkLowX = pp.leftArmLowX();

            if (!rightArmBusy) {
                this.desiredRightArmIkWeight = pp.rightArmIkWeight();
                this.desiredRightArmIkX = pp.rightArmUpX();
                this.desiredRightArmIkY = pp.rightArmUpY();
                this.desiredRightArmWalkZ = pp.rightArmUpZ();
                this.desiredRightArmIkLowX = pp.rightArmLowX();
            }

            this.entityData.set(DATA_HEAD_WATCH_WEIGHT, pp.headWatchWeight());
            this.entityData.set(DATA_HEAD_WATCH_PITCH, pp.headWatchPitchDeg());
            this.entityData.set(DATA_HEAD_WATCH_YAW, pp.headWatchYawDeg());
            return;
        }
        if (this.entityData.get(DATA_EYES_CLOSED)) {
            this.entityData.set(DATA_EYES_CLOSED, false);
        }

        // 抓取流程期间禁止继续停留在攀岩态，确保右臂 IK 与抓取超时逻辑不会被永久阻塞
        if (this.climbController.isClimbing() && this.getGrabState() != GRAB_IDLE) {
            this.finishMantleClimb();
        }

        // 未攀岩时：判断是否遇到高陡山坡/绝壁或深坑，自动启动四肢交替攀岩
        if (!this.climbController.isClimbing()) {
            this.desiredLeftArmIkWeight = Mth.lerp(0.18F, this.desiredLeftArmIkWeight, 0.0F);
            if (this.desiredLeftArmIkWeight < 0.01F) {
                this.desiredLeftArmIkWeight = 0.0F;
            }

            if (this.climbCooldownTicks == 0 && this.getGrabState() == GRAB_IDLE && this.onGround()) {
                boolean hasNav = this.commandGotoTarget != null
                        || this.isFollowingPlayer()
                        || this.directedAttackController.isApproaching();
                boolean steepMountainApproach = hasNav && this.macroLocomotion.getSteepApproachTicks() >= 14;
                boolean navigatingHardStuck = hasNav && this.macroLocomotion.getStuckTicks() >= 40;
                // 仅在存在移动目标且确实发生卡滞时检测深坑受困，避免正常走过山谷或山坡旁误触发手脚攀爬
                boolean deepPitTrapped = hasNav
                        && this.macroLocomotion.getStuckTicks() >= 16
                        && this.tickCount % 15 == 0
                        && this.isDeeplyTrappedInPit();

                if (steepMountainApproach || navigatingHardStuck || deepPitTrapped) {
                    float prefYaw = (steepMountainApproach || navigatingHardStuck)
                            ? this.macroLocomotion.getLastDesiredYaw() : this.yBodyRot;
                    if (!this.tryStartMantleClimb(prefYaw, false)) {
                        this.climbCooldownTicks = 35;
                    }
                }
            }
        }

        if (this.climbController.isClimbing()) {
            Vec3 navGoal = this.directedAttackController.isActive()
                    ? this.directedAttackController.getActiveTargetPos()
                    : (this.commandGotoTarget != null
                            ? this.commandGotoTarget
                            : (this.getFollowPlayer() != null ? this.getFollowPlayer().position() : null));
            boolean hasNavIntent = navGoal != null;

            GiantessClimbController.ClimbFrame cf = this.climbController.tick(this, navGoal, hasNavIntent);
            this.entityData.set(DATA_CLIMB_STATE, cf.stage());
            this.entityData.set(DATA_PELVIS_OFFSET_PX, cf.pelvisOffsetPx());
            this.entityData.set(DATA_PELVIS_SHIFT_X, cf.pelvisShiftXPx());

            this.desiredTorsoPitch = cf.torsoPitchDeg();
            this.desiredTorsoRoll = cf.torsoRollDeg();

            this.desiredLeftArmIkWeight = cf.climbBlend();
            this.desiredLeftArmIkX = cf.leftArmUpX();
            this.desiredLeftArmIkY = cf.leftArmUpY();
            this.desiredLeftArmIkLowX = cf.leftArmLowX();

            this.desiredRightArmIkWeight = cf.climbBlend();
            this.desiredRightArmIkX = cf.rightArmUpX();
            this.desiredRightArmIkY = cf.rightArmUpY();
            this.desiredRightArmIkLowX = cf.rightArmLowX();

            this.desiredLeftLegUpX = cf.leftLegUpX();
            this.desiredLeftLegUpY = cf.leftLegUpY();
            this.desiredLeftLegUpZ = cf.leftLegUpZ();
            this.desiredLeftLegLowX = cf.leftLegLowX();

            this.desiredRightLegUpX = cf.rightLegUpX();
            this.desiredRightLegUpY = cf.rightLegUpY();
            this.desiredRightLegUpZ = cf.rightLegUpZ();
            this.desiredRightLegLowX = cf.rightLegLowX();

            this.entityData.set(DATA_HEAD_WATCH_WEIGHT, cf.headWatchWeight());
            this.entityData.set(DATA_HEAD_WATCH_PITCH, cf.headWatchPitchDeg());
            this.entityData.set(DATA_HEAD_WATCH_YAW, cf.headWatchYawDeg());

            this.gaitAllowedBodyYaw = cf.climbYawDeg();
            this.hasGaitAllowedBodyYaw = true;

            if (cf.gripImpactPos() != null) {
                if (cf.impactIsFoot()) {
                    this.emitHeavyFootstepFeedback(cf.gripImpactPos());
                } else {
                    this.emitClimbHandGripFeedback(cf.gripImpactPos());
                }
            }

            if (cf.finished()) {
                this.finishMantleClimb();
            }
            return;
        }

        // 处于定点重踏 / 连踩 / 俯身掌拍打击阶段时，直接由定点破坏控制器驱动全身 IK
        if (this.directedAttackController.isActive() && this.level() instanceof ServerLevel serverLevel) {
            GiantessDirectedAttackController.AttackPose attackPose =
                    this.directedAttackController.tick(serverLevel, this, this.gaitController);
            this.syncDirectedAttackData();
            if (attackPose != null) {
                this.gaitAllowedBodyYaw = attackPose.lockedBodyYawDeg();
                this.hasGaitAllowedBodyYaw = true;

                this.desiredTorsoPitch = attackPose.torsoPitchDeg();
                this.desiredTorsoRoll = attackPose.torsoRollDeg();
                this.entityData.set(DATA_PELVIS_OFFSET_PX, attackPose.pelvisOffsetPx());
                this.entityData.set(DATA_PELVIS_SHIFT_X, attackPose.pelvisShiftXPx());

                this.desiredLeftLegUpX = attackPose.leftLegUpX();
                this.desiredLeftLegUpY = attackPose.leftLegUpY();
                this.desiredLeftLegUpZ = attackPose.leftLegUpZ();
                this.desiredLeftLegLowX = attackPose.leftLegLowX();
                this.desiredRightLegUpX = attackPose.rightLegUpX();
                this.desiredRightLegUpY = attackPose.rightLegUpY();
                this.desiredRightLegUpZ = attackPose.rightLegUpZ();
                this.desiredRightLegLowX = attackPose.rightLegLowX();

                this.desiredLeftArmWalkX = attackPose.leftArmWalkX();
                this.desiredLeftArmWalkZ = attackPose.leftArmWalkZ();
                this.desiredLeftArmWalkLowX = attackPose.leftArmWalkLowX();
                this.desiredRightArmWalkX = attackPose.rightArmWalkX();
                this.desiredRightArmWalkZ = attackPose.rightArmWalkZ();
                this.desiredRightArmWalkLowX = attackPose.rightArmWalkLowX();

                if (attackPose.useRightArmIk()) {
                    this.desiredRightArmIkWeight = attackPose.rightArmIkWeight();
                    this.desiredRightArmIkX = attackPose.rightArmIkX();
                    this.desiredRightArmIkY = attackPose.rightArmIkY();
                    this.desiredRightArmIkLowX = attackPose.rightArmIkLowX();
                }

                this.entityData.set(DATA_HEAD_WATCH_WEIGHT, attackPose.headWatchWeight());
                this.entityData.set(DATA_HEAD_WATCH_PITCH, attackPose.headWatchPitchDeg());
                this.entityData.set(DATA_HEAD_WATCH_YAW, attackPose.headWatchYawDeg());

                if (attackPose.impactPos() != null) {
                    this.emitDirectedAttackImpactFeedback(serverLevel, attackPose);
                }
                if (attackPose.finished()) {
                    this.gaitController.syncFromExternalFeet(
                            attackPose.finalLeftFootWorld(),
                            attackPose.finalRightFootWorld(),
                            this.yBodyRot
                    );
                    this.commandIdleHoldTicks = COMMAND_IDLE_HOLD_TICKS;
                    this.syncDirectedAttackData();
                }
                return;
            }
        }

        // 正常行走/站立/流畅一步转髋起步/重心驱动双模式奔跑步态
        float rawTargetBodyYaw = this.computeRawTargetBodyYaw();
        BipedalGaitController.GaitPose pose = this.gaitController.tick(
                this,
                this.macroLocomotion.getForwardSlopeRatio(),
                rawTargetBodyYaw,
                this.hasDesiredMoveYaw,
                this.macroLocomotion.getForwardAccelNorm(),
                this.macroLocomotion.getEffectiveRunBlend(),
                this.macroLocomotion.getEffectiveRunStyle());

        this.gaitAllowedBodyYaw = pose.allowedBodyYawDeg();
        this.hasGaitAllowedBodyYaw = true;

        this.desiredTorsoPitch = pose.balanceTorsoPitchDeg();
        this.desiredTorsoRoll = pose.balanceTorsoRollDeg();

        this.entityData.set(DATA_PELVIS_OFFSET_PX, pose.pelvisOffsetPx());
        this.entityData.set(DATA_PELVIS_SHIFT_X, pose.pelvisShiftXPx());

        this.desiredLeftLegUpX = pose.leftUpperRotX();
        this.desiredLeftLegUpY = pose.leftUpperRotY();
        this.desiredLeftLegUpZ = pose.leftUpperRotZ();
        this.desiredLeftLegLowX = pose.leftLowerRotX();
        this.desiredRightLegUpX = pose.rightUpperRotX();
        this.desiredRightLegUpY = pose.rightUpperRotY();
        this.desiredRightLegUpZ = pose.rightUpperRotZ();
        this.desiredRightLegLowX = pose.rightLowerRotX();

        this.desiredLeftArmWalkX = pose.leftArmTargetX();
        this.desiredLeftArmWalkZ = pose.leftArmTargetZ();
        this.desiredLeftArmWalkLowX = pose.leftArmTargetLowerX();
        this.desiredRightArmWalkX = pose.rightArmTargetX();
        this.desiredRightArmWalkZ = pose.rightArmTargetZ();
        this.desiredRightArmWalkLowX = pose.rightArmTargetLowerX();

        this.entityData.set(DATA_HEAD_WATCH_WEIGHT, pose.headWatchWeight());
        this.entityData.set(DATA_HEAD_WATCH_PITCH, pose.headWatchPitchDeg());
        this.entityData.set(DATA_HEAD_WATCH_YAW, pose.headWatchYawDeg());

        if (pose.landedFootPos() != null) {
            this.emitHeavyFootstepFeedback(pose.landedFootPos());
        }
    }

    private void emitClimbHandGripFeedback(Vec3 handPos) {
        if (!(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        float scale = this.getGiantessScale();
        GiantessStompFeedback.emitClimbGripImpact(serverLevel, handPos, scale);

        if (this.footstepSoundScale <= 0.001F) {
            return;
        }
        BlockPos blockPos = BlockPos.containing(handPos.x, handPos.y - 0.3D, handPos.z);
        BlockState state = serverLevel.getBlockState(blockPos);
        if (state.isAir()) {
            state = Blocks.STONE.defaultBlockState();
        }
        float volume = (this.getFootstepHearingRadiusBlocks() / 16.0F) * 0.55F;
        float pitch = Mth.clamp(0.84F - scale * 0.005F, 0.52F, 0.84F);
        serverLevel.playSound(null, handPos.x, handPos.y, handPos.z,
                state.getSoundType().getStepSound(), SoundSource.NEUTRAL, volume, pitch);
    }

    /**
     * 服务端驱动全身破坏扩展：
     * 1. 生活姿态落座稳定瞬间触发一次贴地全身 OBB 压痕与沉稳音效；
     * 2. 周期性执行全身 3D OBB 体积扫掠（仅对正在位移/旋转的部件生效，静止零开销）。
     */
    private void tickFullBodyDestructionServer() {
        if (!(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        if (this.bodySweepForceTicks > 0) {
            this.bodySweepForceTicks--;
        }

        // 1. 姿态落座压痕（坐下/单膝/趴下/猫睡落稳地面后触发一次）
        int posture = this.getPosture();
        if (this.postureSettleImpactPending && posture != POSTURE_STANDING && this.onGround()
                && this.postureController.getPostureTicks() >= 10) {
            this.postureSettleImpactPending = false;
            GiantessStompFeedback.emitPostureSettleImpact(
                    serverLevel, this, posture, this.postureController.isCliffEdgeSitting()
            );
            this.playPostureSettleSound(serverLevel);
        }

        // 2. 全身 OBB 体积扫掠：高速移动/抓取挥臂/姿态过渡期间每 3 tick 扫掠一次，常规每 6 tick 一次
        boolean activeMotion = this.bodySweepForceTicks > 0
                || this.getGrabState() != GRAB_IDLE
                || this.macroLocomotion.getEffectiveRunBlend() > 0.25F
                || this.getDeltaMovement().horizontalDistanceSqr() > 0.0025D;
        int interval = activeMotion ? 3 : 6;
        if ((this.tickCount % interval) == 0) {
            GiantessDestructionEngine.enqueueFullBodyObbSweep(serverLevel, this, this.bodySweepForceTicks > 0);
        }
    }

    private void playPostureSettleSound(ServerLevel serverLevel) {
        if (this.footstepSoundScale <= 0.001F) {
            return;
        }
        float scale = this.getGiantessScale();
        BlockPos below = BlockPos.containing(this.getX(), this.getY() - 0.3D, this.getZ());
        BlockState groundState = serverLevel.getBlockState(below);
        if (groundState.isAir()) {
            groundState = Blocks.GRASS_BLOCK.defaultBlockState();
        }
        float volume = (this.getFootstepHearingRadiusBlocks() / 16.0F) * 0.72F;
        float pitch = Mth.clamp(0.76F - scale * 0.005F, 0.50F, 0.78F);
        serverLevel.playSound(null, this.getX(), this.getY(), this.getZ(),
                groundState.getSoundType().getStepSound(), SoundSource.NEUTRAL, volume, pitch);
        if (scale >= 10.0F) {
            serverLevel.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, volume * 0.80F, pitch);
        }
    }

    /**
     * 高空坠落重击着地时由运动引擎统一调用：触发大范围冲击波、强镜头震感、落地重响与砸坑破坏。
     */
    public void onHeavyGroundLanding(float fallDistance) {
        if (!(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        float scale = this.getGiantessScale();
        float triggerFall = Math.max(3.5F, scale * 0.22F);
        if (fallDistance < triggerFall) {
            return;
        }
        Vec3 impactPos = this.position();
        double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(serverLevel, impactPos.x, impactPos.z, impactPos.y);
        boolean isWater = waterDepth >= 0.8D;

        GiantessStompFeedback.emitHeavyLandingImpact(serverLevel, this, impactPos, scale, fallDistance, isWater);

        if (this.footstepSoundScale <= 0.001F) {
            return;
        }
        float volume = (this.getFootstepHearingRadiusBlocks() / 16.0F) * 1.45F;
        float pitch = Mth.clamp(0.68F - scale * 0.004F, 0.50F, 0.72F);
        if (isWater) {
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.GENERIC_SPLASH, SoundSource.NEUTRAL, volume, pitch);
        } else {
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, volume, pitch);
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.WARDEN_STEP, SoundSource.NEUTRAL, volume * 1.15F, 0.50F);
        }
    }

    private void finishMantleClimb() {
        Vec3 lastLeftFoot = this.climbController.getLeftFootWorld();
        Vec3 lastRightFoot = this.climbController.getRightFootWorld();
        boolean hadFeet = lastLeftFoot.lengthSqr() > 0.01D && lastRightFoot.lengthSqr() > 0.01D;

        this.climbController.reset();
        this.climbCooldownTicks = 40;
        this.entityData.set(DATA_CLIMB_STATE, CLIMB_NONE);
        this.desiredLeftArmIkWeight = 0.0F;
        if (this.getGrabState() == GRAB_IDLE) {
            this.desiredRightArmIkWeight = 0.0F;
        }
        if (hadFeet) {
            this.gaitController.syncFromExternalFeet(lastLeftFoot, lastRightFoot, this.yBodyRot);
        } else {
            this.gaitController.resetToGround(this);
        }
        this.macroLocomotion.resetStuckAndGround(this.getY());
    }

    private boolean isDeeplyTrappedInPit() {
        float scale = this.getGiantessScale();
        double maxClimb = GiantessMacroLocomotion.getMaxClimb(scale);
        double probeDist = Mth.clamp(scale * 0.30D, 2.5D, 14.0D);
        int blockedDirs = 0;
        double[][] dirs = {
                { 1.0D,  0.0D}, {-1.0D,  0.0D}, { 0.0D,  1.0D}, { 0.0D, -1.0D},
                { 0.707D,  0.707D}, { 0.707D, -0.707D}, {-0.707D,  0.707D}, {-0.707D, -0.707D}
        };
        for (double[] d : dirs) {
            // 传入真实向外试探方向 (d[0], d[1])，防止无方向检测把身旁单侧山坡误判成四周绝壁
            GiantessMacroLocomotion.FootprintEval eval = GiantessMacroLocomotion.evaluateFootprint(
                    this.level(),
                    this.getX() + d[0] * probeDist,
                    this.getZ() + d[1] * probeDist,
                    this.getY(), scale, maxClimb, d[0], d[1]);
            if (eval.blocked()) {
                blockedDirs++;
            }
        }
        return blockedDirs >= 7;
    }

    /**
     * 统一最终关节惯性执行器 + 行走手臂防穿模山壁微调：
     * - 所有四肢与躯干角度统一经由与体型等比的二阶弹簧阻尼（JointInertia）限速输出，
     *   彻底消除滞空、落地、抓握、攀爬切换瞬间的肢体瞬移飞舞，赋予千吨巨人厚重流畅的惯性感；
     * - 检测行走双臂手肘/手掌是否即将擦碰实心山岩，自动柔和内收抬肘避让防穿模。
     */
    private void applyUnifiedJointInertiaServer() {
        float scale = this.getGiantessScale();
        // 体型越大，惯性越厚重、角速度上限越克制；进入奔跑态时适度提升关节响应刚度，防止高步频奔跑肢体滞后发飘
        float sizeT = Mth.clamp((scale - 8.0F) / 48.0F, 0.0F, 1.0F);
        float runW = this.macroLocomotion.getEffectiveRunBlend();
        float runAgilityMul = Mth.lerp(runW, 1.0F, 1.38F);
        float stiffness = Mth.lerp(sizeT, 0.28F, 0.16F) * runAgilityMul;
        float damping = Mth.lerp(sizeT, 0.60F, 0.66F);
        float maxDegPerTick = Mth.lerp(sizeT, 16.0F, 9.5F) * runAgilityMul;
        float torsoMaxDeg = Mth.lerp(sizeT, 6.0F, 3.2F) * Mth.lerp(runW, 1.0F, 1.35F);

        // 爆发重踏 / 掌拍下砸瞬间提升关节刚度与限速，赋予势不可挡的冲击爆发力
        boolean fastSlam = this.directedAttackController.isInFastSlam();
        if (fastSlam) {
            stiffness = Math.min(0.68F, stiffness * 2.15F);
            maxDegPerTick *= 2.30F;
            torsoMaxDeg *= 1.95F;
        }

        float torsoPitch = this.jTorsoPitch.step(this.desiredTorsoPitch, stiffness * 0.75F, damping, torsoMaxDeg);
        float torsoRoll = this.jTorsoRoll.step(this.desiredTorsoRoll, stiffness * 0.75F, damping, torsoMaxDeg);

        float lLegTargetUpX = this.desiredLeftLegUpX;
        float lLegTargetUpY = this.desiredLeftLegUpY;
        float lLegTargetUpZ = this.desiredLeftLegUpZ;
        float lLegTargetLowX = this.desiredLeftLegLowX;

        float rLegTargetUpX = this.desiredRightLegUpX;
        float rLegTargetUpY = this.desiredRightLegUpY;
        float rLegTargetUpZ = this.desiredRightLegUpZ;
        float rLegTargetLowX = this.desiredRightLegLowX;

        // 下肢全段防穿模保护（定点重踏/掌拍砸击期间放行，避免把重踏脚从目标建筑弹开）
        double pelvisPx = this.getPelvisOffsetPx();
        double shiftX = this.getPelvisShiftXPx();
        double pelvisPivotY = this.getRigProportions().torsoPivotY() + pelvisPx;
        if (this.getClimbState() == CLIMB_NONE && this.getPosture() == POSTURE_STANDING
                && !this.directedAttackController.isOverridingPose()) {
            float lLegClip = this.measureLegTerrainClip(true, lLegTargetUpX, lLegTargetUpY, lLegTargetUpZ, lLegTargetLowX, pelvisPx, shiftX);
            if (lLegClip > 0.01F) {
                lLegTargetUpX += 26.0F * lLegClip;
                lLegTargetUpZ -= 8.0F * lLegClip;
                lLegTargetLowX -= 30.0F * lLegClip;
            }
            float rLegClip = this.measureLegTerrainClip(false, rLegTargetUpX, rLegTargetUpY, rLegTargetUpZ, rLegTargetLowX, pelvisPx, shiftX);
            if (rLegClip > 0.01F) {
                rLegTargetUpX += 26.0F * rLegClip;
                rLegTargetUpZ += 8.0F * rLegClip;
                rLegTargetLowX -= 30.0F * rLegClip;
            }
        }

        float lLegUpX = this.jLeftLegUpX.step(lLegTargetUpX, stiffness, damping, maxDegPerTick);
        float lLegUpY = this.jLeftLegUpY.step(lLegTargetUpY, stiffness * 0.90F, damping, maxDegPerTick * 0.85F);
        float lLegUpZ = this.jLeftLegUpZ.step(lLegTargetUpZ, stiffness * 0.85F, damping, maxDegPerTick * 0.7F);
        float lLegLowX = this.jLeftLegLowX.step(lLegTargetLowX, stiffness * 1.05F, damping, maxDegPerTick * 1.15F);

        float rLegUpX = this.jRightLegUpX.step(rLegTargetUpX, stiffness, damping, maxDegPerTick);
        float rLegUpY = this.jRightLegUpY.step(rLegTargetUpY, stiffness * 0.90F, damping, maxDegPerTick * 0.85F);
        float rLegUpZ = this.jRightLegUpZ.step(rLegTargetUpZ, stiffness * 0.85F, damping, maxDegPerTick * 0.7F);
        float rLegLowX = this.jRightLegLowX.step(rLegTargetLowX, stiffness * 1.05F, damping, maxDegPerTick * 1.15F);

        // 融合步态平衡臂角与 2-Bone Arm IK（并叠加行走手臂地形防穿模避让）
        float lW = this.desiredLeftArmIkWeight;
        float rW = this.desiredRightArmIkWeight;

        float lTargetX = Mth.lerp(lW, this.desiredLeftArmWalkX, this.desiredLeftArmIkX);
        float lTargetY = Mth.lerp(lW, 0.0F, this.desiredLeftArmIkY);
        float lTargetZ = Mth.lerp(lW, this.desiredLeftArmWalkZ, 0.0F);
        float lTargetLowX = Mth.lerp(lW, this.desiredLeftArmWalkLowX, this.desiredLeftArmIkLowX);

        float rTargetX = Mth.lerp(rW, this.desiredRightArmWalkX, this.desiredRightArmIkX);
        float rTargetY = Mth.lerp(rW, 0.0F, this.desiredRightArmIkY);
        float rTargetZ = Mth.lerp(rW, this.desiredRightArmWalkZ, 0.0F);
        float rTargetLowX = Mth.lerp(rW, this.desiredRightArmWalkLowX, this.desiredRightArmIkLowX);

        // 非攀爬/非抓取态下，多点检测双臂（上臂中点/手肘/前臂中点/手掌外缘）与山岩及地面净空，连续柔和避让防穿模！
        if (lW < 0.25F) {
            float hitRatio = this.measureArmTerrainClip(true, lTargetX, lTargetY, lTargetZ, lTargetLowX,
                    pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
            if (hitRatio > 0.01F) {
                lTargetX += 38.0F * hitRatio;
                lTargetZ = Mth.lerp(hitRatio, lTargetZ, -1.5F);
                lTargetLowX = Math.max(lTargetLowX, 20.0F + 44.0F * hitRatio);
            }
        }
        if (rW < 0.25F) {
            float hitRatio = this.measureArmTerrainClip(false, rTargetX, rTargetY, rTargetZ, rTargetLowX,
                    pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
            if (hitRatio > 0.01F) {
                rTargetX += 38.0F * hitRatio;
                rTargetZ = Mth.lerp(hitRatio, rTargetZ, 1.5F);
                rTargetLowX = Math.max(rTargetLowX, 20.0F + 44.0F * hitRatio);
            }
        }

        float lArmUpX = this.jLeftArmUpX.step(lTargetX, stiffness, damping, maxDegPerTick);
        float lArmUpY = this.jLeftArmUpY.step(lTargetY, stiffness, damping, maxDegPerTick);
        float lArmUpZ = this.jLeftArmUpZ.step(lTargetZ, stiffness * 0.85F, damping, maxDegPerTick * 0.8F);
        float lArmLowX = this.jLeftArmLowX.step(lTargetLowX, stiffness * 1.05F, damping, maxDegPerTick * 1.1F);

        float rArmUpX = this.jRightArmUpX.step(rTargetX, stiffness, damping, maxDegPerTick);
        float rArmUpY = this.jRightArmUpY.step(rTargetY, stiffness, damping, maxDegPerTick);
        float rArmUpZ = this.jRightArmUpZ.step(rTargetZ, stiffness * 0.85F, damping, maxDegPerTick * 0.8F);
        float rArmLowX = this.jRightArmLowX.step(rTargetLowX, stiffness * 1.05F, damping, maxDegPerTick * 1.1F);

        this.entityData.set(DATA_TORSO_PITCH, torsoPitch);
        this.entityData.set(DATA_TORSO_ROLL, torsoRoll);

        this.entityData.set(DATA_LEFT_LEG_UPPER_ROT_X, lLegUpX);
        this.entityData.set(DATA_LEFT_LEG_UPPER_ROT_Y, lLegUpY);
        this.entityData.set(DATA_LEFT_LEG_UPPER_ROT_Z, lLegUpZ);
        this.entityData.set(DATA_LEFT_LEG_LOWER_ROT_X, lLegLowX);
        this.entityData.set(DATA_RIGHT_LEG_UPPER_ROT_X, rLegUpX);
        this.entityData.set(DATA_RIGHT_LEG_UPPER_ROT_Y, rLegUpY);
        this.entityData.set(DATA_RIGHT_LEG_UPPER_ROT_Z, rLegUpZ);
        this.entityData.set(DATA_RIGHT_LEG_LOWER_ROT_X, rLegLowX);

        this.entityData.set(DATA_LEFT_IK_WEIGHT, lW);
        this.entityData.set(DATA_LEFT_IK_UPPER_ROT_X, lArmUpX);
        this.entityData.set(DATA_LEFT_IK_UPPER_ROT_Y, lArmUpY);
        this.entityData.set(DATA_LEFT_IK_UPPER_ROT_Z, lArmUpZ);
        this.entityData.set(DATA_LEFT_IK_LOWER_ROT_X, lArmLowX);

        this.entityData.set(DATA_IK_WEIGHT, rW);
        this.entityData.set(DATA_IK_UPPER_ROT_X, rArmUpX);
        this.entityData.set(DATA_IK_UPPER_ROT_Y, rArmUpY);
        this.entityData.set(DATA_IK_UPPER_ROT_Z, rArmUpZ);
        this.entityData.set(DATA_IK_LOWER_ROT_X, rArmLowX);
    }

    /**
     * 沿整条下肢（膝盖前缘、小腿中段、小腿前侧、脚踝、脚尖上缘 5 个采样点，均高于脚底支撑面以免误判踩地）
     * 实时评估是否即将切入房屋墙壁/山岩/高台阶棱边，返回穿模占比 [0, 1] 供平滑抬膝避让！
     */
    private float measureLegTerrainClip(boolean isLeft, float upX, float upY, float upZ, float lowX,
                                        double pelvisPx, double shiftX) {
        GiantessRigProportions rig = this.getRigProportions();
        double hipX = (isLeft ? rig.hipX() : -rig.hipX()) + shiftX;
        GiantessKinematics.LimbChainPx chain = GiantessKinematics.solveLimbChain(
                new Vec3(hipX, rig.hipY() + pelvisPx, rig.hipZ()),
                rig.legUpperLen(), rig.legLowerLen(), upX, upY, upZ, lowX);

        // 采样点全部取在脚底上方（>= +1.35px 脚踝以上，绝不因正常踩在草地上而误触发抬腿！）
        Vec3 knee = chain.midJointPx();
        Vec3 shinMid = knee.lerp(chain.endPosPx(), 0.48D);
        Vec3 ankle = knee.lerp(chain.endPosPx(), 0.78D);
        Vec3[] samplePtsPx = {
                knee.add(0.0D, 0.0D, -1.6D),
                shinMid.add(0.0D, 0.0D, -1.5D),
                shinMid.add(isLeft ? 1.5D : -1.5D, 0.0D, 0.0D),
                ankle.add(0.0D, 0.8D, -1.7D),
                ankle.add(isLeft ? 1.4D : -1.4D, 0.8D, 0.0D)
        };

        float scale = this.getGiantessScale();
        int hits = 0;
        for (Vec3 ptPx : samplePtsPx) {
            Vec3 world = GiantessKinematics.modelPxToWorld(this, ptPx);
            // 仅把明显高于脚底落点 0.6 格以上的立体阻挡视为穿模（防止平地表面微误差误判）
            if (world.y > this.getY() + 0.65D
                    && GiantessMacroLocomotion.isSolidTerrain(this.level(), BlockPos.containing(world), scale)) {
                hits++;
            }
        }
        return Mth.clamp(hits / 3.0F, 0.0F, 1.0F);
    }

    /**
     * 沿整条手臂（上臂中点、手肘、前臂中点、手掌、手掌外侧轮廓 5 个采样点）评估地形穿模占比 [0, 1]。
     */
    private float measureArmTerrainClip(boolean isLeft, float upX, float upY, float upZ, float lowX,
                                        double pelvisPx, double shiftX, double pelvisPivotY,
                                        float torsoPitch, float torsoRoll) {
        GiantessRigProportions rig = this.getRigProportions();
        double shoulderX = isLeft ? rig.shoulderX() : -rig.shoulderX();
        double outerOffsetPx = isLeft ? rig.armLowerHalfW() : -rig.armLowerHalfW();
        GiantessKinematics.LimbChainPx local = GiantessKinematics.solveLimbChain(
                new Vec3(shoulderX, rig.shoulderY() + pelvisPx, rig.shoulderZ()),
                rig.armUpperLen(), rig.armLowerLen(), upX, upY, upZ, lowX);
        GiantessKinematics.LimbChainPx chain = transformLimbFromTorso(local, shiftX, pelvisPivotY, torsoPitch, torsoRoll);

        Vec3[] samplePtsPx = {
                chain.pivotPx().lerp(chain.midJointPx(), 0.55D),
                chain.midJointPx(),
                chain.midJointPx().lerp(chain.endPosPx(), 0.50D),
                chain.endPosPx(),
                chain.endPosPx().add(outerOffsetPx, 0.0D, 0.0D)
        };

        float scale = this.getGiantessScale();
        int hits = 0;
        for (Vec3 ptPx : samplePtsPx) {
            Vec3 world = GiantessKinematics.modelPxToWorld(this, ptPx);
            if (GiantessMacroLocomotion.isSolidTerrain(this.level(), BlockPos.containing(world), scale)) {
                hits++;
            }
        }
        return Mth.clamp(hits / 3.0F, 0.0F, 1.0F);
    }

    /**
     * 巨脚踩实地面瞬间触发视听冲击反馈、分帧脚印破坏、踩踏伤害与随体型放大传播半径的低沉脚步声：
     * - Minecraft/OpenAL 中 volume > 1.0 会按 volume * 16 格扩大传播与线性衰减半径而不爆音；
     * - 默认倍率 1.0 时，50x 巨人传播半径约 324 格，远景镜头（120~180 格）依然能听见清晰厚重的落脚声；
     * - 可通过 /gtsandbox sound <倍率> 或控制终端「数值」页随时调节。
     */
    private void emitHeavyFootstepFeedback(Vec3 footPos) {
        if (!(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        float scale = this.getGiantessScale();
        float runW = this.macroLocomotion.getEffectiveRunBlend();
        boolean strideRun = runW > 0.35F && this.macroLocomotion.getEffectiveRunStyle() == PACE_STRIDE_RUN;
        boolean jogRun = runW > 0.35F && !strideRun;
        double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(serverLevel, footPos.x, footPos.z, footPos.y);
        boolean isWater = waterDepth >= 0.5D;

        // 触发方向 1：远距冲击尘土/水花粒子环、低频相机微震与可开关建筑安全踩踏压痕（不受静音影响）
        GiantessStompFeedback.emitFootImpact(serverLevel, this, footPos, scale, jogRun, strideRun, isWater);

        if (this.footstepSoundScale <= 0.001F) {
            return;
        }
        BlockPos below = BlockPos.containing(footPos.x, footPos.y - 0.3D, footPos.z);
        BlockState groundState = serverLevel.getBlockState(below);
        if (groundState.isAir()) {
            groundState = Blocks.STONE.defaultBlockState();
        }

        // OpenAL 线性衰减距离 = max(volume, 1.0) * 16 格，音高有效区间 [0.50, 2.0]
        // 按奔跑状态区分脚步声压迫感：B 类日常跑轻快干脆，A 类压迫大步跑传播半径扩至 1.35x 并增强低频震撼感！
        float paceVolMul = strideRun ? 1.35F : (jogRun ? 1.08F : 1.0F);
        float hearingRadius = this.getFootstepHearingRadiusBlocks() * paceVolMul;
        float baseVolume = hearingRadius / 16.0F;
        float lowPitch = Mth.clamp(0.78F - scale * 0.0056F, 0.50F, 0.78F);
        if (jogRun) {
            lowPitch = Mth.clamp(lowPitch * 1.06F, 0.52F, 0.86F);
        } else if (strideRun) {
            lowPitch = Mth.clamp(lowPitch * 0.92F, 0.50F, 0.74F);
        }

        if (isWater) {
            // 涉水重踏：厚重低音踩水 + 巨浪溅水声
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    SoundEvents.GENERIC_SPLASH, SoundSource.NEUTRAL, baseVolume, lowPitch);
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, baseVolume * 0.90F, lowPitch);
        } else {
            // 陆地重踏：劫掠兽重步主音 + 脚下材质步声 + 大体型/压迫大步跑叠加监守者低频重响
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, baseVolume, lowPitch);
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    groundState.getSoundType().getStepSound(), SoundSource.NEUTRAL, baseVolume * 0.85F, lowPitch);
            if (scale >= 12.0F || (strideRun && scale >= 6.0F)) {
                serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                        SoundEvents.WARDEN_STEP, SoundSource.NEUTRAL, baseVolume * (strideRun ? 1.15F : 1.0F), 0.50F);
            }
        }
    }

    /**
     * 玩家下达「指哪踩哪 / 连续踩扁 / 俯身掌拍」命中瞬间触发强化破坏、伤害、震屏与重型音效。
     */
    private void emitDirectedAttackImpactFeedback(
            ServerLevel serverLevel,
            GiantessDirectedAttackController.AttackPose pose
    ) {
        Vec3 impactPos = pose.impactPos();
        if (impactPos == null) {
            return;
        }
        float scale = this.getGiantessScale();
        double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(serverLevel, impactPos.x, impactPos.z, impactPos.y);
        boolean isWater = waterDepth >= 0.65D;
        this.bodySweepForceTicks = 12;

        if (pose.impactIsPalm()) {
            GiantessStompFeedback.emitDirectedPalmSlamImpact(
                    serverLevel, this, impactPos, scale, isWater, pose.impactTargetEntity()
            );
        } else {
            float footYaw = GiantessDestructionEngine.resolveFootYawDeg(this, impactPos);
            GiantessStompFeedback.emitDirectedStompImpact(
                    serverLevel, this, impactPos, footYaw, scale, pose.impactIsHeavyCrush(),
                    isWater, pose.impactTargetEntity()
            );
        }

        if (this.footstepSoundScale <= 0.001F) {
            return;
        }
        BlockPos below = BlockPos.containing(impactPos.x, impactPos.y - 0.3D, impactPos.z);
        BlockState groundState = serverLevel.getBlockState(below);
        if (groundState.isAir()) {
            groundState = Blocks.STONE.defaultBlockState();
        }
        float volume = (this.getFootstepHearingRadiusBlocks() / 16.0F) * 1.45F;
        float pitch = Mth.clamp(0.70F - scale * 0.0045F, 0.50F, 0.72F);
        if (isWater) {
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.GENERIC_SPLASH, SoundSource.NEUTRAL, volume, pitch);
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, volume, pitch);
        } else {
            // 纯厚重踩踏音效：劫掠兽重步 + 脚下材质步声 + 监守者低频重响
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, volume, pitch);
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    groundState.getSoundType().getStepSound(), SoundSource.NEUTRAL, volume * 0.95F, pitch);
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    SoundEvents.WARDEN_STEP, SoundSource.NEUTRAL, volume * 1.25F, 0.50F);
        }
    }

    private void tickGrabSystemServer() {
        // 被抛飞玩家落地摔伤控制：开关关闭时全程免摔；开启时在靠近预计落点平面范围后，由服务端按当时高度精确结算原版摔落伤害
        if (this.thrownSafeTicks > 0 && this.thrownSafeUuid != null) {
            this.thrownSafeTicks--;
            if (this.level() instanceof ServerLevel sl) {
                Entity safeEnt = sl.getEntity(this.thrownSafeUuid);
                if (safeEnt != null && safeEnt.isAlive()) {
                    BlockState groundState = sl.getBlockState(BlockPos.containing(
                            safeEnt.getX(), safeEnt.getY() - 0.2D, safeEnt.getZ()));
                    boolean inSafeMedium = safeEnt.isInWater()
                            || safeEnt.isInLava()
                            || groundState.is(Blocks.COBWEB)
                            || (safeEnt instanceof Player p && p.getAbilities().flying);

                    if (!enableThrowFallDamage || inSafeMedium) {
                        safeEnt.fallDistance = 0.0F;
                        if (inSafeMedium || (safeEnt.onGround() && this.thrownSafeTicks < 185)) {
                            this.clearThrownTracking();
                        } else {
                            this.thrownPrevY = safeEnt.getY();
                        }
                    } else {
                        double curY = safeEnt.getY();
                        boolean descending = curY < this.thrownPrevY - 1.0E-3D;
                        boolean grounded = safeEnt.onGround() && this.thrownSafeTicks < 192;

                        // 始终屏蔽原版 handleMovePlayer 提前消耗/重置 fallDistance，改由下方落地瞬间精确结算
                        safeEnt.fallDistance = 0.0F;

                        if (!this.thrownFallArmed && this.thrownSafeTicks < 195) {
                            double triggerRadius = Math.max(10.0D, this.getGiantessScale() * 0.9D);
                            boolean inZone = this.thrownTargetLanding == null
                                    || Math.hypot(
                                    safeEnt.getX() - this.thrownTargetLanding.x,
                                    safeEnt.getZ() - this.thrownTargetLanding.z) <= triggerRadius;
                            if (inZone && (descending || grounded)) {
                                this.thrownFallArmed = true;
                                this.thrownStartFallY = Math.max(this.thrownPrevY, curY);
                            }
                        }

                        if (grounded) {
                            if (this.thrownFallArmed) {
                                double dropHeight = this.thrownStartFallY - curY;
                                float dmgMul = 1.0F;
                                if (groundState.is(Blocks.SLIME_BLOCK)) {
                                    dmgMul = 0.0F;
                                } else if (groundState.is(Blocks.HAY_BLOCK) || groundState.is(Blocks.HONEY_BLOCK)) {
                                    dmgMul = 0.2F;
                                }
                                if (dropHeight > 3.0D && dmgMul > 0.0F) {
                                    safeEnt.causeFallDamage((float) dropHeight, dmgMul, sl.damageSources().fall());
                                }
                            }
                            this.clearThrownTracking();
                        } else {
                            this.thrownPrevY = curY;
                        }
                    }
                } else {
                    this.clearThrownTracking();
                }
            }
            if (this.thrownSafeTicks <= 0) {
                this.clearThrownTracking();
            }
        }

        // 正在定点打击（尤其是俯身掌拍）期间，右臂 IK 由定点破坏控制器独占，不提前覆盖清零
        if (this.directedAttackController.isOverridingPose()
                && this.directedAttackController.getMode() == GiantessDirectedAttackController.MODE_PALM_SLAM) {
            return;
        }
        // 正在双手撑地攀爬脱困时，右臂 IK 由攀爬状态机独占，不提前覆盖清零
        if (this.getClimbState() != CLIMB_NONE) {
            return;
        }
        int state = this.getGrabState();
        Entity grabbed = this.getGrabbedEntity();

        // 蓄力丢出后的挥臂收尾阶段（grabSubPhase == 1）无需再持有 grabbed
        boolean inThrowFollowThrough = (state == GRAB_WINDUP_THROW && this.grabSubPhase == 1);
        if (state != GRAB_IDLE && !inThrowFollowThrough && (grabbed == null || !grabbed.isAlive())) {
            this.releaseImmediately(false);
            state = GRAB_IDLE;
        }

        if (state == GRAB_IDLE) {
            float nextWeight = Mth.lerp(0.30F, this.desiredRightArmIkWeight, 0.0F);
            if (nextWeight < 0.02F) {
                nextWeight = 0.0F;
            }
            this.desiredRightArmIkWeight = nextWeight;
            this.decayGrabBodyLean();
            return;
        }

        this.grabStateTicks++;

        float scale = this.getGiantessScale();
        double basePelvisPx = this.getPelvisOffsetPx();

        float targetGrabPitch = 0.0F;
        float targetGrabRoll = 0.0F;
        float targetGrabSquatPx = 0.0F;
        boolean activelyWalkingForGrab = false;
        boolean deferArmReachForTurn = false;
        float armReachWeightTarget = 1.0F;
        double ikLerpAlpha = 0.22D;

        Vec3 desiredWorld;

        if (state == GRAB_REACHING && grabbed != null) {
            // ==================== 1. 先转身面向玩家 -> 再俯身伸手接触抓取（绝不背对玩家反手骨折穿胸！） ====================
            double dx = grabbed.getX() - this.getX();
            double dz = grabbed.getZ() - this.getZ();
            double horizDist = Math.hypot(dx, dz);
            float targetYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            float yawErr = Math.abs(Mth.wrapDegrees(targetYaw - this.yBodyRot));
            double comfortableReach = Math.max(4.5D, scale * 0.88D);
            double bendStartDist = Math.max(5.8D, scale * 1.08D);

            if (horizDist > comfortableReach) {
                // 距离较远：由高优先级 GiantessGrabMoveGoal 在 super.aiStep() 中完整驱动 A* 寻路与步态走近玩家
                activelyWalkingForGrab = true;
                this.lockedGrabBodyYaw = this.yBodyRot;
            } else {
                this.setDesiredMoveBodyYaw(targetYaw);
                this.lockedGrabBodyYaw = targetYaw;
                Vec3 curVel = this.getDeltaMovement();
                this.setDeltaMovement(curVel.x * 0.45D, curVel.y, curVel.z * 0.45D);
            }

            // 视线自然先回头看向玩家
            double dyEye = (grabbed.getY() + grabbed.getBbHeight() * 0.5D) - this.getEyeY();
            float pitchToTarget = (float) Mth.clamp(-Math.toDegrees(Math.atan2(dyEye, Math.max(1.0D, horizDist))), -30.0D, 60.0D);
            this.yHeadRot = targetYaw;
            this.setXRot(pitchToTarget);

            // 肢体自然转向就绪度：背对玩家（yawErr > 54°）时先稳稳转过身，绝不反手穿胸伸臂！
            float reachReady = Mth.clamp((56.0F - yawErr) / 30.0F, 0.0F, 1.0F);
            if (reachReady <= 0.02F) {
                deferArmReachForTurn = true;
                armReachWeightTarget = 0.0F;
            } else {
                armReachWeightTarget = reachReady;
            }

            // 根据目标高度与转向就绪度动态计算前倾弯腰角与屈膝微蹲（保证 1.5x~500x 都能真实俯身触地！）
            if (horizDist <= bendStartDist && reachReady > 0.05F) {
                double relHeight = Mth.clamp((grabbed.getY() + grabbed.getBbHeight() * 0.5D - this.getY()) / Math.max(1.5D, scale * 2.0D), 0.0D, 1.0D);
                float lowNeed = Mth.clamp((float) ((0.62D - relHeight) / 0.62D), 0.0F, 1.0F);
                targetGrabPitch = (-16.0F - lowNeed * 52.0F) * reachReady;
                targetGrabSquatPx = (-1.2F - lowNeed * 4.4F) * reachReady;
                targetGrabRoll = (-lowNeed * 4.5F) * reachReady;
            }

            GiantessRigProportions grabRig = this.getRigProportions();
            Vec3 shoulderWorld = GiantessKinematics.modelPxToWorld(
                    this, -grabRig.shoulderX(), grabRig.shoulderY() + basePelvisPx, grabRig.shoulderZ());
            Vec3 rawTarget = grabbed.position().add(0.0D, grabbed.getBbHeight() * 0.48D, 0.0D);
            desiredWorld = deferArmReachForTurn
                    ? GiantessKinematics.modelPxToWorld(
                            this, -grabRig.shoulderX(),
                            Math.max(4.0D, grabRig.shoulderY() - grabRig.totalArmLen() * 0.78D) + basePelvisPx,
                            -2.5D)
                    : GiantessKinematics.computeObstacleAwareTarget(this.level(), this, shoulderWorld, rawTarget);
            ikLerpAlpha = 0.28D;

            // 真实手掌接触判定（仅在已转过身并伸手后生效，绝不强行瞬移或用后背误抓！）
            double contactRadius = Mth.clamp(scale * 0.14D + 0.95D, 1.55D, 4.2D);
            double handDist = this.rightGrabAnchorWorld.distanceTo(rawTarget);
            boolean handTouched = reachReady >= 0.45F
                    && (handDist <= contactRadius
                    || grabbed.getBoundingBox().inflate(contactRadius * 0.55D).contains(this.rightGrabAnchorWorld));

            if (handTouched && this.grabStateTicks >= 4) {
                this.lockedGrabBodyYaw = this.yBodyRot;
                this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
                if (this.pendingPlaceOnShoulder) {
                    this.pendingPlaceOnShoulder = false;
                    this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING_SHOULDER);
                } else {
                    this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
                }
                this.grabStateTicks = 0;
                this.grabSubPhase = 0;
            } else if (this.grabStateTicks >= 260) {
                if (grabbed instanceof Player p) {
                    p.displayClientMessage(Component.literal("§7[GTSandbox] 她没能碰到你，收回了手。"), true);
                }
                this.releaseImmediately(false);
                return;
            }
        } else if (state == GRAB_HOLDING && grabbed != null) {
            // ==================== 2. 稳稳捧在胸前掌心（取消自动放下超时！） ====================
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(22.0F);

            GiantessRigProportions holdRig = this.getRigProportions();
            Vec3 palmPx = GiantessKinematics.rotateAroundPelvis(
                    new Vec3(-Math.min(2.2D, holdRig.shoulderX() * 0.45D),
                            holdRig.shoulderY() - 0.6D + basePelvisPx,
                            -Math.max(5.8D, holdRig.totalArmLen() * 0.68D)),
                    holdRig.torsoPivotY() + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                    .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
            desiredWorld = GiantessKinematics.modelPxToWorld(this, palmPx);
            ikLerpAlpha = 0.20D;

            if (grabbed instanceof Player player && player.isShiftKeyDown() && this.grabStateTicks > 12) {
                this.releaseImmediately(false);
                return;
            }
        } else if (state == GRAB_WALK_AND_PLACE && grabbed != null && this.grabDestinationWorld != null) {
            // ==================== 3. 走过去并俯身温柔放到玩家视角指定的地点 ====================
            Vec3 dest = this.grabDestinationWorld;
            double dx = dest.x - this.getX();
            double dz = dest.z - this.getZ();
            double horizDist = Math.hypot(dx, dz);
            double placeReachDist = Mth.clamp(scale * 0.56D, 3.2D, 120.0D);

            if (this.grabSubPhase == 0) {
                // 阶段 A：捧着玩家大步走到目标位置旁（由 GiantessGrabMoveGoal 完整驱动宏观 A* + 步态）
                if (horizDist <= placeReachDist || this.macroLocomotion.getStuckTicks() >= 30 || this.grabStateTicks >= 420) {
                    this.grabSubPhase = 1;
                    this.grabStateTicks = 0;
                    this.lockedGrabBodyYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
                    this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
                } else {
                    activelyWalkingForGrab = true;
                }
                Vec3 holdPx = GiantessKinematics.rotateAroundPelvis(
                        new Vec3(-2.0D, 22.0D + basePelvisPx, -7.6D),
                        12.0D + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                        .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
                desiredWorld = GiantessKinematics.modelPxToWorld(this, holdPx);
                ikLerpAlpha = 0.34D;
            } else {
                // 阶段 B：抵达位置 -> 面向落点俯身屈膝，将右手温柔降到目标点放下
                float faceYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
                this.lockedGrabBodyYaw = faceYaw;
                this.yHeadRot = faceYaw;
                this.setXRot(44.0F);

                double relHeight = Mth.clamp((dest.y - this.getY()) / Math.max(1.5D, scale * 2.0D), 0.0D, 1.0D);
                float lowNeed = Mth.clamp((float) ((0.62D - relHeight) / 0.62D), 0.0F, 1.0F);
                targetGrabPitch = -18.0F - lowNeed * 48.0F;
                targetGrabSquatPx = -1.2F - lowNeed * 4.2F;
                targetGrabRoll = -lowNeed * 4.0F;

                desiredWorld = dest.add(0.0D, 0.25D, 0.0D);
                ikLerpAlpha = 0.22D;

                double handToDest = this.rightGrabAnchorWorld.distanceTo(desiredWorld);
                if ((handToDest < Math.max(1.8D, scale * 0.16D) && this.grabStateTicks >= 14) || this.grabStateTicks >= 34) {
                    grabbed.teleportTo(dest.x, dest.y + 0.12D, dest.z);
                    grabbed.setDeltaMovement(Vec3.ZERO);
                    grabbed.fallDistance = 0.0F;
                    this.releaseImmediately(false);
                    return;
                }
            }
        } else if (state == GRAB_WINDUP_THROW && this.grabDestinationWorld != null) {
            // ==================== 4. 先转身正对目标方向 -> 蓄力后拉 -> 挥臂弹道抛射 ====================
            Vec3 dest = this.grabDestinationWorld;
            double dx = dest.x - this.getX();
            double dz = dest.z - this.getZ();
            float throwYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            float throwYawErr = Math.abs(Mth.wrapDegrees(throwYaw - this.yBodyRot));
            this.lockedGrabBodyYaw = throwYaw;
            this.yHeadRot = throwYaw;
            this.setXRot(6.0F);

            if (this.grabSubPhase == 0) {
                // 若目标在身后，先稳稳转过身（最多等待 26 ticks）再开始蓄力后拉，杜绝背身反手丢！
                if (this.throwWindupTicks == 0 && throwYawErr > 38.0F && this.grabStateTicks < 26) {
                    Vec3 holdPx = GiantessKinematics.rotateAroundPelvis(
                            new Vec3(-2.4D, 22.8D + basePelvisPx, -7.4D),
                            12.0D + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                            .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
                    desiredWorld = GiantessKinematics.modelPxToWorld(this, holdPx);
                    ikLerpAlpha = 0.24D;
                } else {
                    this.throwWindupTicks++;
                    if (this.throwWindupTicks <= 17) {
                        // 蓄力后拉阶段（1..17 ticks）：躯干后仰侧拧，右手沿肩外侧高举拉向斜后方蓄势
                        float chargeT = Mth.clamp(this.throwWindupTicks / 15.0F, 0.0F, 1.0F);
                        targetGrabPitch = 14.0F * chargeT;
                        targetGrabRoll = -10.0F * chargeT;
                        targetGrabSquatPx = -1.4F * chargeT;
                        this.desiredLeftArmWalkX = Mth.lerp(chargeT, this.desiredLeftArmWalkX, 46.0F);
                        this.desiredLeftArmWalkZ = Mth.lerp(chargeT, this.desiredLeftArmWalkZ, -14.0F);

                        Vec3 backPx = GiantessKinematics.rotateAroundPelvis(
                                new Vec3(-8.8D, 25.4D + basePelvisPx, 5.2D),
                                12.0D + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                                .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
                        desiredWorld = GiantessKinematics.modelPxToWorld(this, backPx);
                        ikLerpAlpha = 0.28D;
                    } else {
                        // 爆发前挥阶段（18..22 ticks）：躯干前压，右手迅猛向前甩出
                        targetGrabPitch = -22.0F;
                        targetGrabRoll = 7.0F;
                        targetGrabSquatPx = -1.6F;
                        Vec3 whipPx = GiantessKinematics.rotateAroundPelvis(
                                new Vec3(-3.8D, 25.8D + basePelvisPx, -11.5D),
                                12.0D + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                                .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
                        desiredWorld = GiantessKinematics.modelPxToWorld(this, whipPx);
                        ikLerpAlpha = 0.58D;

                        if (this.throwWindupTicks >= 22 && grabbed != null) {
                            // 先解除抓取绑定，再带 OBB 豁免与客户端直推包全动量发射（绝不撞手臂、绝不被清零！）
                            Vec3 holdBase = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                                    ? this.rightPalmHoldAnchorWorld
                                    : this.rightGrabAnchorWorld;
                            Vec3 rawLaunch = holdBase.add(0.0D, 0.35D, 0.0D);
                            Vec3 launchVel = computeBallisticThrowVelocity(rawLaunch, dest, scale);
                            Vec3 launchDir = launchVel.lengthSqr() > 1.0E-5D
                                    ? launchVel.normalize()
                                    : Vec3.directionFromRotation(0.0F, throwYaw);
                            Vec3 clearLaunchPos = rawLaunch.add(launchDir.scale(1.25D));

                            this.entityData.set(DATA_GRABBED_ID, -1);
                            // 传入 null 改由 predictThrowLanding 按实际受限速后的初速度求解真实预计落点
                            this.launchEntityWithThrowGrace(grabbed, clearLaunchPos, launchVel, null);

                            this.level().playSound(null, clearLaunchPos.x, clearLaunchPos.y, clearLaunchPos.z,
                                    SoundEvents.PLAYER_ATTACK_SWEEP, SoundSource.NEUTRAL,
                                    Mth.clamp(scale * 0.16F, 1.0F, 6.0F), 0.65F);
                            this.grabSubPhase = 1;
                            this.grabStateTicks = 0;
                        }
                    }
                }
            } else {
                // 抛后短暂收尾缓冲（0..4 ticks）：立刻渐降 IK 权重并回落手臂，尽快恢复正常动作与 AI
                float followOut = Mth.clamp(this.grabStateTicks / 4.0F, 0.0F, 1.0F);
                targetGrabPitch = Mth.lerp(followOut, -8.0F, 0.0F);
                armReachWeightTarget = 1.0F - followOut;
                Vec3 followPx = GiantessKinematics.rotateAroundPelvis(
                        new Vec3(-4.2D, Mth.lerp(followOut, 23.0D, 18.0D) + basePelvisPx,
                                Mth.lerp(followOut, -9.5D, -5.0D)),
                        12.0D + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                        .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
                desiredWorld = GiantessKinematics.modelPxToWorld(this, followPx);
                ikLerpAlpha = 0.34D;
                if (this.grabStateTicks >= 4) {
                    this.releaseImmediately(false);
                    return;
                }
            }
        } else if (state == GRAB_PLACING_SHOULDER && grabbed != null) {
            // ==================== 5. 温柔放到左肩并解除束缚 ====================
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(12.0F);
            GiantessRigProportions shRig = this.getRigProportions();
            double zCurve = this.grabStateTicks < 14 ? -3.0D : shRig.shoulderZ() - 0.4D;
            double yCurve = this.grabStateTicks < 14 ? (shRig.shoulderY() + 2.2D) : (shRig.shoulderY() + 1.4D);
            Vec3 shPx = GiantessKinematics.rotateAroundPelvis(
                    new Vec3(shRig.shoulderX() * 0.85D, yCurve + basePelvisPx, zCurve),
                    shRig.torsoPivotY() + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                    .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
            desiredWorld = GiantessKinematics.modelPxToWorld(this, shPx);
            ikLerpAlpha = 0.20D;

            if (this.grabStateTicks >= 24) {
                OrientedBox shoulderBox = this.obbRig.findCurrBox("shoulder_l");
                Vec3 landPos = shoulderBox != null
                        ? shoulderBox.localToWorld(new Vec3(0.0D, shoulderBox.hy + 0.08D, 0.0D))
                        : this.rightGrabAnchorWorld.add(0.0D, 0.25D, 0.0D);
                grabbed.teleportTo(landPos.x, landPos.y, landPos.z);
                grabbed.setDeltaMovement(Vec3.ZERO);
                grabbed.fallDistance = 0.0F;
                this.releaseImmediately(false);
                return;
            }
        } else {
            // ==================== 6. 直接原地俯身温柔放回身前地面 ====================
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(45.0F);
            targetGrabPitch = -56.0F;
            targetGrabSquatPx = -4.2F;
            targetGrabRoll = -4.0F;
            desiredWorld = GiantessKinematics.modelPxToWorld(this, -4.5D, 1.4D, -10.5D);
            ikLerpAlpha = 0.20D;

            if (this.grabStateTicks >= 28) {
                if (grabbed != null) {
                    double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                            this.level(), this.rightGrabAnchorWorld.x, this.rightGrabAnchorWorld.z, this.getY(), scale);
                    grabbed.teleportTo(this.rightGrabAnchorWorld.x, groundY + 0.1D, this.rightGrabAnchorWorld.z);
                }
                this.releaseImmediately(false);
                return;
            }
        }

        // 平滑叠加抓取俯身弯腰 / 屈膝微蹲（双脚始终钉死在地面方块上，膝盖真实弯曲！）
        this.applyGrabBodyLean(targetGrabPitch, targetGrabRoll, targetGrabSquatPx, activelyWalkingForGrab);

        if (deferArmReachForTurn) {
            this.desiredRightArmIkWeight = Mth.lerp(0.25F, this.desiredRightArmIkWeight, 0.0F);
            if (this.desiredRightArmIkWeight < 0.01F) {
                this.desiredRightArmIkWeight = 0.0F;
            }
            return;
        }

        double effectivePelvisPx = this.getPelvisOffsetPx();
        if (this.smoothedIkTargetWorld == null) {
            this.smoothedIkTargetWorld = desiredWorld;
        } else {
            this.smoothedIkTargetWorld = this.smoothedIkTargetWorld.lerp(desiredWorld, ikLerpAlpha);
        }

        GiantessRigProportions rig = this.getRigProportions();
        Vec3 targetPxRaw = GiantessKinematics.worldToModelPx(this, this.smoothedIkTargetWorld);
        double pelvisPivotY = rig.torsoPivotY() + effectivePelvisPx;
        Vec3 targetPxUnshifted = new Vec3(targetPxRaw.x - this.getPelvisShiftXPx(), targetPxRaw.y, targetPxRaw.z);
        Vec3 targetInTorso = GiantessKinematics.inverseRotateAroundPelvis(
                targetPxUnshifted, pelvisPivotY, this.getTorsoPitchDeg(), this.getTorsoRollDeg());
        GiantessKinematics.ArmIKResult ik = GiantessKinematics.solveArm2BoneIK(
                new Vec3(-rig.shoulderX(), rig.shoulderY() + effectivePelvisPx, rig.shoulderZ()),
                targetInTorso, rig.armUpperLen(), rig.armLowerLen(), false);

        this.desiredRightArmIkWeight = Mth.lerp(0.30F, this.desiredRightArmIkWeight, armReachWeightTarget);
        this.desiredRightArmIkX = ik.upperRotXDeg();
        this.desiredRightArmIkY = ik.upperRotYDeg();
        this.desiredRightArmIkLowX = ik.lowerRotXDeg();
    }

    private void decayGrabBodyLean() {
        this.grabTorsoPitchDeg = Mth.lerp(0.28F, this.grabTorsoPitchDeg, 0.0F);
        this.grabTorsoRollDeg = Mth.lerp(0.28F, this.grabTorsoRollDeg, 0.0F);
        this.grabPelvisSquatPx = Mth.lerp(0.28F, this.grabPelvisSquatPx, 0.0F);
        if (Math.abs(this.grabTorsoPitchDeg) < 0.05F) {
            this.grabTorsoPitchDeg = 0.0F;
        }
        if (Math.abs(this.grabTorsoRollDeg) < 0.05F) {
            this.grabTorsoRollDeg = 0.0F;
        }
        if (Math.abs(this.grabPelvisSquatPx) < 0.02F) {
            this.grabPelvisSquatPx = 0.0F;
        }
        if (Math.abs(this.grabTorsoPitchDeg) > 0.05F || Math.abs(this.grabPelvisSquatPx) > 0.05F) {
            this.applyGrabBodyLean(0.0F, 0.0F, 0.0F, false);
        }
    }

    /**
     * 将抓取动作的俯身前倾、蓄力后仰与屈膝微蹲柔和叠加到全身骨骼（保持双脚踩实地面、左臂自然配重平衡）。
     */
    private void applyGrabBodyLean(float targetPitch, float targetRoll, float targetSquatPx, boolean walking) {
        this.grabTorsoPitchDeg = Mth.lerp(0.22F, this.grabTorsoPitchDeg, targetPitch);
        this.grabTorsoRollDeg = Mth.lerp(0.22F, this.grabTorsoRollDeg, targetRoll);
        this.grabPelvisSquatPx = Mth.lerp(0.22F, this.grabPelvisSquatPx, walking ? 0.0F : targetSquatPx);

        this.desiredTorsoPitch = Mth.clamp(this.desiredTorsoPitch + this.grabTorsoPitchDeg, -74.0F, 24.0F);
        this.desiredTorsoRoll = Mth.clamp(this.desiredTorsoRoll + this.grabTorsoRollDeg, -22.0F, 22.0F);

        // 俯身抓物时左臂自然微后张维持重心平衡
        if (!walking && this.grabTorsoPitchDeg < -12.0F && this.getGrabState() != GRAB_WINDUP_THROW) {
            float bendRatio = Mth.clamp((-this.grabTorsoPitchDeg - 12.0F) / 50.0F, 0.0F, 1.0F);
            this.desiredLeftArmWalkX = Mth.lerp(bendRatio, this.desiredLeftArmWalkX, -18.0F);
            this.desiredLeftArmWalkZ = Mth.lerp(bendRatio, this.desiredLeftArmWalkZ, -14.0F);
            this.desiredLeftArmWalkLowX = Mth.lerp(bendRatio, this.desiredLeftArmWalkLowX, 16.0F);
        }

        // 若正原地屈膝俯身，实时用 2-Bone Leg IK 保持双脚稳踩原地草面并自然弯曲膝盖！
        if (!walking && Math.abs(this.grabPelvisSquatPx) > 0.12F && this.getPosture() == POSTURE_STANDING) {
            GiantessRigProportions rig = this.getRigProportions();
            float newPelvisPx = Mth.clamp(this.getPelvisOffsetPx() + this.grabPelvisSquatPx, -7.8F, 0.0F);
            this.entityData.set(DATA_PELVIS_OFFSET_PX, newPelvisPx);
            double shiftX = this.getPelvisShiftXPx();
            double hipPivotY = rig.hipY() + newPelvisPx;

            Vec3 lFootWorld = this.gaitController.getLeftFootWorldPos();
            Vec3 rFootWorld = this.gaitController.getRightFootWorldPos();
            if (lFootWorld.lengthSqr() > 0.01D && rFootWorld.lengthSqr() > 0.01D) {
                Vec3 lFootPx = GiantessKinematics.worldToModelPx(this, lFootWorld);
                Vec3 rFootPx = GiantessKinematics.worldToModelPx(this, rFootWorld);
                GiantessKinematics.LegIKResult lIK = GiantessKinematics.solveLeg2BoneIK(
                        new Vec3(rig.hipX() + shiftX, hipPivotY, rig.hipZ()),
                        new Vec3(lFootPx.x, Math.max(0.0D, lFootPx.y), lFootPx.z),
                        rig.legUpperLen(), rig.legLowerLen(), true, 0.0F);
                GiantessKinematics.LegIKResult rIK = GiantessKinematics.solveLeg2BoneIK(
                        new Vec3(-rig.hipX() + shiftX, hipPivotY, rig.hipZ()),
                        new Vec3(rFootPx.x, Math.max(0.0D, rFootPx.y), rFootPx.z),
                        rig.legUpperLen(), rig.legLowerLen(), false, 0.0F);
                this.desiredLeftLegUpX = lIK.upperRotXDeg();
                this.desiredLeftLegUpY = lIK.upperRotYDeg();
                this.desiredLeftLegUpZ = lIK.upperRotZDeg();
                this.desiredLeftLegLowX = lIK.lowerRotXDeg();
                this.desiredRightLegUpX = rIK.upperRotXDeg();
                this.desiredRightLegUpY = rIK.upperRotYDeg();
                this.desiredRightLegUpZ = rIK.upperRotZDeg();
                this.desiredRightLegLowX = rIK.lowerRotXDeg();
            }
        }
    }

    private void syncGrabbedEntityPosition() {
        int state = this.getGrabState();
        if (state != GRAB_HOLDING && state != GRAB_PLACING && state != GRAB_PLACING_SHOULDER
                && state != GRAB_WALK_AND_PLACE
                && !(state == GRAB_WINDUP_THROW && this.grabSubPhase == 0)) {
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        if (grabbed == null || !grabbed.isAlive() || GiantessObbCollisionManager.isInThrowGrace(grabbed, this.getId())) {
            return;
        }

        Vec3 holdAnchor = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                ? this.rightPalmHoldAnchorWorld
                : this.rightGrabAnchorWorld.add(0.0D, 0.05D, 0.0D);
        double holdX = holdAnchor.x;
        double holdY = holdAnchor.y;
        double holdZ = holdAnchor.z;

        grabbed.setPos(holdX, holdY, holdZ);
        grabbed.setDeltaMovement(Vec3.ZERO);
        grabbed.fallDistance = 0.0F;
        if (!this.level().isClientSide) {
            grabbed.hurtMarked = true;
        }
    }

    private void updateAllSolidParts() {
        GiantessRigProportions rig = this.getRigProportions();
        double pelvisPx = this.getPelvisOffsetPx();
        double shiftX = this.getPelvisShiftXPx();
        double pelvisPivotY = rig.torsoPivotY() + pelvisPx;
        float torsoPitch = this.getTorsoPitchDeg();
        float torsoRoll = this.getTorsoRollDeg();

        // 计算右手掌心原始骨骼终点（用于伸手抓取接触判定）
        GiantessKinematics.LimbChainPx rightArmLocal = GiantessKinematics.solveLimbChain(
                new Vec3(-rig.shoulderX(), rig.shoulderY() + pelvisPx, rig.shoulderZ()),
                rig.armUpperLen(), rig.armLowerLen(),
                this.getRightArmIkUpperRotX(), this.getRightArmIkUpperRotY(),
                this.getRightArmUpperRotZ(), this.getRightArmIkLowerRotX());
        GiantessKinematics.LimbChainPx rightArm = transformLimbFromTorso(rightArmLocal, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.rightGrabAnchorWorld = GiantessKinematics.modelPxToWorld(this, rightArm.endPosPx());

        // 先重建全身 3D 旋转 OBB 刚体并登记活跃索引，再求解右手末端托举落点（彻底消除大体型手掌穿模与遮挡）
        this.obbRig.rebuild(this);
        GiantessObbCollisionManager.registerActiveGiantess(this);
        this.rightPalmHoldAnchorWorld = this.obbRig.computeRightPalmHoldAnchor(this, this.rightGrabAnchorWorld);
        this.lastOccupancy = GiantessObbCollisionManager.carryStandingEntities(this);
    }

    @Override
    public void remove(RemovalReason reason) {
        GiantessObbCollisionManager.unregisterActiveGiantess(this);
        FootstepSafetyAvoidance.clearEntityModeOverride(this.getUUID());
        if (reason.shouldDestroy() || reason == RemovalReason.CHANGED_DIMENSION) {
            GiantessRegistrySavedData.removeIfServer(this);
        } else {
            // 仅区块卸载时保留并更新最新坐标/外观快照，方便远距终端显示与远程传送
            GiantessRegistrySavedData.recordIfServer(this);
        }
        super.remove(reason);
    }

    private static GiantessKinematics.LimbChainPx transformLimbFromTorso(GiantessKinematics.LimbChainPx chain,
                                                                         double shiftX, double pelvisPivotY,
                                                                         float torsoPitchDeg, float torsoRollDeg) {
        Vec3 p0 = GiantessKinematics.rotateAroundPelvis(chain.pivotPx(), pelvisPivotY, torsoPitchDeg, torsoRollDeg)
                .add(shiftX, 0.0D, 0.0D);
        Vec3 p1 = GiantessKinematics.rotateAroundPelvis(chain.midJointPx(), pelvisPivotY, torsoPitchDeg, torsoRollDeg)
                .add(shiftX, 0.0D, 0.0D);
        Vec3 p2 = GiantessKinematics.rotateAroundPelvis(chain.endPosPx(), pelvisPivotY, torsoPitchDeg, torsoRollDeg)
                .add(shiftX, 0.0D, 0.0D);
        return new GiantessKinematics.LimbChainPx(p0, p1, p2);
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        float scale = this.getGiantessScale();
        double halfWidth = ColossalTerrainSampler.getCullingRadiusXZ(scale);
        double height = ColossalTerrainSampler.getCullingHeightY(scale);
        return new AABB(
                this.getX() - halfWidth,
                this.getY() - Math.max(4.0D, scale * 0.5D),
                this.getZ() - halfWidth,
                this.getX() + halfWidth,
                this.getY() + height,
                this.getZ() + halfWidth
        );
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        float scale = this.getGiantessScale();
        double viewDist = Math.min(
                ColossalTerrainSampler.getHorizonMaxRenderDist(scale),
                Math.max(512.0D, scale * 28.0D)
        );
        return distanceSqr < viewDist * viewDist;
    }

    @Override
    public int getHeadRotSpeed() {
        return Mth.clamp(Math.round(7.0F - this.getGiantessScale() * 0.09F), 2, 7);
    }

    @Override
    public int getMaxHeadXRot() {
        return 65;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "base_breath", 5, state -> state.setAndContinue(IDLE_ANIM)));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animCache;
    }

    // ==================== 大体型定制 AI 目标 ====================

    /**
     * 仅在水深淹过腰部时浮水，浅海涉水完全保持脚踏实地。
     */
    private static class GiantessDeepWaterFloatGoal extends Goal {
        private final GiantessDummyEntity giantess;

        public GiantessDeepWaterFloatGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.JUMP));
        }

        @Override
        public boolean canUse() {
            return this.giantess.getClimbState() == CLIMB_NONE
                    && this.giantess.isInWater()
                    && this.giantess.getFluidHeight(FluidTags.WATER) > this.giantess.getGiantessScale() * 0.85D;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            if (this.giantess.getRandom().nextFloat() < 0.8F) {
                this.giantess.getJumpControl().jump();
            }
        }
    }

    /**
     * 抓取专属移动目标：在伸手够不到玩家（GRAB_REACHING）或捧着玩家走向指定放下地点（GRAB_WALK_AND_PLACE 阶段 A）时，
     * 在标准 AI 周期内驱动完整宏观 A* 寻路与动量步态，确保移动丝滑不掉速。
     */
    private static class GiantessGrabMoveGoal extends Goal {
        private final GiantessDummyEntity giantess;

        public GiantessGrabMoveGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (this.giantess.getClimbState() != CLIMB_NONE || this.giantess.getPosture() != POSTURE_STANDING) {
                return false;
            }
            int st = this.giantess.getGrabState();
            if (st == GRAB_WALK_AND_PLACE && this.giantess.grabSubPhase == 0 && this.giantess.grabDestinationWorld != null) {
                return true;
            }
            if (st == GRAB_REACHING) {
                Entity target = this.giantess.getGrabbedEntity();
                if (target != null && target.isAlive()) {
                    double horizDist = Math.hypot(target.getX() - this.giantess.getX(), target.getZ() - this.giantess.getZ());
                    return horizDist > Math.max(4.5D, this.giantess.getGiantessScale() * 0.88D);
                }
            }
            return false;
        }

        @Override
        public boolean canContinueToUse() {
            return this.canUse();
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            int st = this.giantess.getGrabState();
            float scale = this.giantess.getGiantessScale();
            if (st == GRAB_WALK_AND_PLACE && this.giantess.grabSubPhase == 0 && this.giantess.grabDestinationWorld != null) {
                double placeReachDist = Mth.clamp(scale * 0.56D, 3.2D, 120.0D);
                this.giantess.getMacroLocomotion().stepToward(
                        this.giantess, this.giantess.grabDestinationWorld, placeReachDist * 0.82D, 1.0D, false);
            } else if (st == GRAB_REACHING) {
                Entity target = this.giantess.getGrabbedEntity();
                if (target != null && target.isAlive()) {
                    this.giantess.getMacroLocomotion().stepToward(
                            this.giantess, target.position(), Math.max(2.6D, scale * 0.56D), 1.0D, false);
                }
            }
        }
    }

    /**
     * 定点破坏移动目标：驱动巨大娘在接近/追踪阶段迈步或奔袭前往目标点/目标生物。
     */
    private static class GiantessDirectedAttackGoal extends Goal {
        private final GiantessDummyEntity giantess;

        public GiantessDirectedAttackGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            return this.giantess.getGrabState() == GRAB_IDLE
                    && this.giantess.getClimbState() == CLIMB_NONE
                    && this.giantess.getPosture() == POSTURE_STANDING
                    && this.giantess.directedAttackController.isApproaching();
        }

        @Override
        public boolean canContinueToUse() {
            return this.canUse();
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            Vec3 target = this.giantess.directedAttackController.getActiveTargetPos();
            float scale = this.giantess.getGiantessScale();
            double stopDist = this.giantess.directedAttackController.getApproachStopDistance(scale);
            this.giantess.getMacroLocomotion().stepToward(
                    this.giantess, target, stopDist, 1.12D, false);
        }
    }

    /**
     * 指令定点移动目标（/gtsandbox goto）：用宏观运动引擎大步跨海翻山走到指定坐标。
     */
    private static class GiantessGotoGoal extends Goal {
        private final GiantessDummyEntity giantess;

        public GiantessGotoGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            return this.giantess.getGrabState() == GRAB_IDLE
                    && this.giantess.getClimbState() == CLIMB_NONE
                    && this.giantess.commandGotoTarget != null;
        }

        @Override
        public boolean canContinueToUse() {
            return this.canUse();
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            Vec3 target = this.giantess.commandGotoTarget;
            if (target == null) {
                return;
            }
            double stopDist = Math.max(3.0D, this.giantess.getGiantessScale() * 0.25D);
            boolean stillMoving = this.giantess.getMacroLocomotion().stepToward(
                    this.giantess, target, stopDist, 1.0D, false);
            if (!stillMoving) {
                this.giantess.commandIdleHoldTicks = COMMAND_IDLE_HOLD_TICKS;
                this.giantess.clearCommandGotoTarget();
            }
        }
    }

    /**
     * 跟随玩家目标（/gtsandbox follow）：采用宏观粗网格寻路 + 涉水跨坡，不再卡死在沙滩或小坡前。
     */
    private static class GiantessFollowPlayerGoal extends Goal {
        private final GiantessDummyEntity giantess;

        public GiantessFollowPlayerGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (this.giantess.getGrabState() != GRAB_IDLE
                    || this.giantess.getClimbState() != CLIMB_NONE
                    || this.giantess.getPosture() != POSTURE_STANDING
                    || this.giantess.isDirectedAttackActive()
                    || this.giantess.commandGotoTarget != null) {
                return false;
            }
            Player target = this.giantess.getFollowPlayer();
            if (target == null || !target.isAlive() || target.isSpectator()) {
                return false;
            }
            double stopDist = Math.max(6.0D, this.giantess.getGiantessScale() * 0.72D);
            return this.giantess.distanceToSqr(target) > stopDist * stopDist;
        }

        @Override
        public boolean canContinueToUse() {
            if (this.giantess.getGrabState() != GRAB_IDLE
                    || this.giantess.getClimbState() != CLIMB_NONE
                    || this.giantess.getPosture() != POSTURE_STANDING
                    || this.giantess.isDirectedAttackActive()
                    || this.giantess.commandGotoTarget != null) {
                return false;
            }
            Player target = this.giantess.getFollowPlayer();
            if (target == null || !target.isAlive() || target.isSpectator()) {
                return false;
            }
            double stopDist = Math.max(5.0D, this.giantess.getGiantessScale() * 0.60D);
            return this.giantess.distanceToSqr(target) > stopDist * stopDist;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            Player target = this.giantess.getFollowPlayer();
            if (target == null) {
                return;
            }
            float lookSpeed = Mth.clamp(7.0F - this.giantess.getGiantessScale() * 0.09F, 2.2F, 7.0F);
            this.giantess.getLookControl().setLookAt(target, lookSpeed, lookSpeed);
            double stopDist = Math.max(5.0D, this.giantess.getGiantessScale() * 0.60D);
            this.giantess.getMacroLocomotion().stepToward(
                    this.giantess, target.position(), stopDist, 1.0D);
        }
    }

    /**
     * 大体型宏观漫步目标：替代原版小体格随机寻路，按体型等比挑选 1.5x ~ 4.0x 身高外的目标大步漫步。
     */
    private static class GiantessMacroWanderGoal extends Goal {
        private final GiantessDummyEntity giantess;
        @Nullable
        private Vec3 wanderTarget = null;
        private int moveTicks = 0;
        private int cooldownTicks = 40;

        public GiantessMacroWanderGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            return this.giantess.getGrabState() == GRAB_IDLE
                    && this.giantess.getClimbState() == CLIMB_NONE
                    && this.giantess.getPosture() == POSTURE_STANDING
                    && !this.giantess.isFollowingPlayer()
                    && !this.giantess.isDirectedAttackActive()
                    && this.giantess.commandGotoTarget == null
                    && this.giantess.commandIdleHoldTicks <= 0
                    && this.tickCooldownReady();
        }

        private boolean tickCooldownReady() {
            if (this.cooldownTicks > 0) {
                this.cooldownTicks--;
                return false;
            }
            Level level = this.giantess.level();
            float scale = this.giantess.getGiantessScale();
            double maxWanderDist = ColossalTerrainSampler.isColossal(scale) ? 240.0D : Math.min(260.0D, scale * 4.8D);
            double minWanderDist = Math.min(maxWanderDist * 0.45D, Math.max(8.0D, scale * 1.2D));

            // 最多尝试 4 个方向，并优先收束到已加载区块内，避免 100x~500x 漫步越出服务端视距触发同步生区块
            for (int attempt = 0; attempt < 4; attempt++) {
                double angle = this.giantess.getRandom().nextDouble() * Mth.TWO_PI;
                double rawDist = minWanderDist + this.giantess.getRandom().nextDouble()
                        * Math.max(4.0D, maxWanderDist - minWanderDist);
                double dist = rawDist;
                for (int shrink = 0; shrink < 3; shrink++) {
                    double tx = this.giantess.getX() + Math.cos(angle) * dist;
                    double tz = this.giantess.getZ() + Math.sin(angle) * dist;
                    if (ColossalTerrainSampler.isChunkLoadedAt(level, tx, tz)) {
                        double ty = GiantessMacroLocomotion.sampleSolidGroundY(
                                level, tx, tz, this.giantess.getY(), scale);
                        this.wanderTarget = new Vec3(tx, ty, tz);
                        // 日常长距漫步时约 45% 概率欢快小跑一段（仅 B 类日常直立跑）
                        this.giantess.wanderJogging = dist > Math.min(140.0D, scale * 2.8D)
                                && this.giantess.getRandom().nextFloat() < 0.45F;
                        this.moveTicks = 0;
                        return true;
                    }
                    dist *= 0.55D;
                    if (dist < 12.0D) {
                        break;
                    }
                }
            }
            this.cooldownTicks = 40;
            return false;
        }

        @Override
        public boolean canContinueToUse() {
            return this.giantess.getGrabState() == GRAB_IDLE
                    && this.giantess.getClimbState() == CLIMB_NONE
                    && this.giantess.getPosture() == POSTURE_STANDING
                    && !this.giantess.isFollowingPlayer()
                    && !this.giantess.isDirectedAttackActive()
                    && this.giantess.commandGotoTarget == null
                    && this.giantess.commandIdleHoldTicks <= 0
                    && this.wanderTarget != null
                    && this.moveTicks < 240;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            if (this.wanderTarget == null) {
                return;
            }
            this.moveTicks++;
            // 随机漫步时若遇到陡坡卡住（>= 18 tick 推不动），果断放弃该漫步点原地站稳，绝不在斜坡上死磕倒脚！
            if (this.giantess.getMacroLocomotion().getStuckTicks() >= 18) {
                this.wanderTarget = null;
                this.cooldownTicks = 100 + this.giantess.getRandom().nextInt(100);
                this.giantess.setDeltaMovement(0.0D, Math.min(this.giantess.getDeltaMovement().y, 0.0D), 0.0D);
                return;
            }
            double stopDist = Math.max(3.5D, this.giantess.getGiantessScale() * 0.35D);
            boolean moving = this.giantess.getMacroLocomotion().stepToward(
                    this.giantess, this.wanderTarget, stopDist, this.giantess.wanderJogging ? 0.92D : 0.72D, true);
            if (!moving) {
                this.wanderTarget = null;
                this.giantess.wanderJogging = false;
                this.cooldownTicks = 80 + this.giantess.getRandom().nextInt(100);
            }
        }

        @Override
        public void stop() {
            this.wanderTarget = null;
            this.giantess.wanderJogging = false;
            this.cooldownTicks = 60 + this.giantess.getRandom().nextInt(80);
        }
    }
}
