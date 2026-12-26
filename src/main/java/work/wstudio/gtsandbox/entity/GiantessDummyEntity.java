package work.wstudio.gtsandbox.entity;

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
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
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

/**
 * 巨大娘素体白模实体（Phase 1 + Phase 2 + Phase 3）：
 * - 默认按 10 倍原版比例缩放（总高约 20 格）
 * - 修复超大实体视锥剔除与远距渲染问题
 * - 全身 10 个不可穿透固体子部件（PartEntity），支持站立跟随（Delta Sync）与防卡墙推离
 * - 右臂 2-Bone IK 避障与抓取状态机（伸手 -> 举到眼前 -> 温柔放下 / 投掷 / Shift 挣脱）
 */
public class GiantessDummyEntity extends PathfinderMob implements GeoEntity {

    public static final float DEFAULT_SCALE = 10.0F;

    public static final int GRAB_IDLE = 0;
    public static final int GRAB_REACHING = 1;
    public static final int GRAB_HOLDING = 2;
    public static final int GRAB_PLACING = 3;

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

    private static final RawAnimation IDLE_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.idle");
    private static final RawAnimation WALK_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.walk");

    private final AnimatableInstanceCache animCache = GeckoLibUtil.createInstanceCache(this);

    // 10 个不可穿透固体子部件碰撞箱
    public final GiantessPartEntity partHead;
    public final GiantessPartEntity partTorso;
    public final GiantessPartEntity partLeftArmUpper;
    public final GiantessPartEntity partLeftArmLower;
    public final GiantessPartEntity partRightArmUpper;
    public final GiantessPartEntity partRightArmLower;
    public final GiantessPartEntity partLeftLegUpper;
    public final GiantessPartEntity partLeftLegLower;
    public final GiantessPartEntity partRightLegUpper;
    public final GiantessPartEntity partRightLegLower;
    private final GiantessPartEntity[] subParts;

    // 步态相位
    private float gaitPhase = 0.0F;
    private float gaitWeight = 0.0F;

    // 服务端抓取状态机计时、锁定身体朝向与平滑目标点
    private int grabStateTicks = 0;
    private float lockedGrabBodyYaw = 0.0F;
    @Nullable
    private Vec3 smoothedIkTargetWorld = null;
    private Vec3 rightGrabAnchorWorld = Vec3.ZERO;

    public GiantessDummyEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        this.setMaxUpStep(2.0F);

        float unit = DEFAULT_SCALE / 16.0F; // 0.625 blocks/px
        this.partHead = new GiantessPartEntity(this, "head", 8.0F * unit, 8.0F * unit);
        this.partTorso = new GiantessPartEntity(this, "torso", 6.0F * unit, 12.0F * unit);
        this.partLeftArmUpper = new GiantessPartEntity(this, "left_arm_upper", 3.5F * unit, 6.0F * unit);
        this.partLeftArmLower = new GiantessPartEntity(this, "left_arm_lower", 3.5F * unit, 6.0F * unit);
        this.partRightArmUpper = new GiantessPartEntity(this, "right_arm_upper", 3.5F * unit, 6.0F * unit);
        this.partRightArmLower = new GiantessPartEntity(this, "right_arm_lower", 3.5F * unit, 6.0F * unit);
        this.partLeftLegUpper = new GiantessPartEntity(this, "left_leg_upper", 4.0F * unit, 6.0F * unit);
        this.partLeftLegLower = new GiantessPartEntity(this, "left_leg_lower", 4.0F * unit, 6.0F * unit);
        this.partRightLegUpper = new GiantessPartEntity(this, "right_leg_upper", 4.0F * unit, 6.0F * unit);
        this.partRightLegLower = new GiantessPartEntity(this, "right_leg_lower", 4.0F * unit, 6.0F * unit);

        this.subParts = new GiantessPartEntity[]{
                this.partHead,
                this.partTorso,
                this.partLeftArmUpper,
                this.partLeftArmLower,
                this.partRightArmUpper,
                this.partRightArmLower,
                this.partLeftLegUpper,
                this.partLeftLegLower,
                this.partRightLegUpper,
                this.partRightLegLower
        };

        this.setId(ENTITY_COUNTER.getAndAdd(this.subParts.length + 1) + 1);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_GRAB_STATE, GRAB_IDLE);
        this.entityData.define(DATA_GRABBED_ID, -1);
        this.entityData.define(DATA_IK_WEIGHT, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_X, 0.0F);
        this.entityData.define(DATA_IK_UPPER_ROT_Y, 0.0F);
        this.entityData.define(DATA_IK_LOWER_ROT_X, 0.0F);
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
                .add(Attributes.FOLLOW_RANGE, 64.0D);
    }

    public float getGiantessScale() {
        return DEFAULT_SCALE;
    }

    // ==================== 抓取状态同步访问器 ====================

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

    @Nullable
    public Entity getGrabbedEntity() {
        int id = this.entityData.get(DATA_GRABBED_ID);
        return id >= 0 ? this.level().getEntity(id) : null;
    }

    // ==================== 抓取控制 API（供右键与指令调用） ====================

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
            Vec3 look = Vec3.directionFromRotation(0.0F, this.yBodyRot).normalize();
            grabbed.setDeltaMovement(look.x * 1.4D, 1.05D, look.z * 1.4D);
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
        this.goalSelector.addGoal(1, new LookAtPlayerGoal(this, Player.class, 64.0F, 1.0F) {
            @Override
            public boolean canUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(2, new WaterAvoidingRandomStrollGoal(this, 0.8D) {
            @Override
            public boolean canUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canUse();
            }

            @Override
            public boolean canContinueToUse() {
                return GiantessDummyEntity.this.getGrabState() == GRAB_IDLE && super.canContinueToUse();
            }
        });
        this.goalSelector.addGoal(3, new RandomLookAroundGoal(this) {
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
            this.tickGrabSystemServer();
        }
        this.updateSolidParts();
        this.syncGrabbedEntityPosition();
    }

    /**
     * 服务端抓取状态机与 2-Bone IK + 避障更新。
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

        if (state == GRAB_REACHING && grabbed != null) {
            // 仅在伸手阶段转向目标玩家
            double dx = grabbed.getX() - this.getX();
            double dz = grabbed.getZ() - this.getZ();
            float targetYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            this.yBodyRot = Mth.rotLerp(0.15F, this.yBodyRot, targetYaw);
            this.setYRot(this.yBodyRot);
            this.yHeadRot = Mth.rotLerp(0.25F, this.yHeadRot, targetYaw);
            this.lockedGrabBodyYaw = this.yBodyRot;
        } else {
            // HOLDING / PLACING 阶段强制锁定身体朝向，彻底杜绝“追着手里的人原地打转”
            this.yBodyRot = this.lockedGrabBodyYaw;
            this.yBodyRotO = this.lockedGrabBodyYaw;
            this.setYRot(this.lockedGrabBodyYaw);
            // 头部轻微低头看向掌心位置，不拉动身体旋转
            this.yHeadRot = this.lockedGrabBodyYaw;
            this.setXRot(state == GRAB_HOLDING ? 22.0F : 45.0F);
        }

        Vec3 shoulderWorld = GiantessKinematics.modelPxToWorld(this, -5.5D, 23.0D, 0.0D);
        Vec3 desiredWorld;

        if (state == GRAB_REACHING && grabbed != null) {
            Vec3 rawTarget = grabbed.position().add(0.0D, grabbed.getBbHeight() * 0.5D, 0.0D);
            desiredWorld = GiantessKinematics.computeObstacleAwareTarget(this.level(), this, shoulderWorld, rawTarget);
        } else if (state == GRAB_HOLDING) {
            // 举到眼前胸前正中偏右观察位（局部坐标：-Z 为正前方！）
            desiredWorld = GiantessKinematics.modelPxToWorld(this, -1.8D, 22.5D, -7.8D);
        } else {
            // GRAB_PLACING：温柔降到身前正前方地面上方
            desiredWorld = GiantessKinematics.modelPxToWorld(this, -4.5D, 2.2D, -8.5D);
        }

        if (this.smoothedIkTargetWorld == null) {
            this.smoothedIkTargetWorld = desiredWorld;
        } else {
            double lerpAlpha = (state == GRAB_REACHING) ? 0.24D : 0.14D;
            this.smoothedIkTargetWorld = this.smoothedIkTargetWorld.lerp(desiredWorld, lerpAlpha);
        }

        // 将平滑世界目标点转回局部像素坐标，解算右臂 2-Bone IK（误差严格为 0）
        Vec3 targetPx = GiantessKinematics.worldToModelPx(this, this.smoothedIkTargetWorld);
        GiantessKinematics.ArmIKResult ik = GiantessKinematics.solveArm2BoneIK(
                new Vec3(-5.5D, 23.0D, 0.0D), targetPx, 5.0D, 6.0D);

        this.entityData.set(DATA_IK_WEIGHT, Mth.lerp(0.28F, this.getRightArmIkWeight(), 1.0F));
        this.entityData.set(DATA_IK_UPPER_ROT_X, ik.upperRotXDeg());
        this.entityData.set(DATA_IK_UPPER_ROT_Y, ik.upperRotYDeg());
        this.entityData.set(DATA_IK_LOWER_ROT_X, ik.lowerRotXDeg());

        // 状态流转判定
        if (state == GRAB_REACHING && grabbed != null) {
            double handDist = this.rightGrabAnchorWorld.distanceTo(grabbed.position().add(0.0D, 0.9D, 0.0D));
            if (handDist < 2.6D || this.grabStateTicks >= 28) {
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

    /**
     * 在 HOLDING / PLACING 阶段将被抓实体稳稳绑定到右手掌心正上方。
     */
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
     * 每 tick 在服务端与客户端同步更新 10 个固体子部件的世界坐标与右手掌心锚点。
     */
    private void updateSolidParts() {
        double horizSpeed = this.getDeltaMovement().horizontalDistance();
        boolean moving = this.getGrabState() == GRAB_IDLE && (horizSpeed > 0.01D || this.walkAnimation.speed() > 0.05F);

        if (moving) {
            this.gaitPhase += (Mth.TWO_PI / 32.0F);
            this.gaitWeight = Mth.lerp(0.25F, this.gaitWeight, 1.0F);
        } else {
            this.gaitWeight = Mth.lerp(0.2F, this.gaitWeight, 0.0F);
        }

        float sin = Mth.sin(this.gaitPhase) * this.gaitWeight;
        float cos = Mth.cos(this.gaitPhase) * this.gaitWeight;

        double pelvisBobPx = Math.abs(sin) * 0.45D;
        Vec3 torsoWorld = GiantessKinematics.modelPxToWorld(this, 0.0D, 12.0D + pelvisBobPx, 0.0D);
        Vec3 headWorld = GiantessKinematics.modelPxToWorld(this, 0.0D, 24.0D + pelvisBobPx, 0.0D);
        this.partTorso.updatePartPosition(torsoWorld.x, torsoWorld.y, torsoWorld.z);
        this.partHead.updatePartPosition(headWorld.x, headWorld.y, headWorld.z);

        // 下肢（GeckoLib 约定：rotX > 0 向前迈腿，rotX < 0 膝盖向后弯）
        float leftLegUpperRotX = 26.0F * sin;
        float leftLegLowerRotX = -Math.max(0.0F, 24.0F * cos + 14.0F * this.gaitWeight);
        Vec3[] leftLegPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(2.0D, 12.0D + pelvisBobPx, 0.0D), 6.0D, 6.0D,
                leftLegUpperRotX, leftLegLowerRotX);
        Vec3 leftLegUpperWorld = GiantessKinematics.modelPxToWorld(this, leftLegPx[0].x, leftLegPx[0].y, leftLegPx[0].z);
        Vec3 leftLegLowerWorld = GiantessKinematics.modelPxToWorld(this, leftLegPx[1].x, leftLegPx[1].y, leftLegPx[1].z);
        this.partLeftLegUpper.updatePartPosition(leftLegUpperWorld.x, leftLegUpperWorld.y, leftLegUpperWorld.z);
        this.partLeftLegLower.updatePartPosition(leftLegLowerWorld.x, leftLegLowerWorld.y, leftLegLowerWorld.z);

        float rightLegUpperRotX = -26.0F * sin;
        float rightLegLowerRotX = -Math.max(0.0F, -24.0F * cos + 14.0F * this.gaitWeight);
        Vec3[] rightLegPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(-2.0D, 12.0D + pelvisBobPx, 0.0D), 6.0D, 6.0D,
                rightLegUpperRotX, rightLegLowerRotX);
        Vec3 rightLegUpperWorld = GiantessKinematics.modelPxToWorld(this, rightLegPx[0].x, rightLegPx[0].y, rightLegPx[0].z);
        Vec3 rightLegLowerWorld = GiantessKinematics.modelPxToWorld(this, rightLegPx[1].x, rightLegPx[1].y, rightLegPx[1].z);
        this.partRightLegUpper.updatePartPosition(rightLegUpperWorld.x, rightLegUpperWorld.y, rightLegUpperWorld.z);
        this.partRightLegLower.updatePartPosition(rightLegLowerWorld.x, rightLegLowerWorld.y, rightLegLowerWorld.z);

        // 左臂（普通步态：rotX > 0 向前摆臂，手肘前屈 > 0）
        float leftArmUpperRotX = -20.0F * sin;
        float leftArmLowerRotX = 10.0F + 12.0F * Math.max(0.0F, -sin);
        Vec3[] leftArmPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(5.5D, 23.0D + pelvisBobPx, 0.0D), 5.0D, 6.0D,
                leftArmUpperRotX, 0.0F, leftArmLowerRotX);
        Vec3 leftArmUpperWorld = GiantessKinematics.modelPxToWorld(this, leftArmPx[0].x, leftArmPx[0].y, leftArmPx[0].z);
        Vec3 leftArmLowerWorld = GiantessKinematics.modelPxToWorld(this, leftArmPx[1].x, leftArmPx[1].y, leftArmPx[1].z);
        this.partLeftArmUpper.updatePartPosition(leftArmUpperWorld.x, leftArmUpperWorld.y, leftArmUpperWorld.z);
        this.partLeftArmLower.updatePartPosition(leftArmLowerWorld.x, leftArmLowerWorld.y, leftArmLowerWorld.z);

        // 右臂（步态姿态与 2-Bone IK 按权重平滑混合，旋转矩阵与渲染严格恒等）
        float ikWeight = this.getRightArmIkWeight();
        float rightArmUpperRotX = Mth.lerp(ikWeight, 20.0F * sin, this.getRightArmIkUpperRotX());
        float rightArmUpperRotY = Mth.lerp(ikWeight, 0.0F, this.getRightArmIkUpperRotY());
        float rightArmLowerRotX = Mth.lerp(ikWeight, 10.0F + 12.0F * Math.max(0.0F, sin), this.getRightArmIkLowerRotX());

        Vec3[] rightArmPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(-5.5D, 23.0D + pelvisBobPx, 0.0D), 5.0D, 6.0D,
                rightArmUpperRotX, rightArmUpperRotY, rightArmLowerRotX);
        Vec3 rightArmUpperWorld = GiantessKinematics.modelPxToWorld(this, rightArmPx[0].x, rightArmPx[0].y, rightArmPx[0].z);
        Vec3 rightArmLowerWorld = GiantessKinematics.modelPxToWorld(this, rightArmPx[1].x, rightArmPx[1].y, rightArmPx[1].z);
        this.partRightArmUpper.updatePartPosition(rightArmUpperWorld.x, rightArmUpperWorld.y, rightArmUpperWorld.z);
        this.partRightArmLower.updatePartPosition(rightArmLowerWorld.x, rightArmLowerWorld.y, rightArmLowerWorld.z);

        // 实时记录右手掌心锚点世界坐标（直接对应红色手掌末端中心）
        this.rightGrabAnchorWorld = GiantessKinematics.modelPxToWorld(this, rightArmPx[2].x, rightArmPx[2].y, rightArmPx[2].z);
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        float scale = this.getGiantessScale();
        double halfWidth = scale * 1.4D;
        double height = scale * 2.5D;
        return new AABB(
                this.getX() - halfWidth,
                this.getY() - 1.0D,
                this.getZ() - halfWidth,
                this.getX() + halfWidth,
                this.getY() + height,
                this.getZ() + halfWidth
        );
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        return distanceSqr < 256.0D * 256.0D;
    }

    @Override
    public int getMaxHeadXRot() {
        return 75;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "movement", 5, this::movementPredicate));
    }

    private PlayState movementPredicate(AnimationState<GiantessDummyEntity> state) {
        if (this.getGrabState() == GRAB_IDLE && state.isMoving()) {
            return state.setAndContinue(WALK_ANIM);
        }
        return state.setAndContinue(IDLE_ANIM);
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animCache;
    }
}
