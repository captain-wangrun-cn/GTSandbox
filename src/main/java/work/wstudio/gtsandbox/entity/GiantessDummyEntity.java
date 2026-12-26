package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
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
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.PartEntity;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.EnumSet;
import java.util.UUID;

/**
 * 巨大娘核心躯体实体（超巨体型运动引擎版）：
 * - 动态超大体型适配：scale ∈ [2.0, 60.0]（4 格 ～ 120 格高），永不远距刷没，等比免摔伤
 * - 宏观粗网格寻路与涉水跨坡引擎（GiantessMacroLocomotion）：浅海视若平地，自动跨高坡/绕绝壁
 * - 21 个细化紧凑固体子部件（躯干 4 柱 + 四肢每段 2 分段 + 头部）
 * - 双脚分立高抬腿深屈膝步态（BipedalGaitController + 2-Bone Leg IK + 骨盆跟随）
 * - 右臂 2-Bone Arm IK 避障与抓取状态机
 */
public class GiantessDummyEntity extends PathfinderMob implements GeoEntity {

    public static final float DEFAULT_SCALE = 10.0F;
    public static final float MIN_SCALE = 2.0F;
    public static final float MAX_SCALE = 60.0F;

    public static final float DEFAULT_FOOTSTEP_SOUND_SCALE = 1.0F;
    public static final float MIN_FOOTSTEP_SOUND_SCALE = 0.0F;
    public static final float MAX_FOOTSTEP_SOUND_SCALE = 5.0F;

    public static final int GRAB_IDLE = 0;
    public static final int GRAB_REACHING = 1;
    public static final int GRAB_HOLDING = 2;
    public static final int GRAB_PLACING = 3;

    private static final EntityDataAccessor<Float> DATA_SCALE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_GRAB_STATE =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_GRABBED_ID =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.INT);

    private static final EntityDataAccessor<Float> DATA_IK_WEIGHT =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_UPPER_ROT_Y =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_IK_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    private static final EntityDataAccessor<Float> DATA_PELVIS_OFFSET_PX =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_UPPER_ROT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_LEFT_LEG_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_UPPER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_UPPER_ROT_Z =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_RIGHT_LEG_LOWER_ROT_X =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ARM_SWING =
            SynchedEntityData.defineId(GiantessDummyEntity.class, EntityDataSerializers.FLOAT);

    private static final RawAnimation IDLE_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.idle");

    private final AnimatableInstanceCache animCache = GeckoLibUtil.createInstanceCache(this);
    private final BipedalGaitController gaitController = new BipedalGaitController();
    private final GiantessMacroLocomotion macroLocomotion = new GiantessMacroLocomotion();

    // ==================== 21 个细化紧凑固体子部件 ====================
    public final GiantessPartEntity partHead;
    public final GiantessPartEntity partTorsoLeftLower;
    public final GiantessPartEntity partTorsoRightLower;
    public final GiantessPartEntity partTorsoLeftUpper;
    public final GiantessPartEntity partTorsoRightUpper;
    public final GiantessPartEntity partLeftLegUpperA;
    public final GiantessPartEntity partLeftLegUpperB;
    public final GiantessPartEntity partLeftLegLowerA;
    public final GiantessPartEntity partLeftLegLowerB;
    public final GiantessPartEntity partRightLegUpperA;
    public final GiantessPartEntity partRightLegUpperB;
    public final GiantessPartEntity partRightLegLowerA;
    public final GiantessPartEntity partRightLegLowerB;
    public final GiantessPartEntity partLeftArmUpperA;
    public final GiantessPartEntity partLeftArmUpperB;
    public final GiantessPartEntity partLeftArmLowerA;
    public final GiantessPartEntity partLeftArmLowerB;
    public final GiantessPartEntity partRightArmUpperA;
    public final GiantessPartEntity partRightArmUpperB;
    public final GiantessPartEntity partRightArmLowerA;
    public final GiantessPartEntity partRightArmLowerB;

    private final GiantessPartEntity[] subParts;

    // 服务端状态机与导航目标
    private int grabStateTicks = 0;
    private float lockedGrabBodyYaw = 0.0F;
    @Nullable
    private Vec3 smoothedIkTargetWorld = null;
    private Vec3 rightGrabAnchorWorld = Vec3.ZERO;
    private float appliedScale = -1.0F;
    private float footstepSoundScale = DEFAULT_FOOTSTEP_SOUND_SCALE;
    @Nullable
    private UUID followPlayerUuid = null;
    @Nullable
    private Vec3 commandGotoTarget = null;

    public GiantessDummyEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        // 确保永不自然刷没
        this.setPersistenceRequired();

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
        this.entityData.define(DATA_LEFT_LEG_UPPER_ROT_Z, 0.0F);
        this.entityData.define(DATA_LEFT_LEG_LOWER_ROT_X, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_RIGHT_LEG_UPPER_ROT_Z, 0.0F);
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
        tag.putFloat("FootstepSoundScale", this.footstepSoundScale);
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
     * 返回当前体型与音量倍率下的脚步声有效传播半径（单位：格）。
     * 例：默认倍率 1.0 下，scale=10 约 84 格，scale=50 约 324 格，远景机位清晰可闻。
     */
    public float getFootstepHearingRadiusBlocks() {
        if (this.footstepSoundScale <= 0.001F) {
            return 0.0F;
        }
        return (24.0F + this.getGiantessScale() * 6.0F) * this.footstepSoundScale;
    }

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

        // 将原版 1 帧瞬移式 maxUpStep 限制在 1.0F，彻底杜绝“唰地弹起又落下”；
        // 大高差跨坡完全交由 GiantessMacroLocomotion 做零超调沉重阻尼抬升！
        this.setMaxUpStep(1.0F);

        this.refreshDimensions();
        if (this.subParts != null) {
            for (GiantessPartEntity part : this.subParts) {
                part.applyScale(scale);
            }
        }

        if (!this.level().isClientSide) {
            AttributeInstance followAttr = this.getAttribute(Attributes.FOLLOW_RANGE);
            if (followAttr != null) {
                followAttr.setBaseValue(Math.max(128.0D, scale * 8.0D));
            }
        }
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        float scale = this.getGiantessScale();
        // 主实体碰撞柱保持适度紧凑，避免卡在复杂山地凹凸中；精确外轮廓由 21 个固体子部件承担
        float width = Mth.clamp(scale * 0.24F, 0.8F, 8.0F);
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
    public boolean canBeCollidedWith() {
        return false;
    }

    /**
     * 核心：彻底豁免主实体与自身 21 个硬碰撞子部件之间的自碰撞！
     * 避免主实体被自己的腿/手臂碰撞箱卡死或踩着自己大腿弹飞。
     */
    @Override
    public boolean canCollideWith(Entity other) {
        if (other instanceof GiantessPartEntity part && part.getParent() == this) {
            return false;
        }
        return super.canCollideWith(other);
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
                .add(Attributes.MOVEMENT_SPEED, 0.30D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 256.0D);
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

    public float getLeftLegUpperRotZ() {
        return this.entityData.get(DATA_LEFT_LEG_UPPER_ROT_Z);
    }

    public float getLeftLegLowerRotX() {
        return this.entityData.get(DATA_LEFT_LEG_LOWER_ROT_X);
    }

    public float getRightLegUpperRotX() {
        return this.entityData.get(DATA_RIGHT_LEG_UPPER_ROT_X);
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

    @Nullable
    public Entity getGrabbedEntity() {
        int id = this.entityData.get(DATA_GRABBED_ID);
        return id >= 0 ? this.level().getEntity(id) : null;
    }

    public GiantessMacroLocomotion getMacroLocomotion() {
        return this.macroLocomotion;
    }

    // ==================== 导航、跟随与抓取控制 API ====================

    public boolean toggleFollowPlayer(Player player) {
        this.commandGotoTarget = null;
        if (this.followPlayerUuid != null && this.followPlayerUuid.equals(player.getUUID())) {
            this.followPlayerUuid = null;
            return false;
        }
        this.followPlayerUuid = player.getUUID();
        return true;
    }

    public void setCommandGotoTarget(Vec3 target) {
        this.followPlayerUuid = null;
        this.commandGotoTarget = target;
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
        this.setDeltaMovement(0.0D, this.getDeltaMovement().y, 0.0D);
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
        // 仅在深海淹过腰部时浮水，浅海绝不乱蹦跶
        this.goalSelector.addGoal(0, new GiantessDeepWaterFloatGoal(this));
        this.goalSelector.addGoal(1, new GiantessGotoGoal(this));
        this.goalSelector.addGoal(2, new GiantessFollowPlayerGoal(this));
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 160.0F, 1.0F) {
            @Override
            public boolean canUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canContinueToUse();
            }
        });
        // 全面替换为大体型宏观漫步，彻底告别原版小生物寻路卡死
        this.goalSelector.addGoal(4, new GiantessMacroWanderGoal(this));
        this.goalSelector.addGoal(5, new RandomLookAroundGoal(this) {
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

    private void tickBipedalGaitServer() {
        BipedalGaitController.GaitPose pose = this.gaitController.tick(this);

        this.entityData.set(DATA_PELVIS_OFFSET_PX, pose.pelvisOffsetPx());
        this.entityData.set(DATA_LEFT_LEG_UPPER_ROT_X, pose.leftUpperRotX());
        this.entityData.set(DATA_LEFT_LEG_UPPER_ROT_Z, pose.leftUpperRotZ());
        this.entityData.set(DATA_LEFT_LEG_LOWER_ROT_X, pose.leftLowerRotX());
        this.entityData.set(DATA_RIGHT_LEG_UPPER_ROT_X, pose.rightUpperRotX());
        this.entityData.set(DATA_RIGHT_LEG_UPPER_ROT_Z, pose.rightUpperRotZ());
        this.entityData.set(DATA_RIGHT_LEG_LOWER_ROT_X, pose.rightLowerRotX());
        this.entityData.set(DATA_ARM_SWING, pose.armSwingFactor());

        if (pose.landedFootPos() != null) {
            this.emitHeavyFootstepFeedback(pose.landedFootPos());
        }
    }

    /**
     * 巨脚踩实地面瞬间触发随体型放大传播半径的低沉脚步声（破坏与特效粒子暂留待基础夯实后扩展）：
     * - Minecraft/OpenAL 中 volume > 1.0 会按 volume * 16 格扩大传播与线性衰减半径而不爆音；
     * - 默认倍率 1.0 时，50x 巨人传播半径约 324 格，远景镜头（120~180 格）依然能听见清晰厚重的落脚声；
     * - 可通过 /gtsandbox sound <倍率> 随时调节。
     */
    private void emitHeavyFootstepFeedback(Vec3 footPos) {
        if (!(this.level() instanceof ServerLevel serverLevel) || this.footstepSoundScale <= 0.001F) {
            return;
        }
        float scale = this.getGiantessScale();
        BlockPos below = BlockPos.containing(footPos.x, footPos.y - 0.3D, footPos.z);
        BlockState groundState = serverLevel.getBlockState(below);
        if (groundState.isAir()) {
            groundState = Blocks.STONE.defaultBlockState();
        }

        // OpenAL 线性衰减距离 = max(volume, 1.0) * 16 格，音高有效区间 [0.50, 2.0]
        float hearingRadius = this.getFootstepHearingRadiusBlocks();
        float baseVolume = hearingRadius / 16.0F;
        float lowPitch = Mth.clamp(0.78F - scale * 0.0056F, 0.50F, 0.78F);

        double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(serverLevel, footPos.x, footPos.z, footPos.y);
        if (waterDepth >= 0.5D) {
            // 涉水重踏：厚重低音踩水 + 巨浪溅水声
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    SoundEvents.GENERIC_SPLASH, SoundSource.NEUTRAL, baseVolume, lowPitch);
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, baseVolume * 0.90F, lowPitch);
        } else {
            // 陆地重踏：劫掠兽重步主音 + 脚下材质步声 + 大体型叠加监守者低频重响
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    SoundEvents.RAVAGER_STEP, SoundSource.NEUTRAL, baseVolume, lowPitch);
            serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                    groundState.getSoundType().getStepSound(), SoundSource.NEUTRAL, baseVolume * 0.85F, lowPitch);
            if (scale >= 12.0F) {
                serverLevel.playSound(null, footPos.x, footPos.y, footPos.z,
                        SoundEvents.WARDEN_STEP, SoundSource.NEUTRAL, baseVolume, 0.50F);
            }
        }
    }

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

    private void updateAllSolidParts() {
        double pelvisPx = this.getPelvisOffsetPx();

        movePartPx(this.partHead, 0.0D, 24.0D + pelvisPx, 0.0D);

        movePartPx(this.partTorsoLeftLower, 2.0D, 12.0D + pelvisPx, 0.0D);
        movePartPx(this.partTorsoRightLower, -2.0D, 12.0D + pelvisPx, 0.0D);
        movePartPx(this.partTorsoLeftUpper, 2.0D, 18.0D + pelvisPx, 0.0D);
        movePartPx(this.partTorsoRightUpper, -2.0D, 18.0D + pelvisPx, 0.0D);

        GiantessKinematics.LimbChainPx leftLeg = GiantessKinematics.solveLimbChain(
                new Vec3(2.0D, 12.0D + pelvisPx, 0.0D), 6.0D, 6.0D,
                this.getLeftLegUpperRotX(), 0.0F, this.getLeftLegUpperRotZ(), this.getLeftLegLowerRotX());
        updateSegmentedLimb(leftLeg,
                this.partLeftLegUpperA, this.partLeftLegUpperB,
                this.partLeftLegLowerA, this.partLeftLegLowerB);

        GiantessKinematics.LimbChainPx rightLeg = GiantessKinematics.solveLimbChain(
                new Vec3(-2.0D, 12.0D + pelvisPx, 0.0D), 6.0D, 6.0D,
                this.getRightLegUpperRotX(), 0.0F, this.getRightLegUpperRotZ(), this.getRightLegLowerRotX());
        updateSegmentedLimb(rightLeg,
                this.partRightLegUpperA, this.partRightLegUpperB,
                this.partRightLegLowerA, this.partRightLegLowerB);

        float armSwing = this.getArmSwingFactor();
        float leftArmUpperRotX = -22.0F * armSwing;
        float leftArmLowerRotX = 8.0F + 14.0F * Math.max(0.0F, -armSwing);
        GiantessKinematics.LimbChainPx leftArm = GiantessKinematics.solveLimbChain(
                new Vec3(5.5D, 23.0D + pelvisPx, 0.0D), 5.0D, 6.0D,
                leftArmUpperRotX, 0.0F, leftArmLowerRotX);
        updateSegmentedLimb(leftArm,
                this.partLeftArmUpperA, this.partLeftArmUpperB,
                this.partLeftArmLowerA, this.partLeftArmLowerB);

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
        double halfWidth = scale * 1.6D;
        double height = scale * 2.6D;
        return new AABB(
                this.getX() - halfWidth,
                this.getY() - scale * 0.5D,
                this.getZ() - halfWidth,
                this.getX() + halfWidth,
                this.getY() + height,
                this.getZ() + halfWidth
        );
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        double viewDist = Math.max(512.0D, this.getGiantessScale() * 28.0D);
        return distanceSqr < viewDist * viewDist;
    }

    @Override
    public int getMaxHeadXRot() {
        return 75;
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
            return this.giantess.isInWater()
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
            return this.giantess.getGrabState() == GRAB_IDLE && this.giantess.commandGotoTarget != null;
        }

        @Override
        public boolean canContinueToUse() {
            return this.canUse();
        }

        @Override
        public void tick() {
            Vec3 target = this.giantess.commandGotoTarget;
            if (target == null) {
                return;
            }
            double stopDist = Math.max(3.0D, this.giantess.getGiantessScale() * 0.25D);
            boolean stillMoving = this.giantess.getMacroLocomotion().stepToward(
                    this.giantess, target, stopDist, 1.0D);
            if (!stillMoving) {
                this.giantess.commandGotoTarget = null;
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
            if (this.giantess.getGrabState() != GRAB_IDLE || this.giantess.commandGotoTarget != null) {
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
            if (this.giantess.getGrabState() != GRAB_IDLE || this.giantess.commandGotoTarget != null) {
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
        public void tick() {
            Player target = this.giantess.getFollowPlayer();
            if (target == null) {
                return;
            }
            this.giantess.getLookControl().setLookAt(target, 30.0F, 70.0F);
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
            if (this.giantess.getGrabState() != GRAB_IDLE
                    || this.giantess.followPlayerUuid != null
                    || this.giantess.commandGotoTarget != null) {
                return false;
            }
            if (this.cooldownTicks > 0) {
                this.cooldownTicks--;
                return false;
            }
            float scale = this.giantess.getGiantessScale();
            double angle = this.giantess.getRandom().nextDouble() * Mth.TWO_PI;
            double dist = scale * (1.8D + this.giantess.getRandom().nextDouble() * 2.4D);
            double tx = this.giantess.getX() + Math.cos(angle) * dist;
            double tz = this.giantess.getZ() + Math.sin(angle) * dist;
            double ty = GiantessMacroLocomotion.sampleSolidGroundY(
                    this.giantess.level(), tx, tz, this.giantess.getY(), scale);
            this.wanderTarget = new Vec3(tx, ty, tz);
            this.moveTicks = 0;
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            return this.giantess.getGrabState() == GRAB_IDLE
                    && this.giantess.followPlayerUuid == null
                    && this.giantess.commandGotoTarget == null
                    && this.wanderTarget != null
                    && this.moveTicks < 240;
        }

        @Override
        public void tick() {
            if (this.wanderTarget == null) {
                return;
            }
            this.moveTicks++;
            double stopDist = Math.max(3.5D, this.giantess.getGiantessScale() * 0.35D);
            boolean moving = this.giantess.getMacroLocomotion().stepToward(
                    this.giantess, this.wanderTarget, stopDist, 0.72D);
            if (!moving) {
                this.wanderTarget = null;
                this.cooldownTicks = 80 + this.giantess.getRandom().nextInt(100);
            }
        }

        @Override
        public void stop() {
            this.wanderTarget = null;
            this.cooldownTicks = 60 + this.giantess.getRandom().nextInt(80);
        }
    }
}
