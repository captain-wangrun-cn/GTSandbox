package work.wstudio.gtsandbox.entity;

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
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.core.object.PlayState;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * Phase 1 素体白模巨大娘实体：
 * - 默认按 10 倍原版比例缩放（总高约 20 格）
 * - 修复超大实体视锥剔除与远距渲染问题
 * - 接入 GeckoLib 4 基础待机/走路动画与头部注视
 */
public class GiantessDummyEntity extends PathfinderMob implements GeoEntity {

    public static final float DEFAULT_SCALE = 10.0F;

    private static final RawAnimation IDLE_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.idle");
    private static final RawAnimation WALK_ANIM =
            RawAnimation.begin().thenLoop("animation.giantess_dummy.walk");

    private final AnimatableInstanceCache animCache = GeckoLibUtil.createInstanceCache(this);

    public GiantessDummyEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        this.setMaxUpStep(2.0F);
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
        // 原版眼睛在 1.62 / 2.0 = 0.81 倍身高处，按比例抬高视线，让低头注视角度自然
        return dimensions.height * 0.85F;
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
        // 允许 256 格内始终渲染
        return distanceSqr < 256.0D * 256.0D;
    }

    @Override
    public int getMaxHeadXRot() {
        // 允许较大幅度低头看脚边的玩家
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
