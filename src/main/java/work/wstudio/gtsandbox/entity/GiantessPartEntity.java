package work.wstudio.gtsandbox.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.PartEntity;

import java.util.List;

/**
 * 巨大娘的不可穿透固体子部件碰撞箱（支持运行时动态按体型 scale 调整尺寸）。
 * 玩家无法直接穿过，可以沿细化后的多段肢体斜坡站立/攀爬，
 * 部件移动时会自动带动站立顶部的实体同步平移，并温和推离侧面重叠实体防止卡模。
 */
public class GiantessPartEntity extends PartEntity<GiantessDummyEntity> {

    public final String partName;
    private final float baseWidthPx;
    private final float baseHeightPx;
    private EntityDimensions size;

    /**
     * @param baseWidthPx  在 1x 原版模型中的像素宽度（例如小腿 4.0px）
     * @param baseHeightPx 在 1x 原版模型中的像素高度（例如半段小腿 3.2px）
     */
    public GiantessPartEntity(GiantessDummyEntity parent, String partName, float baseWidthPx, float baseHeightPx) {
        super(parent);
        this.partName = partName;
        this.baseWidthPx = baseWidthPx;
        this.baseHeightPx = baseHeightPx;
        this.applyScale(GiantessDummyEntity.DEFAULT_SCALE);
    }

    /**
     * 随巨大娘体型变化实时缩放子部件碰撞箱尺寸（支持 2x ~ 60x 任意巨型体型）。
     */
    public void applyScale(float scale) {
        float unit = scale / 16.0F;
        this.size = EntityDimensions.scalable(this.baseWidthPx * unit, this.baseHeightPx * unit);
        this.refreshDimensions();
    }

    public float getBaseHeightPx() {
        return this.baseHeightPx;
    }

    @Override
    public boolean canBeCollidedWith() {
        return this.getParent().isAlive() && !this.getParent().isRemoved();
    }

    @Override
    public boolean canCollideWith(Entity other) {
        return false;
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return !this.isInvulnerableTo(source) && this.getParent().hurtFromPart(this, source, amount);
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        return this.getParent().interact(player, hand);
    }

    @Override
    public boolean is(Entity entity) {
        return this == entity || this.getParent() == entity;
    }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        return this.size;
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    protected void defineSynchedData() {
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        throw new UnsupportedOperationException("PartEntity does not use add entity packets");
    }

    /**
     * 将子部件移动到新的世界坐标（以部件底面中心为锚点），
     * 并执行站立跟随位移（Delta Sync）与防卡墙侧面推离。
     */
    public void updatePartPosition(double targetX, double targetY, double targetZ) {
        double oldX = this.getX();
        double oldY = this.getY();
        double oldZ = this.getZ();

        double dx = targetX - oldX;
        double dy = targetY - oldY;
        double dz = targetZ - oldZ;

        AABB oldBox = this.getBoundingBox();

        this.xo = oldX;
        this.yo = oldY;
        this.zo = oldZ;
        this.xOld = oldX;
        this.yOld = oldY;
        this.zOld = oldZ;
        this.setPos(targetX, targetY, targetZ);

        // 首次初始化或瞬间大跨度瞬移/缩放时不执行推动（按当前 scale 放宽超大体型单帧移动上限）
        GiantessDummyEntity parent = this.getParent();
        double maxStepSqr = Math.max(16.0D, Math.pow(parent.getGiantessScale() * 0.6D, 2.0D));
        double distSqr = dx * dx + dy * dy + dz * dz;
        if (distSqr < 1.0E-7D || distSqr > maxStepSqr) {
            return;
        }

        AABB newBox = this.getBoundingBox();
        Entity grabbed = parent.getGrabbedEntity();

        // 1. 站立跟随（Delta Sync）：扫描站在旧顶面上的实体，随部件一起平移
        AABB topDetectBox = new AABB(
                oldBox.minX - 0.12D,
                oldBox.maxY - 0.18D,
                oldBox.minZ - 0.12D,
                oldBox.maxX + 0.12D,
                oldBox.maxY + 0.40D,
                oldBox.maxZ + 0.12D
        );

        List<Entity> riders = this.level().getEntities(this, topDetectBox,
                e -> e != parent && e != grabbed && !(e instanceof GiantessPartEntity) && !e.noPhysics);

        for (Entity entity : riders) {
            if (entity.getY() >= oldBox.maxY - 0.35D) {
                entity.move(MoverType.SHULKER, new Vec3(dx, dy, dz));
                entity.fallDistance = 0.0F;
                entity.setOnGround(true);
            }
        }

        // 2. 防卡墙/防穿模推离
        List<Entity> overlapping = this.level().getEntities(this, newBox,
                e -> e != parent && e != grabbed && !(e instanceof GiantessPartEntity) && !e.noPhysics);

        for (Entity entity : overlapping) {
            if (riders.contains(entity)) {
                continue;
            }
            AABB eBox = entity.getBoundingBox();
            if (eBox.minY >= newBox.maxY - 0.70D) {
                double liftY = (newBox.maxY - eBox.minY) + 0.02D;
                entity.move(MoverType.SHULKER, new Vec3(dx, Math.max(dy, liftY), dz));
                entity.fallDistance = 0.0F;
                entity.setOnGround(true);
            } else {
                double pushLeft = newBox.minX - eBox.maxX;
                double pushRight = newBox.maxX - eBox.minX;
                double pushBack = newBox.minZ - eBox.maxZ;
                double pushFront = newBox.maxZ - eBox.minZ;

                double minPushX = Math.abs(pushLeft) < Math.abs(pushRight) ? pushLeft : pushRight;
                double minPushZ = Math.abs(pushBack) < Math.abs(pushFront) ? pushBack : pushFront;

                if (Math.abs(minPushX) < Math.abs(minPushZ)) {
                    entity.move(MoverType.SHULKER, new Vec3(minPushX + Math.signum(minPushX) * 0.04D, 0.0D, 0.0D));
                } else {
                    entity.move(MoverType.SHULKER, new Vec3(0.0D, 0.0D, minPushZ + Math.signum(minPushZ) * 0.04D));
                }
            }
        }
    }
}
