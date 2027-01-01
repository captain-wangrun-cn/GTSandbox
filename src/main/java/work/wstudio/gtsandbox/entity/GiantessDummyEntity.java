package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
import net.minecraft.world.damagesource.DamageSource;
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
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import work.wstudio.gtsandbox.api.GtsandboxAddonEvents;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueDispatcher;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueTrigger;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSlot;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.item.GiantessSpawnEggItem;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.GiantessPhysicsEvents;
import work.wstudio.gtsandbox.physics.OrientedBox;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.GiantessRegistrySavedData;
import work.wstudio.gtsandbox.world.GiantessStompFeedback;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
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
    private static final double MAX_VANILLA_HEALTH_CAP = 1024.0D; // MC 1.20.1 generic.max_health 原版上限
    private static final double HEALTH_SCALE_FACTOR = 45.0D;      // 平方根血量曲线系数

    public static final float DEFAULT_FOOTSTEP_SOUND_SCALE = 1.0F;
    public static final float MIN_FOOTSTEP_SOUND_SCALE = 0.0F;
    public static final float MAX_FOOTSTEP_SOUND_SCALE = 5.0F;

    public static final String MODEL_DUMMY = "dummy";
    public static final String MODEL_ANIME = "anime";
    public static final String MODEL_SHALIN = "shalin";
    public static final String MODEL_SHALIN_BASE = "shalin_base";
    public static final String DEFAULT_MODEL_PRESET = MODEL_DUMMY;
    public static final String[] MODEL_PRESETS = {MODEL_DUMMY};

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
    public static final int GRAB_THROW_AIM = 7;

    private static final int PENDING_NONE = 0;
    private static final int PENDING_PLACE_BODY = 1;
    private static final int PENDING_PLACE_WORLD = 2;
    private static final int PENDING_THROW_AIM = 3;

    private static final int GENTLE_LANDING_SAFE_TICKS = 160;
    private static final int FULL_BODY_PLACE_GRACE_TICKS = 50;
    private static final int SHIFT_DROP_ARM_GRACE_TICKS = 25;
    private static final int GRAB_HOLD_LIFT_MIN_TICKS = 16;
    private static final int GRAB_HOLD_LIFT_MAX_TICKS = 26;
    private static final int GRAB_PLACE_DESCEND_GUIDE_TICKS = 28;
    private static final int GRAB_PLACE_DESCEND_MAX_TICKS = 95;
    private static final int GRAB_REPOSITION_DURATION_TICKS = 28;
    private static final int GRAB_STALL_REPOSITION_TICKS = 20;
    private static final int GRAB_REACH_HARD_TIMEOUT_TICKS = 520;
    private static final int GRAB_REACH_STALL_TIMEOUT_TICKS = 240;
    private static final int THROW_SAFE_TRACK_TICKS = 460;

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
    private static final EntityDataAccessor<Boolean> DATA_INCAPACITATED =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> DATA_GRAB_STATE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_GRAB_SUB_PHASE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_GRAB_SINGLE_HAND =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_PLACE_GUIDE_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_PLACE_GUIDE_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_PLACE_GUIDE_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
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
    private static final EntityDataAccessor<Float> DATA_PELVIS_SHIFT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_PELVIS_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_PELVIS_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_PELVIS_ROLL =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_TORSO_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_HEAD_ROLL =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_FOOT_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_FOOT_ROLL =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_FOOT_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_FOOT_ROLL =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_FOOT_ACTION_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_FOOT_ACTION_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_HAND_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_HAND_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_HAND_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_HAND_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_HAND_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_HAND_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_BREAST_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_BREAST_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_BREAST_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_VULVA_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_VULVA_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_VULVA_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_VULVA_LEFT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_VULVA_RIGHT_Z =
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
    private static final EntityDataAccessor<Float> DATA_LEFT_FOOT_GROUND_W =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_FOOT_GROUND_W =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_FOOT_SWING_PITCH =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_FOOT_SWING_PITCH =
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
    private static final EntityDataAccessor<Float> DATA_DIRECTED_TARGET_YAW =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Optional<UUID>> DATA_OWNER_UUID =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Boolean> DATA_FOLLOWING =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_FOOTSTEP_SOUND_SCALE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    private static final int COMMAND_IDLE_HOLD_TICKS = 400;     // 指令过来后暂缓自主漫步/乱看 20 秒

    private static final RawAnimation IDLE_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.idle");

    private final AnimatableInstanceCache animCache = GeckoLibUtil.createInstanceCache(this);
    private final BipedalGaitController gaitController = new BipedalGaitController();
    private final GiantessMacroLocomotion macroLocomotion = new GiantessMacroLocomotion();
    private final GiantessClimbController climbController = new GiantessClimbController();
    private final GiantessPostureController postureController = new GiantessPostureController();
    private final GiantessDirectedAttackController directedAttackController = new GiantessDirectedAttackController();
    private final GiantessActionPlayer actionPlayer = new GiantessActionPlayer();
    private final GiantessActionPlayer.LayerState actionLayerState = new GiantessActionPlayer.LayerState();
    private final GiantessObbRig obbRig = new GiantessObbRig();
    private GiantessRigProportions cachedRigProportions = GiantessRigProportions.STANDARD;
    private GiantessObbCollisionManager.OccupancyInfo lastOccupancy = GiantessObbCollisionManager.OccupancyInfo.EMPTY;
    @Nullable
    private GiantessClientPoseSmoother clientPoseSmoother = null;
    private boolean clientPreviewDummy = false;
    private boolean clientBodyYawInitialized = false;

    // 服务端状态机与导航目标
    private int grabStateTicks = 0;
    private int grabSubPhase = 0;
    private int throwWindupTicks = 0;
    private int grabStallTicks = 0;
    private int grabTimeoutTicks = 0;
    private double grabBestHandDist = Double.POSITIVE_INFINITY;
    private int grabRepositionTicks = 0;
    private int grabLeftPlatformTicks = 0;
    private int grabPlatformTicks = 0;
    private boolean pendingHoldingPlatformSnap = false;
    private boolean wasGrabHoldPinned = false;
    private static final int GRAB_RESTORE_MAX_WAIT_TICKS = 2400; // 存档重载后等待玩家重连恢复抓握上限（120 秒）
    @Nullable
    private UUID pendingRestoreGrabUuid = null;
    @Nullable
    private String pendingRestoreGrabName = null;
    private boolean pendingRestoreSingleHand = false;
    private float pendingRestoreLockedYaw = 0.0F;
    private int pendingRestoreGrabTicks = 0;
    private float lockedGrabBodyYaw = 0.0F;
    private int pendingGrabFollowup = PENDING_NONE;
    private boolean grabUseSingleRightHand = false;
    private boolean grabIsBodyPlacement = false;
    @Nullable
    private String grabTargetBodyPartId = null;
    @Nullable
    private Vec3 grabTargetBodyLocalOffset = null;
    @Nullable
    private Vec3 grabResolvedSafePos = null;
    private boolean grabHasDirectionalThrow = false;
    @Nullable
    private Vec3 grabDirectionalThrowVel = null;
    private float grabThrowPower = 1.0F;
    private boolean grabThrowWindmillActive = false;
    private float grabTorsoPitchDeg = 0.0F;
    private float grabTorsoRollDeg = 0.0F;
    private float grabPelvisSquatPx = 0.0F;
    private boolean grabChasingTarget = false;
    private boolean grabBackingOffTarget = false;
    @Nullable
    private Vec3 grabDestinationWorld = null;
    @Nullable
    private UUID thrownSafeUuid = null;
    private int thrownSafeTicks = 0;
    @Nullable
    private UUID gentleLandingSafeUuid = null;
    private int gentleLandingSafeTicks = 0;
    private int gentleLandingGroundedTicks = 0;
    @Nullable
    private Vec3 thrownTargetLanding = null;    // 预计落点（与真实弹道同源）
    private boolean thrownFallArmed = false;    // 进入落点平面范围且开始下降后置为 true
    private double thrownStartFallY = 0.0D;     // 开始计摔伤时的玩家高度
    private double thrownPrevY = 0.0D;          // 上一 tick 服务端记录的玩家 Y（不依赖失真的 ServerPlayer.deltaMovement）
    @Nullable
    private Vec3 smoothedIkTargetWorld = null;
    @Nullable
    private Vec3 smoothedLeftIkTargetWorld = null;
    private Vec3 leftGrabAnchorWorld = Vec3.ZERO;
    private Vec3 rightGrabAnchorWorld = Vec3.ZERO;
    private Vec3 leftPalmHoldAnchorWorld = Vec3.ZERO;
    private Vec3 rightPalmHoldAnchorWorld = Vec3.ZERO;
    private Vec3 twoHandHoldAnchorWorld = Vec3.ZERO;
    private float appliedScale = -1.0F;
    private float footstepSoundScale = DEFAULT_FOOTSTEP_SOUND_SCALE;
    private boolean postureSettleImpactPending = false;
    private int bodySweepForceTicks = 0;
    @Nullable
    private UUID ownerUuid = null;
    private boolean storyProtagonist = false;
    private final GiantessSurvivalGuard survivalGuard = new GiantessSurvivalGuard();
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

        /**
         * 承重支撑腿专用无超调一阶指数追踪：消除骨盆移动而支撑腿滞后引发的滑步发漂，并保留末速度平滑衔接抬脚。
         */
        float stepStance(float target, float alpha, float maxDegPerTick) {
            float delta = Mth.clamp((target - this.value) * alpha, -maxDegPerTick, maxDegPerTick);
            this.value += delta;
            this.velocity = delta;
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
    private boolean desiredLeftFootGrounded = true;
    private boolean desiredRightFootGrounded = true;
    private float desiredLeftFootGroundW = 1.0F;
    private float desiredRightFootGroundW = 1.0F;
    private float desiredLeftFootSwingPitch = 0.0F;
    private float desiredRightFootSwingPitch = 0.0F;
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
        this.entityData.define(DATA_INCAPACITATED, false);
        this.entityData.define(DATA_OWNER_UUID, Optional.empty());
        this.entityData.define(DATA_FOLLOWING, false);
        this.entityData.define(DATA_FOOTSTEP_SOUND_SCALE, DEFAULT_FOOTSTEP_SOUND_SCALE);
        this.entityData.define(DATA_GRAB_STATE, GRAB_IDLE);
        this.entityData.define(DATA_GRAB_SUB_PHASE, 0);
        this.entityData.define(DATA_GRAB_SINGLE_HAND, false);
        this.entityData.define(DATA_PLACE_GUIDE_X, Float.NaN);
        this.entityData.define(DATA_PLACE_GUIDE_Y, Float.NaN);
        this.entityData.define(DATA_PLACE_GUIDE_Z, Float.NaN);
        this.entityData.define(DATA_GRABBED_ID, -1);
        this.entityData.define(DATA_CLIMB_STATE, CLIMB_NONE);
        this.entityData.define(DATA_TORSO_PITCH, 0.0F);
        this.entityData.define(DATA_TORSO_ROLL, 0.0F);
        this.entityData.define(DATA_PELVIS_SHIFT_X, 0.0F);
        this.entityData.define(DATA_PELVIS_SHIFT_Z, 0.0F);
        this.entityData.define(DATA_PELVIS_PITCH, 0.0F);
        this.entityData.define(DATA_PELVIS_YAW, 0.0F);
        this.entityData.define(DATA_PELVIS_ROLL, 0.0F);
        this.entityData.define(DATA_TORSO_YAW, 0.0F);
        this.entityData.define(DATA_HEAD_ROLL, 0.0F);
        this.entityData.define(DATA_LEFT_FOOT_YAW, 0.0F);
        this.entityData.define(DATA_LEFT_FOOT_ROLL, 0.0F);
        this.entityData.define(DATA_RIGHT_FOOT_YAW, 0.0F);
        this.entityData.define(DATA_RIGHT_FOOT_ROLL, 0.0F);
        this.entityData.define(DATA_LEFT_FOOT_ACTION_PITCH, 0.0F);
        this.entityData.define(DATA_RIGHT_FOOT_ACTION_PITCH, 0.0F);
        this.entityData.define(DATA_LEFT_HAND_X, 0.0F);
        this.entityData.define(DATA_LEFT_HAND_Y, 0.0F);
        this.entityData.define(DATA_LEFT_HAND_Z, 0.0F);
        this.entityData.define(DATA_RIGHT_HAND_X, 0.0F);
        this.entityData.define(DATA_RIGHT_HAND_Y, 0.0F);
        this.entityData.define(DATA_RIGHT_HAND_Z, 0.0F);
        this.entityData.define(DATA_BREAST_X, 0.0F);
        this.entityData.define(DATA_BREAST_Y, 0.0F);
        this.entityData.define(DATA_BREAST_Z, 0.0F);
        this.entityData.define(DATA_VULVA_X, 0.0F);
        this.entityData.define(DATA_VULVA_Y, 0.0F);
        this.entityData.define(DATA_VULVA_Z, 0.0F);
        this.entityData.define(DATA_VULVA_LEFT_Z, 0.0F);
        this.entityData.define(DATA_VULVA_RIGHT_Z, 0.0F);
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
        this.entityData.define(DATA_LEFT_FOOT_GROUND_W, 1.0F);
        this.entityData.define(DATA_RIGHT_FOOT_GROUND_W, 1.0F);
        this.entityData.define(DATA_LEFT_FOOT_SWING_PITCH, 0.0F);
        this.entityData.define(DATA_RIGHT_FOOT_SWING_PITCH, 0.0F);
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
        this.entityData.define(DATA_DIRECTED_TARGET_YAW, Float.NaN);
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
        tag.put("ActionPlayer", this.actionPlayer.saveToNbt());
        tag.putBoolean("StoryProtagonist", this.storyProtagonist);
        tag.putBoolean("Incapacitated", this.isIncapacitated());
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
        int saveGrabState = this.getGrabState();
        Entity saveGrabbed = this.getGrabbedEntity();
        boolean activelyHolding = saveGrabState == GRAB_HOLDING
                || saveGrabState == GRAB_THROW_AIM
                || saveGrabState == GRAB_PLACING
                || saveGrabState == GRAB_PLACING_SHOULDER
                || saveGrabState == GRAB_WALK_AND_PLACE
                || (saveGrabState == GRAB_WINDUP_THROW && this.grabSubPhase == 0);
        if (activelyHolding && saveGrabbed != null && saveGrabbed.isAlive()) {
            tag.putBoolean("GrabHoldSaved", true);
            tag.putUUID("GrabbedEntityUUID", saveGrabbed.getUUID());
            boolean singleHand = this.isGrabSingleHand()
                    || saveGrabState == GRAB_THROW_AIM
                    || saveGrabState == GRAB_WINDUP_THROW;
            tag.putBoolean("GrabSingleHand", singleHand);
            tag.putFloat("GrabLockedYaw", this.lockedGrabBodyYaw);
            if (saveGrabbed instanceof Player savePlayer) {
                tag.putString("GrabbedPlayerName", savePlayer.getGameProfile().getName());
            }
        } else if (this.pendingRestoreGrabTicks > 0
                && (this.pendingRestoreGrabUuid != null || this.pendingRestoreGrabName != null)) {
            tag.putBoolean("GrabHoldSaved", true);
            if (this.pendingRestoreGrabUuid != null) {
                tag.putUUID("GrabbedEntityUUID", this.pendingRestoreGrabUuid);
            }
            tag.putBoolean("GrabSingleHand", this.pendingRestoreSingleHand);
            tag.putFloat("GrabLockedYaw", this.pendingRestoreLockedYaw);
            if (this.pendingRestoreGrabName != null && !this.pendingRestoreGrabName.isBlank()) {
                tag.putString("GrabbedPlayerName", this.pendingRestoreGrabName);
            }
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
        if (tag.contains("ActionPlayer", Tag.TAG_COMPOUND)) {
            this.actionPlayer.loadFromNbt(tag.getCompound("ActionPlayer"));
        }
        this.storyProtagonist = tag.getBoolean("StoryProtagonist");
        this.setIncapacitated(tag.getBoolean("Incapacitated"));
        if (tag.hasUUID("OwnerUUID")) {
            this.ownerUuid = tag.getUUID("OwnerUUID");
        } else {
            this.ownerUuid = null;
        }
        this.syncOwnerData();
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
        this.syncFollowingData();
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
        if (tag.getBoolean("GrabHoldSaved")) {
            this.pendingRestoreGrabUuid = tag.hasUUID("GrabbedEntityUUID")
                    ? tag.getUUID("GrabbedEntityUUID") : null;
            String savedGrabName = tag.contains("GrabbedPlayerName", Tag.TAG_STRING)
                    ? tag.getString("GrabbedPlayerName") : "";
            this.pendingRestoreGrabName = savedGrabName.isBlank() ? null : savedGrabName;
            this.pendingRestoreSingleHand = tag.getBoolean("GrabSingleHand");
            this.pendingRestoreLockedYaw = tag.contains("GrabLockedYaw")
                    ? tag.getFloat("GrabLockedYaw") : this.yBodyRot;
            this.pendingRestoreGrabTicks = GRAB_RESTORE_MAX_WAIT_TICKS;
        } else {
            this.clearPendingGrabRestore();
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
            this.syncOwnerData();
        }
        return super.finalizeSpawn(level, difficulty, reason, spawnData, dataTag);
    }

    private void syncOwnerData() {
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_OWNER_UUID, Optional.ofNullable(this.ownerUuid));
        }
    }

    private void syncFollowingData() {
        if (!this.level().isClientSide) {
            boolean following = this.followPlayerUuid != null
                    || (this.followPlayerName != null && !this.followPlayerName.isBlank());
            this.entityData.set(DATA_FOLLOWING, following);
        }
    }

    @Nullable
    public UUID getOwnerUuid() {
        return this.level().isClientSide
                ? this.entityData.get(DATA_OWNER_UUID).orElse(null)
                : this.ownerUuid;
    }

    public void setOwnerUuid(@Nullable UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
        this.syncOwnerData();
    }

    public boolean hasOwner() {
        return this.getOwnerUuid() != null;
    }

    public boolean isOwner(@Nullable Entity entity) {
        UUID owner = this.getOwnerUuid();
        return owner != null && entity != null && owner.equals(entity.getUUID());
    }

    public void assignOwnerIfAbsent(@Nullable Player player) {
        if (this.ownerUuid == null && player != null) {
            this.ownerUuid = player.getUUID();
            this.syncOwnerData();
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
                        this.onHeavyGroundLanding(landingFall, Math.abs(vy));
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
        float clamped = Mth.clamp(multiplier, MIN_FOOTSTEP_SOUND_SCALE, MAX_FOOTSTEP_SOUND_SCALE);
        this.footstepSoundScale = clamped;
        this.entityData.set(DATA_FOOTSTEP_SOUND_SCALE, clamped);
    }

    public float getFootstepSoundScale() {
        return this.level().isClientSide
                ? this.entityData.get(DATA_FOOTSTEP_SOUND_SCALE)
                : this.footstepSoundScale;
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
            this.setRigProportions(GiantessModelCatalog.getRigProportions(normalized));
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

    /** 返回步伐模式显示名的本地化键。 */
    public static String getPaceModeTranslationKey(int mode) {
        return switch (Mth.clamp(mode, PACE_AUTO, PACE_STRIDE_RUN)) {
            case PACE_WALK -> "gtsandbox.pace.walk";
            case PACE_JOG -> "gtsandbox.pace.jog";
            case PACE_STRIDE_RUN -> "gtsandbox.pace.stride_run";
            default -> "gtsandbox.pace.auto";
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
            if (!this.level().isClientSide) {
                GiantessDialogueDispatcher.tryTrigger(
                        this, this.getModelPreset(), this.resolveDialoguePlayer(), GiantessDialogueTrigger.POSTURE_CHANGE);
            }
        }
        if (clamped != POSTURE_STANDING) {
            if (!this.level().isClientSide && this.getGrabState() != GRAB_IDLE) {
                this.preserveHoldOrCancelUnheld();
            }
            this.stopCurrentPathAndActions();
            if (this.climbController.isClimbing()) {
                this.finishMantleClimb();
            }
            if (clamped != prev && !this.level().isClientSide) {
                this.postureSettleImpactPending = true;
                this.bodySweepForceTicks = 18;
            }
        } else if (prev != POSTURE_STANDING && !this.level().isClientSide) {
            if (this.getGrabState() != GRAB_IDLE) {
                this.preserveHoldOrCancelUnheld();
            }
            this.entityData.set(DATA_EYES_CLOSED, false);
            this.postureController.reset();
            this.gaitController.riseFromPosture(this);
            this.postureSettleImpactPending = false;
            this.bodySweepForceTicks = 14;
        }
    }

    public boolean areEyesClosed() {
        if (this.clientPreviewDummy) {
            return this.getPosture() == POSTURE_CURL_SLEEP
                    && this.getClientPoseSmoother().get(GiantessClientPoseSmoother.CH_TORSO_ROLL) > 42.0F;
        }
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

    /** 视觉低头看人时的温和前倾躯干补偿角（度，负值为前倾俯身） */
    private float visionLeanTorsoPitchDeg = 0.0F;
    /** 视觉互动时的灵动好奇歪头角（度，正/负左右微歪） */
    private float visionCuriousHeadRollDeg = 0.0F;

    /**
     * 判断当前是否应抑制主动转头盯人：
     * 仅在玩家站在头顶/肩上/身上、正在攀爬躯体，或紧贴脸部/头顶上方时稳住头部防穿模掀人；
     * 站在地面脚边的玩家不再锁死头部，允许巨娘温柔低头俯身看玩家（脚部防扫人由 {@link #isBodyTurnSuppressedByNearbyPlayer()} 独立负责）。
     */
    public boolean isHeadLookSuppressed() {
        if (this.hasPlayerOnHead() || this.hasPlayerOnShoulder() || this.lastOccupancy.playerOnBody()) {
            return true;
        }
        if (!this.obbRig.isInitialized()) {
            return false;
        }
        List<? extends Player> players = this.level().players();
        if (players.isEmpty()) {
            return false;
        }
        float scale = this.getGiantessScale();
        OrientedBox headBox = this.findHeadObb();
        double headSafeRadSq = Math.pow(Math.max(1.8D, scale * 0.34D), 2.0D);
        for (Player p : players) {
            if (!p.isAlive() || p.isSpectator()) {
                continue;
            }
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

    /**
     * 判断玩家处于脚边警戒区（与 {@link GiantessVisionSystem} 的脚下判定对齐）时，
     * 是否应禁止身体/双脚原地跟随转身（允许头部柔和低头注视，但绝不转髋扫脚跟动）。
     */
    private boolean isBodyTurnSuppressedByNearbyPlayer() {
        if (this.isHeadLookSuppressed()) {
            return true;
        }
        if (!this.obbRig.isInitialized()) {
            return false;
        }
        List<? extends Player> players = this.level().players();
        if (players.isEmpty()) {
            return false;
        }
        float scale = this.getGiantessScale();
        double minY = this.getY() - 2.5D;
        double maxY = this.getY() + Math.max(3.5D, scale * 0.65D);
        double underfootRadSq = Math.pow(Math.max(2.6D, scale * 0.58D), 2.0D);
        double footPad = Math.max(1.5D, scale * 0.16D);
        for (Player p : players) {
            if (!p.isAlive() || p.isSpectator()) {
                continue;
            }
            if (p.getY() < minY || p.getY() > maxY) {
                continue;
            }
            double fdx = p.getX() - this.getX();
            double fdz = p.getZ() - this.getZ();
            if (fdx * fdx + fdz * fdz <= underfootRadSq) {
                return true;
            }
            if (this.isPointNearFootObb(p.position(), footPad)) {
                return true;
            }
        }
        return false;
    }

    private boolean isPointNearFootObb(Vec3 point, double horizontalPad) {
        for (OrientedBox box : this.obbRig.getCurrentBoxes()) {
            if (box.region != OrientedBox.BodyRegion.FOOT) {
                continue;
            }
            if (box.broadPhase.inflate(horizontalPad, 1.2D, horizontalPad).contains(point)) {
                return true;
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
            this.updateMaxHealthForScale(scale);
        }
    }

    /**
     * 按体型缩放计算最大生命值（平方根曲线覆盖 1.5x~500x 全预设范围，且不突破原版 1024 上限）：
     * 1.5x≈55、10x≈142、50x≈318、100x≈450、250x≈712、500x≈1006。
     */
    public static double calculateMaxHealthForScale(float scale) {
        float clampedScale = Mth.clamp(scale, MIN_SCALE, MAX_SCALE);
        double scaledHealth = Math.round(Math.sqrt(clampedScale) * HEALTH_SCALE_FACTOR);
        return Mth.clamp(scaledHealth, 20.0D, MAX_VANILLA_HEALTH_CAP);
    }

    private void updateMaxHealthForScale(float scale) {
        AttributeInstance healthAttr = this.getAttribute(Attributes.MAX_HEALTH);
        if (healthAttr == null) {
            return;
        }
        double oldMaxHealth = healthAttr.getValue();
        double targetMaxHealth = calculateMaxHealthForScale(scale);
        if (Math.abs(healthAttr.getBaseValue() - targetMaxHealth) < 1.0E-3D) {
            return;
        }
        float currentHealth = this.getHealth();
        healthAttr.setBaseValue(targetMaxHealth);
        if (oldMaxHealth > 0.0D && currentHealth > 0.0F) {
            // 按比例同步当前生命值，避免放大变残血或缩小时血量溢出
            float healthRatio = Mth.clamp((float) (currentHealth / oldMaxHealth), 0.0F, 1.0F);
            this.setHealth(Math.max(1.0F, (float) (targetMaxHealth * healthRatio)));
        } else if (currentHealth > targetMaxHealth) {
            this.setHealth((float) targetMaxHealth);
        }
    }

    private float getPostureHeightMultiplier() {
        if (this.isIncapacitated()) {
            return 0.42F;
        }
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

    @Override
    public void push(Entity entity) {
    }

    @Override
    public void push(double x, double y, double z) {
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, calculateMaxHealthForScale(DEFAULT_SCALE))
                .add(Attributes.MOVEMENT_SPEED, 0.30D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 256.0D);
    }

    // ==================== 步态与 IK 同步访问器 ====================

    public int getGrabState() {
        return this.entityData.get(DATA_GRAB_STATE);
    }

    public int getGrabSubPhase() {
        return this.level().isClientSide ? this.entityData.get(DATA_GRAB_SUB_PHASE) : this.grabSubPhase;
    }

    private void setGrabSubPhase(int subPhase) {
        this.grabSubPhase = subPhase;
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_GRAB_SUB_PHASE, subPhase);
        }
    }

    public boolean isGrabSingleHand() {
        return this.entityData.get(DATA_GRAB_SINGLE_HAND);
    }

    private void setGrabSingleHand(boolean singleHand) {
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_GRAB_SINGLE_HAND, singleHand);
        }
    }

    /**
     * 判断当前是否正处于「捧持状态下执行高动态全身动作」或「单手抓起」期间（踩踏/连踩/掌拍/趴卧/蜷缩）。
     * 这些阶段双手会剧烈起伏或仅单手握持，双端统一切换为稳固托持以杜绝意外掉落，
     * 动作结束后（双手捧持态）自动平滑交还自由走动掌台。
     */
    public boolean isGrabHoldPinnedByAction() {
        if (this.getGrabState() != GRAB_HOLDING || this.getGrabbedEntity() == null) {
            return false;
        }
        if (this.isGrabSingleHand()) {
            return true;
        }
        int attackMode = this.getDirectedAttackMode();
        if (attackMode == GiantessDirectedAttackController.MODE_PALM_SLAM
                || attackMode == GiantessDirectedAttackController.MODE_STOMP_SINGLE
                || attackMode == GiantessDirectedAttackController.MODE_STOMP_MULTI) {
            return true;
        }
        int posture = this.getPosture();
        return posture == POSTURE_LYING || posture == POSTURE_CURL_SLEEP;
    }

    /**
     * 捧持状态下执行移动/跟随他人/定点攻击指令时，允许身体与头部正常转向目标。
     */
    private boolean isFreeToTurnWhileHolding() {
        if (this.directedAttackController.isActive() || this.commandGotoTarget != null) {
            return true;
        }
        if (this.isFollowingPlayer()) {
            Player followTarget = this.getFollowPlayer();
            return followTarget != null && followTarget != this.getGrabbedEntity();
        }
        return false;
    }

    /**
     * 判断指定实体当前是否正处于双手合拢闭合后的「自由走动平台段」。
     */
    public boolean isHoldingPlayerFreeWalkPlatform(@Nullable Entity entity) {
        return entity != null
                && this.getGrabState() == GRAB_HOLDING
                && this.getGrabSubPhase() == 1
                && this.getGrabbedEntity() == entity
                && !this.isGrabHoldPinnedByAction();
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

    public float getPelvisShiftZPx() {
        return this.entityData.get(DATA_PELVIS_SHIFT_Z);
    }

    public float getPelvisPitchDeg() {
        return this.entityData.get(DATA_PELVIS_PITCH);
    }

    public float getPelvisYawDeg() {
        return this.entityData.get(DATA_PELVIS_YAW);
    }

    public float getPelvisRollDeg() {
        return this.entityData.get(DATA_PELVIS_ROLL);
    }

    public float getTorsoYawDeg() {
        return this.entityData.get(DATA_TORSO_YAW);
    }

    public float getHeadRollDeg() {
        return this.entityData.get(DATA_HEAD_ROLL);
    }

    public float getLeftFootYawDeg() {
        return this.entityData.get(DATA_LEFT_FOOT_YAW);
    }

    public float getLeftFootRollDeg() {
        return this.entityData.get(DATA_LEFT_FOOT_ROLL);
    }

    public float getRightFootYawDeg() {
        return this.entityData.get(DATA_RIGHT_FOOT_YAW);
    }

    public float getRightFootRollDeg() {
        return this.entityData.get(DATA_RIGHT_FOOT_ROLL);
    }

    public float getLeftFootActionPitchDeg() {
        return this.entityData.get(DATA_LEFT_FOOT_ACTION_PITCH);
    }

    public float getRightFootActionPitchDeg() {
        return this.entityData.get(DATA_RIGHT_FOOT_ACTION_PITCH);
    }

    public float getLeftHandRotXDeg() {
        return this.entityData.get(DATA_LEFT_HAND_X);
    }

    public float getLeftHandRotYDeg() {
        return this.entityData.get(DATA_LEFT_HAND_Y);
    }

    public float getLeftHandRotZDeg() {
        return this.entityData.get(DATA_LEFT_HAND_Z);
    }

    public float getRightHandRotXDeg() {
        return this.entityData.get(DATA_RIGHT_HAND_X);
    }

    public float getRightHandRotYDeg() {
        return this.entityData.get(DATA_RIGHT_HAND_Y);
    }

    public float getRightHandRotZDeg() {
        return this.entityData.get(DATA_RIGHT_HAND_Z);
    }

    public float getBreastRotXDeg() {
        return this.entityData.get(DATA_BREAST_X);
    }

    public float getBreastRotYDeg() {
        return this.entityData.get(DATA_BREAST_Y);
    }

    public float getBreastRotZDeg() {
        return this.entityData.get(DATA_BREAST_Z);
    }

    public float getVulvaRotXDeg() {
        return this.entityData.get(DATA_VULVA_X);
    }

    public float getVulvaRotYDeg() {
        return this.entityData.get(DATA_VULVA_Y);
    }

    public float getVulvaRotZDeg() {
        return this.entityData.get(DATA_VULVA_Z);
    }

    public float getVulvaLeftRotZDeg() {
        return this.entityData.get(DATA_VULVA_LEFT_Z);
    }

    public float getVulvaRightRotZDeg() {
        return this.entityData.get(DATA_VULVA_RIGHT_Z);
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

    public float getLeftFootGroundWeight() {
        return this.entityData.get(DATA_LEFT_FOOT_GROUND_W);
    }

    public float getRightFootGroundWeight() {
        return this.entityData.get(DATA_RIGHT_FOOT_GROUND_W);
    }

    public float getLeftFootSwingPitchDeg() {
        return this.entityData.get(DATA_LEFT_FOOT_SWING_PITCH);
    }

    public float getRightFootSwingPitchDeg() {
        return this.entityData.get(DATA_RIGHT_FOOT_SWING_PITCH);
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

    public boolean isClientPreviewDummy() {
        return this.clientPreviewDummy;
    }

    public void setClientPreviewDummy(boolean previewDummy) {
        this.clientPreviewDummy = previewDummy;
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
        this.syncFollowingData();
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
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), player, GiantessDialogueTrigger.FOLLOW_STOP);
            return false;
        }
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        if (!this.level().isClientSide && this.getGrabState() != GRAB_IDLE) {
            this.preserveHoldOrCancelUnheld();
        }
        this.followPlayerUuid = player.getUUID();
        this.followPlayerName = player.getGameProfile().getName();
        this.syncFollowingData();
        GiantessRegistrySavedData.recordIfServer(this);
        GiantessDialogueDispatcher.tryTrigger(
                this, this.getModelPreset(), player, GiantessDialogueTrigger.FOLLOW_START);
        return true;
    }

    public void setCommandGotoTarget(Vec3 target) {
        if (this.getPosture() != POSTURE_STANDING) {
            this.setPosture(POSTURE_STANDING);
        }
        if (!this.level().isClientSide && this.getGrabState() != GRAB_IDLE) {
            this.preserveHoldOrCancelUnheld();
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
        if (!this.level().isClientSide && this.getGrabState() != GRAB_IDLE) {
            this.preserveHoldOrCancelUnheld();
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
        this.startDirectedAttack(attackMode, targetPos, targetEntity, false, 0.0F);
    }

    /**
     * 下达「指哪踩哪 / 连续踩扁 / 俯身掌拍」定点破坏指令，支持指定滚轮旋转后的落脚/掌拍朝向角。
     */
    public void startDirectedAttack(int attackMode, Vec3 targetPos, @Nullable Entity targetEntity,
                                    boolean useCustomYaw, float customYawDeg) {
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
            this.preserveHoldOrCancelUnheld();
        }
        this.clearCommandGotoTarget();
        this.wanderJogging = false;
        this.commandIdleHoldTicks = COMMAND_IDLE_HOLD_TICKS;
        this.macroLocomotion.clearMacroPath();
        this.directedAttackController.start(attackMode, targetPos, targetEntity, useCustomYaw, customYawDeg);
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
            this.entityData.set(DATA_DIRECTED_TARGET_YAW, Float.NaN);
            return;
        }
        Vec3 pos = this.directedAttackController.getActiveTargetPos();
        this.entityData.set(DATA_DIRECTED_ATTACK_MODE, this.directedAttackController.getMode());
        this.entityData.set(DATA_DIRECTED_TARGET_X, (float) pos.x);
        this.entityData.set(DATA_DIRECTED_TARGET_Y, (float) pos.y);
        this.entityData.set(DATA_DIRECTED_TARGET_Z, (float) pos.z);
        this.entityData.set(DATA_DIRECTED_TARGET_ENTITY_ID, this.directedAttackController.getTargetEntityId());
        this.entityData.set(DATA_DIRECTED_TARGET_YAW,
                this.directedAttackController.hasCustomYaw()
                        ? this.directedAttackController.getCustomYawDeg()
                        : Float.NaN);
    }

    public boolean hasSyncedDirectedCustomYaw() {
        return Float.isFinite(this.entityData.get(DATA_DIRECTED_TARGET_YAW));
    }

    public float getSyncedDirectedCustomYawDeg() {
        float yaw = this.entityData.get(DATA_DIRECTED_TARGET_YAW);
        return Float.isFinite(yaw) ? yaw : this.yBodyRot;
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
        if (!this.level().isClientSide && this.getGrabState() != GRAB_IDLE) {
            this.preserveHoldOrCancelUnheld();
        }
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
        if (this.level().isClientSide) {
            return this.entityData.get(DATA_FOLLOWING);
        }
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
        if (!this.level().isClientSide && this.getGrabState() != GRAB_IDLE) {
            this.releaseForActionInterrupt(true);
        }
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
        if (this.level().isClientSide || this.climbController.isClimbing()) {
            return false;
        }
        if (!manualTrigger && this.getGrabState() != GRAB_IDLE) {
            return false;
        }
        boolean started = this.climbController.tryStartClimb(
                this, preferredYaw, manualTrigger,
                this.gaitController.getLeftFootWorldPos(),
                this.gaitController.getRightFootWorldPos());
        if (!started) {
            return false;
        }
        if (this.getGrabState() != GRAB_IDLE) {
            this.releaseForActionInterrupt(false);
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

    private void clearPlaceGuideAnchor() {
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_PLACE_GUIDE_X, Float.NaN);
            this.entityData.set(DATA_PLACE_GUIDE_Y, Float.NaN);
            this.entityData.set(DATA_PLACE_GUIDE_Z, Float.NaN);
        }
    }

    private void setPlaceGuideAnchor(Vec3 guidePos) {
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_PLACE_GUIDE_X, (float) guidePos.x);
            this.entityData.set(DATA_PLACE_GUIDE_Y, (float) guidePos.y);
            this.entityData.set(DATA_PLACE_GUIDE_Z, (float) guidePos.z);
        }
    }

    private void resetGrabTransientFields() {
        if (this.grabThrowWindmillActive || Math.abs(this.jRightArmUpX.value) > 180.0F) {
            this.jRightArmUpX.value = Mth.wrapDegrees(this.jRightArmUpX.value);
            this.desiredRightArmIkX = this.jRightArmUpX.value;
        }
        this.pendingGrabFollowup = PENDING_NONE;
        this.grabUseSingleRightHand = false;
        this.setGrabSingleHand(false);
        this.grabIsBodyPlacement = false;
        this.grabTargetBodyPartId = null;
        this.grabTargetBodyLocalOffset = null;
        this.grabResolvedSafePos = null;
        this.grabHasDirectionalThrow = false;
        this.grabDirectionalThrowVel = null;
        this.grabThrowPower = 1.0F;
        this.grabThrowWindmillActive = false;
        this.grabChasingTarget = false;
        this.grabBackingOffTarget = false;
        this.grabDestinationWorld = null;
        this.smoothedLeftIkTargetWorld = null;
        this.clearPlaceGuideAnchor();
        this.setGrabSubPhase(0);
        this.grabStateTicks = 0;
        this.throwWindupTicks = 0;
        this.grabStallTicks = 0;
        this.grabTimeoutTicks = 0;
        this.grabBestHandDist = Double.POSITIVE_INFINITY;
        this.grabRepositionTicks = 0;
        this.grabLeftPlatformTicks = 0;
        this.grabPlatformTicks = 0;
        this.pendingHoldingPlatformSnap = false;
        this.wasGrabHoldPinned = false;
    }

    public void startGrabbing(Entity target) {
        this.startGrabbingInternal(target, true);
    }

    private void startGrabbingInternal(Entity target, boolean triggerDialogue) {
        if (this.level().isClientSide || target == null || !target.isAlive()) {
            return;
        }
        int curState = this.getGrabState();
        if (curState != GRAB_IDLE && this.getGrabbedEntity() == target) {
            if (curState == GRAB_HOLDING) {
                this.pendingGrabFollowup = PENDING_NONE;
                this.grabUseSingleRightHand = false;
                if (this.isGrabSingleHand()) {
                    this.setGrabSingleHand(false);
                    this.wasGrabHoldPinned = this.isGrabHoldPinnedByAction();
                    this.pendingHoldingPlatformSnap = !this.wasGrabHoldPinned;
                }
                return;
            }
            if (curState == GRAB_THROW_AIM
                    || curState == GRAB_WALK_AND_PLACE || curState == GRAB_PLACING) {
                this.resetGrabTransientFields();
                this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
                return;
            }
            if (curState == GRAB_REACHING) {
                this.pendingGrabFollowup = PENDING_NONE;
                this.grabUseSingleRightHand = false;
                this.setGrabSingleHand(false);
                return;
            }
        } else if (curState != GRAB_IDLE) {
            // 切换抓取新目标前，先安全放下当前手里的旧实体（避免丢失免摔护盾与撤掌豁免）
            this.releaseForActionInterrupt(false);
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
        this.resetGrabTransientFields();
        this.entityData.set(DATA_GRABBED_ID, target.getId());
        this.entityData.set(DATA_GRAB_STATE, GRAB_REACHING);
        this.smoothedIkTargetWorld = this.rightGrabAnchorWorld.lengthSqr() > 0.01D
                ? this.rightGrabAnchorWorld
                : GiantessKinematics.modelPxToWorld(this, -5.5D, 12.0D, 0.0D);
        this.setDeltaMovement(0.0D, this.getDeltaMovement().y, 0.0D);
        if (triggerDialogue) {
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.GRAB_HOLD);
        }
    }

    /**
     * 单手（右手）「抓起」：与双手「捧起」区分，仅用右手伸出抓握并托持目标，
     * 抓起后可按正常流程在轮盘中选择「放到」或「丢到」。
     */
    public void startPickingUp(Entity target) {
        if (this.level().isClientSide || target == null || !target.isAlive()) {
            return;
        }
        int curState = this.getGrabState();
        if (curState != GRAB_IDLE && this.getGrabbedEntity() == target) {
            this.pendingGrabFollowup = PENDING_NONE;
            this.grabUseSingleRightHand = true;
            this.setGrabSingleHand(true);
            if (curState == GRAB_HOLDING) {
                this.wasGrabHoldPinned = true;
                this.pendingHoldingPlatformSnap = false;
            } else if (curState != GRAB_REACHING) {
                this.resetGrabTransientFields();
                this.grabUseSingleRightHand = true;
                this.setGrabSingleHand(true);
                this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
                this.setGrabSubPhase(1);
                this.wasGrabHoldPinned = true;
            }
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.PICKUP_SINGLE);
            return;
        }
        this.startGrabbingInternal(target, false);
        this.pendingGrabFollowup = PENDING_NONE;
        this.grabUseSingleRightHand = true;
        this.setGrabSingleHand(true);
        GiantessDialogueDispatcher.tryTrigger(
                this, this.getModelPreset(), target, GiantessDialogueTrigger.PICKUP_SINGLE);
    }

    /**
     * 解耦交互「放到」：无需先捧起，直接选定世界坐标 -> 若未捧起则自动走来拿起 -> 捧往目标 -> 温柔精准放下。
     */
    public void startPlaceAtWorld(Entity target, Vec3 destination) {
        if (this.level().isClientSide || target == null || !target.isAlive() || destination == null) {
            return;
        }
        int curState = this.getGrabState();
        boolean holdingSame = this.getGrabbedEntity() == target
                && (curState == GRAB_HOLDING || curState == GRAB_THROW_AIM
                || curState == GRAB_WALK_AND_PLACE || curState == GRAB_PLACING
                || curState == GRAB_PLACING_SHOULDER);
        if (holdingSame) {
            this.startWalkAndPlaceAt(destination);
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.PLACE_DOWN);
            return;
        }
        if (curState == GRAB_REACHING && this.getGrabbedEntity() == target) {
            this.pendingGrabFollowup = PENDING_PLACE_WORLD;
            this.grabUseSingleRightHand = false;
            this.grabIsBodyPlacement = false;
            this.grabTargetBodyPartId = null;
            this.grabTargetBodyLocalOffset = null;
            this.grabDestinationWorld = destination;
            this.grabResolvedSafePos = null;
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.PLACE_DOWN);
            return;
        }
        this.startGrabbingInternal(target, false);
        this.pendingGrabFollowup = PENDING_PLACE_WORLD;
        this.grabUseSingleRightHand = false;
        this.grabIsBodyPlacement = false;
        this.grabDestinationWorld = destination;
        GiantessDialogueDispatcher.tryTrigger(
                this, this.getModelPreset(), target, GiantessDialogueTrigger.PLACE_DOWN);
    }

    /**
     * 解耦交互「放到她自己身上」：无需先捧起，自动拿起后平滑举送至目标骨骼 OBB 顶面正上方并温柔释放。
     */
    public void startPlaceOnBodyPart(Entity target, String partId, Vec3 localOffset) {
        if (this.level().isClientSide || target == null || !target.isAlive()) {
            return;
        }
        String safePartId = (partId == null || partId.isBlank()) ? "shoulder_l" : partId;
        Vec3 safeOffset = localOffset != null ? localOffset : Vec3.ZERO;

        int curState = this.getGrabState();
        boolean holdingSame = this.getGrabbedEntity() == target
                && (curState == GRAB_HOLDING || curState == GRAB_THROW_AIM
                || curState == GRAB_WALK_AND_PLACE || curState == GRAB_PLACING
                || curState == GRAB_PLACING_SHOULDER);
        if (holdingSame) {
            this.pendingGrabFollowup = PENDING_NONE;
            this.grabIsBodyPlacement = true;
            this.grabTargetBodyPartId = safePartId;
            this.grabTargetBodyLocalOffset = safeOffset;
            this.grabDestinationWorld = null;
            this.grabResolvedSafePos = null;
            this.grabHasDirectionalThrow = false;
            this.grabDirectionalThrowVel = null;
            this.setGrabSubPhase(0);
            this.grabStateTicks = 0;
            this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING_SHOULDER);
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.PLACE_SHOULDER);
            return;
        }
        if (curState == GRAB_REACHING && this.getGrabbedEntity() == target) {
            this.pendingGrabFollowup = PENDING_PLACE_BODY;
            this.grabIsBodyPlacement = true;
            this.grabTargetBodyPartId = safePartId;
            this.grabTargetBodyLocalOffset = safeOffset;
            this.grabUseSingleRightHand = false;
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.PLACE_SHOULDER);
            return;
        }
        this.startGrabbingInternal(target, false);
        this.pendingGrabFollowup = PENDING_PLACE_BODY;
        this.grabIsBodyPlacement = true;
        this.grabTargetBodyPartId = safePartId;
        this.grabTargetBodyLocalOffset = safeOffset;
        this.grabUseSingleRightHand = false;
        GiantessDialogueDispatcher.tryTrigger(
                this, this.getModelPreset(), target, GiantessDialogueTrigger.PLACE_SHOULDER);
    }

    /**
     * 解耦交互「丢到」：无需先捧起，右手单手拿起玩家并进入方向式抛投瞄准态（GRAB_THROW_AIM）。
     */
    public void startPrepareThrow(@Nullable Entity target) {
        if (this.level().isClientSide) {
            return;
        }
        int curState = this.getGrabState();
        Entity grabbed = this.getGrabbedEntity();
        if (curState == GRAB_THROW_AIM && (target == null || grabbed == target)) {
            return;
        }
        if (curState == GRAB_HOLDING && grabbed != null && (target == null || grabbed == target)) {
            this.pendingGrabFollowup = PENDING_NONE;
            this.grabUseSingleRightHand = true;
            this.setGrabSingleHand(true);
            this.grabIsBodyPlacement = false;
            this.grabTargetBodyPartId = null;
            this.grabTargetBodyLocalOffset = null;
            this.grabDestinationWorld = null;
            this.grabResolvedSafePos = null;
            this.grabHasDirectionalThrow = false;
            this.grabDirectionalThrowVel = null;
            this.setGrabSubPhase(0);
            this.grabStateTicks = 0;
            this.lockedGrabBodyYaw = this.yBodyRot;
            this.entityData.set(DATA_GRAB_STATE, GRAB_THROW_AIM);
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), grabbed, GiantessDialogueTrigger.THROW_PREPARE);
            return;
        }
        if (curState == GRAB_REACHING && grabbed != null && (target == null || grabbed == target)) {
            this.pendingGrabFollowup = PENDING_THROW_AIM;
            this.grabUseSingleRightHand = true;
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), grabbed, GiantessDialogueTrigger.THROW_PREPARE);
            return;
        }
        if (target != null && target.isAlive()) {
            this.startGrabbingInternal(target, false);
            this.pendingGrabFollowup = PENDING_THROW_AIM;
            this.grabUseSingleRightHand = true;
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), target, GiantessDialogueTrigger.THROW_PREPARE);
        }
    }

    /**
     * 在 GRAB_THROW_AIM 状态下确认方向式抛掷（服务端权威校验力度与速度上限）。
     */
    public void confirmDirectionalThrow(Vec3 lookDir, float powerMultiplier) {
        if (this.level().isClientSide) {
            return;
        }
        if (this.getGrabState() != GRAB_THROW_AIM || this.getGrabbedEntity() == null) {
            return;
        }
        float safePower = Mth.clamp(powerMultiplier, 0.50F, 2.00F);
        Vec3 launchVel = computeDirectionalThrowVelocity(lookDir, this.getGiantessScale(), safePower);
        double horizLen = Math.hypot(launchVel.x, launchVel.z);
        float throwYaw = horizLen > 0.05D
                ? (float) (Mth.atan2(launchVel.z, launchVel.x) * Mth.RAD_TO_DEG) - 90.0F
                : this.yBodyRot;

        this.pendingGrabFollowup = PENDING_NONE;
        this.grabHasDirectionalThrow = true;
        this.grabDirectionalThrowVel = launchVel;
        this.grabThrowPower = safePower;
        this.grabThrowWindmillActive = safePower > 1.35F;
        this.grabDestinationWorld = this.position().add(launchVel.scale(15.0D));
        this.lockedGrabBodyYaw = throwYaw;
        this.clearPlaceGuideAnchor();
        this.setGrabSubPhase(0);
        this.grabStateTicks = 0;
        this.throwWindupTicks = 0;
        this.entityData.set(DATA_GRAB_STATE, GRAB_WINDUP_THROW);
    }

    /**
     * 取消待抛瞄准态并温柔放下玩家。
     */
    public void cancelThrowAim() {
        if (this.level().isClientSide) {
            return;
        }
        if (this.getGrabState() == GRAB_THROW_AIM) {
            this.startPlacingDown();
        }
    }

    /**
     * 玩家在掌心中通过【双击右键 / 放到】下达「走过去温柔放到指定地点」指令。
     */
    public void startWalkAndPlaceAt(Vec3 destination) {
        if (this.level().isClientSide || destination == null) {
            return;
        }
        int st = this.getGrabState();
        if ((st != GRAB_HOLDING && st != GRAB_THROW_AIM && st != GRAB_WALK_AND_PLACE
                && st != GRAB_PLACING && st != GRAB_PLACING_SHOULDER) || this.getGrabbedEntity() == null) {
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
        this.pendingGrabFollowup = PENDING_NONE;
        this.grabUseSingleRightHand = false;
        this.setGrabSingleHand(false);
        this.grabIsBodyPlacement = false;
        this.grabTargetBodyPartId = null;
        this.grabTargetBodyLocalOffset = null;
        this.grabHasDirectionalThrow = false;
        this.grabDirectionalThrowVel = null;
        this.grabDestinationWorld = destination;
        this.grabResolvedSafePos = null;
        this.setGrabSubPhase(0);
        this.grabStateTicks = 0;
        this.macroLocomotion.clearMacroPath();
        this.entityData.set(DATA_GRAB_STATE, GRAB_WALK_AND_PLACE);
    }

    /**
     * 玩家在掌心中通过【蓄力丢向目标地点】下达指令（兼容旧 C2SGrabAimConfirmPacket）。
     */
    public void startWindupThrowTo(Vec3 destination) {
        if (this.level().isClientSide || destination == null) {
            return;
        }
        int st = this.getGrabState();
        if ((st != GRAB_HOLDING && st != GRAB_THROW_AIM) || this.getGrabbedEntity() == null) {
            return;
        }
        this.pendingGrabFollowup = PENDING_NONE;
        this.grabUseSingleRightHand = true;
        this.grabIsBodyPlacement = false;
        this.grabHasDirectionalThrow = false;
        this.grabDirectionalThrowVel = null;
        this.grabThrowPower = 1.0F;
        this.grabThrowWindmillActive = false;
        this.grabDestinationWorld = destination;
        this.clearPlaceGuideAnchor();
        this.setGrabSubPhase(0);
        this.grabStateTicks = 0;
        this.throwWindupTicks = 0;
        this.entityData.set(DATA_GRAB_STATE, GRAB_WINDUP_THROW);
    }

    /**
     * 方向式抛投出手安全净空偏移（双端预览白线与服务端实抛 100% 同源）。
     */
    public static Vec3 computeThrowLaunchOffset(Vec3 launchDir, float scale) {
        double forwardClear = Mth.clamp(1.25D + scale * 0.03D, 1.25D, 8.0D);
        return launchDir.scale(forwardClear).add(0.0D, 0.38D, 0.0D);
    }

    /**
     * 泰坦级方向式抛投初速度解算（双端同源，配合 {@link GiantessPhysicsEvents.BallisticProfile}
     * 自适应阻力与重力曲线，在 100x~500x 下可破云跨山飞跃 1000~3000+ 格且不越 MC 单步限速）：
     * <ul>
     *   <li>{@code 1.5x ~ 10x}：轻抛 {@code 1.1~1.8}，满力 {@code 2.8~4.5} 格/tick；</li>
     *   <li>{@code 50x}：默认 {@code 5.6}，满力 {@code 8.8} 格/tick；</li>
     *   <li>{@code 100x}：轻抛 {@code 3.8}，默认 {@code 6.8}，满力 {@code 9.2} 格/tick；</li>
     *   <li>{@code 500x}：默认 {@code 8.2}，满力 {@code 9.4} 格/tick。</li>
     * </ul>
     */
    public static Vec3 computeDirectionalThrowVelocity(Vec3 lookDir, float scale, float powerMultiplier) {
        Vec3 dir = lookDir.lengthSqr() > 1.0E-6D ? lookDir.normalize() : new Vec3(0.0D, 0.4D, 1.0D).normalize();
        float power = Mth.clamp(powerMultiplier, 0.50F, 2.00F);
        double speed = GiantessPhysicsEvents.sampleThrowSpeed(scale, power);

        double vx = dir.x * speed;
        double vy = dir.y * speed;
        double vz = dir.z * speed;

        // 水平方向抛出时补充适度抛物抬升弧线；大仰角或大俯角则严格贴合玩家准星方向
        double levelFactor = Mth.clamp(1.0D - Math.abs(dir.y) * 1.45D, 0.0D, 1.0D);
        double gentleArcBoost = levelFactor
                * Mth.clamp(0.24D + Math.pow(Math.max(1.0D, scale), 0.36D) * 0.16D, 0.28D, 1.25D)
                * (0.55D + 0.45D * power);
        vy += gentleArcBoost;

        double totalSpeed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        double maxSafeSpeed = GiantessPhysicsEvents.MAX_BALLISTIC_SPEED;
        if (totalSpeed > maxSafeSpeed) {
            double k = maxSafeSpeed / totalSpeed;
            vx *= k;
            vy *= k;
            vz *= k;
        }
        return new Vec3(vx, vy, vz);
    }

    /**
     * 精确自适应低阻高空弹道反解（匹配 {@link GiantessPhysicsEvents#computeBallisticProfile}），
     * 确保旧式定点抛掷同样具备泰坦级射程且落点精准。
     */
    public static Vec3 computeBallisticThrowVelocity(Vec3 start, Vec3 target, float scale) {
        double dx = target.x - start.x;
        double dy = target.y - start.y;
        double dz = target.z - start.z;
        double horizDist = Math.hypot(dx, dz);

        GiantessPhysicsEvents.BallisticProfile profile =
                GiantessPhysicsEvents.computeBallisticProfile(scale, 1.0F);
        double drag = profile.horizDrag();
        double vDrag = profile.vertDrag();
        double grav = profile.effectiveGravity();
        double flightTicks = Mth.clamp(16.0D + horizDist * 0.26D, 18.0D, profile.ballisticTicks() * 0.85D);
        double horizDragFactor = (1.0D - Math.pow(drag, flightTicks)) / Math.max(1.0E-6D, 1.0D - drag);
        double vertDragFactor = (vDrag * (1.0D - Math.pow(vDrag, flightTicks))) / Math.max(1.0E-6D, 1.0D - vDrag);
        double termVy = (grav * vDrag) / Math.max(1.0E-6D, 1.0D - vDrag);

        double vx = dx / Math.max(1.0D, horizDragFactor);
        double vz = dz / Math.max(1.0D, horizDragFactor);
        double vy = (dy + termVy * (flightTicks - vertDragFactor)) / Math.max(1.0D, vertDragFactor);

        vy = Mth.clamp(vy, Math.max(0.55D, 0.36D + scale * 0.010D), 4.80D);
        double horizSpeed = Math.hypot(vx, vz);
        double maxHorizSpeed = Mth.clamp(GiantessPhysicsEvents.sampleThrowSpeed(scale, 1.0F) * 1.35D, 2.4D, 9.2D);
        if (horizSpeed > maxHorizSpeed && horizSpeed > 1.0E-5D) {
            double k = maxHorizSpeed / horizSpeed;
            vx *= k;
            vz *= k;
        }
        return new Vec3(vx, vy, vz);
    }

    public Vec3 getLeftGrabAnchorWorld() {
        return this.leftGrabAnchorWorld;
    }

    public Vec3 getRightGrabAnchorWorld() {
        return this.rightGrabAnchorWorld;
    }

    public Vec3 getRightPalmHoldAnchorWorld() {
        return this.rightPalmHoldAnchorWorld;
    }

    public Vec3 getTwoHandHoldAnchorWorld() {
        return this.twoHandHoldAnchorWorld;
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
        Entity active = this.getGrabbedEntity();
        if (active != null && active.isAlive() && (targetIfNotHeld == null || active == targetIfNotHeld)) {
            this.startPlaceOnBodyPart(active, "shoulder_l", Vec3.ZERO);
        } else if (targetIfNotHeld != null && targetIfNotHeld.isAlive()) {
            this.startPlaceOnBodyPart(targetIfNotHeld, "shoulder_l", Vec3.ZERO);
        }
    }

    public void startPlacingDown() {
        if (this.level().isClientSide) {
            return;
        }
        int st = this.getGrabState();
        if (st == GRAB_HOLDING || st == GRAB_THROW_AIM || st == GRAB_REACHING
                || st == GRAB_PLACING_SHOULDER || st == GRAB_WALK_AND_PLACE) {
            this.pendingGrabFollowup = PENDING_NONE;
            this.grabUseSingleRightHand = false;
            this.grabIsBodyPlacement = false;
            this.grabTargetBodyPartId = null;
            this.grabTargetBodyLocalOffset = null;
            this.grabDestinationWorld = null;
            this.grabResolvedSafePos = null;
            this.grabHasDirectionalThrow = false;
            this.grabDirectionalThrowVel = null;
            this.setGrabSubPhase(0);
            this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING);
            this.grabStateTicks = 0;
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), this.getGrabbedEntity(), GiantessDialogueTrigger.PLACE_DOWN);
        }
    }

    public void releaseImmediately(boolean withThrow) {
        if (this.level().isClientSide) {
            return;
        }
        if (!withThrow) {
            this.releaseForActionInterrupt(false);
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        this.resetGrabTransientFields();
        this.entityData.set(DATA_GRABBED_ID, -1);
        this.entityData.set(DATA_GRAB_STATE, GRAB_IDLE);
        if (grabbed != null) {
            Vec3 look = Vec3.directionFromRotation(0.0F, this.yBodyRot).normalize();
            Vec3 launchAnchor = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.rightPalmHoldAnchorWorld
                    : this.rightGrabAnchorWorld;
            Vec3 launchDirInput = look.add(0.0D, 0.48D, 0.0D).normalize();
            Vec3 launchVel = computeDirectionalThrowVelocity(launchDirInput, this.getGiantessScale(), 1.0F);
            Vec3 launchDir = launchVel.lengthSqr() > 1.0E-5D ? launchVel.normalize() : look;
            Vec3 launchPos = launchAnchor.add(computeThrowLaunchOffset(launchDir, this.getGiantessScale()));
            GiantessPhysicsEvents.BallisticProfile profile =
                    GiantessPhysicsEvents.computeBallisticProfile(this.getGiantessScale(), 1.0F);
            this.launchEntityWithThrowGrace(grabbed, launchPos, launchVel, profile, null);
            GiantessDialogueDispatcher.tryTrigger(
                    this, this.getModelPreset(), grabbed, GiantessDialogueTrigger.THROW_LAUNCH);
        }
    }

    /**
     * 切换至移动/跟随/踩踏/掌拍/生活姿态/停下等动作时，保留当前抓握捧持状态：
     * - 若正捧着/托着实体（含待抛、走去放下、放肩、蓄力未脱手），平滑回切至 {@code GRAB_HOLDING} 继续稳捧；
     * - 若尚未抓到（{@code GRAB_REACHING}）或已抛飞进入收尾（{@code GRAB_WINDUP_THROW subPhase=1}），则干净取消。
     */
    private void preserveHoldOrCancelUnheld() {
        if (this.level().isClientSide) {
            return;
        }
        int curState = this.getGrabState();
        if (curState == GRAB_IDLE) {
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        boolean activelyHeld = curState == GRAB_HOLDING
                || curState == GRAB_THROW_AIM
                || curState == GRAB_PLACING
                || curState == GRAB_PLACING_SHOULDER
                || curState == GRAB_WALK_AND_PLACE
                || (curState == GRAB_WINDUP_THROW && this.grabSubPhase == 0);
        if (!activelyHeld || grabbed == null || !grabbed.isAlive()) {
            this.releaseForActionInterrupt(false);
            return;
        }
        if (curState == GRAB_HOLDING) {
            this.pendingGrabFollowup = PENDING_NONE;
            return;
        }
        boolean keepSingleHand = curState == GRAB_THROW_AIM
                || (curState == GRAB_WINDUP_THROW && this.grabSubPhase == 0)
                || this.isGrabSingleHand();
        this.resetGrabTransientFields();
        this.grabTorsoPitchDeg = 0.0F;
        this.grabTorsoRollDeg = 0.0F;
        this.grabPelvisSquatPx = 0.0F;
        this.smoothedIkTargetWorld = null;
        this.grabUseSingleRightHand = keepSingleHand;
        this.setGrabSingleHand(keepSingleHand);
        this.lockedGrabBodyYaw = this.yBodyRot;
        this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
        this.setGrabSubPhase(1);
        this.grabPlatformTicks = 0;
        this.grabLeftPlatformTicks = 0;
        boolean pinnedNow = this.isGrabHoldPinnedByAction();
        this.pendingHoldingPlatformSnap = !pinnedNow;
        this.wasGrabHoldPinned = pinnedNow;
    }

    /**
     * 动作被打断或切换为其他行为（如手动攀爬/传送/死亡/移除/换抓新目标）时，
     * 统一安全释放当前抓取/捧持目标，使其自然从手掌落下且不穿模、不被挥臂击飞或摔死。
     *
     * @param fullBodyGrace true 时授予全身 OBB 短暂撤离豁免（适用于掌拍/坐卧/传送/死亡等躯干剧烈侵入掌部空间的切换）
     */
    private void releaseForActionInterrupt(boolean fullBodyGrace) {
        if (this.level().isClientSide) {
            return;
        }
        int prevState = this.getGrabState();
        if (prevState == GRAB_IDLE) {
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        boolean wasFreeWalkPlatform = prevState == GRAB_HOLDING && this.grabSubPhase == 1;
        boolean wasHeldInHands = prevState == GRAB_HOLDING
                || prevState == GRAB_PLACING
                || prevState == GRAB_PLACING_SHOULDER
                || prevState == GRAB_WALK_AND_PLACE
                || prevState == GRAB_THROW_AIM
                || (prevState == GRAB_WINDUP_THROW && this.grabSubPhase == 0);

        this.resetGrabTransientFields();
        this.grabTorsoPitchDeg = 0.0F;
        this.grabTorsoRollDeg = 0.0F;
        this.grabPelvisSquatPx = 0.0F;
        this.smoothedIkTargetWorld = null;
        this.entityData.set(DATA_GRABBED_ID, -1);
        this.entityData.set(DATA_GRAB_STATE, GRAB_IDLE);

        // 伸手未触及、或抛投收尾阶段（目标已脱手飞出）均无需再干预目标物理
        if (!wasHeldInHands || grabbed == null || !grabbed.isAlive()) {
            return;
        }

        if (this.level() instanceof ServerLevel sl && !sl.noCollision(grabbed, grabbed.getBoundingBox())) {
            Vec3 safePos = resolveSafePlacementPos(sl, grabbed.position(), grabbed);
            this.finishGentlePlacement(grabbed, safePos, false);
            return;
        }

        // 正常悬空脱手：激活全程免摔护盾 + 双端同步撤掌/撤身 OBB 豁免，让玩家顺畅自然落回地面
        this.activateGentleLandingShield(grabbed);
        this.grantArmWithdrawalGrace(grabbed, this.computeWithdrawalGraceTicks(fullBodyGrace), fullBodyGrace);
        if (!wasFreeWalkPlatform) {
            grabbed.setDeltaMovement(Vec3.ZERO);
            grabbed.setOnGround(false);
            grabbed.hurtMarked = true;
        }
    }

    /**
     * 玩家双击 Shift 主动从捧持 / 单手抓起 / 待抛瞄准态轻盈跳下（由客户端双击检测触发）。
     */
    public void hopDownFromGrab() {
        if (this.level().isClientSide) {
            return;
        }
        int state = this.getGrabState();
        Entity grabbed = this.getGrabbedEntity();
        if (grabbed == null || (state != GRAB_HOLDING && state != GRAB_THROW_AIM)) {
            return;
        }
        if (state == GRAB_HOLDING) {
            boolean palmSlamActive = this.getDirectedAttackMode() == GiantessDirectedAttackController.MODE_PALM_SLAM;
            if (this.isGrabHoldPinnedByAction()) {
                this.releaseForActionInterrupt(palmSlamActive || this.getPosture() != POSTURE_STANDING);
            } else {
                this.releaseFromHoldingPlatform(grabbed, true, false);
            }
        } else {
            this.releaseForActionInterrupt(false);
        }
    }

    /**
     * 从双手闭合托台平滑退回 {@code GRAB_IDLE}（绝不把已跳下/走下的玩家瞬移拽回手里）。
     */
    private void releaseFromHoldingPlatform(Entity grabbed, boolean withArmGrace, boolean preserveVelocity) {
        this.resetGrabTransientFields();
        this.entityData.set(DATA_GRABBED_ID, -1);
        this.entityData.set(DATA_GRAB_STATE, GRAB_IDLE);
        if (!preserveVelocity) {
            grabbed.setDeltaMovement(Vec3.ZERO);
            grabbed.hurtMarked = true;
        }
        this.activateGentleLandingShield(grabbed);
        if (withArmGrace) {
            this.grantArmWithdrawalGrace(grabbed, this.computeWithdrawalGraceTicks(false), false);
        }
    }

    private int computeGentleLandingSafeTicks() {
        float scale = this.getGiantessScale();
        // 按体型等比延长免摔护盾窗口（10x -> 160 tick，500x -> ~385 tick），防止超巨型松手高空坠落提前失效
        return Mth.clamp(
                Math.round(Math.max(GENTLE_LANDING_SAFE_TICKS, 110.0F + scale * 0.55F)),
                GENTLE_LANDING_SAFE_TICKS,
                400);
    }

    private int computeWithdrawalGraceTicks(boolean fullBody) {
        float scale = this.getGiantessScale();
        if (fullBody) {
            return Mth.clamp(
                    Math.round(FULL_BODY_PLACE_GRACE_TICKS + scale * 0.08F),
                    FULL_BODY_PLACE_GRACE_TICKS,
                    90);
        }
        return Mth.clamp(
                Math.round(SHIFT_DROP_ARM_GRACE_TICKS + scale * 0.06F),
                SHIFT_DROP_ARM_GRACE_TICKS,
                55);
    }

    private void activateGentleLandingShield(Entity entity) {
        int safeTicks = this.computeGentleLandingSafeTicks();
        entity.fallDistance = 0.0F;
        entity.resetFallDistance();
        this.gentleLandingSafeUuid = entity.getUUID();
        this.gentleLandingSafeTicks = safeTicks;
        this.gentleLandingGroundedTicks = 0;
        GiantessPhysicsEvents.grantGentleFallShield(entity, safeTicks);
    }

    private void grantArmWithdrawalGrace(Entity entity, int durationTicks, boolean fullBody) {
        long durationMs = durationTicks * 50L;
        GiantessObbCollisionManager.grantArmPlaceGrace(entity, this.getId(), durationMs, fullBody);
        if (entity instanceof ServerPlayer sp) {
            ModNetwork.sendArmPlaceGraceTo(sp, this.getId(), durationTicks, fullBody);
        }
    }

    /**
     * 精准安全落点解算器：使用真实方块碰撞箱 VoxelShape 精确贴合半砖/楼梯/雪层/地毯，
     * 并通过 noCollision 严格确保不会将玩家塞进地面或墙体内部。
     */
    public static Vec3 resolveSafePlacementPos(ServerLevel level, Vec3 rawPos, Entity target) {
        EntityDimensions dims = target.getDimensions(target.getPose());
        double halfW = dims.width * 0.5D;
        double height = dims.height;

        double exactY = findExactSupportSurfaceY(level, rawPos.x, rawPos.y, rawPos.z, height, 10.0F);
        Vec3 primary = new Vec3(rawPos.x, exactY, rawPos.z);
        if (isTargetSpaceClear(level, target, primary, halfW, height)) {
            return primary;
        }

        // 1. 垂直向上微搜（处理墙根、屋檐、台阶边缘）
        double[] yOffsets = {0.25D, 0.5D, 0.75D, 1.0D, 1.5D, 2.0D, 2.5D, 3.0D, 4.0D};
        for (double dy : yOffsets) {
            Vec3 cand = new Vec3(primary.x, primary.y + dy, primary.z);
            if (isTargetSpaceClear(level, target, cand, halfW, height)) {
                return cand;
            }
        }

        // 2. 小范围水平螺旋微搜（半径 0.65 ~ 1.95 格）
        double[] radii = {0.65D, 1.25D, 1.95D};
        for (double r : radii) {
            for (int i = 0; i < 8; i++) {
                double ang = (Mth.TWO_PI * i) / 8.0D;
                double cx = rawPos.x + Math.cos(ang) * r;
                double cz = rawPos.z + Math.sin(ang) * r;
                double cy = findExactSupportSurfaceY(level, cx, rawPos.y, cz, height, 10.0F);
                Vec3 cand = new Vec3(cx, cy, cz);
                if (isTargetSpaceClear(level, target, cand, halfW, height)) {
                    return cand;
                }
                Vec3 candUp = new Vec3(cx, cy + 1.0D, cz);
                if (isTargetSpaceClear(level, target, candUp, halfW, height)) {
                    return candUp;
                }
            }
        }

        // 3. 兜底垂直向上逃逸（防止厚山体/大树冠/巨木内部无净空时将玩家直接传送进实心方块）
        if (ColossalTerrainSampler.isBlockChunkLoaded(level, Mth.floor(rawPos.x), Mth.floor(rawPos.z))) {
            int maxEscapeY = Math.min(level.getMaxBuildHeight() - 2, Mth.floor(primary.y) + 48);
            for (int y = Mth.floor(primary.y) + 1; y <= maxEscapeY; y++) {
                Vec3 cand = new Vec3(primary.x, y + 0.02D, primary.z);
                if (isTargetSpaceClear(level, target, cand, halfW, height)) {
                    return cand;
                }
            }
            int topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(rawPos.x), Mth.floor(rawPos.z));
            Vec3 skyTop = new Vec3(rawPos.x, topY + 0.02D, rawPos.z);
            if (isTargetSpaceClear(level, target, skyTop, halfW, height)) {
                return skyTop;
            }
        }

        return primary;
    }

    private static boolean isVerticalClearAt(Level level, BlockPos.MutableBlockPos pos,
                                             int bx, int bz, int startY, int requiredAirBlocks) {
        int maxY = level.getMaxBuildHeight() - 1;
        for (int k = 0; k < requiredAirBlocks; k++) {
            int cy = startY + k;
            if (cy > maxY) {
                return true;
            }
            pos.set(bx, cy, bz);
            if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static double findExactSupportSurfaceY(Level level, double x, double refY, double z,
                                                   double targetHeight, float fallbackScale) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(bx, minY, bz);

        // 0. 若参考点本身已陷在实心方块/山体/树干内部，优先向上寻出首个露空支撑顶面，绝不返回埋在内部的方块顶面
        if (ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            int refBlockY = Mth.clamp(Mth.floor(refY), minY, maxY);
            pos.set(bx, refBlockY, bz);
            VoxelShape refShape = level.getBlockState(pos).getCollisionShape(level, pos);
            boolean insideRefBlock = !refShape.isEmpty() && refY < refBlockY + refShape.max(Direction.Axis.Y) - 0.02D;
            if (insideRefBlock) {
                int requiredAir = Math.max(1, Mth.ceil(targetHeight - 0.05D));
                int topLimit = Math.min(maxY - requiredAir, refBlockY + 48);
                for (int y = refBlockY + 1; y <= topLimit; y++) {
                    if (isVerticalClearAt(level, pos, bx, bz, y, requiredAir)) {
                        pos.set(bx, y - 1, bz);
                        VoxelShape below = level.getBlockState(pos).getCollisionShape(level, pos);
                        double surfaceY = below.isEmpty() ? y : ((y - 1) + below.max(Direction.Axis.Y));
                        return surfaceY + 0.02D;
                    }
                }
            }
        }

        // 1. 优先在目标高度附近精准匹配半砖/楼梯/雪层/地毯/树冠碰撞箱顶面（要求上方具备站立净空）
        int startY = Mth.clamp(Mth.floor(refY) + 2, minY, maxY);
        int endY = Mth.clamp(Mth.floor(refY) - 4, minY, maxY);
        for (int y = startY; y >= endY; y--) {
            pos.set(bx, y, bz);
            BlockState state = level.getBlockState(pos);
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) {
                continue;
            }
            double topY = y + shape.max(Direction.Axis.Y);
            int aboveStartY = y + 1;
            int needBlocks = Math.max(1, Mth.ceil(topY + targetHeight - aboveStartY - 0.05D));
            if (topY <= refY + 1.25D && topY >= refY - 4.0D
                    && isVerticalClearAt(level, pos, bx, bz, aboveStartY, needBlocks)) {
                return topY + 0.02D;
            }
        }

        // 2. 若参考点偏离地面 > 4 格（防半空悬空落点），沿该列向下逐格搜索真实实心方块顶面
        if (ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            int wideEndY = Mth.clamp(Mth.floor(refY) - 64, minY, maxY);
            for (int y = endY - 1; y >= wideEndY; y--) {
                pos.set(bx, y, bz);
                BlockState state = level.getBlockState(pos);
                VoxelShape shape = state.getCollisionShape(level, pos);
                if (!shape.isEmpty()) {
                    return y + shape.max(Direction.Axis.Y) + 0.02D;
                }
            }
            // 3. 若参考点高于/低于地表较远，使用 MOTION_BLOCKING（保留树冠作为有效站立面）再向下确认碰撞箱顶面
            int hmY = Mth.clamp(level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz), minY, maxY);
            int hmStartY = Mth.clamp(hmY + 2, minY, maxY);
            int hmEndY = Mth.clamp(hmY - 24, minY, maxY);
            for (int y = hmStartY; y >= hmEndY; y--) {
                pos.set(bx, y, bz);
                BlockState state = level.getBlockState(pos);
                VoxelShape shape = state.getCollisionShape(level, pos);
                if (!shape.isEmpty()) {
                    return y + shape.max(Direction.Axis.Y) + 0.02D;
                }
            }
        }
        return GiantessMacroLocomotion.sampleFootSurfaceY(level, x, z, refY, fallbackScale) + 0.02D;
    }

    /**
     * 判断实体脚底正下方是否存在真实实心世界方块（严格排除巨娘 OBB 临时踩停导致免摔护盾提前解除）。
     */
    private static boolean hasSolidWorldBlockBelow(ServerLevel level, Entity entity) {
        AABB box = entity.getBoundingBox();
        AABB probe = new AABB(
                box.minX + 0.04D,
                box.minY - 0.18D,
                box.minZ + 0.04D,
                box.maxX - 0.04D,
                box.minY + 0.02D,
                box.maxZ - 0.04D
        );
        return level.getBlockCollisions(entity, probe).iterator().hasNext();
    }

    private static boolean isTargetSpaceClear(ServerLevel level, Entity target, Vec3 footPos,
                                              double halfW, double height) {
        AABB box = new AABB(
                footPos.x - halfW + 0.02D,
                footPos.y + 0.01D,
                footPos.z - halfW + 0.02D,
                footPos.x + halfW - 0.02D,
                footPos.y + height - 0.02D,
                footPos.z + halfW - 0.02D
        );
        return level.noCollision(target, box);
    }

    /**
     * 实时求解巨大娘自身身体 OBB 顶面安全放置坐标（确保放头顶/肩上/手臂不穿模不弹飞）。
     */
    private Vec3 resolveLiveBodyPlacementPos(@Nullable String partId, @Nullable Vec3 localOffset) {
        OrientedBox targetBox = partId != null ? this.obbRig.findCurrBox(partId) : null;
        if (targetBox == null) {
            targetBox = this.obbRig.findCurrBox("shoulder_l");
        }
        if (targetBox == null) {
            return this.rightGrabAnchorWorld.add(0.0D, 0.25D, 0.0D);
        }

        Vec3 rawLocal = localOffset != null ? localOffset : Vec3.ZERO;
        Vec3 clampedLocal = new Vec3(
                Mth.clamp(rawLocal.x, -targetBox.hx * 0.72D, targetBox.hx * 0.72D),
                Mth.clamp(rawLocal.y, -targetBox.hy * 0.72D, targetBox.hy * 0.72D),
                Mth.clamp(rawLocal.z, -targetBox.hz * 0.72D, targetBox.hz * 0.72D)
        );
        Vec3 worldRef = targetBox.localToWorld(clampedLocal);
        double topY = targetBox.queryTopSurfaceY(
                worldRef.x, worldRef.z,
                targetBox.broadPhase.minY - 1.0D,
                targetBox.broadPhase.maxY + 2.0D,
                0.25D
        );
        if (Double.isNaN(topY)) {
            topY = targetBox.center.y + verticalHalfExt(targetBox);
        }
        return new Vec3(worldRef.x, topY + 0.06D, worldRef.z);
    }

    private static double verticalHalfExt(OrientedBox box) {
        return Math.abs(box.axisX.y) * box.hx
                + Math.abs(box.axisY.y) * box.hy
                + Math.abs(box.axisZ.y) * box.hz;
    }

    /**
     * 统一温柔释放结算：精准置位 + 双端同步 + 撤掌手臂 OBB 短暂豁免（仅世界地面） + 落地全程免摔护盾。
     */
    private void finishGentlePlacement(Entity grabbed, Vec3 safePos, boolean isBodyPlacement) {
        this.resetGrabTransientFields();
        this.entityData.set(DATA_GRABBED_ID, -1);
        this.entityData.set(DATA_GRAB_STATE, GRAB_IDLE);

        // 放到世界地面时授予双端 50 ticks（2.5s）针对该巨娘全身的撤离碰撞豁免，
        // 避免 100x~500x 俯身起立时头/躯干/腿/巨掌 OBB 把地面玩家顶飞或扫飞摔死！
        // 放到她自己身体部位（头顶/肩膀等）时不开启豁免，确保玩家稳踩在她身上。
        if (!isBodyPlacement) {
            this.grantArmWithdrawalGrace(grabbed, this.computeWithdrawalGraceTicks(true), true);
        }

        if (this.level() instanceof ServerLevel sl && grabbed instanceof ServerPlayer sp) {
            sp.teleportTo(sl, safePos.x, safePos.y, safePos.z, sp.getYRot(), sp.getXRot());
            sp.connection.resetPosition();
        } else {
            grabbed.teleportTo(safePos.x, safePos.y, safePos.z);
        }

        grabbed.fallDistance = 0.0F;
        grabbed.resetFallDistance();
        grabbed.setDeltaMovement(Vec3.ZERO);
        grabbed.hurtMarked = true;
        if (isBodyPlacement) {
            grabbed.setOnGround(true);
        }

        // 清空抛掷残留追踪并启用全程免摔护盾（保护至真实世界实心方块上连续着地 5 tick 或最长 160 ticks）
        this.clearThrownTracking();
        this.activateGentleLandingShield(grabbed);
    }

    /**
     * 安全抛射玩家/实体：授予 1200ms 自身 OBB 碰撞豁免期 + 同步激活自适应低阻高空弹道飞行态 + 直推客户端权威发射包，
     * 并记录预计落点用于进入落点平面范围后的摔落伤害结算。
     */
    private void launchEntityWithThrowGrace(Entity target, Vec3 launchPos, Vec3 launchVel,
                                            GiantessPhysicsEvents.BallisticProfile profile,
                                            @Nullable Vec3 predictedLanding) {
        if (target instanceof Player p && p.getAbilities().flying) {
            p.getAbilities().flying = false;
            p.onUpdateAbilities();
        }
        // 抛掷前解除可能残留的温柔落地免摔护盾，确保 enableThrowFallDamage 开关准确生效
        GiantessPhysicsEvents.clearGentleFallShield(target);
        if (target.getUUID().equals(this.gentleLandingSafeUuid)) {
            this.gentleLandingSafeUuid = null;
            this.gentleLandingSafeTicks = 0;
            this.gentleLandingGroundedTicks = 0;
        }
        GiantessObbCollisionManager.grantThrowGrace(target, this.getId(), 1200L);
        target.setPos(launchPos.x, launchPos.y, launchPos.z);
        target.setDeltaMovement(launchVel);
        target.hurtMarked = true;
        target.fallDistance = 0.0F;
        if (target instanceof ServerPlayer sp) {
            sp.connection.resetPosition();
        }
        GiantessPhysicsEvents.activateBallisticFlight(target, profile, launchVel);
        this.thrownSafeUuid = target.getUUID();
        this.thrownSafeTicks = THROW_SAFE_TRACK_TICKS;
        this.thrownFallArmed = false;
        this.thrownStartFallY = 0.0D;
        this.thrownPrevY = launchPos.y;
        this.thrownTargetLanding = predictedLanding != null
                ? predictedLanding
                : predictThrowLanding(this.level(), launchPos, launchVel, profile, target);
        if (target instanceof ServerPlayer sp) {
            ModNetwork.sendThrowLaunchTo(sp, this.getId(), launchPos, launchVel, profile);
        }
    }

    /**
     * 按自适应低阻高空弹道 {@link GiantessPhysicsEvents.BallisticProfile} 模拟轨迹，
     * 求解预计落点坐标（与客户端 3D 体积白线预览 100% 同源）。
     */
    private static Vec3 predictThrowLanding(Level level, Vec3 start, Vec3 vel,
                                            GiantessPhysicsEvents.BallisticProfile profile, Entity entity) {
        Vec3 simPos = start;
        Vec3 simVel = vel;
        for (int step = 0; step < 420; step++) {
            Vec3 nextPos = simPos.add(simVel);
            simVel = profile.stepVelocity(simVel, step);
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
        // 倒地休眠态：允许玩家喂食甜品或使用治疗药水加速恢复并搀扶起身
        if (this.isIncapacitated()) {
            InteractionResult feedResult = this.survivalGuard.tryFeedOrHeal(this, player, hand);
            if (feedResult.consumesAction()) {
                return feedResult;
            }
        }
        int state = this.getGrabState();
        if (player == this.getGrabbedEntity() && (state == GRAB_HOLDING || state == GRAB_THROW_AIM)) {
            // 玩家被双手捧持或右手待抛时，由客户端控制器接管轮盘/抛投瞄准，避免单击放下
            return InteractionResult.PASS;
        }
        // 非控制器普通单次右键不再直接触发抓取（避免误触并兼容食物/道具交互）；
        // 先派发给已安装的角色逻辑扩展包（如偏好投喂/抚摸互动），未消费时交由客户端双击右键近距离沟通轮盘。
        GtsandboxAddonEvents.GiantessInteractEvent interactEvent = new GtsandboxAddonEvents.GiantessInteractEvent(
                this,
                GiantessModelCatalog.normalizeModelId(this.getModelPreset()),
                player,
                hand,
                held
        );
        MinecraftForge.EVENT_BUS.post(interactEvent);
        if (interactEvent.getInteractionResult() != InteractionResult.PASS) {
            return interactEvent.getInteractionResult();
        }
        return InteractionResult.PASS;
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
                        && !GiantessDummyEntity.this.isMovementLocked()
                        && GiantessDummyEntity.this.getGrabState() == GRAB_IDLE
                        && GiantessDummyEntity.this.getClimbState() == CLIMB_NONE
                        && GiantessDummyEntity.this.getPosture() != POSTURE_CURL_SLEEP
                        && !GiantessDummyEntity.this.isHeadLookSuppressed()
                        && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return !GiantessVisionSystem.enabled
                        && !GiantessDummyEntity.this.isMovementLocked()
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
                        && !GiantessDummyEntity.this.isMovementLocked()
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
        // 倒地或摆拍冻结态在 AI 目标和物理位移之前即刻清零水平速度并停步，杜绝倒地漂移滑行
        if (!this.level().isClientSide && this.isMovementLocked()) {
            this.getNavigation().stop();
            this.setDeltaMovement(0.0D, Math.min(0.0D, this.getDeltaMovement().y), 0.0D);
        }
        super.aiStep();
        if (!this.level().isClientSide) {
            // 还原上一帧真实惯性身体朝向，防止原版 LivingEntity.tickHeadTurn 在脚没迈步前偷扭身体！
            if (this.rotInertiaInitialized) {
                this.yBodyRot = this.jBodyYaw.value;
            }
            if (!this.hasDesiredMoveYaw || this.isMovementLocked()) {
                this.macroLocomotion.decayMomentumWhenIdle();
            }
            if (this.commandIdleHoldTicks > 0 && this.commandGotoTarget == null) {
                this.commandIdleHoldTicks--;
            }
            this.tryRestorePendingGrabServer();
            this.survivalGuard.tickServer(this);
            if (!this.isMovementLocked()) {
                this.tickClimbAndGaitServer();
                this.tickGrabSystemServer();
            } else {
                this.setDeltaMovement(0.0D, Math.min(0.0D, this.getDeltaMovement().y), 0.0D);
            }
            this.applyActionLayerServer();
            this.applyVisionLookControlServer();
            this.applyVisionBodyInteractionServer();
            this.applyHeavyTurningInertiaServer();
            this.applyUnifiedJointInertiaServer();
        } else {
            this.getClientPoseSmoother().sampleClientTick(this);
        }
        this.updateAllSolidParts();
        if (!this.level().isClientSide && this.pendingHoldingPlatformSnap) {
            this.pendingHoldingPlatformSnap = false;
            this.performHoldingPlatformInitialSnap();
        }
        if (!this.level().isClientSide) {
            this.tickFullBodyDestructionServer();
            this.visionSystem.tick(this);
            GiantessVisionSystem.VisionEvent visionEvent = this.visionSystem.consumeLatestEvent();
            if (!this.isIncapacitated() && !this.areEyesClosed()) {
                if (visionEvent == GiantessVisionSystem.VisionEvent.OWNER_SPOTTED) {
                    GiantessDialogueDispatcher.tryTrigger(
                            this, this.getModelPreset(), this.resolveDialoguePlayer(),
                            GiantessDialogueTrigger.VISION_SPOTTED);
                } else if (visionEvent == GiantessVisionSystem.VisionEvent.OWNER_LOST) {
                    GiantessDialogueDispatcher.tryTrigger(
                            this, this.getModelPreset(), this.resolveDialoguePlayer(),
                            GiantessDialogueTrigger.VISION_LOST);
                }
            }
            if (this.level() instanceof ServerLevel serverLevel) {
                MinecraftForge.EVENT_BUS.post(new GtsandboxAddonEvents.GiantessServerTickEvent(
                        serverLevel,
                        this,
                        GiantessModelCatalog.normalizeModelId(this.getModelPreset()),
                        visionEvent
                ));
            }
            // 低频刷新按维度持久化花名册（第 1 tick 或每 1 秒一次），确保走远卸载区块后终端仍能找到她
            if (this.tickCount == 1 || (this.tickCount % 20) == 0) {
                GiantessRegistrySavedData.recordIfServer(this);
            }
        }
        this.syncGrabbedEntityPosition();
    }

    public GiantessActionPlayer getActionPlayer() {
        return this.actionPlayer;
    }

    /**
     * 将 Layer 1 动作播放器（{@link GiantessActionPlayer}）叠加到当前服务端目标姿态通道，并同步新增 DoF。
     */
    private void applyActionLayerServer() {
        if (!this.actionPlayer.hasActiveClip() && !this.actionPlayer.isPoseStudioFrozen()) {
            this.entityData.set(DATA_PELVIS_SHIFT_Z, 0.0F);
            this.entityData.set(DATA_PELVIS_PITCH, 0.0F);
            this.entityData.set(DATA_PELVIS_YAW, 0.0F);
            this.entityData.set(DATA_PELVIS_ROLL, 0.0F);
            this.entityData.set(DATA_TORSO_YAW, 0.0F);
            this.entityData.set(DATA_HEAD_ROLL, 0.0F);
            this.entityData.set(DATA_LEFT_FOOT_YAW, 0.0F);
            this.entityData.set(DATA_LEFT_FOOT_ROLL, 0.0F);
            this.entityData.set(DATA_RIGHT_FOOT_YAW, 0.0F);
            this.entityData.set(DATA_RIGHT_FOOT_ROLL, 0.0F);
            this.entityData.set(DATA_LEFT_FOOT_ACTION_PITCH, 0.0F);
            this.entityData.set(DATA_RIGHT_FOOT_ACTION_PITCH, 0.0F);
            this.entityData.set(DATA_LEFT_HAND_X, 0.0F);
            this.entityData.set(DATA_LEFT_HAND_Y, 0.0F);
            this.entityData.set(DATA_LEFT_HAND_Z, 0.0F);
            this.entityData.set(DATA_RIGHT_HAND_X, 0.0F);
            this.entityData.set(DATA_RIGHT_HAND_Y, 0.0F);
            this.entityData.set(DATA_RIGHT_HAND_Z, 0.0F);
            this.entityData.set(DATA_BREAST_X, 0.0F);
            this.entityData.set(DATA_BREAST_Y, 0.0F);
            this.entityData.set(DATA_BREAST_Z, 0.0F);
            this.entityData.set(DATA_VULVA_X, 0.0F);
            this.entityData.set(DATA_VULVA_Y, 0.0F);
            this.entityData.set(DATA_VULVA_Z, 0.0F);
            this.entityData.set(DATA_VULVA_LEFT_Z, 0.0F);
            this.entityData.set(DATA_VULVA_RIGHT_Z, 0.0F);
            return;
        }

        // 1. 采集 Layer 0 现有期望姿态
        GiantessActionPlayer.LayerState s = this.actionLayerState;
        s.pelvisOffsetY = this.getPelvisOffsetPx();
        s.pelvisShiftX = this.getPelvisShiftXPx();
        s.pelvisShiftZ = 0.0F;
        s.pelvisPitch = 0.0F;
        s.pelvisYaw = 0.0F;
        s.pelvisRoll = 0.0F;
        s.torsoPitch = this.desiredTorsoPitch;
        s.torsoYaw = 0.0F;
        s.torsoRoll = this.desiredTorsoRoll;
        s.headRelYaw = Float.isNaN(this.getSyncedHeadYawDeg()) || Float.isNaN(this.getSyncedBodyYawDeg())
                ? 0.0F
                : Mth.wrapDegrees(this.getSyncedHeadYawDeg() - this.getSyncedBodyYawDeg());
        s.headPitch = Float.isNaN(this.getSyncedHeadPitchDeg()) ? this.getXRot() : this.getSyncedHeadPitchDeg();
        s.headRoll = 0.0F;

        s.leftLegUpX = this.desiredLeftLegUpX;
        s.leftLegUpY = this.desiredLeftLegUpY;
        s.leftLegUpZ = this.desiredLeftLegUpZ;
        s.leftLegLowX = this.desiredLeftLegLowX;
        s.rightLegUpX = this.desiredRightLegUpX;
        s.rightLegUpY = this.desiredRightLegUpY;
        s.rightLegUpZ = this.desiredRightLegUpZ;
        s.rightLegLowX = this.desiredRightLegLowX;

        s.leftArmUpX = Mth.lerp(this.desiredLeftArmIkWeight, this.desiredLeftArmWalkX, this.desiredLeftArmIkX);
        s.leftArmUpY = Mth.lerp(this.desiredLeftArmIkWeight, 0.0F, this.desiredLeftArmIkY);
        s.leftArmUpZ = Mth.lerp(this.desiredLeftArmIkWeight, this.desiredLeftArmWalkZ, 0.0F);
        s.leftArmLowX = Mth.lerp(this.desiredLeftArmIkWeight, this.desiredLeftArmWalkLowX, this.desiredLeftArmIkLowX);
        s.rightArmUpX = Mth.lerp(this.desiredRightArmIkWeight, this.desiredRightArmWalkX, this.desiredRightArmIkX);
        s.rightArmUpY = Mth.lerp(this.desiredRightArmIkWeight, 0.0F, this.desiredRightArmIkY);
        s.rightArmUpZ = Mth.lerp(this.desiredRightArmIkWeight, this.desiredRightArmWalkZ, 0.0F);
        s.rightArmLowX = Mth.lerp(this.desiredRightArmIkWeight, this.desiredRightArmWalkLowX, this.desiredRightArmIkLowX);

        s.leftFootYaw = 0.0F;
        s.leftFootRoll = 0.0F;
        s.rightFootYaw = 0.0F;
        s.rightFootRoll = 0.0F;
        s.leftFootPitch = 0.0F;
        s.rightFootPitch = 0.0F;
        s.leftHandX = 0.0F;
        s.leftHandY = 0.0F;
        s.leftHandZ = 0.0F;
        s.rightHandX = 0.0F;
        s.rightHandY = 0.0F;
        s.rightHandZ = 0.0F;
        s.breastX = 0.0F;
        s.breastY = 0.0F;
        s.breastZ = 0.0F;
        s.vulvaX = 0.0F;
        s.vulvaY = 0.0F;
        s.vulvaZ = 0.0F;
        s.vulvaLeftZ = 0.0F;
        s.vulvaRightZ = 0.0F;

        // 2. 执行 Layer 1 混合与 Layer 2 解剖限位
        this.actionPlayer.tickAndApply(s);

        // 2.5 无力倒地动作按当前模型的真实骨盆枢轴与躯干厚度自适应贴地，彻底解决沙林等高腿模型倒地浮空问题
        if (this.actionPlayer.isPlayingClip(work.wstudio.gtsandbox.api.pose.ActionClipCatalog.CLIP_INCAPACITATED)) {
            GiantessRigProportions rig = this.getRigProportions();
            float targetPvY = Math.max(3.50F, rig.torsoHalfW() * 0.98F + 0.65F);
            float standardPvY = Math.max(3.50F, GiantessRigProportions.STANDARD.torsoHalfW() * 0.98F + 0.65F);
            float modelOffsetDelta = (targetPvY - rig.torsoPivotY())
                    - (standardPvY - GiantessRigProportions.STANDARD.torsoPivotY());
            s.pelvisOffsetY += modelOffsetDelta;
            this.desiredLeftFootGroundW = 0.0F;
            this.desiredRightFootGroundW = 0.0F;
            this.entityData.set(DATA_LEFT_FOOT_GROUND_W, 0.0F);
            this.entityData.set(DATA_RIGHT_FOOT_GROUND_W, 0.0F);
            this.entityData.set(DATA_EYES_CLOSED, true);
        }

        // 3. 回写核心期望值（继续走统一二阶弹簧惯性）
        this.entityData.set(DATA_PELVIS_OFFSET_PX, s.pelvisOffsetY);
        this.entityData.set(DATA_PELVIS_SHIFT_X, s.pelvisShiftX);
        this.entityData.set(DATA_PELVIS_SHIFT_Z, s.pelvisShiftZ);
        this.entityData.set(DATA_PELVIS_PITCH, s.pelvisPitch);
        this.entityData.set(DATA_PELVIS_YAW, s.pelvisYaw);
        this.entityData.set(DATA_PELVIS_ROLL, s.pelvisRoll);

        this.desiredTorsoPitch = s.torsoPitch;
        this.entityData.set(DATA_TORSO_YAW, s.torsoYaw);
        this.desiredTorsoRoll = s.torsoRoll;
        this.entityData.set(DATA_HEAD_ROLL, s.headRoll);

        this.desiredLeftLegUpX = s.leftLegUpX;
        this.desiredLeftLegUpY = s.leftLegUpY;
        this.desiredLeftLegUpZ = s.leftLegUpZ;
        this.desiredLeftLegLowX = s.leftLegLowX;
        this.desiredRightLegUpX = s.rightLegUpX;
        this.desiredRightLegUpY = s.rightLegUpY;
        this.desiredRightLegUpZ = s.rightLegUpZ;
        this.desiredRightLegLowX = s.rightLegLowX;

        this.desiredLeftArmWalkX = s.leftArmUpX;
        this.desiredLeftArmIkX = s.leftArmUpX;
        this.desiredLeftArmIkY = s.leftArmUpY;
        this.desiredLeftArmWalkZ = s.leftArmUpZ;
        this.desiredLeftArmWalkLowX = s.leftArmLowX;
        this.desiredLeftArmIkLowX = s.leftArmLowX;

        this.desiredRightArmWalkX = s.rightArmUpX;
        this.desiredRightArmIkX = s.rightArmUpX;
        this.desiredRightArmIkY = s.rightArmUpY;
        this.desiredRightArmWalkZ = s.rightArmUpZ;
        this.desiredRightArmWalkLowX = s.rightArmLowX;
        this.desiredRightArmIkLowX = s.rightArmLowX;

        this.entityData.set(DATA_LEFT_FOOT_YAW, s.leftFootYaw);
        this.entityData.set(DATA_LEFT_FOOT_ROLL, s.leftFootRoll);
        this.entityData.set(DATA_RIGHT_FOOT_YAW, s.rightFootYaw);
        this.entityData.set(DATA_RIGHT_FOOT_ROLL, s.rightFootRoll);
        this.entityData.set(DATA_LEFT_FOOT_ACTION_PITCH, s.leftFootPitch);
        this.entityData.set(DATA_RIGHT_FOOT_ACTION_PITCH, s.rightFootPitch);

        this.entityData.set(DATA_LEFT_HAND_X, s.leftHandX);
        this.entityData.set(DATA_LEFT_HAND_Y, s.leftHandY);
        this.entityData.set(DATA_LEFT_HAND_Z, s.leftHandZ);
        this.entityData.set(DATA_RIGHT_HAND_X, s.rightHandX);
        this.entityData.set(DATA_RIGHT_HAND_Y, s.rightHandY);
        this.entityData.set(DATA_RIGHT_HAND_Z, s.rightHandZ);

        this.entityData.set(DATA_BREAST_X, s.breastX);
        this.entityData.set(DATA_BREAST_Y, s.breastY);
        this.entityData.set(DATA_BREAST_Z, s.breastZ);
        this.entityData.set(DATA_VULVA_X, s.vulvaX);
        this.entityData.set(DATA_VULVA_Y, s.vulvaY);
        this.entityData.set(DATA_VULVA_Z, s.vulvaZ);
        this.entityData.set(DATA_VULVA_LEFT_Z, s.vulvaLeftZ);
        this.entityData.set(DATA_VULVA_RIGHT_Z, s.vulvaRightZ);

        // 4. 若请求立即定格（snap），同步弹簧初值避免拖尾
        if (this.actionPlayer.consumePendingSnap()) {
            this.jTorsoPitch.snap(this.desiredTorsoPitch);
            this.jTorsoRoll.snap(this.desiredTorsoRoll);
            this.jLeftLegUpX.snap(this.desiredLeftLegUpX);
            this.jLeftLegUpY.snap(this.desiredLeftLegUpY);
            this.jLeftLegUpZ.snap(this.desiredLeftLegUpZ);
            this.jLeftLegLowX.snap(this.desiredLeftLegLowX);
            this.jRightLegUpX.snap(this.desiredRightLegUpX);
            this.jRightLegUpY.snap(this.desiredRightLegUpY);
            this.jRightLegUpZ.snap(this.desiredRightLegUpZ);
            this.jRightLegLowX.snap(this.desiredRightLegLowX);
            this.jLeftArmUpX.snap(s.leftArmUpX);
            this.jLeftArmUpY.snap(s.leftArmUpY);
            this.jLeftArmUpZ.snap(s.leftArmUpZ);
            this.jLeftArmLowX.snap(s.leftArmLowX);
            this.jRightArmUpX.snap(s.rightArmUpX);
            this.jRightArmUpY.snap(s.rightArmUpY);
            this.jRightArmUpZ.snap(s.rightArmUpZ);
            this.jRightArmLowX.snap(s.rightArmLowX);
        }
        if (this.actionPlayer.isSuppressingLookAt()) {
            float bodyYaw = Float.isNaN(this.getSyncedBodyYawDeg()) ? this.yBodyRot : this.getSyncedBodyYawDeg();
            this.entityData.set(DATA_HEAD_YAW, bodyYaw + s.headRelYaw);
            this.entityData.set(DATA_HEAD_PITCH, s.headPitch);
            this.entityData.set(DATA_HEAD_WATCH_WEIGHT, 0.0F);
        }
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
                || this.isMovementLocked()
                || this.getPosture() == POSTURE_CURL_SLEEP
                || this.actionPlayer.isSuppressingLookAt()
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
        float speed = Math.max(1.8F, this.getHeadRotSpeed() * look.turnSpeedMul());
        this.getLookControl().setLookAt(
                look.worldPos().x, look.worldPos().y, look.worldPos().z, speed, speed);
    }

    /**
     * 视觉互动肢体微表达：当巨娘低头专注看着身前近距玩家时，柔和地微微俯身前倾并轻微好奇歪头，
     * 告别僵硬直立高抬头的木偶感；行走、抓取、攻击、倒地或玩家在身上时平滑归零不干扰物理。
     */
    private void applyVisionBodyInteractionServer() {
        float targetLeanDeg = 0.0F;
        float targetHeadRollDeg = 0.0F;

        boolean canExpress = GiantessVisionSystem.enabled
                && !this.isMovementLocked()
                && !this.actionPlayer.hasActiveClip()
                && this.getGrabState() == GRAB_IDLE
                && this.getClimbState() == CLIMB_NONE
                && !this.isDirectedAttackActive()
                && !this.isHeadLookSuppressed()
                && this.getPosture() != POSTURE_CURL_SLEEP;

        if (canExpress) {
            GiantessVisionSystem.VisionLookTarget look = this.visionSystem.getSuggestedLookTarget();
            boolean watchingPlayer = look != null
                    && (look.reason() == GiantessVisionSystem.LookTargetReason.OWNER
                    || look.reason() == GiantessVisionSystem.LookTargetReason.UNDERFOOT
                    || look.reason() == GiantessVisionSystem.LookTargetReason.NEARBY_CURIOSITY);

            if (watchingPlayer) {
                float scale = this.getGiantessScale();
                Vec3 tgt = look.worldPos();
                double dx = tgt.x - this.getX();
                double dz = tgt.z - this.getZ();
                double horizDist = Math.hypot(dx, dz);
                double interactRadius = Math.max(12.0D, scale * 2.25D);

                if (horizDist <= interactRadius) {
                    double dy = tgt.y - this.getEyeY();
                    float worldDownDeg = (float) (-Math.toDegrees(Math.atan2(dy, Math.max(0.4D, horizDist))));
                    float proximity = 1.0F - Mth.clamp((float) (horizDist / interactRadius), 0.0F, 1.0F);

                    // 站立静止时，看脚下越陡越近，上身越温柔地微微俯身前倾（最多 -18°），自然俯视玩家
                    boolean standingStill = this.getPosture() == POSTURE_STANDING
                            && this.getDeltaMovement().horizontalDistanceSqr() < 0.0012D;
                    if (standingStill && worldDownDeg > 24.0F) {
                        float steepness = Mth.clamp((worldDownDeg - 24.0F) / 42.0F, 0.0F, 1.0F);
                        targetLeanDeg = -(4.0F + 14.0F * steepness * (0.45F + 0.55F * proximity));
                    }

                    // 灵动微歪头：随玩家相对身体左右方位 + 极缓慢呼吸节律轻轻歪头端详
                    float yawToTarget = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
                    float relYaw = Mth.wrapDegrees(yawToTarget - this.yBodyRot);
                    float sideBias = Mth.clamp(relYaw / 45.0F, -1.0F, 1.0F);
                    float gentleSway = Mth.sin((this.tickCount + (this.getId() & 0x3F)) * 0.032F) * 3.2F;
                    targetHeadRollDeg = Mth.clamp(sideBias * 7.0F + gentleSway, -10.5F, 10.5F);
                }
            }
        }

        this.visionLeanTorsoPitchDeg = Mth.lerp(0.11F, this.visionLeanTorsoPitchDeg, targetLeanDeg);
        this.visionCuriousHeadRollDeg = Mth.lerp(0.12F, this.visionCuriousHeadRollDeg, targetHeadRollDeg);
        if (Math.abs(this.visionLeanTorsoPitchDeg) < 0.05F) {
            this.visionLeanTorsoPitchDeg = 0.0F;
        }
        if (Math.abs(this.visionCuriousHeadRollDeg) < 0.05F) {
            this.visionCuriousHeadRollDeg = 0.0F;
        }

        if (this.visionLeanTorsoPitchDeg != 0.0F) {
            this.desiredTorsoPitch = Mth.clamp(this.desiredTorsoPitch + this.visionLeanTorsoPitchDeg, -86.0F, 28.0F);
        }
        if (!this.actionPlayer.hasActiveClip() && !this.actionPlayer.isPoseStudioFrozen()) {
            this.entityData.set(DATA_HEAD_ROLL, this.visionCuriousHeadRollDeg);
        }
    }

    /**
     * 计算本 tick 期望身体目标朝向（未经过脚部转髋许可前的原始意图朝向）。
     */
    private float computeRawTargetBodyYaw() {
        int grabState = this.getGrabState();
        if ((grabState == GRAB_HOLDING && !this.isFreeToTurnWhileHolding())
                || grabState == GRAB_THROW_AIM
                || grabState == GRAB_PLACING || grabState == GRAB_PLACING_SHOULDER) {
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
        if (this.isBodyTurnSuppressedByNearbyPlayer()) {
            return curBody;
        }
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
        float maxHeadYawDeg = Mth.lerp(sizeT, 8.2F, 3.6F);
        float maxHeadPitchDeg = Mth.lerp(sizeT, 6.8F, 3.0F);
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

        if ((grabState == GRAB_HOLDING && !this.isFreeToTurnWhileHolding())
                || grabState == GRAB_THROW_AIM
                || grabState == GRAB_PLACING || grabState == GRAB_PLACING_SHOULDER
                || (grabState == GRAB_WALK_AND_PLACE && this.grabSubPhase == 1)) {
            targetBodyYaw = this.lockedGrabBodyYaw;
            targetHeadYaw = this.lockedGrabBodyYaw;
            if (grabState == GRAB_WALK_AND_PLACE || grabState == GRAB_PLACING) {
                maxBodyYawDeg *= 1.85F;
                turnStiffness = Math.min(0.38F, turnStiffness * 1.75F);
            }
        } else if (grabState == GRAB_REACHING && this.getGrabbedEntity() != null) {
            Entity grabTarget = this.getGrabbedEntity();
            float desiredGrabYaw = (float) (Mth.atan2(
                    grabTarget.getZ() - this.getZ(), grabTarget.getX() - this.getX()) * Mth.RAD_TO_DEG) - 90.0F;
            float curYaw = this.rotInertiaInitialized ? this.jBodyYaw.value : this.yBodyRot;
            float grabYawErr = Math.abs(Mth.wrapDegrees(desiredGrabYaw - curYaw));
            // 侧身/背身抓取时主动强制面向玩家转身（突破原步态许可滞后），并在 100x 下保持利落干脆！
            if (grabYawErr > 12.0F) {
                targetBodyYaw = desiredGrabYaw;
                maxBodyYawDeg *= 2.25F;
                turnStiffness = Math.min(0.42F, turnStiffness * 2.15F);
                turnDamping = Math.min(turnDamping, 0.64F);
                maxHeadYawDeg *= 1.85F;
            } else if (this.hasGaitAllowedBodyYaw) {
                targetBodyYaw = this.gaitAllowedBodyYaw;
            } else {
                targetBodyYaw = desiredGrabYaw;
            }
        } else if (grabState == GRAB_WINDUP_THROW) {
            targetBodyYaw = this.lockedGrabBodyYaw;
            targetHeadYaw = this.lockedGrabBodyYaw;
            maxBodyYawDeg *= 1.85F;
            turnStiffness *= 1.45F;
        } else if (this.isMovementLocked()) {
            targetBodyYaw = this.jBodyYaw.value;
            if (this.actionPlayer.isSuppressingLookAt()) {
                float actionHeadYaw = this.getSyncedHeadYawDeg();
                float actionHeadPitch = this.getSyncedHeadPitchDeg();
                if (!Float.isNaN(actionHeadYaw)) {
                    targetHeadYaw = actionHeadYaw;
                }
                if (!Float.isNaN(actionHeadPitch)) {
                    targetHeadPitch = actionHeadPitch;
                }
            }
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
        float smoothHeadYaw;
        float smoothHeadPitch;
        if (this.actionPlayer.isSuppressingLookAt()) {
            // 动作层接管头姿期间直接保留动作层已写入的精确头朝向，防止被旧 yHeadRot 覆盖导致头姿失效
            smoothHeadYaw = Float.isNaN(this.getSyncedHeadYawDeg()) ? targetHeadYaw : this.getSyncedHeadYawDeg();
            smoothHeadPitch = Float.isNaN(this.getSyncedHeadPitchDeg()) ? targetHeadPitch : this.getSyncedHeadPitchDeg();
            this.jHeadYaw.snap(smoothHeadYaw);
            this.jHeadPitch.snap(smoothHeadPitch);
        } else {
            smoothHeadYaw = this.jHeadYaw.stepAngle(targetHeadYaw, turnStiffness * 1.25F, turnDamping, maxHeadYawDeg);
            float relHead = Mth.clamp(Mth.wrapDegrees(smoothHeadYaw - smoothBodyYaw), -72.0F, 72.0F);
            smoothHeadYaw = Mth.wrapDegrees(smoothBodyYaw + relHead);
            this.jHeadYaw.value = smoothHeadYaw;
            // 当上身因视觉互动微微前倾俯身时，同步扣除躯干前倾贡献，保证双眼精准对准玩家而不过冲
            float compensatedHeadPitch = this.visionLeanTorsoPitchDeg < -0.25F
                    ? (targetHeadPitch + this.jTorsoPitch.value * 0.85F)
                    : targetHeadPitch;
            smoothHeadPitch = this.jHeadPitch.step(Mth.clamp(compensatedHeadPitch, -45.0F, 72.0F),
                    turnStiffness * 1.25F, turnDamping, maxHeadPitchDeg);
        }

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
            this.desiredLeftFootGroundW = pp.leftFootGroundWeight();
            this.desiredRightFootGroundW = pp.rightFootGroundWeight();
            this.desiredLeftFootSwingPitch = pp.leftFootSwingPitchDeg();
            this.desiredRightFootSwingPitch = pp.rightFootSwingPitchDeg();
            this.desiredLeftFootGrounded = pp.leftFootGroundWeight() >= 0.85F;
            this.desiredRightFootGrounded = pp.rightFootGroundWeight() >= 0.85F;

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
        // 注意：双手捧持 / 掌拍左手托持 / 放下阶段由抓取系统驱动左臂 IK，严禁在此衰减拉扯；
        // 单手抓起（非掌拍）时左臂空闲，自然衰减放回身侧
        int curGrabState = this.getGrabState();
        boolean palmSlamHold = curGrabState == GRAB_HOLDING
                && this.directedAttackController.isActive()
                && this.directedAttackController.getMode() == GiantessDirectedAttackController.MODE_PALM_SLAM;
        boolean grabDrivesLeftArm = (curGrabState == GRAB_HOLDING && (!this.isGrabSingleHand() || palmSlamHold))
                || curGrabState == GRAB_WALK_AND_PLACE
                || curGrabState == GRAB_PLACING
                || curGrabState == GRAB_PLACING_SHOULDER;
        if (!this.climbController.isClimbing()) {
            if (!grabDrivesLeftArm) {
                this.desiredLeftArmIkWeight = Mth.lerp(0.18F, this.desiredLeftArmIkWeight, 0.0F);
                if (this.desiredLeftArmIkWeight < 0.01F) {
                    this.desiredLeftArmIkWeight = 0.0F;
                }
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
            this.desiredLeftFootGroundW = cf.leftFootGroundWeight();
            this.desiredRightFootGroundW = cf.rightFootGroundWeight();
            this.desiredLeftFootSwingPitch = 0.0F;
            this.desiredRightFootSwingPitch = 0.0F;
            this.desiredLeftFootGrounded = cf.leftFootGroundWeight() >= 0.80F;
            this.desiredRightFootGrounded = cf.rightFootGroundWeight() >= 0.80F;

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
                this.desiredLeftFootGroundW = attackPose.leftFootGroundWeight();
                this.desiredRightFootGroundW = attackPose.rightFootGroundWeight();
                this.desiredLeftFootSwingPitch = attackPose.leftFootSwingPitchDeg();
                this.desiredRightFootSwingPitch = attackPose.rightFootSwingPitchDeg();
                this.desiredLeftFootGrounded = attackPose.leftFootGroundWeight() >= 0.85F;
                this.desiredRightFootGrounded = attackPose.rightFootGroundWeight() >= 0.85F;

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
        this.desiredLeftFootGrounded = pose.leftFootGrounded();
        this.desiredRightFootGrounded = pose.rightFootGrounded();
        this.desiredLeftFootGroundW = pose.leftFootGroundWeight();
        this.desiredRightFootGroundW = pose.rightFootGroundWeight();
        this.desiredLeftFootSwingPitch = pose.leftFootSwingPitchDeg();
        this.desiredRightFootSwingPitch = pose.rightFootSwingPitchDeg();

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
        GiantessSoundResolver.playScaled(
                serverLevel, this.getModelPreset(), GiantessSoundSlot.CLIMB_HAND,
                handPos.x, handPos.y, handPos.z, SoundSource.NEUTRAL,
                state.getSoundType().getStepSound(), volume, pitch, scale, false);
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
                && this.postureController.hasSettled()) {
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
        // 放松换腿与休息呼吸只更新碰撞，不把巨型肢体的被动位移当作清障动作。
        if (!activeMotion && this.onGround() && this.getClimbState() == CLIMB_NONE && !this.isDirectedAttackActive()
                && (posture == POSTURE_STANDING ? this.gaitController.isResting() : this.postureController.hasSettled())) {
            return;
        }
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
        GiantessSoundResolver.playScaled(
                serverLevel, this.getModelPreset(), GiantessSoundSlot.POSTURE_SETTLE,
                this.getX(), this.getY(), this.getZ(), SoundSource.NEUTRAL,
                groundState.getSoundType().getStepSound(), volume, pitch, scale, false);
        if (scale >= 10.0F) {
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_SUB_BASS,
                    this.getX(), this.getY(), this.getZ(), SoundSource.NEUTRAL,
                    SoundEvents.RAVAGER_STEP, volume * 0.80F, pitch, scale, false);
        }
    }

    /**
     * 高空坠落重击着地时由运动引擎统一调用：触发大范围冲击波、强镜头震感、落地重响与砸坑破坏。
     */
    public void onHeavyGroundLanding(float fallDistance) {
        this.onHeavyGroundLanding(fallDistance, Math.abs(Math.min(0.0D, this.getDeltaMovement().y)));
    }

    /**
     * 高空坠落重击着地时调用（携带撞击瞬间真实垂直速度以精确计算势能转动能）。
     */
    public void onHeavyGroundLanding(float fallDistance, double impactSpeedY) {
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

        GiantessStompFeedback.emitHeavyLandingImpact(
                serverLevel, this, impactPos, scale, fallDistance, impactSpeedY, isWater
        );

        if (this.footstepSoundScale <= 0.001F) {
            return;
        }
        float volume = (this.getFootstepHearingRadiusBlocks() / 16.0F) * 1.45F;
        float pitch = Mth.clamp(0.68F - scale * 0.004F, 0.50F, 0.72F);
        if (isWater) {
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.HEAVY_LANDING_WATER,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.GENERIC_SPLASH, volume, pitch, scale, false);
        } else {
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.HEAVY_LANDING_LAND,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.RAVAGER_STEP, volume, pitch, scale, false);
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_SUB_BASS,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.WARDEN_STEP, volume * 1.15F, 0.50F, scale, false);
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

        // 爆发重踏 / 掌拍下砸瞬间提升关节刚度与限速；主动俯身抓人/放下期间同样提升灵活性跟手追人
        boolean fastSlam = this.directedAttackController.isInFastSlam();
        int grabState = this.getGrabState();
        boolean activeGrabFlex = grabState == GRAB_REACHING
                || (grabState == GRAB_HOLDING && this.grabSubPhase == 0)
                || grabState == GRAB_PLACING
                || grabState == GRAB_PLACING_SHOULDER
                || (grabState == GRAB_WALK_AND_PLACE && this.grabSubPhase == 1);
        boolean throwActive = grabState == GRAB_WINDUP_THROW;
        boolean windmillThrow = throwActive && this.grabThrowWindmillActive;
        boolean throwWhipWindow = throwActive && this.grabSubPhase == 0 && this.throwWindupTicks >= 6;
        float torsoStiffness = stiffness * 0.75F;
        if (fastSlam) {
            stiffness = Math.min(0.68F, stiffness * 2.15F);
            torsoStiffness = Math.min(0.62F, torsoStiffness * 2.15F);
            maxDegPerTick *= 2.30F;
            torsoMaxDeg *= 1.95F;
        } else if (windmillThrow) {
            stiffness = 0.72F;
            damping = 0.46F;
            torsoStiffness = 0.56F;
            maxDegPerTick = Math.max(maxDegPerTick * 3.00F, 48.0F);
            torsoMaxDeg = Math.max(torsoMaxDeg * 2.40F, 15.0F);
        } else if (throwActive) {
            stiffness = 0.70F;
            damping = 0.48F;
            torsoStiffness = 0.54F;
            maxDegPerTick = Math.max(maxDegPerTick * 2.60F, 40.0F);
            torsoMaxDeg = Math.max(torsoMaxDeg * 2.00F, 12.0F);
        } else if (activeGrabFlex) {
            stiffness = Math.min(0.54F, stiffness * 1.65F);
            torsoStiffness = Math.min(0.46F, torsoStiffness * 1.65F);
            maxDegPerTick *= 1.75F;
            torsoMaxDeg *= 1.85F;
        }

        float torsoPitch = this.jTorsoPitch.step(this.desiredTorsoPitch, torsoStiffness, damping, torsoMaxDeg);
        float torsoRoll = this.jTorsoRoll.step(this.desiredTorsoRoll, torsoStiffness, damping, torsoMaxDeg);

        float lLegTargetUpX = this.desiredLeftLegUpX;
        float lLegTargetUpY = this.desiredLeftLegUpY;
        float lLegTargetUpZ = this.desiredLeftLegUpZ;
        float lLegTargetLowX = this.desiredLeftLegLowX;

        float rLegTargetUpX = this.desiredRightLegUpX;
        float rLegTargetUpY = this.desiredRightLegUpY;
        float rLegTargetUpZ = this.desiredRightLegUpZ;
        float rLegTargetLowX = this.desiredRightLegLowX;

        // 下肢防穿模抬膝保护：严格仅对摆动离地脚生效！严禁把稳踩地面的承重支撑脚强行抬离地面发漂！
        boolean squatGrabbing = Math.abs(this.grabPelvisSquatPx) > 0.1F;
        double pelvisPx = this.getPelvisOffsetPx();
        double shiftX = this.getPelvisShiftXPx();
        double pelvisPivotY = this.getRigProportions().torsoPivotY() + pelvisPx;
        if (this.getClimbState() == CLIMB_NONE && this.getPosture() == POSTURE_STANDING
                && !this.directedAttackController.isOverridingPose() && !squatGrabbing) {
            if (!this.desiredLeftFootGrounded) {
                float lLegClip = this.measureLegTerrainClip(true, lLegTargetUpX, lLegTargetUpY, lLegTargetUpZ, lLegTargetLowX, pelvisPx, shiftX);
                if (lLegClip > 0.01F) {
                    lLegTargetUpX += 26.0F * lLegClip;
                    lLegTargetUpZ -= 8.0F * lLegClip;
                    lLegTargetLowX -= 30.0F * lLegClip;
                }
            }
            if (!this.desiredRightFootGrounded) {
                float rLegClip = this.measureLegTerrainClip(false, rLegTargetUpX, rLegTargetUpY, rLegTargetUpZ, rLegTargetLowX, pelvisPx, shiftX);
                if (rLegClip > 0.01F) {
                    rLegTargetUpX += 26.0F * rLegClip;
                    rLegTargetUpZ += 8.0F * rLegClip;
                    rLegTargetLowX -= 30.0F * rLegClip;
                }
            }
        }

        // 区分承重支撑腿与摆动腿：支撑腿（或深蹲抓取双腿）用无超调高频一阶追踪紧钉骨盆与地面落点，彻底根治滑步发漂！
        boolean stanceLockLeft = !fastSlam && (this.desiredLeftFootGrounded || squatGrabbing)
                && this.getPosture() == POSTURE_STANDING && this.getClimbState() == CLIMB_NONE;
        boolean stanceLockRight = !fastSlam && (this.desiredRightFootGrounded || squatGrabbing)
                && this.getPosture() == POSTURE_STANDING && this.getClimbState() == CLIMB_NONE;
        float stanceAlpha = squatGrabbing ? 0.90F : 0.86F;
        float stanceMaxDeg = Math.max(maxDegPerTick * 2.8F, 36.0F);

        float lLegUpX = stanceLockLeft
                ? this.jLeftLegUpX.stepStance(lLegTargetUpX, stanceAlpha, stanceMaxDeg)
                : this.jLeftLegUpX.step(lLegTargetUpX, stiffness, damping, maxDegPerTick);
        float lLegUpY = stanceLockLeft
                ? this.jLeftLegUpY.stepStance(lLegTargetUpY, stanceAlpha, stanceMaxDeg * 0.9F)
                : this.jLeftLegUpY.step(lLegTargetUpY, stiffness * 0.90F, damping, maxDegPerTick * 0.85F);
        float lLegUpZ = stanceLockLeft
                ? this.jLeftLegUpZ.stepStance(lLegTargetUpZ, stanceAlpha, stanceMaxDeg * 0.8F)
                : this.jLeftLegUpZ.step(lLegTargetUpZ, stiffness * 0.85F, damping, maxDegPerTick * 0.7F);
        float lLegLowX = stanceLockLeft
                ? this.jLeftLegLowX.stepStance(lLegTargetLowX, stanceAlpha, stanceMaxDeg * 1.15F)
                : this.jLeftLegLowX.step(lLegTargetLowX, stiffness * 1.05F, damping, maxDegPerTick * 1.15F);

        float rLegUpX = stanceLockRight
                ? this.jRightLegUpX.stepStance(rLegTargetUpX, stanceAlpha, stanceMaxDeg)
                : this.jRightLegUpX.step(rLegTargetUpX, stiffness, damping, maxDegPerTick);
        float rLegUpY = stanceLockRight
                ? this.jRightLegUpY.stepStance(rLegTargetUpY, stanceAlpha, stanceMaxDeg * 0.9F)
                : this.jRightLegUpY.step(rLegTargetUpY, stiffness * 0.90F, damping, maxDegPerTick * 0.85F);
        float rLegUpZ = stanceLockRight
                ? this.jRightLegUpZ.stepStance(rLegTargetUpZ, stanceAlpha, stanceMaxDeg * 0.8F)
                : this.jRightLegUpZ.step(rLegTargetUpZ, stiffness * 0.85F, damping, maxDegPerTick * 0.7F);
        float rLegLowX = stanceLockRight
                ? this.jRightLegLowX.stepStance(rLegTargetLowX, stanceAlpha, stanceMaxDeg * 1.15F)
                : this.jRightLegLowX.step(rLegTargetLowX, stiffness * 1.05F, damping, maxDegPerTick * 1.15F);

        // 融合步态平衡臂角与 2-Bone Arm IK（并叠加行走手臂地形防穿模避让）
        float lW = this.desiredLeftArmIkWeight;
        float rW = this.desiredRightArmIkWeight;

        boolean actionActive = this.actionPlayer.hasActiveClip() || this.actionPlayer.isPoseStudioFrozen();
        float lTargetX = Mth.lerp(lW, this.desiredLeftArmWalkX, this.desiredLeftArmIkX);
        float lTargetY = actionActive ? this.desiredLeftArmIkY : Mth.lerp(lW, 0.0F, this.desiredLeftArmIkY);
        float lTargetZ = actionActive ? this.desiredLeftArmWalkZ : Mth.lerp(lW, this.desiredLeftArmWalkZ, 0.0F);
        float lTargetLowX = Mth.lerp(lW, this.desiredLeftArmWalkLowX, this.desiredLeftArmIkLowX);

        float rTargetX = Mth.lerp(rW, this.desiredRightArmWalkX, this.desiredRightArmIkX);
        float rTargetY = actionActive ? this.desiredRightArmIkY : Mth.lerp(rW, 0.0F, this.desiredRightArmIkY);
        float rTargetZ = actionActive ? this.desiredRightArmWalkZ : Mth.lerp(rW, this.desiredRightArmWalkZ, 0.0F);
        float rTargetLowX = Mth.lerp(rW, this.desiredRightArmWalkLowX, this.desiredRightArmIkLowX);

        // 非攀爬/非抓取态下，多点检测双臂（上臂中点/手肘/前臂中点/手掌外缘）与山岩及地面净空，连续柔和避让防穿模！
        // 动作播放器激活时放行精确动作关键帧，避免手臂被地形避让强行上举破坏姿态。
        if (lW < 0.25F && !actionActive) {
            float hitRatio = this.measureArmTerrainClip(true, lTargetX, lTargetY, lTargetZ, lTargetLowX,
                    pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
            if (hitRatio > 0.01F) {
                lTargetX += 38.0F * hitRatio;
                lTargetZ = Mth.lerp(hitRatio, lTargetZ, -1.5F);
                lTargetLowX = Math.max(lTargetLowX, 20.0F + 44.0F * hitRatio);
            }
        }
        if (rW < 0.25F && !throwActive && !actionActive) {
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

        float rArmStiff = throwWhipWindow ? 0.82F : stiffness;
        float rArmDamp = throwWhipWindow ? 0.42F : damping;
        float rArmMaxDeg = throwWhipWindow ? (windmillThrow ? 56.0F : 46.0F) : maxDegPerTick;
        float rArmUpX = this.jRightArmUpX.step(rTargetX, rArmStiff, rArmDamp, rArmMaxDeg);
        float rArmUpY = this.jRightArmUpY.step(rTargetY, rArmStiff, rArmDamp, rArmMaxDeg);
        float rArmUpZ = this.jRightArmUpZ.step(rTargetZ, rArmStiff * 0.85F, rArmDamp, rArmMaxDeg * 0.8F);
        float rArmLowX = this.jRightArmLowX.step(rTargetLowX, rArmStiff * 1.05F, rArmDamp, rArmMaxDeg * 1.1F);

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
        this.entityData.set(DATA_LEFT_FOOT_GROUND_W, Mth.clamp(this.desiredLeftFootGroundW, 0.0F, 1.0F));
        this.entityData.set(DATA_RIGHT_FOOT_GROUND_W, Mth.clamp(this.desiredRightFootGroundW, 0.0F, 1.0F));
        this.entityData.set(DATA_LEFT_FOOT_SWING_PITCH, this.desiredLeftFootSwingPitch);
        this.entityData.set(DATA_RIGHT_FOOT_SWING_PITCH, this.desiredRightFootSwingPitch);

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

        // 触发方向 1：远距冲击尘土/水花粒子环、低频相机微震与基于动能/硬度的分帧脚印破坏
        Vec3 vel = this.getDeltaMovement();
        GiantessStompFeedback.emitFootImpact(
                serverLevel, this, footPos, scale, jogRun, strideRun, isWater,
                vel.horizontalDistance(), Math.abs(Math.min(0.0D, vel.y))
        );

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
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_WATER,
                    footPos.x, footPos.y, footPos.z, SoundSource.NEUTRAL,
                    SoundEvents.GENERIC_SPLASH, baseVolume, lowPitch, scale, false);
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_LAND,
                    footPos.x, footPos.y, footPos.z, SoundSource.NEUTRAL,
                    SoundEvents.RAVAGER_STEP, baseVolume * 0.90F, lowPitch, scale, false);
        } else {
            // 陆地重踏：劫掠兽重步主音 + 脚下材质步声 + 大体型/压迫大步跑叠加监守者低频重响
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_LAND,
                    footPos.x, footPos.y, footPos.z, SoundSource.NEUTRAL,
                    SoundEvents.RAVAGER_STEP, baseVolume, lowPitch, scale, false);
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    groundState.getSoundType().getStepSound(), SoundSource.NEUTRAL, baseVolume * 0.85F, lowPitch);
            if (scale >= 12.0F || (strideRun && scale >= 6.0F)) {
                GiantessSoundResolver.playScaled(
                        serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_SUB_BASS,
                        footPos.x, footPos.y, footPos.z, SoundSource.NEUTRAL,
                        SoundEvents.WARDEN_STEP, baseVolume * (strideRun ? 1.15F : 1.0F), 0.50F, scale, false);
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
                    serverLevel, this, impactPos, scale,
                    pose.impactSpeed(), pose.impactPitchFactor(),
                    isWater, pose.impactTargetEntity()
            );
        } else {
            float footYaw = GiantessDestructionEngine.resolveFootYawDeg(this, impactPos);
            GiantessStompFeedback.emitDirectedStompImpact(
                    serverLevel, this, impactPos, footYaw, scale, pose.impactIsHeavyCrush(),
                    pose.impactSpeed(), pose.impactHitIndex(),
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
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.STOMP_IMPACT_WATER,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.GENERIC_SPLASH, volume, pitch, scale, false);
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.STOMP_IMPACT_LAND,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.RAVAGER_STEP, volume, pitch, scale, false);
        } else {
            // 纯厚重踩踏音效：劫掠兽重步 + 脚下材质步声 + 监守者低频重响
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.STOMP_IMPACT_LAND,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.RAVAGER_STEP, volume, pitch, scale, false);
            serverLevel.playSound(null, impactPos.x, impactPos.y, impactPos.z,
                    groundState.getSoundType().getStepSound(), SoundSource.NEUTRAL, volume * 0.95F, pitch);
            GiantessSoundResolver.playScaled(
                    serverLevel, this.getModelPreset(), GiantessSoundSlot.FOOTSTEP_SUB_BASS,
                    impactPos.x, impactPos.y, impactPos.z, SoundSource.NEUTRAL,
                    SoundEvents.WARDEN_STEP, volume * 1.25F, 0.50F, scale, false);
        }
        GiantessDialogueDispatcher.tryTrigger(
                this, this.getModelPreset(), pose.impactTargetEntity(),
                pose.impactIsPalm() ? GiantessDialogueTrigger.PALM_SLAM : GiantessDialogueTrigger.STOMP_ATTACK);
    }

    private void tickGrabSystemServer() {
        // 被抛飞玩家落地摔伤控制：开关关闭时全程免摔；开启时在靠近预计落点平面范围后，由服务端按当时高度精确结算原版摔落伤害
        if (this.thrownSafeTicks > 0 && this.thrownSafeUuid != null) {
            this.thrownSafeTicks--;
            if (this.level() instanceof ServerLevel sl) {
                Entity safeEnt = sl.getEntity(this.thrownSafeUuid);
                if (safeEnt != null && safeEnt.isAlive()) {
                    GiantessPhysicsEvents.tickNonPlayerBallistic(safeEnt);
                    BlockState groundState = sl.getBlockState(BlockPos.containing(
                            safeEnt.getX(), safeEnt.getY() - 0.2D, safeEnt.getZ()));
                    boolean inSafeMedium = safeEnt.isInWater()
                            || safeEnt.isInLava()
                            || groundState.is(Blocks.COBWEB)
                            || (safeEnt instanceof Player p && p.getAbilities().flying);

                    if (!enableThrowFallDamage || inSafeMedium) {
                        safeEnt.fallDistance = 0.0F;
                        if (inSafeMedium || (safeEnt.onGround() && this.thrownSafeTicks < THROW_SAFE_TRACK_TICKS - 15)) {
                            this.clearThrownTracking();
                        } else {
                            this.thrownPrevY = safeEnt.getY();
                        }
                    } else {
                        double curY = safeEnt.getY();
                        boolean descending = curY < this.thrownPrevY - 1.0E-3D;
                        boolean grounded = safeEnt.onGround() && this.thrownSafeTicks < THROW_SAFE_TRACK_TICKS - 8;

                        // 始终屏蔽原版 handleMovePlayer 提前消耗/重置 fallDistance，改由下方落地瞬间精确结算
                        safeEnt.fallDistance = 0.0F;

                        if (!this.thrownFallArmed && this.thrownSafeTicks < THROW_SAFE_TRACK_TICKS - 5) {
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

        // 温柔放下保护期：持续保护至真正落在【真实世界实心方块（非巨娘 OBB）】上连续 5 tick 或最长安全时长
        // 置于掌拍与攀爬早退之前，确保放下后立刻切入掌拍/攀爬时依然持续监测落地并及时清除护盾
        if (this.gentleLandingSafeTicks > 0 && this.gentleLandingSafeUuid != null) {
            this.gentleLandingSafeTicks--;
            if (this.level() instanceof ServerLevel sl) {
                Entity safeEnt = sl.getEntity(this.gentleLandingSafeUuid);
                if (safeEnt != null && safeEnt.isAlive()) {
                    safeEnt.fallDistance = 0.0F;
                    safeEnt.resetFallDistance();
                    if (safeEnt.onGround() && hasSolidWorldBlockBelow(sl, safeEnt)) {
                        this.gentleLandingGroundedTicks++;
                    } else {
                        this.gentleLandingGroundedTicks = 0;
                    }
                    if (this.gentleLandingGroundedTicks >= 5) {
                        GiantessPhysicsEvents.clearGentleFallShield(safeEnt);
                        this.gentleLandingSafeTicks = 0;
                        this.gentleLandingSafeUuid = null;
                        this.gentleLandingGroundedTicks = 0;
                    }
                } else {
                    this.gentleLandingSafeTicks = 0;
                    this.gentleLandingSafeUuid = null;
                    this.gentleLandingGroundedTicks = 0;
                }
            }
            if (this.gentleLandingSafeTicks <= 0) {
                this.gentleLandingSafeUuid = null;
                this.gentleLandingGroundedTicks = 0;
            }
        }

        // 正在双手撑地攀爬脱困时，双臂 IK 由攀爬状态机独占，不提前覆盖清零
        if (this.getClimbState() != CLIMB_NONE) {
            return;
        }

        // 俯身掌拍期间右臂 IK 由定点破坏控制器独占；若正捧着目标，则继续驱动左臂稳托目标不掉落
        boolean palmSlamActive = this.directedAttackController.isActive()
                && this.directedAttackController.getMode() == GiantessDirectedAttackController.MODE_PALM_SLAM;
        boolean palmSlamOverriding = this.directedAttackController.isOverridingPose() && palmSlamActive;
        if (palmSlamOverriding && this.getGrabState() != GRAB_HOLDING) {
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
            // 坐姿和俯卧时右臂仍在撑地，不能按空闲抓取的规则衰减它的 IK。
            if (this.getPosture() == POSTURE_STANDING) {
                float nextWeight = Mth.lerp(0.30F, this.desiredRightArmIkWeight, 0.0F);
                this.desiredRightArmIkWeight = nextWeight < 0.02F ? 0.0F : nextWeight;
            }
            this.smoothedLeftIkTargetWorld = null;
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
        float leftArmWeightTarget = 1.0F;
        boolean driveRightArmWithIk = true;
        boolean driveLeftArmWithIk = false;
        double ikLerpAlpha = 0.22D;
        double leftIkLerpAlpha = 0.22D;

        Vec3 desiredWorld = this.rightGrabAnchorWorld;
        Vec3 desiredLeftWorld = null;

        if (state == GRAB_REACHING && grabbed != null) {
            // ==================== 1. 主动转身 + 侧步补位 -> 自适应深屈膝俯身伸手抓取（1.5x~500x 全尺度可达） ====================
            double dx = grabbed.getX() - this.getX();
            double dz = grabbed.getZ() - this.getZ();
            double horizDist = Math.hypot(dx, dz);
            float targetYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            float signedYawErr = Mth.wrapDegrees(targetYaw - this.yBodyRot);
            float yawErr = Math.abs(signedYawErr);

            // 最优正前方抓取距离与滞回区间：避免站太近或侧身干等
            double optimalGrabDist = Math.max(1.20D, scale * 0.52D);
            double stopGrabDist = Math.max(1.30D, scale * 0.64D);
            double chaseStartDist = Math.max(1.75D, scale * 0.82D);
            double bendStartDist = Math.max(2.60D, scale * 1.12D);
            double minGrabDist = scale >= 10.0F ? scale * 0.24D : 0.0D;
            double backOffExitDist = scale >= 10.0F ? scale * 0.38D : 0.0D;

            GiantessRigProportions grabRig = this.getRigProportions();
            Vec3 rawTarget = grabbed.position().add(0.0D, grabbed.getBbHeight() * 0.48D, 0.0D);
            double curHandDist = this.rightGrabAnchorWorld.lengthSqr() > 0.01D
                    ? this.rightGrabAnchorWorld.distanceTo(rawTarget)
                    : horizDist;
            boolean handMadeProgress = curHandDist < this.grabBestHandDist - 0.15D;
            if (handMadeProgress) {
                this.grabBestHandDist = curHandDist;
                this.grabStallTicks = 0;
            } else {
                this.grabStallTicks++;
            }

            if (horizDist > chaseStartDist) {
                this.grabChasingTarget = true;
                this.grabBackingOffTarget = false;
                this.grabRepositionTicks = 0;
            } else if (horizDist <= stopGrabDist) {
                this.grabChasingTarget = false;
            }
            if (!this.grabChasingTarget && minGrabDist > 0.0D) {
                if (horizDist < minGrabDist) {
                    this.grabBackingOffTarget = true;
                } else if (horizDist >= backOffExitDist) {
                    this.grabBackingOffTarget = false;
                }
            } else {
                this.grabBackingOffTarget = false;
            }

            // 侧身绕行或手掌 20 ticks 未逼近时，主动触发小步补位把玩家纳入正前方最佳抓取区
            if (!this.grabChasingTarget && horizDist > 0.35D
                    && ((yawErr > 35.0F && horizDist <= chaseStartDist)
                    || this.grabStallTicks >= GRAB_STALL_REPOSITION_TICKS)) {
                this.grabRepositionTicks = GRAB_REPOSITION_DURATION_TICKS;
                this.grabStallTicks = 0;
            }
            if (this.grabRepositionTicks > 0) {
                this.grabRepositionTicks--;
                if (yawErr <= 18.0F && horizDist >= Math.max(0.0D, scale * 0.36D) && horizDist <= stopGrabDist) {
                    this.grabRepositionTicks = 0;
                }
            }

            if (this.grabChasingTarget) {
                // 距离较远：由高优先级 GiantessGrabMoveGoal 驱动 A* 寻路与步态走近玩家
                activelyWalkingForGrab = true;
                this.lockedGrabBodyYaw = targetYaw;
            } else if (this.grabBackingOffTarget && horizDist > 0.05D) {
                // 玩家钻进脚底死角：保持转身面向玩家并柔和后退腾出俯身下探空间
                activelyWalkingForGrab = true;
                this.setDesiredMoveBodyYaw(targetYaw);
                this.lockedGrabBodyYaw = targetYaw;
                double backSpeed = Mth.clamp(scale * 0.018D, 0.14D, 1.05D);
                double invDist = 1.0D / horizDist;
                Vec3 curVel = this.getDeltaMovement();
                this.setDeltaMovement(-dx * invDist * backSpeed, curVel.y, -dz * invDist * backSpeed);
            } else if (this.grabRepositionTicks > 0 && horizDist > 0.05D) {
                // 侧步/前后微调站位：朝面向玩家的最优抓取点移动，同时始终转头并转体盯紧玩家
                activelyWalkingForGrab = true;
                this.setDesiredMoveBodyYaw(targetYaw);
                this.lockedGrabBodyYaw = targetYaw;
                float bodyRad = this.yBodyRot * Mth.DEG_TO_RAD;
                double frontX = -Mth.sin(bodyRad);
                double frontZ = Mth.cos(bodyRad);
                double optX = grabbed.getX() - frontX * optimalGrabDist;
                double optZ = grabbed.getZ() - frontZ * optimalGrabDist;
                double stepDx = optX - this.getX();
                double stepDz = optZ - this.getZ();
                double stepLen = Math.hypot(stepDx, stepDz);
                if (stepLen > 0.25D) {
                    double repSpeed = Mth.clamp(scale * 0.020D, 0.14D, 1.25D);
                    double invLen = 1.0D / stepLen;
                    Vec3 curVel = this.getDeltaMovement();
                    this.setDeltaMovement(stepDx * invLen * repSpeed, curVel.y, stepDz * invLen * repSpeed);
                } else {
                    this.grabRepositionTicks = 0;
                }
            } else {
                this.setDesiredMoveBodyYaw(targetYaw);
                this.lockedGrabBodyYaw = targetYaw;
                Vec3 curVel = this.getDeltaMovement();
                this.setDeltaMovement(curVel.x * 0.45D, curVel.y, curVel.z * 0.45D);
            }

            // 视线自然先回头看向玩家
            double dyEye = (grabbed.getY() + grabbed.getBbHeight() * 0.5D) - this.getEyeY();
            float pitchToTarget = (float) Mth.clamp(-Math.toDegrees(Math.atan2(dyEye, Math.max(1.0D, horizDist))), -30.0D, 65.0D);
            this.yHeadRot = targetYaw;
            this.setXRot(pitchToTarget);

            // 扩大有效俯身伸手包络：yawErr <= 68° 即可平滑启动，20° 内即达 1.0 满幅度伸手
            float reachReady = Mth.clamp((68.0F - yawErr) / 48.0F, 0.0F, 1.0F);
            if (reachReady <= 0.02F) {
                deferArmReachForTurn = true;
                armReachWeightTarget = 0.0F;
            } else {
                // 让视线和屈膝先行，手掌随后伸出；近身追抓完成起势后不重复蓄势。
                armReachWeightTarget = reachReady * GiantessMotion.ease(this.grabStateTicks, 1, 8);
            }

            GrabBodyTarget bodyTarget = this.solveAdaptiveGrabBodyPose(grabRig, rawTarget, reachReady);
            if (horizDist <= bendStartDist && reachReady > 0.05F) {
                float sideRatio = Mth.clamp(signedYawErr / 35.0F, -1.0F, 1.0F);
                float obliqueRollDeg = -sideRatio * 9.5F * reachReady;
                targetGrabPitch = bodyTarget.pitchDeg();
                targetGrabRoll = Mth.clamp(bodyTarget.rollDeg() + obliqueRollDeg, -22.0F, 22.0F);
                targetGrabSquatPx = bodyTarget.squatPx();
            }

            desiredWorld = deferArmReachForTurn
                    ? GiantessKinematics.modelPxToWorld(
                            this, -grabRig.shoulderX(),
                            Math.max(4.0D, grabRig.shoulderY() - grabRig.totalArmLen() * 0.78D) + basePelvisPx,
                            -2.5D)
                    : GiantessKinematics.computeObstacleAwareTarget(
                            this.level(), this, bodyTarget.shoulderWorld(), rawTarget);
            ikLerpAlpha = 0.38D;

            // 双手捧起/放到模式下，左臂同步温柔合拢配合抄起玩家
            if (!this.grabUseSingleRightHand && !deferArmReachForTurn && horizDist <= bendStartDist && reachReady >= 0.35F) {
                float yawRad = this.yBodyRot * Mth.DEG_TO_RAD;
                double handSideBlocks = Math.max(1.05D, grabRig.armLowerHalfW() * 0.65D) * (scale / 16.0D);
                Vec3 leftOffset = new Vec3(Mth.cos(yawRad) * handSideBlocks, 0.0D, Mth.sin(yawRad) * handSideBlocks);
                desiredLeftWorld = desiredWorld.add(leftOffset);
                driveLeftArmWithIk = true;
                leftArmWeightTarget = reachReady * GiantessMotion.ease(this.grabStateTicks, 3, 10);
                leftIkLerpAlpha = 0.34D;
            }

            // 真实手掌自适应接触判定（适度放宽斜侧扫捞判定，杜绝背身误抓）
            Vec3 targetPxCheck = GiantessKinematics.worldToModelPx(this, rawTarget);
            boolean targetInFront = yawErr <= 52.0F && targetPxCheck.z <= 2.2D;
            boolean handTouched = reachReady >= 0.35F && targetInFront
                    && this.obbRig.isPointTouchedByRightPalm(this, rawTarget, grabbed.getBoundingBox(), scale, grabRig);

            // 仍在主动追近、转身对齐或调整站位时放宽超时判定
            boolean makingActiveProgress = this.grabChasingTarget
                    || this.grabRepositionTicks > 0
                    || yawErr > 20.0F
                    || handMadeProgress;
            if (!makingActiveProgress) {
                this.grabTimeoutTicks++;
            }

            if (handTouched && this.grabStateTicks >= 4) {
                this.grabChasingTarget = false;
                this.grabBackingOffTarget = false;
                this.grabRepositionTicks = 0;
                this.grabStallTicks = 0;
                this.grabTimeoutTicks = 0;
                this.grabLeftPlatformTicks = 0;
                this.lockedGrabBodyYaw = this.yBodyRot;
                this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
                switch (this.pendingGrabFollowup) {
                    case PENDING_PLACE_BODY -> {
                        this.pendingGrabFollowup = PENDING_NONE;
                        this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING_SHOULDER);
                    }
                    case PENDING_PLACE_WORLD -> {
                        this.pendingGrabFollowup = PENDING_NONE;
                        this.macroLocomotion.clearMacroPath();
                        this.entityData.set(DATA_GRAB_STATE, GRAB_WALK_AND_PLACE);
                    }
                    case PENDING_THROW_AIM -> {
                        this.pendingGrabFollowup = PENDING_NONE;
                        this.grabUseSingleRightHand = true;
                        this.entityData.set(DATA_GRAB_STATE, GRAB_THROW_AIM);
                    }
                    default -> {
                        this.setGrabSingleHand(this.grabUseSingleRightHand);
                        this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
                    }
                }
                this.grabStateTicks = 0;
                this.setGrabSubPhase(0);
            } else if (this.grabTimeoutTicks >= GRAB_REACH_STALL_TIMEOUT_TICKS
                    || this.grabStateTicks >= GRAB_REACH_HARD_TIMEOUT_TICKS) {
                if (grabbed instanceof Player p) {
                    p.displayClientMessage(Component.translatable("gtsandbox.message.grab_missed"), true);
                }
                this.releaseImmediately(false);
                return;
            }
        } else if (state == GRAB_HOLDING && grabbed != null) {
            // ==================== 2. 双手紧紧并拢水平托举成闭合固体大平台（过渡段 -> 自由走动段；掌拍时左臂单手稳托） ====================
            boolean freeToTurn = this.isFreeToTurnWhileHolding();
            boolean attackActive = this.directedAttackController.isActive();
            if (freeToTurn) {
                this.lockedGrabBodyYaw = this.yBodyRot;
            } else {
                this.yBodyRot = this.lockedGrabBodyYaw;
                this.setYRot(this.lockedGrabBodyYaw);
            }
            float lift = GiantessMotion.ease(this.grabStateTicks, 0, GRAB_HOLD_LIFT_MIN_TICKS);
            if (!attackActive && this.getPosture() != POSTURE_CURL_SLEEP) {
                float inspect = GiantessMotion.beat(this.grabPlatformTicks % 138, 6, 30, 50, 86);
                this.setXRot(Mth.lerp(lift, 48.0F, 22.0F) + 9.0F * inspect);
                this.yHeadRot = this.lockedGrabBodyYaw + inspect * 8.0F;
            }

            GiantessRigProportions holdRig = this.getRigProportions();
            boolean singleRightHand = !palmSlamActive && this.isGrabSingleHand();
            driveLeftArmWithIk = !singleRightHand;
            double minHoldWorldY = this.getY() + Math.max(1.0D, scale * 0.14D);

            if (palmSlamActive) {
                // 俯身掌拍模式：右臂腾出执行蓄力拍砸，左臂在胸前左侧保持水平 upright 稳托玩家不穿地不掉落
                driveRightArmWithIk = false;
                double sideDistPx = Math.max(holdRig.shoulderX() + 1.8D, holdRig.totalArmLen() * 0.52D);
                double fwdDistPx = Math.max(4.5D, holdRig.totalArmLen() * 0.44D);
                double holdYPx = Math.max(
                        Math.max(4.0D, holdRig.armLowerHalfD() + 2.0D),
                        holdRig.shoulderY() - holdRig.armUpperLen() * 0.65D + basePelvisPx);
                desiredLeftWorld = GiantessKinematics.modelPxToWorld(this, sideDistPx, holdYPx, -fwdDistPx);
                if (desiredLeftWorld.y < minHoldWorldY) {
                    desiredLeftWorld = new Vec3(desiredLeftWorld.x, minHoldWorldY, desiredLeftWorld.z);
                }
                leftIkLerpAlpha = 0.34D;
            } else if (singleRightHand) {
                // 单手（右手）抓起模式：左臂自然垂放，右手稳稳将目标抓举在胸前右侧
                double sideDistPx = Math.max(holdRig.shoulderX() * 0.88D, 4.4D);
                double fwdDistPx = Math.max(6.4D, holdRig.totalArmLen() * 0.66D);
                double holdYPx = Math.max(
                        Math.max(4.0D, holdRig.armLowerHalfD() + 2.0D),
                        holdRig.shoulderY() - holdRig.armUpperLen() * 0.55D + basePelvisPx);
                desiredWorld = GiantessKinematics.modelPxToWorld(this, -sideDistPx, holdYPx, -fwdDistPx);
                if (desiredWorld.y < minHoldWorldY) {
                    desiredWorld = new Vec3(desiredWorld.x, minHoldWorldY, desiredWorld.z);
                }
                ikLerpAlpha = Mth.lerp(lift, 0.20D, 0.32D);
            } else {
                Vec3[] palmTargetsPx = this.computeCuppedHoldTargetsPx(holdRig, basePelvisPx);
                desiredWorld = GiantessKinematics.modelPxToWorld(this, palmTargetsPx[0]);
                desiredLeftWorld = GiantessKinematics.modelPxToWorld(this, palmTargetsPx[1]);
                if (this.grabSubPhase == 0) {
                    // 合掌后先收向身前，后托至观察高度；转为可行走掌台后不再附加起伏。
                    double gather = 1.0D - lift;
                    Vec3 offset = new Vec3(0, -holdRig.armLowerLen() * 0.56D * gather * scale / 16.0D, 0);
                    desiredWorld = desiredWorld.add(offset);
                    desiredLeftWorld = desiredLeftWorld.add(offset);
                }
                // 趴卧/蜷缩/大幅前倾踩踏时保底抬高掌心，避免将捧着的玩家压入地面方块
                if (desiredWorld.y < minHoldWorldY) {
                    desiredWorld = new Vec3(desiredWorld.x, minHoldWorldY, desiredWorld.z);
                }
                if (desiredLeftWorld.y < minHoldWorldY) {
                    desiredLeftWorld = new Vec3(desiredLeftWorld.x, minHoldWorldY, desiredLeftWorld.z);
                }
                ikLerpAlpha = Mth.lerp(lift, 0.18D, 0.32D);
                leftIkLerpAlpha = ikLerpAlpha;
            }

            if (this.grabSubPhase == 0) {
                // 举起过渡段：等双臂抬平合拢到胸前后切入自由走动平台段，并于本 tick OBB 重建完成后对齐新掌台中心
                if (palmSlamActive || singleRightHand) {
                    if (this.grabStateTicks >= GRAB_HOLD_LIFT_MIN_TICKS) {
                        this.setGrabSubPhase(1);
                        this.grabLeftPlatformTicks = 0;
                        this.grabPlatformTicks = 0;
                        this.wasGrabHoldPinned = true;
                    }
                } else {
                    Vec3 goalMidWorld = desiredWorld.add(desiredLeftWorld).scale(0.5D);
                    double handMidDist = this.rightGrabAnchorWorld.add(this.leftGrabAnchorWorld)
                            .scale(0.5D).distanceTo(goalMidWorld);
                    boolean armsSettled = handMidDist <= Math.max(0.85D, scale * 0.08D);
                    if (this.grabStateTicks >= GRAB_HOLD_LIFT_MIN_TICKS
                            && (armsSettled || this.grabStateTicks >= GRAB_HOLD_LIFT_MAX_TICKS)) {
                        this.setGrabSubPhase(1);
                        this.grabLeftPlatformTicks = 0;
                        this.grabPlatformTicks = 0;
                        this.wasGrabHoldPinned = this.isGrabHoldPinnedByAction();
                        this.pendingHoldingPlatformSnap = !this.wasGrabHoldPinned;
                    }
                }
            } else {
                boolean pinnedByAction = this.isGrabHoldPinnedByAction();
                if (this.wasGrabHoldPinned && !pinnedByAction) {
                    // 高动态动作（踩踏/连踩/掌拍/趴卧/蜷缩）刚结束：平滑无缝交还双手自由走动平台并置位到掌心正中
                    this.grabLeftPlatformTicks = 0;
                    this.grabPlatformTicks = 0;
                    this.pendingHoldingPlatformSnap = true;
                }
                this.wasGrabHoldPinned = pinnedByAction;

                // 自由走动平台段：高动态动作期间跳过边缘误判脱手；行进/转身/坐姿期间放宽服务端延迟容差
                if (!pinnedByAction) {
                    this.grabPlatformTicks++;
                    if (this.grabPlatformTicks > 4) {
                        OrientedBox platform = this.obbRig.findCuppedPalmPlatform();
                        if (platform != null) {
                            Vec3 localPt = platform.worldToLocal(grabbed.position());
                            boolean lagAction = freeToTurn || this.getPosture() != POSTURE_STANDING;
                            double edgeMarginXZ = Mth.clamp(scale * 0.08D, 1.4D, 3.5D);
                            double releaseScale = lagAction ? 3.5D : 2.5D;
                            boolean outsideXZ = Math.abs(localPt.x) > platform.hx + edgeMarginXZ
                                    || Math.abs(localPt.z) > platform.hz + edgeMarginXZ;
                            boolean farOutsideXZ = Math.abs(localPt.x) > platform.hx + edgeMarginXZ * releaseScale
                                    || Math.abs(localPt.z) > platform.hz + edgeMarginXZ * releaseScale;
                            double dropBelowTop = (platform.center.y + platform.hy) - grabbed.getY();
                            double maxDropBeforeRelease = Mth.clamp(scale * 0.055D, 2.2D, 6.5D)
                                    * (lagAction ? 2.2D : 1.0D);
                            int leaveTickLimit = lagAction ? 16 : 6;

                            if (outsideXZ && dropBelowTop > 0.65D) {
                                this.grabLeftPlatformTicks++;
                            } else {
                                this.grabLeftPlatformTicks = 0;
                            }
                            if (farOutsideXZ || dropBelowTop > maxDropBeforeRelease
                                    || this.grabLeftPlatformTicks >= leaveTickLimit) {
                                this.releaseFromHoldingPlatform(grabbed, false, true);
                                return;
                            }
                        }
                    }
                }
            }
        } else if (state == GRAB_THROW_AIM && grabbed != null) {
            // ==================== 2B. 单手（右手）稳托待抛瞄准态 ====================
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(14.0F);

            GiantessRigProportions aimRig = this.getRigProportions();
            double aimX = -Math.max(4.6D, aimRig.shoulderX() * 0.88D);
            double aimY = aimRig.shoulderY() - 1.2D + basePelvisPx;
            double aimZ = -Math.max(6.8D, aimRig.totalArmLen() * 0.68D);
            Vec3 palmPx = GiantessKinematics.rotateAroundPelvis(
                    new Vec3(aimX, aimY, aimZ),
                    aimRig.torsoPivotY() + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                    .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
            desiredWorld = GiantessKinematics.modelPxToWorld(this, palmPx);
            driveLeftArmWithIk = false;
            ikLerpAlpha = 0.24D;
        } else if (state == GRAB_WALK_AND_PLACE && grabbed != null && this.grabDestinationWorld != null) {
            // ==================== 3. 双手捧着走到最优站位 -> 自适应深屈膝俯身精准温柔放下（1.5x~500x） ====================
            Vec3 dest = this.grabDestinationWorld;
            double dx = dest.x - this.getX();
            double dz = dest.z - this.getZ();
            double horizDist = Math.hypot(dx, dz);
            double placeReachDist = Math.max(2.2D, scale * 0.62D);
            GiantessRigProportions placeRig = this.getRigProportions();

            if (this.grabSubPhase == 0) {
                // 阶段 A：双手闭合稳稳捧在胸前走向目标点最优前向站位（无 120 格截断，完整适配 500x）
                this.clearPlaceGuideAnchor();
                if (horizDist <= placeReachDist || this.macroLocomotion.getStuckTicks() >= 45 || this.grabStateTicks >= 600) {
                    this.setGrabSubPhase(1);
                    this.grabStateTicks = 0;
                    this.lockedGrabBodyYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
                    this.setDeltaMovement(0.0D, Math.min(this.getDeltaMovement().y, 0.0D), 0.0D);
                    this.grabResolvedSafePos = (this.level() instanceof ServerLevel sl)
                            ? resolveSafePlacementPos(sl, dest, grabbed)
                            : dest;
                } else {
                    activelyWalkingForGrab = true;
                }
                Vec3[] holdTargetsPx = this.computeCuppedHoldTargetsPx(placeRig, basePelvisPx);
                desiredWorld = GiantessKinematics.modelPxToWorld(this, holdTargetsPx[0]);
                desiredLeftWorld = GiantessKinematics.modelPxToWorld(this, holdTargetsPx[1]);
                driveLeftArmWithIk = true;
                ikLerpAlpha = 0.34D;
                leftIkLerpAlpha = 0.34D;
            } else {
                // 阶段 B：抵达最优站位 -> 面向 safePos 自适应深屈膝俯身，双端同步平滑引导玩家逼近目标上方 0.08~1.15 格
                Vec3 safePos = this.grabResolvedSafePos != null ? this.grabResolvedSafePos : dest;
                double sdx = safePos.x - this.getX();
                double sdz = safePos.z - this.getZ();
                float faceYaw = Math.hypot(sdx, sdz) > 0.05D
                        ? (float) (Mth.atan2(sdz, sdx) * Mth.RAD_TO_DEG) - 90.0F
                        : this.lockedGrabBodyYaw;
                this.lockedGrabBodyYaw = faceYaw;
                this.yHeadRot = faceYaw;
                this.setXRot(48.0F);

                double palmTopOffset = this.computeCurrentTwoHandPalmTopOffset(scale);
                Vec3 handCenterWorld = new Vec3(safePos.x, safePos.y + 0.04D - palmTopOffset, safePos.z);
                float yawRad = faceYaw * Mth.DEG_TO_RAD;
                double handSideBlocks = Math.max(0.55D, placeRig.armLowerHalfW() * 0.78D) * (scale / 16.0D);
                Vec3 leftDir = new Vec3(Mth.cos(yawRad), 0.0D, Mth.sin(yawRad));

                desiredWorld = handCenterWorld.subtract(leftDir.scale(handSideBlocks));
                desiredLeftWorld = handCenterWorld.add(leftDir.scale(handSideBlocks));
                driveLeftArmWithIk = true;

                GrabBodyTarget placeBody = this.solveAdaptiveGrabBodyPose(
                        placeRig, safePos.add(0.0D, 0.08D, 0.0D), 1.0F);
                float descendT = Mth.clamp(this.grabStateTicks / (float) GRAB_PLACE_DESCEND_GUIDE_TICKS, 0.0F, 1.0F);
                float bow = GiantessMotion.ease(descendT, 0.0F, 0.46F);
                float smoothT = GiantessMotion.ease(descendT, 0.12F, 1.0F);
                targetGrabPitch = placeBody.pitchDeg() * bow;
                targetGrabRoll = placeBody.rollDeg() * bow;
                targetGrabSquatPx = placeBody.squatPx() * GiantessMotion.ease(descendT, 0.0F, 0.34F);
                ikLerpAlpha = Mth.lerp(bow, 0.12D, 0.38D);
                leftIkLerpAlpha = ikLerpAlpha;
                Vec3 anchorBase = this.twoHandHoldAnchorWorld.lengthSqr() > 0.01D
                        ? this.twoHandHoldAnchorWorld
                        : handCenterWorld.add(0.0D, palmTopOffset, 0.0D);
                Vec3 guideTarget = safePos.add(0.0D, Mth.lerp(smoothT, 1.15D, 0.08D), 0.0D);
                Vec3 syncedGuide = anchorBase.lerp(guideTarget, smoothT);
                this.setPlaceGuideAnchor(syncedGuide);

                double handToSafeHoriz = Math.hypot(
                        this.twoHandHoldAnchorWorld.x - safePos.x,
                        this.twoHandHoldAnchorWorld.z - safePos.z);
                double handAboveSafeY = this.twoHandHoldAnchorWorld.y - safePos.y;
                boolean preciseReady = handToSafeHoriz <= 1.25D
                        && handAboveSafeY >= -0.25D && handAboveSafeY <= 1.85D
                        && this.grabStateTicks >= 12;
                boolean guideArrived = descendT >= 0.96F && syncedGuide.distanceTo(safePos) <= 1.25D;
                if (preciseReady || guideArrived || this.grabStateTicks >= GRAB_PLACE_DESCEND_MAX_TICKS) {
                    this.finishGentlePlacement(grabbed, safePos, false);
                    return;
                }
            }
        } else if (state == GRAB_WINDUP_THROW && (this.grabDestinationWorld != null || this.grabHasDirectionalThrow)) {
            // ==================== 4. 先转身正对目标方向 -> 三档力度分档动作（轻抛 / 中力过肩 / 满力 360° 大风车抡圆） ====================
            Vec3 dest = this.grabDestinationWorld != null ? this.grabDestinationWorld : this.position();
            float throwYaw = this.lockedGrabBodyYaw;
            if (this.grabHasDirectionalThrow && this.grabDirectionalThrowVel != null) {
                double vx = this.grabDirectionalThrowVel.x;
                double vz = this.grabDirectionalThrowVel.z;
                if (Math.hypot(vx, vz) > 0.05D) {
                    throwYaw = (float) (Mth.atan2(vz, vx) * Mth.RAD_TO_DEG) - 90.0F;
                }
            } else {
                double dx = dest.x - this.getX();
                double dz = dest.z - this.getZ();
                throwYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            }
            float throwYawErr = Math.abs(Mth.wrapDegrees(throwYaw - this.yBodyRot));
            this.lockedGrabBodyYaw = throwYaw;
            this.yHeadRot = throwYaw;
            this.setXRot(6.0F);

            float power = this.grabThrowPower;
            boolean isLightTier = power <= 0.85F;
            boolean isWindmillTier = this.grabThrowWindmillActive;

            if (this.grabSubPhase == 0) {
                // 若目标在身后，先稳稳转过身（最多等待 26 ticks）再开始蓄力，杜绝背身反手丢！
                if (this.throwWindupTicks == 0 && throwYawErr > 38.0F && this.grabStateTicks < 26) {
                    Vec3 holdPx = GiantessKinematics.rotateAroundPelvis(
                            new Vec3(-4.6D, 21.8D + basePelvisPx, -7.4D),
                            12.0D + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                            .add(this.getPelvisShiftXPx(), 0.0D, 0.0D);
                    desiredWorld = GiantessKinematics.modelPxToWorld(this, holdPx);
                    ikLerpAlpha = 0.24D;
                } else {
                    // 全三档统一采用 C² 连续 FK 角曲线（彻底告别 IK 瞬跳卡顿），并在手臂高速前挥最高点精确脱手！
                    this.throwWindupTicks++;
                    driveRightArmWithIk = false;
                    int releaseTick;
                    float rUpX;
                    float rUpY;
                    float rLowX;

                    if (isWindmillTier) {
                        // 满力 360° 抡圆风车档：21 tick 连续丝滑大圆蓄势与爆发，第 21 tick 手臂掠过前上 38° 峰值角速度瞬间脱手！
                        releaseTick = 21;
                        if (this.throwWindupTicks <= 8) {
                            float s = smoothStep01(this.throwWindupTicks / 8.0F);
                            targetGrabSquatPx = -2.8F * s;
                            targetGrabPitch = -14.0F * s;
                            targetGrabRoll = 10.0F * s;
                            this.desiredLeftArmWalkX = Mth.lerp(s, 18.0F, 60.0F);
                            this.desiredLeftArmWalkZ = -14.0F;
                            this.desiredLeftArmWalkLowX = 26.0F;
                            rUpX = Mth.lerp(s, 46.0F, -48.0F);
                            rUpY = Mth.lerp(s, -10.0F, 16.0F);
                            rLowX = Mth.lerp(s, 46.0F, 16.0F);
                        } else if (this.throwWindupTicks <= 17) {
                            float s = smoothStep01((this.throwWindupTicks - 8) / 9.0F);
                            targetGrabSquatPx = Mth.lerp(s, -2.8F, -1.2F);
                            targetGrabPitch = Mth.lerp(s, -14.0F, 24.0F);
                            targetGrabRoll = Mth.lerp(s, 10.0F, -16.0F);
                            this.desiredLeftArmWalkX = Mth.lerp(s, 60.0F, 88.0F);
                            this.desiredLeftArmWalkZ = -18.0F;
                            this.desiredLeftArmWalkLowX = 22.0F;
                            rUpX = Mth.lerp(s, -48.0F, -186.0F);
                            rUpY = Mth.lerp(s, 16.0F, 6.0F);
                            rLowX = Mth.lerp(s, 16.0F, 10.0F);
                        } else {
                            // 爆发前挥前半程：-186° -> -232°（+128° 前上方 38° 峰值速度脱手，后半程由 subPhase 1 顺势大幅随挥！）
                            float u = Mth.clamp((this.throwWindupTicks - 17) / 4.0F, 0.0F, 1.0F);
                            float accel = u * u * (2.0F - u);
                            targetGrabSquatPx = Mth.lerp(accel, -1.2F, -2.0F);
                            targetGrabPitch = Mth.lerp(accel, 24.0F, -18.0F);
                            targetGrabRoll = Mth.lerp(accel, -16.0F, 6.0F);
                            this.desiredLeftArmWalkX = Mth.lerp(accel, 88.0F, 10.0F);
                            this.desiredLeftArmWalkZ = -14.0F;
                            this.desiredLeftArmWalkLowX = 24.0F;
                            rUpX = Mth.lerp(accel, -186.0F, -232.0F);
                            rUpY = Mth.lerp(accel, 6.0F, -2.0F);
                            rLowX = Mth.lerp(accel, 10.0F, 14.0F);
                        }
                    } else if (isLightTier) {
                        // 轻抛档：10 tick 丝滑轻摆，第 10 tick 前上抛中段精准脱手，随挥优雅收手
                        releaseTick = 10;
                        if (this.throwWindupTicks <= 6) {
                            float s = smoothStep01(this.throwWindupTicks / 6.0F);
                            targetGrabPitch = 6.0F * s;
                            targetGrabRoll = -4.0F * s;
                            targetGrabSquatPx = -0.6F * s;
                            rUpX = Mth.lerp(s, 50.0F, 10.0F);
                            rUpY = Mth.lerp(s, -10.0F, 6.0F);
                            rLowX = Mth.lerp(s, 50.0F, 42.0F);
                        } else {
                            float u = Mth.clamp((this.throwWindupTicks - 6) / 4.0F, 0.0F, 1.0F);
                            float s = smoothStep01(u);
                            targetGrabPitch = Mth.lerp(s, 6.0F, -6.0F);
                            targetGrabRoll = Mth.lerp(s, -4.0F, 3.0F);
                            targetGrabSquatPx = Mth.lerp(s, -0.6F, -0.4F);
                            rUpX = Mth.lerp(s, 10.0F, 88.0F);
                            rUpY = Mth.lerp(s, 6.0F, -4.0F);
                            rLowX = Mth.lerp(s, 42.0F, 24.0F);
                        }
                    } else {
                        // 中力过肩投掷档：16 tick 连续平滑后拉与加速过肩前甩，第 16 tick 掠过 -228° 峰值速度瞬间脱手！
                        releaseTick = 16;
                        if (this.throwWindupTicks <= 11) {
                            float s = smoothStep01(this.throwWindupTicks / 11.0F);
                            targetGrabPitch = 16.0F * s;
                            targetGrabRoll = -11.0F * s;
                            targetGrabSquatPx = -1.4F * s;
                            this.desiredLeftArmWalkX = Mth.lerp(s, 16.0F, 52.0F);
                            this.desiredLeftArmWalkZ = -14.0F;
                            this.desiredLeftArmWalkLowX = 26.0F;
                            rUpX = Mth.lerp(s, 48.0F, -118.0F);
                            rUpY = Mth.lerp(s, -10.0F, 14.0F);
                            rLowX = Mth.lerp(s, 46.0F, 56.0F);
                        } else {
                            float u = Mth.clamp((this.throwWindupTicks - 11) / 5.0F, 0.0F, 1.0F);
                            float accel = u * u * (2.0F - u);
                            targetGrabPitch = Mth.lerp(accel, 16.0F, -14.0F);
                            targetGrabRoll = Mth.lerp(accel, -11.0F, 5.0F);
                            targetGrabSquatPx = Mth.lerp(accel, -1.4F, -1.8F);
                            this.desiredLeftArmWalkX = Mth.lerp(accel, 52.0F, 0.0F);
                            this.desiredLeftArmWalkZ = -12.0F;
                            this.desiredLeftArmWalkLowX = 24.0F;
                            rUpX = Mth.lerp(accel, -118.0F, -228.0F);
                            rUpY = Mth.lerp(accel, 14.0F, -3.0F);
                            rLowX = Mth.lerp(accel, 56.0F, 18.0F);
                        }
                    }

                    // 投掷前先沉髋，肘部后收蓄力，肩先带动前臂展开；脱手帧回到各档标定角。
                    float wind = (float) this.throwWindupTicks / releaseTick;
                    float load = GiantessMotion.beat(wind, 0, 0.26F, 0.37F, 0.72F);
                    float lag = GiantessMotion.beat(wind, 0.36F, 0.64F, 0.76F, 1);
                    targetGrabSquatPx -= load * (isLightTier ? 0.55F : 0.92F);
                    targetGrabPitch -= load * (isWindmillTier ? 4.0F : 7.0F);
                    this.desiredLeftArmWalkLowX += 20.0F * load;
                    rLowX += lag * (isWindmillTier ? 12.0F : 26.0F);
                    rUpY += lag * 9.0F;
                    this.desiredRightArmIkWeight = 1.0F;
                    this.desiredRightArmIkX = rUpX;
                    this.desiredRightArmIkY = rUpY;
                    this.desiredRightArmIkLowX = rLowX;

                    if (this.throwWindupTicks >= releaseTick && grabbed != null) {
                        // 在手臂前挥峰值速度的精确同一帧立刻切 subPhase=1、解绑并全动量发射！
                        Vec3 holdBase = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                                ? this.rightPalmHoldAnchorWorld
                                : this.rightGrabAnchorWorld;
                        GiantessPhysicsEvents.BallisticProfile profile =
                                GiantessPhysicsEvents.computeBallisticProfile(scale, power);
                        Vec3 launchVel = (this.grabHasDirectionalThrow && this.grabDirectionalThrowVel != null)
                                ? this.grabDirectionalThrowVel
                                : computeBallisticThrowVelocity(holdBase.add(0.0D, 0.38D, 0.0D), dest, scale);
                        Vec3 launchDir = launchVel.lengthSqr() > 1.0E-5D
                                ? launchVel.normalize()
                                : Vec3.directionFromRotation(0.0F, throwYaw);
                        Vec3 clearLaunchPos = holdBase.add(computeThrowLaunchOffset(launchDir, scale));

                        this.grabHasDirectionalThrow = false;
                        this.grabDirectionalThrowVel = null;
                        this.setGrabSubPhase(1);
                        this.grabStateTicks = 0;
                        this.entityData.set(DATA_GRABBED_ID, -1);
                        this.launchEntityWithThrowGrace(grabbed, clearLaunchPos, launchVel, profile, null);

                        float sweepVol = Mth.clamp(scale * (isWindmillTier ? 0.24F : 0.16F), 1.0F, 8.0F);
                        float sweepPitch = Mth.clamp(0.82F - scale * 0.0022F, 0.45F, 0.85F);
                        GiantessSoundResolver.playScaled(
                                this.level(), this.getModelPreset(), GiantessSoundSlot.THROW_SWEEP,
                                clearLaunchPos.x, clearLaunchPos.y, clearLaunchPos.z,
                                SoundSource.NEUTRAL, SoundEvents.PLAYER_ATTACK_SWEEP, sweepVol, sweepPitch, scale, false);
                        if (isWindmillTier) {
                            float boomPitch = Mth.clamp(0.72F - scale * 0.0025F, 0.42F, 0.72F);
                            GiantessSoundResolver.playScaled(
                                    this.level(), this.getModelPreset(), GiantessSoundSlot.THROW_WINDMILL_BOOM,
                                    clearLaunchPos.x, clearLaunchPos.y, clearLaunchPos.z,
                                    SoundSource.NEUTRAL, SoundEvents.ENDER_DRAGON_FLAP,
                                    Mth.clamp(scale * 0.22F, 1.5F, 8.0F), boomPitch, scale, false);
                        }
                        GiantessDialogueDispatcher.tryTrigger(
                                this, this.getModelPreset(), grabbed, GiantessDialogueTrigger.THROW_LAUNCH);
                    }
                }
            } else if (isWindmillTier) {
                // 满力大风车脱手后大幅随挥（1..14 ticks）：玩家已高速飞出，巨臂顺势继续劈挥至身前下方再柔和回正
                driveRightArmWithIk = false;
                float u = Mth.clamp(this.grabStateTicks / 14.0F, 0.0F, 1.0F);
                float decel = 1.0F - (1.0F - u) * (1.0F - u);
                float recover = smoothStep01(Mth.clamp((this.grabStateTicks - 5) / 9.0F, 0.0F, 1.0F));
                targetGrabPitch = this.grabStateTicks <= 5
                        ? Mth.lerp(this.grabStateTicks / 5.0F, -18.0F, -30.0F)
                        : Mth.lerp(recover, -30.0F, 0.0F);
                targetGrabRoll = Mth.lerp(recover, 12.0F, 0.0F);
                targetGrabSquatPx = Mth.lerp(recover, -2.2F, 0.0F);
                this.desiredLeftArmWalkX = Mth.lerp(recover, -28.0F, 0.0F);
                this.desiredLeftArmWalkZ = Mth.lerp(recover, -12.0F, -3.0F);
                armReachWeightTarget = this.grabStateTicks <= 9
                        ? 1.0F
                        : Mth.clamp(1.0F - (this.grabStateTicks - 9) / 5.0F, 0.0F, 1.0F);
                this.desiredRightArmIkWeight = armReachWeightTarget;
                this.desiredRightArmIkX = Mth.lerp(decel, -232.0F, -332.0F);
                this.desiredRightArmIkY = Mth.lerp(recover, -4.0F, 0.0F);
                this.desiredRightArmIkLowX = Mth.lerp(decel, 14.0F, 30.0F);
                if (this.grabStateTicks >= 14) {
                    this.jRightArmUpX.value = Mth.wrapDegrees(this.jRightArmUpX.value);
                    this.desiredRightArmIkX = this.jRightArmUpX.value;
                    this.releaseImmediately(false);
                    return;
                }
            } else if (isLightTier) {
                // 轻抛脱手后优雅轻送随挥（1..8 ticks）
                driveRightArmWithIk = false;
                float u = Mth.clamp(this.grabStateTicks / 8.0F, 0.0F, 1.0F);
                float decel = 1.0F - (1.0F - u) * (1.0F - u);
                targetGrabPitch = Mth.lerp(decel, -6.0F, 0.0F);
                targetGrabRoll = Mth.lerp(decel, 3.0F, 0.0F);
                targetGrabSquatPx = Mth.lerp(decel, -0.4F, 0.0F);
                armReachWeightTarget = this.grabStateTicks <= 4
                        ? 1.0F
                        : Mth.clamp(1.0F - (this.grabStateTicks - 4) / 4.0F, 0.0F, 1.0F);
                this.desiredRightArmIkWeight = armReachWeightTarget;
                this.desiredRightArmIkX = this.grabStateTicks <= 4
                        ? Mth.lerp(this.grabStateTicks / 4.0F, 88.0F, 112.0F)
                        : Mth.lerp((this.grabStateTicks - 4) / 4.0F, 112.0F, 64.0F);
                this.desiredRightArmIkY = Mth.lerp(decel, -4.0F, 0.0F);
                this.desiredRightArmIkLowX = Mth.lerp(decel, 24.0F, 18.0F);
                if (this.grabStateTicks >= 8) {
                    this.releaseImmediately(false);
                    return;
                }
            } else {
                // 中力过肩脱手后流畅挥落随挥（1..12 ticks）
                driveRightArmWithIk = false;
                float u = Mth.clamp(this.grabStateTicks / 12.0F, 0.0F, 1.0F);
                float decel = 1.0F - (1.0F - u) * (1.0F - u);
                float recover = smoothStep01(Mth.clamp((this.grabStateTicks - 4) / 8.0F, 0.0F, 1.0F));
                targetGrabPitch = this.grabStateTicks <= 4
                        ? Mth.lerp(this.grabStateTicks / 4.0F, -14.0F, -22.0F)
                        : Mth.lerp(recover, -22.0F, 0.0F);
                targetGrabRoll = Mth.lerp(recover, 8.0F, 0.0F);
                targetGrabSquatPx = Mth.lerp(recover, -1.6F, 0.0F);
                armReachWeightTarget = this.grabStateTicks <= 7
                        ? 1.0F
                        : Mth.clamp(1.0F - (this.grabStateTicks - 7) / 5.0F, 0.0F, 1.0F);
                this.desiredRightArmIkWeight = armReachWeightTarget;
                this.desiredRightArmIkX = Mth.lerp(decel, -228.0F, -318.0F);
                this.desiredRightArmIkY = Mth.lerp(recover, -3.0F, 0.0F);
                this.desiredRightArmIkLowX = Mth.lerp(decel, 18.0F, 28.0F);
                if (this.grabStateTicks >= 12) {
                    this.jRightArmUpX.value = Mth.wrapDegrees(this.jRightArmUpX.value);
                    this.desiredRightArmIkX = this.jRightArmUpX.value;
                    this.releaseImmediately(false);
                    return;
                }
            }
        } else if (state == GRAB_PLACING_SHOULDER && grabbed != null) {
            // ==================== 5. 温柔放到左肩或她自己身上任意指定 OBB 部位并解除束缚 ====================
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;

            String partId = this.grabTargetBodyPartId != null ? this.grabTargetBodyPartId : "shoulder_l";
            boolean useLeftArm = partId.startsWith("arm_r");
            Vec3 liveTarget = this.resolveLiveBodyPlacementPos(partId, this.grabTargetBodyLocalOffset);

            // 头部轻柔看向放置部位附近
            double dyWatch = liveTarget.y - this.getEyeY();
            double distWatch = Math.max(0.5D, Math.hypot(liveTarget.x - this.getX(), liveTarget.z - this.getZ()));
            this.setXRot((float) Mth.clamp(-Math.toDegrees(Math.atan2(dyWatch, distWatch)), -35.0D, 45.0D));

            // 从胸前绕过，先让手臂转至目标上方，再降低手掌。
            double arcT = 1.0D - GiantessMotion.ease(this.grabStateTicks, 4, 18);
            double lower = 1.0D - GiantessMotion.ease(this.grabStateTicks, 9, 21);
            float yawRad = this.lockedGrabBodyYaw * Mth.DEG_TO_RAD;
            Vec3 fwdDir = new Vec3(-Mth.sin(yawRad), 0.0D, Mth.cos(yawRad));
            Vec3 arcOffset = fwdDir.scale(arcT * Math.max(0.8D, scale * 0.22D))
                    .add(0.0D, lower * Math.max(0.5D, scale * 0.12D), 0.0D);
            double palmTopOffset = this.computeSingleHandPalmTopOffset(useLeftArm, scale);
            Vec3 guideTarget = liveTarget.add(arcOffset).add(0.0D, -palmTopOffset, 0.0D);

            if (useLeftArm) {
                driveRightArmWithIk = false;
                driveLeftArmWithIk = true;
                desiredLeftWorld = guideTarget;
                leftIkLerpAlpha = 0.24D;
            } else {
                driveRightArmWithIk = true;
                driveLeftArmWithIk = false;
                desiredWorld = guideTarget;
                ikLerpAlpha = 0.24D;
            }

            Vec3 curAnchor = useLeftArm ? this.leftPalmHoldAnchorWorld : this.rightPalmHoldAnchorWorld;
            double anchorDist = curAnchor.distanceTo(liveTarget);
            if ((anchorDist <= 0.35D && this.grabStateTicks >= 14) || this.grabStateTicks >= 28) {
                this.finishGentlePlacement(grabbed, liveTarget, true);
                return;
            }
        } else {
            // ==================== 6. 直接原地自适应深屈膝俯身双手温柔放回身前安全地面 ====================
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(48.0F);

            GiantessRigProportions dropRig = this.getRigProportions();
            if (this.grabResolvedSafePos == null && grabbed != null) {
                Vec3 rawDrop = GiantessKinematics.modelPxToWorld(
                        this, 0.0D, 0.2D, -Math.max(8.8D, dropRig.totalArmLen() * 0.85D));
                this.grabResolvedSafePos = (this.level() instanceof ServerLevel sl)
                        ? resolveSafePlacementPos(sl, rawDrop, grabbed)
                        : rawDrop;
            }
            Vec3 safePos = this.grabResolvedSafePos != null
                    ? this.grabResolvedSafePos
                    : GiantessKinematics.modelPxToWorld(this, 0.0D, 0.2D, -10.5D);

            double palmTopOffset = this.computeCurrentTwoHandPalmTopOffset(scale);
            Vec3 handCenterWorld = new Vec3(safePos.x, safePos.y + 0.04D - palmTopOffset, safePos.z);
            float yawRad = this.lockedGrabBodyYaw * Mth.DEG_TO_RAD;
            double handSideBlocks = Math.max(0.55D, dropRig.armLowerHalfW() * 0.78D) * (scale / 16.0D);
            Vec3 leftDir = new Vec3(Mth.cos(yawRad), 0.0D, Mth.sin(yawRad));

            desiredWorld = handCenterWorld.subtract(leftDir.scale(handSideBlocks));
            desiredLeftWorld = handCenterWorld.add(leftDir.scale(handSideBlocks));
            driveLeftArmWithIk = true;

            GrabBodyTarget dropBody = this.solveAdaptiveGrabBodyPose(
                    dropRig, safePos.add(0.0D, 0.08D, 0.0D), 1.0F);
            float descendT = Mth.clamp(this.grabStateTicks / (float) GRAB_PLACE_DESCEND_GUIDE_TICKS, 0.0F, 1.0F);
            float bow = GiantessMotion.ease(descendT, 0.0F, 0.46F);
            float smoothT = GiantessMotion.ease(descendT, 0.12F, 1.0F);
            targetGrabPitch = dropBody.pitchDeg() * bow;
            targetGrabRoll = dropBody.rollDeg() * bow;
            targetGrabSquatPx = dropBody.squatPx() * GiantessMotion.ease(descendT, 0.0F, 0.34F);
            ikLerpAlpha = Mth.lerp(bow, 0.12D, 0.38D);
            leftIkLerpAlpha = ikLerpAlpha;
            Vec3 anchorBase = this.twoHandHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.twoHandHoldAnchorWorld
                    : handCenterWorld.add(0.0D, palmTopOffset, 0.0D);
            Vec3 guideTarget = safePos.add(0.0D, Mth.lerp(smoothT, 1.15D, 0.08D), 0.0D);
            Vec3 syncedGuide = anchorBase.lerp(guideTarget, smoothT);
            this.setPlaceGuideAnchor(syncedGuide);

            double handToSafeHoriz = Math.hypot(
                    this.twoHandHoldAnchorWorld.x - safePos.x,
                    this.twoHandHoldAnchorWorld.z - safePos.z);
            double handAboveSafeY = this.twoHandHoldAnchorWorld.y - safePos.y;
            boolean preciseReady = handToSafeHoriz <= 1.25D
                    && handAboveSafeY >= -0.25D && handAboveSafeY <= 1.85D
                    && this.grabStateTicks >= 12;
            boolean guideArrived = descendT >= 0.96F && syncedGuide.distanceTo(safePos) <= 1.25D;
            if (preciseReady || guideArrived || this.grabStateTicks >= GRAB_PLACE_DESCEND_MAX_TICKS) {
                if (grabbed != null) {
                    this.finishGentlePlacement(grabbed, safePos, false);
                } else {
                    this.releaseImmediately(false);
                }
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
            this.smoothedLeftIkTargetWorld = null;
            return;
        }

        double effectivePelvisPx = this.getPelvisOffsetPx();
        GiantessRigProportions rig = this.getRigProportions();
        double pelvisPivotY = rig.torsoPivotY() + effectivePelvisPx;

        if (driveRightArmWithIk) {
            if (this.smoothedIkTargetWorld == null) {
                this.smoothedIkTargetWorld = desiredWorld;
            } else {
                this.smoothedIkTargetWorld = this.smoothedIkTargetWorld.lerp(desiredWorld, ikLerpAlpha);
            }
            Vec3 targetPxRaw = GiantessKinematics.worldToModelPx(this, this.smoothedIkTargetWorld);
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
        } else if (state != GRAB_WINDUP_THROW && !palmSlamOverriding) {
            this.desiredRightArmIkWeight = Mth.lerp(0.25F, this.desiredRightArmIkWeight, 0.0F);
            if (this.desiredRightArmIkWeight < 0.01F) {
                this.desiredRightArmIkWeight = 0.0F;
            }
        }

        if (driveLeftArmWithIk && desiredLeftWorld != null) {
            if (this.smoothedLeftIkTargetWorld == null) {
                this.smoothedLeftIkTargetWorld = desiredLeftWorld;
            } else {
                this.smoothedLeftIkTargetWorld = this.smoothedLeftIkTargetWorld.lerp(desiredLeftWorld, leftIkLerpAlpha);
            }
            Vec3 leftPxRaw = GiantessKinematics.worldToModelPx(this, this.smoothedLeftIkTargetWorld);
            Vec3 leftPxUnshifted = new Vec3(leftPxRaw.x - this.getPelvisShiftXPx(), leftPxRaw.y, leftPxRaw.z);
            Vec3 leftInTorso = GiantessKinematics.inverseRotateAroundPelvis(
                    leftPxUnshifted, pelvisPivotY, this.getTorsoPitchDeg(), this.getTorsoRollDeg());
            GiantessKinematics.ArmIKResult leftIk = GiantessKinematics.solveArm2BoneIK(
                    new Vec3(rig.shoulderX(), rig.shoulderY() + effectivePelvisPx, rig.shoulderZ()),
                    leftInTorso, rig.armUpperLen(), rig.armLowerLen(), true);

            this.desiredLeftArmIkWeight = Mth.lerp(0.30F, this.desiredLeftArmIkWeight, leftArmWeightTarget);
            this.desiredLeftArmIkX = leftIk.upperRotXDeg();
            this.desiredLeftArmIkY = leftIk.upperRotYDeg();
            this.desiredLeftArmIkLowX = leftIk.lowerRotXDeg();
        } else {
            this.smoothedLeftIkTargetWorld = null;
        }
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

    private record GrabBodyTarget(float pitchDeg, float rollDeg, float squatPx, Vec3 shoulderWorld) {
    }

    /**
     * 按目标相对模型空间位置自适应反算「深屈膝半蹲 + 大角度腰背前倾 + 抓取侧沉肩」协同姿态：
     * - 确保在 1.5x ~ 500x 全尺度下旋转后的真实右肩到目标距离 {@code <= totalArmLen * 0.88}；
     * - 同时受双腿合法 IK 范围与胸腹离地安全净空约束，绝不穿地或反折畸变；
     * - 返回已包含骨盆下蹲、侧移、躯干俯仰与侧倾的真实 {@code shoulderWorld}（供避障射线准确取起点）。
     */
    private GrabBodyTarget solveAdaptiveGrabBodyPose(GiantessRigProportions rig, Vec3 targetWorld, float reachReady) {
        double scale = this.getGiantessScale();
        double basePelvisPx = this.getPelvisOffsetPx();
        double shiftX = this.getPelvisShiftXPx();
        Vec3 realShoulderLocal = GiantessKinematics.rotateAroundPelvis(
                new Vec3(-rig.shoulderX(), rig.shoulderY() + basePelvisPx, rig.shoulderZ()),
                rig.torsoPivotY() + basePelvisPx, this.getTorsoPitchDeg(), this.getTorsoRollDeg())
                .add(shiftX, 0.0D, 0.0D);
        Vec3 realShoulderWorld = GiantessKinematics.modelPxToWorld(this, realShoulderLocal);

        Vec3 targetPx = GiantessKinematics.worldToModelPx(this, targetWorld);
        double relHeight = Mth.clamp((targetWorld.y - this.getY()) / Math.max(1.5D, scale * 2.0D), 0.0D, 1.0D);
        float lowNeed = Mth.clamp((float) ((0.68D - relHeight) / 0.68D), 0.0F, 1.0F);

        float minHipClearY = Math.max(2.65F, rig.torsoHalfD() * 1.15F + 0.55F);
        float maxSquatMag = Mth.clamp(rig.hipY() - minHipClearY, 3.0F, 9.6F);
        float basePitch = -18.0F - lowNeed * 48.0F;
        float baseRoll = -lowNeed * 6.5F;
        float baseSquat = -1.2F - lowNeed * Math.min(4.8F, maxSquatMag * 0.55F);

        // 若目标已接近或高于肩部（例如飞行目标/高台目标），无需继续深蹲低俯把肩膀压远
        if (targetPx.y >= rig.shoulderY() - 2.0D) {
            return new GrabBodyTarget(
                    basePitch * reachReady,
                    baseRoll * reachReady,
                    0.0F,
                    realShoulderWorld
            );
        }

        double desiredReach = rig.totalArmLen() * 0.88D;
        float chosenPitch = basePitch;
        float chosenRoll = baseRoll;
        float chosenSquat = baseSquat;
        double bestDist = Double.POSITIVE_INFINITY;

        for (int step = 0; step <= 20; step++) {
            float depthT = step / 20.0F;
            float candPitch = Mth.lerp(depthT, basePitch, -84.0F);
            float candRoll = Mth.lerp(depthT, baseRoll, -13.5F);
            float candSquat = Mth.lerp(depthT, baseSquat, -maxSquatMag);
            Vec3 candShoulder = GiantessKinematics.rotateAroundPelvis(
                    new Vec3(-rig.shoulderX(), rig.shoulderY() + candSquat, rig.shoulderZ()),
                    rig.torsoPivotY() + candSquat, candPitch, candRoll)
                    .add(shiftX, 0.0D, 0.0D);
            double dist = candShoulder.distanceTo(targetPx);
            if (dist < bestDist) {
                bestDist = dist;
                chosenPitch = candPitch;
                chosenRoll = candRoll;
                chosenSquat = candSquat;
            }
            if (dist <= desiredReach) {
                break;
            }
        }

        return new GrabBodyTarget(
                chosenPitch * reachReady,
                chosenRoll * reachReady,
                chosenSquat * reachReady,
                realShoulderWorld
        );
    }

    /**
     * 将抓取动作的俯身前倾、蓄力后仰与自适应深屈膝柔和叠加到全身骨骼（保持双脚稳踩地面、左臂自然配重平衡）。
     */
    private static float smoothStep01(float t) {
        float c = Mth.clamp(t, 0.0F, 1.0F);
        return c * c * (3.0F - 2.0F * c);
    }

    private void applyGrabBodyLean(float targetPitch, float targetRoll, float targetSquatPx, boolean walking) {
        float leanAlpha = this.getGrabState() == GRAB_WINDUP_THROW ? 0.52F : 0.28F;
        this.grabTorsoPitchDeg = Mth.lerp(leanAlpha, this.grabTorsoPitchDeg, targetPitch);
        this.grabTorsoRollDeg = Mth.lerp(leanAlpha, this.grabTorsoRollDeg, targetRoll);
        this.grabPelvisSquatPx = Mth.lerp(leanAlpha, this.grabPelvisSquatPx, walking ? 0.0F : targetSquatPx);

        this.desiredTorsoPitch = Mth.clamp(this.desiredTorsoPitch + this.grabTorsoPitchDeg, -86.0F, 28.0F);
        this.desiredTorsoRoll = Mth.clamp(this.desiredTorsoRoll + this.grabTorsoRollDeg, -24.0F, 24.0F);

        // 俯身抓物时左臂自然微后张维持重心平衡
        if (!walking && this.grabTorsoPitchDeg < -12.0F && this.getGrabState() != GRAB_WINDUP_THROW) {
            float bendRatio = Mth.clamp((-this.grabTorsoPitchDeg - 12.0F) / 58.0F, 0.0F, 1.0F);
            this.desiredLeftArmWalkX = Mth.lerp(bendRatio, this.desiredLeftArmWalkX, -22.0F);
            this.desiredLeftArmWalkZ = Mth.lerp(bendRatio, this.desiredLeftArmWalkZ, -16.0F);
            this.desiredLeftArmWalkLowX = Mth.lerp(bendRatio, this.desiredLeftArmWalkLowX, 18.0F);
        }

        // 若正原地屈膝俯身，实时用 2-Bone Leg IK 保持双脚稳踩原地地表并自然深屈膝（保留脚朝向偏航！）
        if (!walking && Math.abs(this.grabPelvisSquatPx) > 0.12F && this.getPosture() == POSTURE_STANDING) {
            GiantessRigProportions rig = this.getRigProportions();
            float minHipClearY = Math.max(2.65F, rig.torsoHalfD() * 1.15F + 0.55F);
            float maxSafeSquatPx = Mth.clamp(rig.hipY() - minHipClearY, 3.0F, 9.6F);
            float newPelvisPx = Mth.clamp(this.getPelvisOffsetPx() + this.grabPelvisSquatPx, -maxSafeSquatPx, 0.0F);
            this.entityData.set(DATA_PELVIS_OFFSET_PX, newPelvisPx);
            double shiftX = this.getPelvisShiftXPx();
            double hipPivotY = rig.hipY() + newPelvisPx;

            Vec3 lFootWorld = this.gaitController.getLeftFootWorldPos();
            Vec3 rFootWorld = this.gaitController.getRightFootWorldPos();
            if (lFootWorld.lengthSqr() > 0.01D && rFootWorld.lengthSqr() > 0.01D) {
                Vec3 lFootPx = GiantessKinematics.worldToModelPx(this, lFootWorld);
                Vec3 rFootPx = GiantessKinematics.worldToModelPx(this, rFootWorld);
                float lYaw = this.getLeftLegUpperRotY();
                float rYaw = this.getRightLegUpperRotY();
                GiantessKinematics.LegIKResult lIK = GiantessKinematics.solveLeg2BoneIK(
                        new Vec3(rig.hipX() + shiftX, hipPivotY, rig.hipZ()),
                        new Vec3(lFootPx.x, Mth.clamp(lFootPx.y, -3.5D, 3.5D), lFootPx.z),
                        rig.legUpperLen(), rig.legLowerLen(), true, lYaw);
                GiantessKinematics.LegIKResult rIK = GiantessKinematics.solveLeg2BoneIK(
                        new Vec3(-rig.hipX() + shiftX, hipPivotY, rig.hipZ()),
                        new Vec3(rFootPx.x, Mth.clamp(rFootPx.y, -3.5D, 3.5D), rFootPx.z),
                        rig.legUpperLen(), rig.legLowerLen(), false, rYaw);
                this.desiredLeftLegUpX = lIK.upperRotXDeg();
                this.desiredLeftLegUpY = lIK.upperRotYDeg();
                this.desiredLeftLegUpZ = lIK.upperRotZDeg();
                this.desiredLeftLegLowX = lIK.lowerRotXDeg();
                this.desiredRightLegUpX = rIK.upperRotXDeg();
                this.desiredRightLegUpY = rIK.upperRotYDeg();
                this.desiredRightLegUpZ = rIK.upperRotZDeg();
                this.desiredRightLegLowX = rIK.lowerRotXDeg();
                this.desiredLeftFootGrounded = true;
                this.desiredRightFootGrounded = true;
                this.desiredLeftFootGroundW = 1.0F;
                this.desiredRightFootGroundW = 1.0F;
                this.desiredLeftFootSwingPitch = 0.0F;
                this.desiredRightFootSwingPitch = 0.0F;
            }
        }
    }

    /**
     * 计算胸前并拢平托的双手捧持局部像素目标点（供 {@code GRAB_HOLDING} 与搬运阶段共用）：
     * 双肘略微收前、前臂近似水平并拢，避免胸口与手掌之间拉出巨大 V 字空洞，玩家稳站在真实双掌正上方。
     */
    /**
     * 计算胸前紧密合拢、几乎水平平托的双手捧持局部像素目标点（供 {@code GRAB_HOLDING} 与搬运阶段共用）：
     * 精确补偿内置模型与外置 YSM 烘焙模型的肩/肘/掌偏心（{@code armCenterOutX}），
     * 让左右可见手掌在胸前正中 {@code x = 0} 真正贴紧微重叠、消除双掌间空气缝隙！
     */
    private Vec3[] computeCuppedHoldTargetsPx(GiantessRigProportions holdRig, double basePelvisPx) {
        boolean isBaked = holdRig.hasBakedObbs();
        String preset = this.getModelPreset();
        double visualHalfW;
        double effectiveOutX;
        if (isBaked) {
            visualHalfW = holdRig.armLowerHalfW();
            effectiveOutX = holdRig.armCenterOutX() + holdRig.armElbowOutX() * 0.50D;
        } else if (MODEL_ANIME.equals(preset)) {
            visualHalfW = 0.92D;
            effectiveOutX = -1.02D;
        } else if (MODEL_DUMMY.equals(preset)) {
            visualHalfW = 1.50D;
            effectiveOutX = 0.0D;
        } else {
            visualHalfW = holdRig.armLowerHalfW();
            effectiveOutX = holdRig.armCenterOutX();
        }
        // 目标让可见双掌中心落在 ±(visualHalfW * 0.48)，内缘紧密贴合微重叠，彻底消灭双掌间中空缝隙！
        double desiredVisualSideX = Math.max(0.20D, visualHalfW * 0.48D);
        double holdSideX = Mth.clamp(desiredVisualSideX - effectiveOutX * 0.85D, -1.60D, 1.35D);
        double holdY = holdRig.shoulderY() - holdRig.armUpperLen() * 0.82D + basePelvisPx;
        double holdZ = -Math.max(6.4D, holdRig.totalArmLen() * 0.72D);
        double pivotY = holdRig.torsoPivotY() + basePelvisPx;
        float pitch = this.getTorsoPitchDeg();
        float roll = this.getTorsoRollDeg();
        double shiftX = this.getPelvisShiftXPx();

        Vec3 rightPalmPx = GiantessKinematics.rotateAroundPelvis(
                new Vec3(-holdSideX, holdY, holdZ), pivotY, pitch, roll)
                .add(shiftX, 0.0D, 0.0D);
        Vec3 leftPalmPx = GiantessKinematics.rotateAroundPelvis(
                new Vec3(holdSideX, holdY, holdZ), pivotY, pitch, roll)
                .add(shiftX, 0.0D, 0.0D);
        return new Vec3[]{rightPalmPx, leftPalmPx};
    }

    /**
     * 在 {@code updateAllSolidParts()} 重建新掌台 OBB 后执行一次精准初置位，
     * 确保玩家直接站上刚闭合的真实双掌顶面正中，绝不落到上一帧残留坐标。
     */
    private void performHoldingPlatformInitialSnap() {
        Entity grabbed = this.getGrabbedEntity();
        if (grabbed == null || !grabbed.isAlive() || this.getGrabState() != GRAB_HOLDING) {
            return;
        }
        OrientedBox platform = this.obbRig.findCuppedPalmPlatform();
        Vec3 snapAnchor;
        if (platform != null) {
            snapAnchor = new Vec3(platform.center.x, platform.center.y + platform.hy + 0.06D, platform.center.z);
        } else if (this.twoHandHoldAnchorWorld.lengthSqr() > 0.01D) {
            snapAnchor = this.twoHandHoldAnchorWorld.add(0.0D, 0.04D, 0.0D);
        } else {
            return;
        }
        if (this.level() instanceof ServerLevel sl && grabbed instanceof ServerPlayer sp) {
            sp.teleportTo(sl, snapAnchor.x, snapAnchor.y, snapAnchor.z, sp.getYRot(), sp.getXRot());
            sp.connection.resetPosition();
        } else {
            grabbed.setPos(snapAnchor.x, snapAnchor.y, snapAnchor.z);
        }
        grabbed.setDeltaMovement(Vec3.ZERO);
        grabbed.setOnGround(true);
        grabbed.fallDistance = 0.0F;
        if (!this.level().isClientSide) {
            grabbed.hurtMarked = true;
        }
    }

    private double computeCurrentTwoHandPalmTopOffset(float scale) {
        if (this.twoHandHoldAnchorWorld.lengthSqr() > 0.01D
                && this.leftGrabAnchorWorld.lengthSqr() > 0.01D
                && this.rightGrabAnchorWorld.lengthSqr() > 0.01D) {
            double avgBoneY = (this.leftGrabAnchorWorld.y + this.rightGrabAnchorWorld.y) * 0.5D;
            return Mth.clamp(this.twoHandHoldAnchorWorld.y - avgBoneY, 0.0D, scale * 0.22D);
        }
        return Mth.clamp(scale * (this.getRigProportions().armLowerHalfD() / 16.0D), 0.0D, scale * 0.22D);
    }

    private double computeSingleHandPalmTopOffset(boolean isLeftArm, float scale) {
        Vec3 palm = isLeftArm ? this.leftPalmHoldAnchorWorld : this.rightPalmHoldAnchorWorld;
        Vec3 bone = isLeftArm ? this.leftGrabAnchorWorld : this.rightGrabAnchorWorld;
        if (palm.lengthSqr() > 0.01D && bone.lengthSqr() > 0.01D) {
            return Mth.clamp(palm.y - bone.y, 0.0D, scale * 0.22D);
        }
        return Mth.clamp(scale * (this.getRigProportions().armLowerHalfD() / 16.0D), 0.0D, scale * 0.22D);
    }

    private Vec3 computeTwoHandHoldAnchor(Vec3 leftEndWorld, Vec3 rightEndWorld, Vec3 fallbackRightPalm) {
        if (this.obbRig.isInitialized()) {
            OrientedBox platform = this.obbRig.findCuppedPalmPlatform();
            if (platform != null) {
                return new Vec3(platform.center.x, platform.center.y + platform.hy + 0.04D, platform.center.z);
            }
        }
        Vec3 mid = leftEndWorld.add(rightEndWorld).scale(0.5D);
        if (!this.obbRig.isInitialized()) {
            return mid.add(0.0D, 0.08D, 0.0D);
        }
        double bestTopY = Double.NEGATIVE_INFINITY;
        double searchPad = Math.max(0.45D, this.getGiantessScale() * 0.08D);
        OrientedBox leftLow = this.obbRig.findCurrBox("arm_l_low");
        OrientedBox rightLow = this.obbRig.findCurrBox("arm_r_low");
        if (leftLow != null || rightLow != null) {
            if (leftLow != null) {
                double ly = leftLow.queryTopSurfaceY(
                        mid.x, mid.z, leftLow.broadPhase.minY - 2.0D, leftLow.broadPhase.maxY + 2.0D, searchPad);
                if (!Double.isNaN(ly) && ly > bestTopY) {
                    bestTopY = ly;
                }
            }
            if (rightLow != null) {
                double ry = rightLow.queryTopSurfaceY(
                        mid.x, mid.z, rightLow.broadPhase.minY - 2.0D, rightLow.broadPhase.maxY + 2.0D, searchPad);
                if (!Double.isNaN(ry) && ry > bestTopY) {
                    bestTopY = ry;
                }
            }
            if (bestTopY == Double.NEGATIVE_INFINITY) {
                double extL = leftLow != null ? (leftLow.center.y + verticalHalfExt(leftLow)) : Double.NEGATIVE_INFINITY;
                double extR = rightLow != null ? (rightLow.center.y + verticalHalfExt(rightLow)) : Double.NEGATIVE_INFINITY;
                bestTopY = Math.max(extL, extR);
            }
        } else {
            // 兼容外置烘焙模型（partId 为 baked_*，按靠近左右手掌中心的 ARM 区域 OBB 采样顶面）
            double maxDistSq = Math.pow(Math.max(1.8D, this.getGiantessScale() * 0.25D), 2.0D);
            for (OrientedBox box : this.obbRig.getCurrentBoxes()) {
                if (box.region != OrientedBox.BodyRegion.ARM) {
                    continue;
                }
                if (box.distanceToSqr(leftEndWorld) > maxDistSq && box.distanceToSqr(rightEndWorld) > maxDistSq) {
                    continue;
                }
                double hy = box.queryTopSurfaceY(
                        mid.x, mid.z, box.broadPhase.minY - 2.0D, box.broadPhase.maxY + 2.0D, searchPad);
                if (!Double.isNaN(hy) && hy > bestTopY) {
                    bestTopY = hy;
                }
            }
            if (bestTopY == Double.NEGATIVE_INFINITY) {
                bestTopY = fallbackRightPalm.y - 0.04D;
            }
        }
        return new Vec3(mid.x, bestTopY + 0.04D, mid.z);
    }

    private Vec3 computeLeftPalmHoldAnchor(Vec3 fallbackEndWorld) {
        return this.obbRig.computeSingleHandPalmHoldAnchor(true, this, fallbackEndWorld);
    }

    private void syncGrabbedEntityPosition() {
        int state = this.getGrabState();
        if (state == GRAB_HOLDING && this.getGrabSubPhase() == 1 && !this.isGrabHoldPinnedByAction()) {
            // 自由走动平台段：不再每 tick 强行钉死玩家，由 cupped_palm_platform OBB 碰撞与 Delta Sync 随动承载
            return;
        }
        if (state != GRAB_HOLDING && state != GRAB_THROW_AIM && state != GRAB_PLACING
                && state != GRAB_PLACING_SHOULDER && state != GRAB_WALK_AND_PLACE
                && !(state == GRAB_WINDUP_THROW && this.getGrabSubPhase() == 0)) {
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        if (grabbed == null || !grabbed.isAlive() || GiantessObbCollisionManager.isInThrowGrace(grabbed, this.getId())) {
            return;
        }

        Vec3 holdAnchor;
        float gx = this.entityData.get(DATA_PLACE_GUIDE_X);
        float gy = this.entityData.get(DATA_PLACE_GUIDE_Y);
        float gz = this.entityData.get(DATA_PLACE_GUIDE_Z);
        boolean hasPlaceGuide = (state == GRAB_PLACING || (state == GRAB_WALK_AND_PLACE && this.getGrabSubPhase() == 1))
                && Float.isFinite(gx) && Float.isFinite(gy) && Float.isFinite(gz);
        if (hasPlaceGuide) {
            holdAnchor = new Vec3(gx, gy, gz);
        } else if (state == GRAB_HOLDING
                && this.getDirectedAttackMode() == GiantessDirectedAttackController.MODE_PALM_SLAM) {
            holdAnchor = this.leftPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.leftPalmHoldAnchorWorld
                    : this.leftGrabAnchorWorld.add(0.0D, 0.05D, 0.0D);
        } else if (state == GRAB_HOLDING && this.isGrabSingleHand()) {
            holdAnchor = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.rightPalmHoldAnchorWorld
                    : this.rightGrabAnchorWorld.add(0.0D, 0.05D, 0.0D);
        } else if (state == GRAB_HOLDING || state == GRAB_WALK_AND_PLACE || state == GRAB_PLACING) {
            holdAnchor = this.twoHandHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.twoHandHoldAnchorWorld
                    : (this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.rightPalmHoldAnchorWorld
                    : this.rightGrabAnchorWorld.add(0.0D, 0.05D, 0.0D));
        } else if (state == GRAB_PLACING_SHOULDER
                && this.grabTargetBodyPartId != null && this.grabTargetBodyPartId.startsWith("arm_r")) {
            holdAnchor = this.leftPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.leftPalmHoldAnchorWorld
                    : this.leftGrabAnchorWorld.add(0.0D, 0.05D, 0.0D);
        } else {
            holdAnchor = this.rightPalmHoldAnchorWorld.lengthSqr() > 0.01D
                    ? this.rightPalmHoldAnchorWorld
                    : this.rightGrabAnchorWorld.add(0.0D, 0.05D, 0.0D);
        }

        grabbed.setPos(holdAnchor.x, holdAnchor.y, holdAnchor.z);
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

        // 计算左右手掌心原始骨骼终点（含真实肘部偏移，与 GiantessObbRig 100% 同构，供伸手抓取与双手捧持使用）
        Vec3 leftElbowOffset = new Vec3(rig.armElbowOutX(), -rig.armUpperLen(), rig.armElbowOffsetZ());
        GiantessKinematics.LimbChainPx leftArmLocal = GiantessKinematics.solveLimbChain(
                new Vec3(rig.shoulderX(), rig.shoulderY() + pelvisPx, rig.shoulderZ()),
                leftElbowOffset, rig.armLowerLen(),
                this.getLeftArmIkUpperRotX(), this.getLeftArmIkUpperRotY(),
                this.getLeftArmUpperRotZ(), this.getLeftArmIkLowerRotX());
        GiantessKinematics.LimbChainPx leftArm = transformLimbFromTorso(leftArmLocal, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.leftGrabAnchorWorld = GiantessKinematics.modelPxToWorld(this, leftArm.endPosPx());

        Vec3 rightElbowOffset = new Vec3(-rig.armElbowOutX(), -rig.armUpperLen(), rig.armElbowOffsetZ());
        GiantessKinematics.LimbChainPx rightArmLocal = GiantessKinematics.solveLimbChain(
                new Vec3(-rig.shoulderX(), rig.shoulderY() + pelvisPx, rig.shoulderZ()),
                rightElbowOffset, rig.armLowerLen(),
                this.getRightArmIkUpperRotX(), this.getRightArmIkUpperRotY(),
                this.getRightArmUpperRotZ(), this.getRightArmIkLowerRotX());
        GiantessKinematics.LimbChainPx rightArm = transformLimbFromTorso(rightArmLocal, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.rightGrabAnchorWorld = GiantessKinematics.modelPxToWorld(this, rightArm.endPosPx());

        // 先重建全身 3D 旋转 OBB 刚体并登记活跃索引，再求解单手与双手托举落点（彻底消除大体型手掌穿模与遮挡）
        this.obbRig.rebuild(this);
        GiantessObbCollisionManager.registerActiveGiantess(this);
        this.rightPalmHoldAnchorWorld = this.obbRig.computeRightPalmHoldAnchor(this, this.rightGrabAnchorWorld);
        this.leftPalmHoldAnchorWorld = this.computeLeftPalmHoldAnchor(this.leftGrabAnchorWorld);
        this.twoHandHoldAnchorWorld = this.computeTwoHandHoldAnchor(
                this.leftGrabAnchorWorld, this.rightGrabAnchorWorld, this.rightPalmHoldAnchorWorld);
        this.lastOccupancy = GiantessObbCollisionManager.carryStandingEntities(this);
    }

    public boolean isStoryProtagonist() {
        return this.storyProtagonist;
    }

    public void setStoryProtagonist(boolean storyProtagonist) {
        this.storyProtagonist = storyProtagonist;
    }

    public boolean isIncapacitated() {
        return this.entityData.get(DATA_INCAPACITATED);
    }

    /**
     * 判断当前是否处于移动与转向锁定态（无力倒地或 Pose Studio 摆拍冻结期间禁止任何 AI 漫步/跟随/漂移）。
     */
    public boolean isMovementLocked() {
        return this.isIncapacitated() || this.actionPlayer.isPoseStudioFrozen();
    }

    public void setIncapacitated(boolean incapacitated) {
        boolean prev = this.entityData.get(DATA_INCAPACITATED);
        this.entityData.set(DATA_INCAPACITATED, incapacitated);
        if (incapacitated) {
            this.entityData.set(DATA_EYES_CLOSED, true);
        } else if (prev) {
            this.entityData.set(DATA_EYES_CLOSED, this.getPosture() == POSTURE_CURL_SLEEP);
        }
        if (prev != incapacitated) {
            this.refreshDimensions();
        }
    }

    /** 记录最近一次受到非零伤害的世界时间（供语音情境门控抑制刚挨打后立刻说开心话）。 */
    private long lastHurtGameTime = Long.MIN_VALUE / 2;

    public void markHurtNow() {
        this.lastHurtGameTime = this.level().getGameTime();
    }

    public boolean wasRecentlyHurt(int windowTicks) {
        return (this.level().getGameTime() - this.lastHurtGameTime) <= windowTicks;
    }

    public GiantessSurvivalGuard getSurvivalGuard() {
        return this.survivalGuard;
    }

    public void triggerIncapacitated(boolean notifyOwner) {
        this.survivalGuard.enterIncapacitated(this, notifyOwner);
    }

    public void reviveFromIncapacitated(@Nullable Player helper) {
        this.survivalGuard.revive(this, helper);
    }

    @Nullable
    private Player resolveDialoguePlayer() {
        if (this.ownerUuid != null) {
            Player owner = this.level().getPlayerByUUID(this.ownerUuid);
            if (owner != null) {
                return owner;
            }
        }
        return this.level().getNearestPlayer(this, 128.0D);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide && this.survivalGuard.interceptDamage(this, source, amount)) {
            return false;
        }
        return super.hurt(source, amount);
    }

    @Override
    public void die(DamageSource cause) {
        if (!this.level().isClientSide) {
            // 不死底线兜底：任何绕过 hurt 直接将血量清零的常规伤害均拦截为倒地休眠，绝不触发原版死亡掉落
            this.survivalGuard.enterIncapacitated(this, true);
            return;
        }
        super.die(cause);
    }

    private void clearPendingGrabRestore() {
        this.pendingRestoreGrabUuid = null;
        this.pendingRestoreGrabName = null;
        this.pendingRestoreSingleHand = false;
        this.pendingRestoreLockedYaw = 0.0F;
        this.pendingRestoreGrabTicks = 0;
    }

    /**
     * 存档重载后等待原被抓/捧持实体重新就绪（尤其是玩家重新登录），
     * 找到后立即恢复抓握/捧持并授予免摔护盾，防止重进世界直接高空坠落。
     */
    private void tryRestorePendingGrabServer() {
        if (this.pendingRestoreGrabTicks <= 0
                || (this.pendingRestoreGrabUuid == null && this.pendingRestoreGrabName == null)) {
            return;
        }
        if (this.getGrabState() != GRAB_IDLE) {
            this.clearPendingGrabRestore();
            return;
        }
        this.pendingRestoreGrabTicks--;

        Entity found = null;
        if (this.level() instanceof ServerLevel sl) {
            if (this.pendingRestoreGrabUuid != null) {
                found = sl.getEntity(this.pendingRestoreGrabUuid);
            }
            if (found == null && this.pendingRestoreGrabName != null) {
                for (Player candidate : sl.players()) {
                    if (this.pendingRestoreGrabName.equalsIgnoreCase(candidate.getGameProfile().getName())) {
                        found = candidate;
                        break;
                    }
                }
            }
            // 兼容纯单人离线开发环境重启后随机用户名导致的 UUID 变化
            if (found == null
                    && this.pendingRestoreGrabName != null
                    && sl.getServer().isSingleplayer()
                    && !sl.getServer().isPublished()
                    && sl.players().size() == 1) {
                found = sl.players().get(0);
            }
        }
        if (found == null || !found.isAlive()) {
            if (this.pendingRestoreGrabTicks <= 0) {
                this.clearPendingGrabRestore();
            }
            return;
        }

        boolean singleHand = this.pendingRestoreSingleHand;
        float lockedYaw = this.pendingRestoreLockedYaw;
        this.clearPendingGrabRestore();
        this.resetGrabTransientFields();
        this.grabUseSingleRightHand = singleHand;
        this.setGrabSingleHand(singleHand);
        this.lockedGrabBodyYaw = lockedYaw;
        this.yBodyRot = lockedYaw;
        this.setYRot(lockedYaw);
        this.yHeadRot = lockedYaw;
        this.jBodyYaw.snap(lockedYaw);
        this.jHeadYaw.snap(lockedYaw);
        this.entityData.set(DATA_GRABBED_ID, found.getId());
        this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
        // 以 subPhase=0 重入，先稳固托住实体并授予免摔护盾，待双臂从默认垂落姿态抬平后自动切回自由走动平台
        this.setGrabSubPhase(0);
        this.grabStateTicks = 0;
        this.grabPlatformTicks = 0;
        this.grabLeftPlatformTicks = 0;
        this.wasGrabHoldPinned = singleHand || this.isGrabHoldPinnedByAction();
        this.pendingHoldingPlatformSnap = false;
        this.activateGentleLandingShield(found);
        found.fallDistance = 0.0F;
        found.resetFallDistance();
        found.setDeltaMovement(Vec3.ZERO);
        found.hurtMarked = true;
    }

    @Override
    public void remove(RemovalReason reason) {
        if (!this.level().isClientSide
                && this.getGrabState() != GRAB_IDLE
                && (reason.shouldDestroy() || reason == RemovalReason.CHANGED_DIMENSION)) {
            this.releaseForActionInterrupt(true);
        }
        GiantessObbCollisionManager.unregisterActiveGiantess(this);
        FootstepSafetyAvoidance.clearEntityModeOverride(this.getUUID());
        GiantessDialogueDispatcher.forget(this.getUUID());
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
        return 72;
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
            if (this.giantess.isMovementLocked()
                    || this.giantess.getClimbState() != CLIMB_NONE
                    || this.giantess.getPosture() != POSTURE_STANDING) {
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
                    double chaseStartDist = Math.max(1.55D, this.giantess.getGiantessScale() * 0.84D);
                    return this.giantess.grabChasingTarget || horizDist > chaseStartDist;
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
                double placeReachDist = Math.max(2.2D, scale * 0.62D);
                this.giantess.getMacroLocomotion().stepToward(
                        this.giantess, this.giantess.grabDestinationWorld, placeReachDist * 0.90D, 1.0D, false);
            } else if (st == GRAB_REACHING) {
                Entity target = this.giantess.getGrabbedEntity();
                if (target != null && target.isAlive()) {
                    this.giantess.getMacroLocomotion().stepToward(
                            this.giantess, target.position(), Math.max(1.05D, scale * 0.52D), 1.0D, false);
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
            int grabState = this.giantess.getGrabState();
            return !this.giantess.isMovementLocked()
                    && (grabState == GRAB_IDLE || grabState == GRAB_HOLDING)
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
            float scale = this.giantess.getGiantessScale();
            if (this.giantess.directedAttackController.hasCustomYaw()) {
                Vec3 standPos = this.giantess.directedAttackController.getApproachStandPos(scale);
                double standStop = Math.max(0.85D, scale * 0.14D);
                this.giantess.getMacroLocomotion().stepToward(
                        this.giantess, standPos, standStop, 1.12D, false);
                return;
            }
            Vec3 target = this.giantess.directedAttackController.getActiveTargetPos();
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
            int grabState = this.giantess.getGrabState();
            return !this.giantess.isMovementLocked()
                    && (grabState == GRAB_IDLE || grabState == GRAB_HOLDING)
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
            int grabState = this.giantess.getGrabState();
            if (this.giantess.isMovementLocked()
                    || (grabState != GRAB_IDLE && grabState != GRAB_HOLDING)
                    || this.giantess.getClimbState() != CLIMB_NONE
                    || this.giantess.getPosture() != POSTURE_STANDING
                    || this.giantess.isDirectedAttackActive()
                    || this.giantess.commandGotoTarget != null) {
                return false;
            }
            Player target = this.giantess.getFollowPlayer();
            if (target == null || !target.isAlive() || target.isSpectator()
                    || (grabState == GRAB_HOLDING && this.giantess.getGrabbedEntity() == target)) {
                return false;
            }
            double stopDist = Math.max(6.0D, this.giantess.getGiantessScale() * 0.72D);
            return this.giantess.distanceToSqr(target) > stopDist * stopDist;
        }

        @Override
        public boolean canContinueToUse() {
            int grabState = this.giantess.getGrabState();
            if (this.giantess.isMovementLocked()
                    || (grabState != GRAB_IDLE && grabState != GRAB_HOLDING)
                    || this.giantess.getClimbState() != CLIMB_NONE
                    || this.giantess.getPosture() != POSTURE_STANDING
                    || this.giantess.isDirectedAttackActive()
                    || this.giantess.commandGotoTarget != null) {
                return false;
            }
            Player target = this.giantess.getFollowPlayer();
            if (target == null || !target.isAlive() || target.isSpectator()
                    || (grabState == GRAB_HOLDING && this.giantess.getGrabbedEntity() == target)) {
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
            return !this.giantess.isMovementLocked()
                    && this.giantess.getGrabState() == GRAB_IDLE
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
            return !this.giantess.isMovementLocked()
                    && this.giantess.getGrabState() == GRAB_IDLE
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
