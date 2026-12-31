package work.wstudio.gtsandbox.model;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;

/**
 * 仿虚幻引擎 Physics Asset 风格的「逐骨局部简易 OBB」描述（纯数据，零客户端依赖，可安全随网络包与 NBT 同步）：
 * <p>
 * 每块 OBB 在外置模型加载阶段由原模型 {@code GeoCube} 自动聚类烘焙生成，存储于所属驱动骨骼的局部坐标系中
 * （统一归一化至 32px 标准空间，+X = 左，+Y = 上，-Z = 前）；运行时只需随骨骼刚体矩阵做一次刚性变换，
 * 即可与任意外置模型的躯干、裙摆、宽袖、靴子/鞋尖、头饰轮廓严丝合缝同步运动。
 */
public record BakedBoneObb(
        byte boneId,
        byte regionId,
        float cx,
        float cy,
        float cz,
        float hx,
        float hy,
        float hz,
        float qx,
        float qy,
        float qz,
        float qw
) {
    public static final byte BONE_PELVIS = 0;
    public static final byte BONE_TORSO = 1;
    public static final byte BONE_HEAD = 2;
    public static final byte BONE_LEFT_ARM_UPPER = 3;
    public static final byte BONE_LEFT_ARM_LOWER = 4;
    public static final byte BONE_RIGHT_ARM_UPPER = 5;
    public static final byte BONE_RIGHT_ARM_LOWER = 6;
    public static final byte BONE_LEFT_LEG_UPPER = 7;
    public static final byte BONE_LEFT_LEG_LOWER = 8;
    public static final byte BONE_RIGHT_LEG_UPPER = 9;
    public static final byte BONE_RIGHT_LEG_LOWER = 10;
    public static final byte BONE_LEFT_FOOT = 11;
    public static final byte BONE_RIGHT_FOOT = 12;
    public static final int BONE_COUNT = 13;

    /** 单模型最大同步烘焙 OBB 数量上限（支持高精曲面胸/臀、裙摆、宽袖与马丁靴精细贴合，同时保持网络与 NBT 轻量） */
    public static final int MAX_BAKED_OBBS = 128;

    public BakedBoneObb clamped() {
        byte safeBone = (byte) Mth.clamp(this.boneId, 0, BONE_COUNT - 1);
        byte safeRegion = (byte) Mth.clamp(this.regionId, 0, 5);
        float len = (float) Math.sqrt(
                (double) this.qx * this.qx + (double) this.qy * this.qy
                        + (double) this.qz * this.qz + (double) this.qw * this.qw);
        float nqx = 0.0F;
        float nqy = 0.0F;
        float nqz = 0.0F;
        float nqw = 1.0F;
        if (Float.isFinite(len) && len > 1.0E-4F) {
            nqx = this.qx / len;
            nqy = this.qy / len;
            nqz = this.qz / len;
            nqw = this.qw / len;
        }
        return new BakedBoneObb(
                safeBone,
                safeRegion,
                Mth.clamp(this.cx, -18.0F, 18.0F),
                Mth.clamp(this.cy, -24.0F, 24.0F),
                Mth.clamp(this.cz, -18.0F, 18.0F),
                Mth.clamp(this.hx, 0.25F, 12.0F),
                Mth.clamp(this.hy, 0.25F, 16.0F),
                Mth.clamp(this.hz, 0.25F, 12.0F),
                nqx, nqy, nqz, nqw
        );
    }

    public boolean isIdentityRotation() {
        return Math.abs(this.qx) < 1.0E-3F
                && Math.abs(this.qy) < 1.0E-3F
                && Math.abs(this.qz) < 1.0E-3F;
    }

    public boolean approxEquals(BakedBoneObb o) {
        if (o == null || this.boneId != o.boneId || this.regionId != o.regionId) {
            return false;
        }
        return Math.abs(this.cx - o.cx) <= 0.04F
                && Math.abs(this.cy - o.cy) <= 0.04F
                && Math.abs(this.cz - o.cz) <= 0.04F
                && Math.abs(this.hx - o.hx) <= 0.04F
                && Math.abs(this.hy - o.hy) <= 0.04F
                && Math.abs(this.hz - o.hz) <= 0.04F
                && Math.abs(this.qx - o.qx) <= 0.02F
                && Math.abs(this.qy - o.qy) <= 0.02F
                && Math.abs(this.qz - o.qz) <= 0.02F;
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putByte("b", this.boneId);
        tag.putByte("r", this.regionId);
        tag.putFloat("cx", this.cx);
        tag.putFloat("cy", this.cy);
        tag.putFloat("cz", this.cz);
        tag.putFloat("hx", this.hx);
        tag.putFloat("hy", this.hy);
        tag.putFloat("hz", this.hz);
        if (!this.isIdentityRotation()) {
            tag.putFloat("qx", this.qx);
            tag.putFloat("qy", this.qy);
            tag.putFloat("qz", this.qz);
            tag.putFloat("qw", this.qw);
        }
        return tag;
    }

    public static BakedBoneObb fromNbt(CompoundTag tag) {
        boolean hasQ = tag.contains("qw");
        return new BakedBoneObb(
                tag.getByte("b"),
                tag.getByte("r"),
                tag.getFloat("cx"),
                tag.getFloat("cy"),
                tag.getFloat("cz"),
                tag.getFloat("hx"),
                tag.getFloat("hy"),
                tag.getFloat("hz"),
                hasQ ? tag.getFloat("qx") : 0.0F,
                hasQ ? tag.getFloat("qy") : 0.0F,
                hasQ ? tag.getFloat("qz") : 0.0F,
                hasQ ? tag.getFloat("qw") : 1.0F
        ).clamped();
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeByte(this.boneId);
        buf.writeByte(this.regionId);
        buf.writeFloat(this.cx);
        buf.writeFloat(this.cy);
        buf.writeFloat(this.cz);
        buf.writeFloat(this.hx);
        buf.writeFloat(this.hy);
        buf.writeFloat(this.hz);
        boolean hasRot = !this.isIdentityRotation();
        buf.writeBoolean(hasRot);
        if (hasRot) {
            buf.writeFloat(this.qx);
            buf.writeFloat(this.qy);
            buf.writeFloat(this.qz);
            buf.writeFloat(this.qw);
        }
    }

    public static BakedBoneObb read(FriendlyByteBuf buf) {
        byte boneId = buf.readByte();
        byte regionId = buf.readByte();
        float cx = buf.readFloat();
        float cy = buf.readFloat();
        float cz = buf.readFloat();
        float hx = buf.readFloat();
        float hy = buf.readFloat();
        float hz = buf.readFloat();
        float qx = 0.0F;
        float qy = 0.0F;
        float qz = 0.0F;
        float qw = 1.0F;
        if (buf.readBoolean()) {
            qx = buf.readFloat();
            qy = buf.readFloat();
            qz = buf.readFloat();
            qw = buf.readFloat();
        }
        return new BakedBoneObb(boneId, regionId, cx, cy, cz, hx, hy, hz, qx, qy, qz, qw).clamped();
    }
}
