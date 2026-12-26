package work.wstudio.gtsandbox.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.PartEntity;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.core.object.PlayState;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.EnumSet;
import java.util.UUID;

/**
 * 巨大娘核心躯体实体（夯实躯体引擎版）：
 * - 动态超大体型适配：支持 scale ∈ [2.0, 60.0]（4 格 ～ 120 格高），NBT 持久化 + 实时同步
 * - 21 个细化紧凑固体子部件（躯干 4 柱 + 四肢每段 2 分段 + 头部），贴合旋转肢体与斜坡攀爬
 * - 双脚分立程序化行走（BipedalGaitController + 下肢 2-Bone Leg IK + 骨盆地形高度跟随，零滑步）
 * - 右臂 2-Bone Arm IK 避障与抓取状态机（伸手 -> 举到眼前 -> 温柔放下 / 投掷 / Shift 挣脱）
 */
public class GiantessDummyEntity extends PathfinderMob implements GeoEntity {

    public static final float DEFAULT_SCALE = 10.0F;
    public static final float MIN_SCALE = 2.0F;
    public static final float MAX_SCALE = 60.0F;

    public static final int GRAB_IDLE = 0;
    public static final int GRAB_REACHING = 1;
    public static final int GRAB_HOLDING = 2;
    public static final int GRAB_PLACING = 3;

    // 体型与抓取同步字段
    private static final EntityDataAccessor<Float> DATA_SCALE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_GRAB_STATE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_GRABBED_ID =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);

    // 右臂 IK 同步字段
    private static final EntityDataAccessor<Float> DATA_IK_WEIGHT =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    // 双脚分立程序化步态 + 骨盆跟随同步字段（服务端权威解算，驱动客户端渲染与双端碰撞箱）
    private static final EntityDataAccessor<Float> DATA_PELVIS_OFFSET_PX =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ARM_SWING =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    // 呼吸待机基础动画（四肢与骨盆由程序化步态 + IK 实时接管）
    private static final RawAnimation IDLE_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.idle");

    private final AnimatableInstanceCache animCache = GeckoLibUtil.createInstanceCache(this);
    private final BipedalGaitController gaitController = new BipedalGaitController();

    // ==================== 21 个细化紧凑固体子部件 ====================
    public final GiantessPartEntity partHead;
    // 躯干 4 柱（左/右 × 下/上），贴合 8×12×4 扁平躯干，消除前后空气墙
    public final GiantessPartEntity partTorsoLeftLower;
    public final GiantessPartEntity partTorsoRightLower;
    public final GiantessPartEntity partTorsoLeftUpper;
    public final GiantessPartEntity partTorsoRightUpper;
    // 左腿 4 分段（大腿上/下 + 小腿上/下）
    public final GiantessPartEntity partLeftLegUpperA;
    public final GiantessPartEntity partLeftLegUpperB;
    public final GiantessPartEntity partLeftLegLowerA;
    public final GiantessPartEntity partLeftLegLowerB;
    // 右腿 4 分段
    public final GiantessPartEntity partRightLegUpperA;
    public final GiantessPartEntity partRightLegUpperB;
    public final GiantessPartEntity partRightLegLowerA;
    public final GiantessPartEntity partRightLegLowerB;
    // 左臂 4 分段（大臂上/下 + 小臂上/下）
    public final GiantessPartEntity partLeftArmUpperA;
    public final GiantessPartEntity partLeftArmUpperB;
    public final GiantessPartEntity partLeftArmLowerA;
    public final GiantessPartEntity partLeftArmLowerB;
    // 右臂 4 分段（沿倾斜手臂形成可走斜坡）
    public final GiantessPartEntity partRightArmUpperA;
    public final GiantessPartEntity partRightArmUpperB;
    public final GiantessPartEntity partRightArmLowerA;
    public final GiantessPartEntity partRightArmLowerB;

    private final GiantessPartEntity[] subParts;

    // 服务端状态机与跟随目标
    private int grabStateTicks = 0;
    private float lockedGrabBodyYaw = 0.0F;
    @Nullable
    private Vec3 smoothedIkTargetWorld = null;
    private Vec3 rightGrabAnchorWorld = Vec3.ZERO;
    private float appliedScale = -1.0F;
    @Nullable
    private UUID followPlayerUuid = null;

    public GiantessDummyEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);

        this.partHead = new GiantessPartEntity(this, "head", 8.0F, 8.0F);

        this.partTorsoLeftLower = new GiantessPartEntity(this, "torso_l_low", 4.0F, 6.0F);
        this.partTorsoRightLower = new GiantessPartEntity(this, "torso_r_low", 4.0F, 6.0F);
        this.partTorsoLeftUpper = new GiantessPartEntity(this, "torso_l_up", 4.0F, 6.0F);
        this.partTorsoRightUpper = new GiantessPartEntity(this, "torso_r_up", 4.0F, 6.0F);

        this.partLeftLegUpperA = new GiantessPartEntity(this, "l_leg_up_a", 4.0F, 3.2F);
        this.partLeftLegUpperB = new GiantessPartEntity(this, "l_leg_up_b", 4.0F, 3.2F);
        this.partLeftLegLowerA = new GiantessPartEntity(this, "l_leg_low_a", 4.0F, 3.2F);
        this.partLeftLegLowerB = new GiantessPartEntity(this, "l_leg_low_b", 4.0F, 3.2F);

        this.partRightLegUpperA = new GiantessPartEntity(this, "r_leg_up_a", 4.0F, 3.2F);
        this.partRightLegUpperB = new GiantessPartEntity(this, "r_leg_up_b", 4.0F, 3.2F);
        this.partRightLegLowerA = new GiantessPartEntity(this, "r_leg_low_a", 4.0F, 3.2F);
        this.partRightLegLowerB = new GiantessPartEntity(this, "r_leg_low_b", 4.0F, 3.2F);

        this.partLeftArmUpperA = new GiantessPartEntity(this, "l_arm_up_a", 3.4F, 3.0F);
        this.partLeftArmUpperB = new GiantessPartEntity(this, "l_arm_up_b", 3.4F, 3.0F);
        this.partLeftArmLowerA = new GiantessPartEntity(this, "l_arm_low_a", 3.4F, 3.2F);
        this.partLeftArmLowerB = new GiantessPartEntity(this, "l_arm_low_b", 3.4F, 3.2F);

        this.partRightArmUpperA = new GiantessPartEntity(this, "r_arm_up_a", 3.4F, 3.0F);
        this.partRightArmUpperB = new GiantessPartEntity(this, "r_arm_up_b", 3.4F, 3.0F);
        this.partRightArmLowerA = new GiantessPartEntity(this, "r_arm_low_a", 3.4F, 3.2F);
        this.partRightArmLowerB = new GiantessPartEntity(this, "r_arm_low_b", 3.4F, 3.2F);

        this.subParts = new GiantessPartEntity[]{
                this.partHead,
                this.partTorsoLeftLower, this.partTorsoRightLower,
                this.partTorsoLeftUpper, this.partTorsoRightUpper,
                this.partLeftLegUpperA, this.partLeftLegUpperB,
                this.partLeftLegLowerA, this.partLeftLegLowerB,
                this.partRightLegUpperA, this.partRightLegUpperB,
                this.partRightLegLowerA, this.partRightLegLowerB,
                this.partLeftArmUpperA, this.partLeftArmUpperB,
                this.partLeftArmLowerA, this.partLeftArmLowerB,
                this.partRightArmUpperA, this.partRightArmUpperB,
                this.partRightArmLowerA, this.partRightArmLowerB
        };

        this.setId(ENTITY_COUNTER.getAndAdd(this.subParts.length + 1) + 1);
        this.applyScaleParams(DEFAULT_SCALE);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_SCALE, DEFAULT_SCALE);
        this.entityData.define(DATA_GRAB_STATE, GRAB_IDLE);
        this.entityData.define(DATA_GRABBED_ID, -1);
        this.entityData.define(DATA_IK_WEIGHT, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_Y, 0.0F);
        this.entityData.define(DATA_IK_LOWER_ROT_X, 0.0F);
        this.entityData.define(DATA_PELVIS_OFFSET_PX, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_LOWER_ROT_X, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_LOWER_ROT_X, 0.0F);
        this.entityData.define(DATA_ARM_SWING, 0.0F);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_SCALE.equals(key)) {
            this.applyScaleParams(this.getGiantessScale());
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putFloat("GiantessScale", this.getGiantessScale());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("GiantessScale")) {
            this.setGiantessScale(tag.getFloat("GiantessScale"));
        }
    }

    /**
     * 动态调整体型倍数（支持 2x ~ 60x，即 4 格 ～ 120 格高），双端同步并重算全部 21 个子部件。
     */
    public void setGiantessScale(float scale) {
        float clamped = Mth.clamp(scale, MIN_SCALE, MAX_SCALE);
        this.entityData.set(DATA_SCALE, clamped);
        this.applyScaleParams(clamped);
    }

    public float getGiantessScale() {
        return this.entityData.get(DATA_SCALE);
    }

    private void applyScaleParams(float scale) {
        if (Math.abs(scale - this.appliedScale) < 1.0E-3F) {
            return;
        }
        this.appliedScale = scale;

        // 1. 按体型放宽跨阶高度（10x 可跨 3 格，40x 可一步跨 12 格小山坡）
        this.setMaxUpStep(Mth.clamp(scale * 0.30F, 1.5F, 12.0F));

        // 2. 刷新主实体与全部 21 个固体子部件尺寸
        this.refreshDimensions();
        if (this.subParts != null) {
            for (GiantessPartEntity part : this.subParts) {
                part.applyScale(scale);
            }
        }

        // 3. 服务端按体型温和放大移动速度与视野追踪距离（体现超大步幅的沉重移动感）
        if (!this.level().isClientSide) {
            AttributeInstance speedAttr = this.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speedAttr != null) {
                double scaledSpeed = 0.25D * Math.sqrt(scale / DEFAULT_SCALE);
                speedAttr.setBaseValue(Mth.clamp(scaledSpeed, 0.18D, 0.72D));
            }
            AttributeInstance followAttr = this.getAttribute(Attributes.FOLLOW_RANGE);
            if (followAttr != null) {
                followAttr.setBaseValue(Math.max(64.0D, scale * 6.0D));
            }
        }
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        float scale = this.getGiantessScale();
        // 主实体水平宽度适度限制，防止超大体型在寻路/地形碰撞时被细小地形完全卡死
        float width = Mth.clamp(scale * 0.34F, 0.8F, 12.0F);
        float height = scale * 2.0F;
        return EntityDimensions.scalable(width, height);
    }

    @Override
    public void setId(int id) {
        super.setId(id);
        for (int i = 0; i < this.subParts.length; i++) {
            this.subParts[i].setId(id + i + 1);
        }
    }

    @Override
    public boolean isMultipartEntity() {
        return true;
    }

    @Override
    public PartEntity<?>[] getParts() {
        return this.subParts;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
    }

    public boolean hurtFromPart(GiantessPartEntity part, DamageSource source, float amount) {
        return super.hurt(source, amount);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 500.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.25D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 128.0D);
    }

    // ==================== 步态与 IK 同步访问器 ====================

    public int getGrabState() {
        return this.entityData.get(DATA_GRAB_STATE);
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

    public float getRightArmIkLowerRotX() {
        return this.entityData.get(DATA_IK_LOWER_ROT_X);
    }

    public float getPelvisOffsetPx() {
        return this.entityData.get(DATA_PELVIS_OFFSET_PX);
    }

    public float getLeftLegUpperRotX() {
        return this.entityData.get(DATA_LEFT_LEG_UPPER_ROT_X);
    }

    public float getLeftLegLowerRotX() {
        return this.entityData.get(DATA_LEFT_LEG_LOWER_ROT_X);
    }

    public float getRightLegUpperRotX() {
        return this.entityData.get(DATA_RIGHT_LEG_UPPER_ROT_X);
    }

    public float getRightLegLowerRotX() {
        return this.entityData.get(DATA_RIGHT_LEG_LOWER_ROT_X);
    }

    public float getArmSwingFactor() {
        return this.entityData.get(DATA_ARM_SWING);
    }

    @Nullable
    public Entity getGrabbedEntity() {
        int id = this.entityData.get(DATA_GRABBED_ID);
        return id >= 0 ? this.level().getEntity(id) : null;
    }

    // ==================== 跟随与抓取控制 API ====================

    public boolean toggleFollowPlayer(Player player) {
        if (this.followPlayerUuid != null && this.followPlayerUuid.equals(player.getUUID())) {
            this.followPlayerUuid = null;
            this.getNavigation().stop();
            return false;
        }
        this.followPlayerUuid = player.getUUID();
        return true;
    }

    @Nullable
    public Player getFollowPlayer() {
        return this.followPlayerUuid != null ? this.level().getPlayerByUUID(this.followPlayerUuid) : null;
    }

    public void startGrabbing(Entity target) {
        if (this.level().isClientSide || target == null || !target.isAlive()) {
            return;
        }
        this.entityData.set(DATA_GRABBED_ID, target.getId());
        this.entityData.set(DATA_GRAB_STATE, GRAB_REACHING);
        this.grabStateTicks = 0;
        this.smoothedIkTargetWorld = this.rightGrabAnchorWorld.lengthSqr() > 0.01D
                ? this.rightGrabAnchorWorld
                : GiantessKinematics.modelPxToWorld(this, -5.5D, 12.0D, 0.0D);
        this.getNavigation().stop();
    }

    public void startPlacingDown() {
        if (this.level().isClientSide) {
            return;
        }
        if (this.getGrabState() == GRAB_HOLDING || this.getGrabState() == GRAB_REACHING) {
            this.entityData.set(DATA_GRAB_STATE, GRAB_PLACING);
            this.grabStateTicks = 0;
        }
    }

    public void releaseImmediately(boolean withThrow) {
        if (this.level().isClientSide) {
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        if (grabbed != null && withThrow) {
            float power = Mth.clamp(1.2F + this.getGiantessScale() * 0.04F, 1.2F, 2.8F);
            Vec3 look = Vec3.directionFromRotation(0.0F, this.yBodyRot).normalize();
            grabbed.setDeltaMovement(look.x * power, Math.min(1.6D, 0.9D + this.getGiantessScale() * 0.02D), look.z * power);
            grabbed.hurtMarked = true;
            grabbed.fallDistance = 0.0F;
        } else if (grabbed != null) {
            grabbed.setDeltaMovement(Vec3.ZERO);
            grabbed.hurtMarked = true;
            grabbed.fallDistance = 0.0F;
        }
        this.entityData.set(DATA_GRABBED_ID, -1);
        this.entityData.set(DATA_GRAB_STATE, GRAB_IDLE);
        this.grabStateTicks = 0;
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        if (!this.level().isClientSide) {
            int state = this.getGrabState();
            if (state == GRAB_IDLE) {
                this.startGrabbing(player);
                player.displayClientMessage(Component.literal("§e[GTSandbox] 正在伸手抓你...（按 Shift 可挣脱）"), true);
            } else if (player == this.getGrabbedEntity()) {
                if (player.getItemInHand(hand).is(Items.FEATHER)) {
                    this.releaseImmediately(true);
                    player.displayClientMessage(Component.literal("§b[GTSandbox] 已将你轻轻抛起！"), true);
                } else {
                    this.startPlacingDown();
                    player.displayClientMessage(Component.literal("§a[GTSandbox] 正在将你温柔放回地面..."), true);
                }
            }
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new GiantessFollowPlayerGoal(this));
        this.goalSelector.addGoal(2, new LookAtPlayerGoal(this, Player.class, 96.0F, 1.0F) {
            @Override
            public boolean canUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(3, new WaterAvoidingRandomStrollGoal(this, 0.85D) {
            @Override
            public boolean canUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE
                        && GiantessDummyEntity.this.followPlayerUuid == null
                        && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE
                        && GiantessDummyEntity.this.followPlayerUuid == null
                        && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(4, new RandomLookAroundGoal(this) {
            @Override
            public boolean canUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canUse();
            }
        });
    }

    @Override
    protected float getStandingEyeHeight(Pose pose, EntityDimensions dimensions) {
        return dimensions.height * 0.85F;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!this.level().isClientSide) {
            this.tickBipedalGaitServer();
            this.tickGrabSystemServer();
        }
        this.updateAllSolidParts();
        this.syncGrabbedEntityPosition();
    }

    /**
     * 服务端双脚分立步态更新：解算独立落脚点、下肢 2-Bone IK 和骨盆高度跟随，同步给客户端。
     */
    private void tickBipedalGaitServer() {
        BipedalGaitController.GaitPose pose = this.gaitController.tick(this);
        this.entityData.set(DATA_PELVIS_OFFSET_PX, pose.pelvisOffsetPx());
        this.entityData.set(DATA_LEFT_LEG_UPPER_ROT_X, pose.leftUpperRotX());
        this.entityData.set(DATA_LEFT_LEG_LOWER_ROT_X, pose.leftLowerRotX());
        this.entityData.set(DATA_RIGHT_LEG_UPPER_ROT_X, pose.rightUpperRotX());
        this.entityData.set(DATA_RIGHT_LEG_LOWER_ROT_X, pose.rightLowerRotX());
        this.entityData.set(DATA_ARM_SWING, pose.armSwingFactor());
    }

    /**
     * 服务端抓取状态机与 2-Bone Arm IK + 避障更新（距离与抬升均随体型 scale 自适应）。
     */
    private void tickGrabSystemServer() {
        int state = this.getGrabState();
        Entity grabbed = this.getGrabbedEntity();

        if (state != GRAB_IDLE && (grabbed == null || !grabbed.isAlive())) {
            this.releaseImmediately(false);
            state = GRAB_IDLE;
        }

        if (state == GRAB_IDLE) {
            float nextWeight = Mth.lerp(0.18F, this.getRightArmIkWeight(), 0.0F);
            if (nextWeight < 0.01F) {
                nextWeight = 0.0F;
            }
            this.entityData.set(DATA_IK_WEIGHT, nextWeight);
            return;
        }

        this.grabStateTicks++;
        this.getNavigation().stop();

        float scale = this.getGiantessScale();
        double pelvisPx = this.getPelvisOffsetPx();

        if (state == GRAB_REACHING && grabbed != null) {
            double dx = grabbed.getX() - this.getX();
            double dz = grabbed.getZ() - this.getZ();
            float targetYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            this.yBodyRot = Mth.rotLerp(0.15F, this.yBodyRot, targetYaw);
            this.setYRot(this.yBodyRot);
            this.yHeadRot = Mth.rotLerp(0.25F, this.yHeadRot, targetYaw);
            this.lockedGrabBodyYaw = this.yBodyRot;
        } else {
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.yBodyRotO = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(state == GRAB_HOLDING ? 22.0F : 45.0F);
        }

        Vec3 shoulderWorld = GiantessKinematics.modelPxToWorld(this, -5.5D, 23.0D + pelvisPx, 0.0D);
        Vec3 desiredWorld;

        if (state == GRAB_REACHING && grabbed != null) {
            Vec3 rawTarget = grabbed.position().add(0.0D, grabbed.getBbHeight() * 0.5D, 0.0D);
            desiredWorld = GiantessKinematics.computeObstacleAwareTarget(this.level(), this, shoulderWorld, rawTarget);
        } else if (state == GRAB_HOLDING) {
            desiredWorld = GiantessKinematics.modelPxToWorld(this, -1.8D, 22.5D + pelvisPx, -7.8D);
        } else {
            desiredWorld = GiantessKinematics.modelPxToWorld(this, -4.5D, 2.2D, -8.5D);
        }

        if (this.smoothedIkTargetWorld == null) {
            this.smoothedIkTargetWorld = desiredWorld;
        } else {
            double lerpAlpha = (state == GRAB_REACHING) ? 0.24D : 0.14D;
            this.smoothedIkTargetWorld = this.smoothedIkTargetWorld.lerp(desiredWorld, lerpAlpha);
        }

        Vec3 targetPx = GiantessKinematics.worldToModelPx(this, this.smoothedIkTargetWorld);
        GiantessKinematics.ArmIKResult ik = GiantessKinematics.solveArm2BoneIK(
                new Vec3(-5.5D, 23.0D + pelvisPx, 0.0D), targetPx, 5.0D, 6.0D);

        this.entityData.set(DATA_IK_WEIGHT, Mth.lerp(0.28F, this.getRightArmIkWeight(), 1.0F));
        this.entityData.set(DATA_IK_UPPER_ROT_X, ik.upperRotXDeg());
        this.entityData.set(DATA_IK_UPPER_ROT_Y, ik.upperRotYDeg());
        this.entityData.set(DATA_IK_LOWER_ROT_X, ik.lowerRotXDeg());

        double grabReachTol = Math.max(2.6D, scale * 0.28D);
        if (state == GRAB_REACHING && grabbed != null) {
            double handDist = this.rightGrabAnchorWorld.distanceTo(grabbed.position().add(0.0D, 0.9D, 0.0D));
            if (handDist < grabReachTol || this.grabStateTicks >= 28) {
                this.lockedGrabBodyYaw = this.yBodyRot;
                this.entityData.set(DATA_GRAB_STATE, GRAB_HOLDING);
                this.grabStateTicks = 0;
            }
        } else if (state == GRAB_HOLDING && grabbed != null) {
            if (grabbed instanceof Player player && player.isShiftKeyDown() && this.grabStateTicks > 10) {
                this.releaseImmediately(false);
                player.displayClientMessage(Component.literal("§7[GTSandbox] 你挣脱了她的手掌！"), true);
                return;
            }
            if (this.grabStateTicks >= 120) {
                this.startPlacingDown();
            }
        } else if (state == GRAB_PLACING) {
            if (this.grabStateTicks >= 26) {
                this.releaseImmediately(false);
            }
        }
    }

    private void syncGrabbedEntityPosition() {
        int state = this.getGrabState();
        if (state != GRAB_HOLDING && state != GRAB_PLACING) {
            return;
        }
        Entity grabbed = this.getGrabbedEntity();
        if (grabbed == null || !grabbed.isAlive()) {
            return;
        }

        double holdX = this.rightGrabAnchorWorld.x;
        double holdY = this.rightGrabAnchorWorld.y + 0.05D;
        double holdZ = this.rightGrabAnchorWorld.z;

        grabbed.setPos(holdX, holdY, holdZ);
        grabbed.setDeltaMovement(Vec3.ZERO);
        grabbed.fallDistance = 0.0F;
        if (!this.level().isClientSide) {
            grabbed.hurtMarked = true;
        }
    }

    /**
     * 每 tick 在服务端与客户端严格同步更新全部 21 个细化固体子部件。
     */
    private void updateAllSolidParts() {
        double pelvisPx = this.getPelvisOffsetPx();

        // 1. 头部（1 部件）
        movePartPx(this.partHead, 0.0D, 24.0D + pelvisPx, 0.0D);

        // 2. 躯干 4 柱（左/右 × 下/上，精确贴合 8×12×4）
        movePartPx(this.partTorsoLeftLower, 2.0D, 12.0D + pelvisPx, 0.0D);
        movePartPx(this.partTorsoRightLower, -2.0D, 12.0D + pelvisPx, 0.0D);
        movePartPx(this.partTorsoLeftUpper, 2.0D, 18.0D + pelvisPx, 0.0D);
        movePartPx(this.partTorsoRightUpper, -2.0D, 18.0D + pelvisPx, 0.0D);

        // 3. 左腿 4 分段（直接采用双脚分立步态解算出的精确 Leg IK 角度）
        GiantessKinematics.LimbChainPx leftLeg = GiantessKinematics.solveLimbChain(
                new Vec3(2.0D, 12.0D + pelvisPx, 0.0D), 6.0D, 6.0D,
                this.getLeftLegUpperRotX(), 0.0F, this.getLeftLegLowerRotX());
        updateSegmentedLimb(leftLeg,
                this.partLeftLegUpperA, this.partLeftLegUpperB,
                this.partLeftLegLowerA, this.partLeftLegLowerB);

        // 4. 右腿 4 分段
        GiantessKinematics.LimbChainPx rightLeg = GiantessKinematics.solveLimbChain(
                new Vec3(-2.0D, 12.0D + pelvisPx, 0.0D), 6.0D, 6.0D,
                this.getRightLegUpperRotX(), 0.0F, this.getRightLegLowerRotX());
        updateSegmentedLimb(rightLeg,
                this.partRightLegUpperA, this.partRightLegUpperB,
                this.partRightLegLowerA, this.partRightLegLowerB);

        // 5. 左臂 4 分段（随双腿步态自然反相摆动）
        float armSwing = this.getArmSwingFactor();
        float leftArmUpperRotX = -22.0F * armSwing;
        float leftArmLowerRotX = 8.0F + 14.0F * Math.max(0.0F, -armSwing);
        GiantessKinematics.LimbChainPx leftArm = GiantessKinematics.solveLimbChain(
                new Vec3(5.5D, 23.0D + pelvisPx, 0.0D), 5.0D, 6.0D,
                leftArmUpperRotX, 0.0F, leftArmLowerRotX);
        updateSegmentedLimb(leftArm,
                this.partLeftArmUpperA, this.partLeftArmUpperB,
                this.partLeftArmLowerA, this.partLeftArmLowerB);

        // 6. 右臂 4 分段（步态摆臂与 2-Bone Arm IK 按权重混合）
        float ikWeight = this.getRightArmIkWeight();
        float rightArmUpperRotX = Mth.lerp(ikWeight, 22.0F * armSwing, this.getRightArmIkUpperRotX());
        float rightArmUpperRotY = Mth.lerp(ikWeight, 0.0F, this.getRightArmIkUpperRotY());
        float rightArmLowerRotX = Mth.lerp(ikWeight, 8.0F + 14.0F * Math.max(0.0F, armSwing), this.getRightArmIkLowerRotX());

        GiantessKinematics.LimbChainPx rightArm = GiantessKinematics.solveLimbChain(
                new Vec3(-5.5D, 23.0D + pelvisPx, 0.0D), 5.0D, 6.0D,
                rightArmUpperRotX, rightArmUpperRotY, rightArmLowerRotX);
        updateSegmentedLimb(rightArm,
                this.partRightArmUpperA, this.partRightArmUpperB,
                this.partRightArmLowerA, this.partRightArmLowerB);

        this.rightGrabAnchorWorld = GiantessKinematics.modelPxToWorld(this, rightArm.endPosPx());
    }

    private void updateSegmentedLimb(GiantessKinematics.LimbChainPx chain,
                                     GiantessPartEntity upperA, GiantessPartEntity upperB,
                                     GiantessPartEntity lowerA, GiantessPartEntity lowerB) {
        movePartPx(upperA, GiantessKinematics.LimbChainPx.sampleSegmentBottomPx(
                chain.pivotPx(), chain.midJointPx(), 0.25D, upperA.getBaseHeightPx()));
        movePartPx(upperB, GiantessKinematics.LimbChainPx.sampleSegmentBottomPx(
                chain.pivotPx(), chain.midJointPx(), 0.75D, upperB.getBaseHeightPx()));
        movePartPx(lowerA, GiantessKinematics.LimbChainPx.sampleSegmentBottomPx(
                chain.midJointPx(), chain.endPosPx(), 0.25D, lowerA.getBaseHeightPx()));
        movePartPx(lowerB, GiantessKinematics.LimbChainPx.sampleSegmentBottomPx(
                chain.midJointPx(), chain.endPosPx(), 0.75D, lowerB.getBaseHeightPx()));
    }

    private void movePartPx(GiantessPartEntity part, double pxX, double pxY, double pxZ) {
        Vec3 world = GiantessKinematics.modelPxToWorld(this, pxX, pxY, pxZ);
        part.updatePartPosition(world.x, world.y, world.z);
    }

    private void movePartPx(GiantessPartEntity part, Vec3 px) {
        Vec3 world = GiantessKinematics.modelPxToWorld(this, px);
        part.updatePartPosition(world.x, world.y, world.z);
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        float scale = this.getGiantessScale();
        double halfWidth = scale * 1.5D;
        double height = scale * 2.6D;
        return new AABB(
                this.getX() - halfWidth,
                this.getY() - scale * 0.4D,
                this.getZ() - halfWidth,
                this.getX() + halfWidth,
                this.getY() + height,
                this.getZ() + halfWidth
        );
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        // 视距随体型等比扩大（10x -> 256 格，40x -> 960 格，60x -> 1440 格）
        double viewDist = Math.max(256.0D, this.getGiantessScale() * 24.0D);
        return distanceSqr < viewDist * viewDist;
    }

    @Override
    public int getMaxHeadXRot() {
        return 75;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        // 四肢与骨盆已由双脚分立程序化步态和 2-Bone IK 全面接管，保留轻微呼吸基础动画
        controllers.add(new AnimationController<>(this, "base_breath", 5, state -> state.setAndContinue(IDLE_ANIM)));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animCache;
    }

    /**
     * 简易超大体型跟随 AI（供 /gtsandbox follow 实测双脚分立行走与跨地形迈步）。
     * 采用直接平滑转向 + 直线步进（不受原版小体格寻路卡死限制），距离小于安全观察距时停步。
     */
    private static class GiantessFollowPlayerGoal extends Goal {
        private final GiantessDummyEntity giantess;

        public GiantessFollowPlayerGoal(GiantessDummyEntity giantess) {
            this.giantess = giantess;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (this.giantess.getGrabState() != GRAB_IDLE) {
                return false;
            }
            Player target = this.giantess.getFollowPlayer();
            if (target == null || !target.isAlive() || target.isSpectator()) {
                return false;
            }
            double stopDist = Math.max(6.0D, this.giantess.getGiantessScale() * 0.85D);
            return this.giantess.distanceToSqr(target) > stopDist * stopDist;
        }

        @Override
        public boolean canContinueToUse() {
            if (this.giantess.getGrabState() != GRAB_IDLE) {
                return false;
            }
            Player target = this.giantess.getFollowPlayer();
            if (target == null || !target.isAlive() || target.isSpectator()) {
                return false;
            }
            double stopDist = Math.max(5.0D, this.giantess.getGiantessScale() * 0.72D);
            return this.giantess.distanceToSqr(target) > stopDist * stopDist;
        }

        @Override
        public void tick() {
            Player target = this.giantess.getFollowPlayer();
            if (target == null) {
                return;
            }
            this.giantess.getLookControl().setLookAt(target, 30.0F, 70.0F);
            // 直接驱动 MoveControl 朝目标水平坐标迈进，规避原版 1x1 寻路在大体型下频繁算路失败的问题
            this.giantess.getMoveControl().setWantedPosition(target.getX(), target.getY(), target.getZ(), 1.0D);
        }
    }
}
