package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import work.wstudio.gtsandbox.client.fx.GiantessCameraShakeHandler;

import java.util.function.Supplier;

/**
 * 服务端 -> 客户端 巨足震感相机微震数据包。
 * 严格隔离客户端类：仅在 DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...) 内转发至客户端震动处理器。
 */
public record S2CCameraShakePacket(
        double originX,
        double originY,
        double originZ,
        float intensity,
        float radiusBlocks,
        int durationTicks
) {

    public static void encode(S2CCameraShakePacket msg, FriendlyByteBuf buf) {
        buf.writeDouble(msg.originX);
        buf.writeDouble(msg.originY);
        buf.writeDouble(msg.originZ);
        buf.writeFloat(msg.intensity);
        buf.writeFloat(msg.radiusBlocks);
        buf.writeVarInt(msg.durationTicks);
    }

    public static S2CCameraShakePacket decode(FriendlyByteBuf buf) {
        return new S2CCameraShakePacket(
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readVarInt()
        );
    }

    public static void handle(S2CCameraShakePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> GiantessCameraShakeHandler.triggerShake(
                        msg.originX(),
                        msg.originY(),
                        msg.originZ(),
                        msg.intensity(),
                        msg.radiusBlocks(),
                        msg.durationTicks()
                )));
        ctx.setPacketHandled(true);
    }
}
