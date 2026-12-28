package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import work.wstudio.gtsandbox.client.horizon.ClientHorizonStore;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 服务端 -> 客户端超远距地平线巨像剪影快照同步包（5Hz 广播，每条记录约 52 字节）。
 * 严格隔离客户端类加载：仅在 DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...) 闭包内触碰客户端存储。
 */
public record S2CHorizonGiantsPacket(List<HorizonGiantSnapshot> giants) {

    private static final int MAX_SNAPSHOTS_PER_PACKET = 256;

    private static final int PRESET_ID_DUMMY = 0;
    private static final int PRESET_ID_ANIME = 1;
    private static final int PRESET_ID_CUSTOM = 2;

    private static final float YAW_TO_SHORT = 32767.0F / 180.0F;
    private static final float SHORT_TO_YAW = 180.0F / 32767.0F;
    private static final float SCALE_QUANT = 50.0F; // 精度 0.02，无符号 short 可覆盖至 1310.7x（完整支持 500x 破云泰坦）
    private static final float SWING_RAD_QUANT = 4096.0F;
    private static final float PITCH_DEG_QUANT = 100.0F;

    public S2CHorizonGiantsPacket {
        giants = giants == null || giants.isEmpty() ? List.of() : List.copyOf(giants);
    }

    /**
     * 单个超远距巨大娘的轻量级不可变快照（紧凑序列化约 52 字节）。
     */
    public record HorizonGiantSnapshot(
            UUID uuid,
            double x,
            double y,
            double z,
            float bodyYawDeg,
            float scale,
            String modelPreset,
            float legSwingRad,
            float armSwingRad,
            float torsoPitchDeg,
            int postureId
    ) {
        public HorizonGiantSnapshot {
            modelPreset = modelPreset == null ? GiantessDummyEntity.MODEL_DUMMY : modelPreset;
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(this.uuid);
            buf.writeDouble(this.x);
            buf.writeDouble(this.y);
            buf.writeDouble(this.z);

            float wrappedYaw = Mth.wrapDegrees(this.bodyYawDeg);
            buf.writeShort(Mth.clamp(Math.round(wrappedYaw * YAW_TO_SHORT), Short.MIN_VALUE, Short.MAX_VALUE));

            buf.writeShort(Mth.clamp(Math.round(this.scale * SCALE_QUANT), 0, 65535));

            if (GiantessDummyEntity.MODEL_DUMMY.equals(this.modelPreset)) {
                buf.writeByte(PRESET_ID_DUMMY);
            } else if (GiantessDummyEntity.MODEL_ANIME.equals(this.modelPreset)) {
                buf.writeByte(PRESET_ID_ANIME);
            } else {
                buf.writeByte(PRESET_ID_CUSTOM);
                buf.writeUtf(this.modelPreset, 128);
            }

            buf.writeShort(Mth.clamp(Math.round(this.legSwingRad * SWING_RAD_QUANT), Short.MIN_VALUE, Short.MAX_VALUE));
            buf.writeShort(Mth.clamp(Math.round(this.armSwingRad * SWING_RAD_QUANT), Short.MIN_VALUE, Short.MAX_VALUE));
            buf.writeShort(Mth.clamp(Math.round(this.torsoPitchDeg * PITCH_DEG_QUANT), Short.MIN_VALUE, Short.MAX_VALUE));
            buf.writeByte(this.postureId & 0xFF);
        }

        public static HorizonGiantSnapshot read(FriendlyByteBuf buf) {
            UUID uuid = buf.readUUID();
            double x = buf.readDouble();
            double y = buf.readDouble();
            double z = buf.readDouble();

            float bodyYawDeg = buf.readShort() * SHORT_TO_YAW;
            float scale = Math.max(0.1F, buf.readUnsignedShort() / SCALE_QUANT);

            int presetId = buf.readUnsignedByte();
            String modelPreset = switch (presetId) {
                case PRESET_ID_ANIME -> GiantessDummyEntity.MODEL_ANIME;
                case PRESET_ID_CUSTOM -> buf.readUtf(128);
                default -> GiantessDummyEntity.MODEL_DUMMY;
            };

            float legSwingRad = buf.readShort() / SWING_RAD_QUANT;
            float armSwingRad = buf.readShort() / SWING_RAD_QUANT;
            float torsoPitchDeg = buf.readShort() / PITCH_DEG_QUANT;
            int postureId = buf.readUnsignedByte();

            return new HorizonGiantSnapshot(
                    uuid, x, y, z,
                    bodyYawDeg, scale, modelPreset,
                    legSwingRad, armSwingRad, torsoPitchDeg, postureId
            );
        }
    }

    public static void encode(S2CHorizonGiantsPacket msg, FriendlyByteBuf buf) {
        int count = Math.min(msg.giants.size(), MAX_SNAPSHOTS_PER_PACKET);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            msg.giants.get(i).write(buf);
        }
    }

    public static S2CHorizonGiantsPacket decode(FriendlyByteBuf buf) {
        int rawCount = buf.readVarInt();
        int count = Mth.clamp(rawCount, 0, MAX_SNAPSHOTS_PER_PACKET);
        if (count == 0) {
            return new S2CHorizonGiantsPacket(List.of());
        }
        List<HorizonGiantSnapshot> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(HorizonGiantSnapshot.read(buf));
        }
        return new S2CHorizonGiantsPacket(list);
    }

    public static void handle(S2CHorizonGiantsPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientHorizonStore.applyServerSnapshot(msg.giants())));
        ctx.setPacketHandled(true);
    }
}
