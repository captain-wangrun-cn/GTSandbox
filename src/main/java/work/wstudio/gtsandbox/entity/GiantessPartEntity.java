package work.wstudio.gtsandbox.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.entity.PartEntity;

/**
 * 巨大娘子部件交互与受击代理（右键抓取/控制终端锁定目标/攻击命中）：
 * 实际固体物理碰撞与防抖自由行走携带已全面升级为 {@code GiantessObbRig} 的 12 块真·3D 旋转 OBB 刚体，
 * 因此本代理关闭原版粗糙轴对齐 AABB 碰撞，避免锯齿台阶与重复叠推。
 */
public class GiantessPartEntity extends PartEntity<GiantessDummyEntity> {

    public final String partName;
    private final float baseWidthPx;
    private final float baseHeightPx;
    private EntityDimensions size;

    public GiantessPartEntity(GiantessDummyEntity parent, String partName, float baseWidthPx, float baseHeightPx) {
        super(parent);
        this.partName = partName;
        this.baseWidthPx = baseWidthPx;
        this.baseHeightPx = baseHeightPx;
        this.applyScale(GiantessDummyEntity.DEFAULT_SCALE);
    }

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
        // 实体硬碰撞已全面由真·3D 旋转 OBB 引擎接管，彻底消除轴对齐方盒锯齿与重复叠推！
        return false;
    }

    @Override
    public boolean canCollideWith(Entity other) {
        return false;
    }

    @Override
    public boolean isPickable() {
        return this.getParent().isAlive() && !this.getParent().isRemoved();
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

    public void updatePartPosition(double targetX, double targetY, double targetZ) {
        this.xo = this.getX();
        this.yo = this.getY();
        this.zo = this.getZ();
        this.xOld = this.xo;
        this.yOld = this.yo;
        this.zOld = this.zo;
        this.setPos(targetX, targetY, targetZ);
    }
}
