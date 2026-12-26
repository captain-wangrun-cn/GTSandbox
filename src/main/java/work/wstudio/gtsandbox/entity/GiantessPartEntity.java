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
 * 巨大娘的不可穿透固体子部件碰撞箱（参考船/潜影贝硬碰撞机制）。
 * 玩家无法直接穿过，可以稳稳站在脚背、小腿、手臂或头顶上；
 * 部件移动时会自动带动站立在顶部的实体同步平移，并温和推开侧面阻挡的实体防止卡模。
 */
public class GiantessPartEntity extends PartEntity<GiantessDummyEntity> {

    public final String partName;
    private final EntityDimensions size;

    public GiantessPartEntity(GiantessDummyEntity parent, String partName, float width, float height) {
        super(parent);
        this.partName = partName;
        this.size = EntityDimensions.scalable(width, height);
        this.refreshDimensions();
    }

    /**
     * 核心：返回 true 让原版物理引擎将该子部件视为不可穿透的固体（类似船/潜影贝）。
     */
    @Override
    public boolean canBeCollidedWith() {
        return this.getParent().isAlive() && !this.getParent().isRemoved();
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

        // 首次初始化（位移过大，如刚召唤）不执行推动，避免瞬间把周围实体弹飞
        double distSqr = dx * dx + dy * dy + dz * dz;
        if (distSqr < 1.0E-7D || distSqr > 16.0D) {
            return;
        }

        AABB newBox = this.getBoundingBox();
        GiantessDummyEntity parent = this.getParent();
        Entity grabbed = parent.getGrabbedEntity();

        // 1. 站立跟随（Delta Sync）：扫描站在旧顶面上的实体，随部件一起平移
        AABB topDetectBox = new AABB(
                oldBox.minX - 0.1D,
                oldBox.maxY - 0.15D,
                oldBox.minZ - 0.1D,
                oldBox.maxX + 0.1D,
                oldBox.maxY + 0.35D,
                oldBox.maxZ + 0.1D
        );

        List<Entity> riders = this.level().getEntities(this, topDetectBox,
                e -> e != parent && e != grabbed && !(e instanceof GiantessPartEntity) && !e.noPhysics);

        for (Entity entity : riders) {
            if (entity.getY() >= oldBox.maxY - 0.30D) {
                entity.move(MoverType.SHULKER, new Vec3(dx, dy, dz));
                entity.fallDistance = 0.0F;
                entity.setOnGround(true);
            }
        }

        // 2. 防卡墙/防穿模推离：扫描被新位置吞入的实体，沿移动方向或最短轴温和推出
        List<Entity> overlapping = this.level().getEntities(this, newBox,
                e -> e != parent && e != grabbed && !(e instanceof GiantessPartEntity) && !e.noPhysics);

        for (Entity entity : overlapping) {
            if (riders.contains(entity)) {
                continue;
            }
            AABB eBox = entity.getBoundingBox();
            // 如果实体脚底接近部件顶面，直接抬上顶面（方便被脚背/手掌托起）
            if (eBox.minY >= newBox.maxY - 0.65D) {
                double liftY = (newBox.maxY - eBox.minY) + 0.02D;
                entity.move(MoverType.SHULKER, new Vec3(dx, Math.max(dy, liftY), dz));
                entity.fallDistance = 0.0F;
                entity.setOnGround(true);
            } else {
                // 侧面碰撞：沿水平最短逃逸轴推离，防止卡进躯体内部
                double pushLeft = newBox.minX - eBox.maxX;
                double pushRight = newBox.maxX - eBox.minX;
                double pushBack = newBox.minZ - eBox.maxZ;
                double pushFront = newBox.maxZ - eBox.minZ;

                double minPushX = Math.abs(pushLeft) < Math.abs(pushRight) ? pushLeft : pushRight;
                double minPushZ = Math.abs(pushBack) < Math.abs(pushFront) ? pushBack : pushFront;

                if (Math.abs(minPushX) < Math.abs(minPushZ)) {
                    entity.move(MoverType.SHULKER, new Vec3(minPushX + Math.signum(minPushX) * 0.03D, 0.0D, 0.0D));
                } else {
                    entity.move(MoverType.SHULKER, new Vec3(0.0D, 0.0D, minPushZ + Math.signum(minPushZ) * 0.03D));
                }
            }
        }
    }
}
