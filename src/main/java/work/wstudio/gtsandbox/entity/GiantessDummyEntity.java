package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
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
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.PartEntity;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.core.object.PlayState;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * 巨大娘素体白模实体（Phase 1 + Phase 2）：
 * - 默认按 10 倍原版比例缩放（总高约 20 格）
 * - 修复超大实体视锥剔除与远距渲染问题
 * - 全身 10 个不可穿透固体子部件（PartEntity），支持站立跟随（Delta Sync）与防卡墙推离
 * - 接入 GeckoLib 4 基础待机/走路动画与头部注视
 */
public class GiantessDummyEntity extends PathfinderMob implements GeoEntity {

    public static final float DEFAULT_SCALE = 10.0F;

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

    // 用于双端同步运动学估算的步态相位（弧度）与平滑权重
    private float gaitPhase = 0.0F;
    private float gaitWeight = 0.0F;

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

        // 避免主实体与自身子部件发生冲突，同时给 Forge 分配连续的 PartEntity ID
        this.setId(ENTITY_COUNTER.getAndAdd(this.subParts.length + 1) + 1);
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

    /**
     * 主实体关闭软挤推，完全由 10 个精确的固体子部件负责硬碰撞和推离，
     * 这样玩家可以自由走到两腿之间、脚边或手掌下方，不会撞空气墙。
     */
    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
        // 由子部件硬碰撞处理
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

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new LookAtPlayerGoal(this, Player.class, 64.0F, 1.0F));
        this.goalSelector.addGoal(2, new WaterAvoidingRandomStrollGoal(this, 0.8D));
        this.goalSelector.addGoal(3, new RandomLookAroundGoal(this));
    }

    @Override
    protected float getStandingEyeHeight(Pose pose, EntityDimensions dimensions) {
        return dimensions.height * 0.85F;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        this.updateSolidParts();
    }

    /**
     * 每 tick 在服务端与客户端同步更新 10 个固体子部件的世界坐标。
     */
    private void updateSolidParts() {
        double horizSpeed = this.getDeltaMovement().horizontalDistance();
        boolean moving = horizSpeed > 0.01D || this.walkAnimation.speed() > 0.05F;

        if (moving) {
            // 与 walk 动画 1.6s 周期保持相近频率（20 tick/s -> 32 tick 一周期）
            this.gaitPhase += (Mth.TWO_PI / 32.0F);
            this.gaitWeight = Mth.lerp(0.25F, this.gaitWeight, 1.0F);
        } else {
            this.gaitWeight = Mth.lerp(0.2F, this.gaitWeight, 0.0F);
        }

        float sin = Mth.sin(this.gaitPhase) * this.gaitWeight;
        float cos = Mth.cos(this.gaitPhase) * this.gaitWeight;

        // 躯干与头部（随走路轻微上下起伏）
        double pelvisBobPx = Math.abs(sin) * 0.45D;
        Vec3 torsoWorld = GiantessKinematics.modelPxToWorld(this, 0.0D, 12.0D + pelvisBobPx, 0.0D);
        Vec3 headWorld = GiantessKinematics.modelPxToWorld(this, 0.0D, 24.0D + pelvisBobPx, 0.0D);
        this.partTorso.updatePartPosition(torsoWorld.x, torsoWorld.y, torsoWorld.z);
        this.partHead.updatePartPosition(headWorld.x, headWorld.y, headWorld.z);

        // 左腿与右腿（正反相位摆动 + 膝盖屈伸）
        float leftLegUpperPitch = -26.0F * sin;
        float leftLegLowerPitch = Math.max(0.0F, 24.0F * cos + 14.0F * this.gaitWeight);
        Vec3[] leftLegPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(2.0D, 12.0D + pelvisBobPx, 0.0D), 6.0D, 6.0D,
                leftLegUpperPitch, leftLegLowerPitch);
        Vec3 leftLegUpperWorld = GiantessKinematics.modelPxToWorld(this, leftLegPx[0].x, leftLegPx[0].y, leftLegPx[0].z);
        Vec3 leftLegLowerWorld = GiantessKinematics.modelPxToWorld(this, leftLegPx[1].x, leftLegPx[1].y, leftLegPx[1].z);
        this.partLeftLegUpper.updatePartPosition(leftLegUpperWorld.x, leftLegUpperWorld.y, leftLegUpperWorld.z);
        this.partLeftLegLower.updatePartPosition(leftLegLowerWorld.x, leftLegLowerWorld.y, leftLegLowerWorld.z);

        float rightLegUpperPitch = 26.0F * sin;
        float rightLegLowerPitch = Math.max(0.0F, -24.0F * cos + 14.0F * this.gaitWeight);
        Vec3[] rightLegPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(-2.0D, 12.0D + pelvisBobPx, 0.0D), 6.0D, 6.0D,
                rightLegUpperPitch, rightLegLowerPitch);
        Vec3 rightLegUpperWorld = GiantessKinematics.modelPxToWorld(this, rightLegPx[0].x, rightLegPx[0].y, rightLegPx[0].z);
        Vec3 rightLegLowerWorld = GiantessKinematics.modelPxToWorld(this, rightLegPx[1].x, rightLegPx[1].y, rightLegPx[1].z);
        this.partRightLegUpper.updatePartPosition(rightLegUpperWorld.x, rightLegUpperWorld.y, rightLegUpperWorld.z);
        this.partRightLegLower.updatePartPosition(rightLegLowerWorld.x, rightLegLowerWorld.y, rightLegLowerWorld.z);

        // 左臂与右臂（与腿反相摆动，小臂微屈）
        float leftArmUpperPitch = 20.0F * sin;
        float leftArmLowerPitch = -10.0F - 12.0F * Math.max(0.0F, -sin);
        Vec3[] leftArmPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(5.5D, 23.0D + pelvisBobPx, 0.0D), 5.0D, 6.0D,
                leftArmUpperPitch, leftArmLowerPitch);
        Vec3 leftArmUpperWorld = GiantessKinematics.modelPxToWorld(this, leftArmPx[0].x, leftArmPx[0].y, leftArmPx[0].z);
        Vec3 leftArmLowerWorld = GiantessKinematics.modelPxToWorld(this, leftArmPx[1].x, leftArmPx[1].y, leftArmPx[1].z);
        this.partLeftArmUpper.updatePartPosition(leftArmUpperWorld.x, leftArmUpperWorld.y, leftArmUpperWorld.z);
        this.partLeftArmLower.updatePartPosition(leftArmLowerWorld.x, leftArmLowerWorld.y, leftArmLowerWorld.z);

        float rightArmUpperPitch = -20.0F * sin;
        float rightArmLowerPitch = -10.0F - 12.0F * Math.max(0.0F, sin);
        Vec3[] rightArmPx = GiantessKinematics.solveTwoSegmentLimb(
                new Vec3(-5.5D, 23.0D + pelvisBobPx, 0.0D), 5.0D, 6.0D,
                rightArmUpperPitch, rightArmLowerPitch);
        Vec3 rightArmUpperWorld = GiantessKinematics.modelPxToWorld(this, rightArmPx[0].x, rightArmPx[0].y, rightArmPx[0].z);
        Vec3 rightArmLowerWorld = GiantessKinematics.modelPxToWorld(this, rightArmPx[1].x, rightArmPx[1].y, rightArmPx[1].z);
        this.partRightArmUpper.updatePartPosition(rightArmUpperWorld.x, rightArmUpperWorld.y, rightArmUpperWorld.z);
        this.partRightArmLower.updatePartPosition(rightArmLowerWorld.x, rightArmLowerWorld.y, rightArmLowerWorld.z);
    }

    /**
     * 核心：覆盖视锥剔除包围盒，覆盖全身及手臂伸展余量，
     * 防止玩家抬头看脸或移开脚底视角时整个实体凭空消失。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        float scale = this.getGiantessScale();
        double halfWidth = scale * 1.2D;
        double height = scale * 2.4D;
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
        if (state.isMoving()) {
            return state.setAndContinue(WALK_ANIM);
        }
        return state.setAndContinue(IDLE_ANIM);
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animCache;
    }
}
