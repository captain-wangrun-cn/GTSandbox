package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraftforge.registries.ForgeRegistries;

import work.wstudio.gtsandbox.client.fx.GiantessAcousticEngine;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * 尺度驱动声学空间化网络包：将音效事件、世界坐标与巨大娘体型尺度同步至附近客户端，
 * 由客户端 {@link GiantessAcousticEngine} 统一完成对数降调、远距低通模拟与巨型回声队列调度。
 */
public final class AcousticSoundPackets {

    private static SimpleChannel channel;

    private AcousticSoundPackets() {
    }

    /**
     * 在 {@link ModNetwork#register()} 中注册声学空间化数据包。
     */
    public static int registerAll(SimpleChannel targetChannel, int nextPacketId) {
        channel = targetChannel;
        targetChannel.registerMessage(nextPacketId++,
                S2CAcousticSoundPacket.class,
                S2CAcousticSoundPacket::encode,
                S2CAcousticSoundPacket::decode,
                S2CAcousticSoundPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        return nextPacketId;
    }

    /**
     * 服务端按体型自适应声学半径广播音效包。
     */
    public static void sendToNearby(
            ServerLevel level,
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float volume,
            float pitch,
            float giantessScale,
            boolean isVoice
    ) {
        if (channel == null || soundEvent == null || volume <= 0.001F) {
            return;
        }
        ResourceLocation soundId = ForgeRegistries.SOUND_EVENTS.getKey(soundEvent);
        if (soundId == null) {
            soundId = soundEvent.getLocation();
        }
        float clampedScale = Math.max(1.5F, giantessScale);
        // 巨大娘体型越大，低频传播与声场覆盖半径越广（限制上限避免全图刷包）
        double radius = Math.min(512.0D, Math.max(48.0D, 36.0D + clampedScale * (isVoice ? 2.4D : 3.4D)));
        S2CAcousticSoundPacket packet = new S2CAcousticSoundPacket(
                soundId,
                source != null ? source : SoundSource.NEUTRAL,
                x, y, z,
                volume,
                pitch,
                clampedScale,
                isVoice
        );
        channel.send(
                PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(x, y, z, radius, level.dimension())),
                packet
        );
    }

    /**
     * S2C：携带巨大娘尺度与语音标记的声学音效包。
     */
    public record S2CAcousticSoundPacket(
            ResourceLocation soundId,
            SoundSource source,
            double x,
            double y,
            double z,
            float baseVolume,
            float basePitch,
            float giantessScale,
            boolean isVoice
    ) {
        public static void encode(S2CAcousticSoundPacket msg, FriendlyByteBuf buf) {
            buf.writeResourceLocation(msg.soundId);
            buf.writeEnum(msg.source);
            buf.writeDouble(msg.x);
            buf.writeDouble(msg.y);
            buf.writeDouble(msg.z);
            buf.writeFloat(msg.baseVolume);
            buf.writeFloat(msg.basePitch);
            buf.writeFloat(msg.giantessScale);
            buf.writeBoolean(msg.isVoice);
        }

        public static S2CAcousticSoundPacket decode(FriendlyByteBuf buf) {
            return new S2CAcousticSoundPacket(
                    buf.readResourceLocation(),
                    buf.readEnum(SoundSource.class),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readBoolean()
            );
        }

        public static void handle(S2CAcousticSoundPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
            NetworkEvent.Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> GiantessAcousticEngine.handleSoundPacket(msg)));
            ctx.setPacketHandled(true);
        }
    }
}
