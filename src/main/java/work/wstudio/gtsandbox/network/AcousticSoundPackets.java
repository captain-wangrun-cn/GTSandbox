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

import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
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

    /** 音效/回声优先级（不占用角色人声通道） */
    public static final int PRIORITY_SFX = 0;
    /** 被动视野语音优先级（最低人声优先级，绝不打断正在播放的语音） */
    public static final int PRIORITY_VOICE_PASSIVE = 1;
    /** 常规交互/受伤/喂食语音优先级 */
    public static final int PRIORITY_VOICE_ACTION = 2;
    /** 关键状态语音优先级（倒地/起身/紧急缩尺，可打断低优先级人声） */
    public static final int PRIORITY_VOICE_CRITICAL = 3;

    /**
     * 服务端按体型自适应声学半径广播音效包（无绑定发声实体重载）。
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
        sendToNearby(level, soundEvent, source, x, y, z, volume, pitch, giantessScale, isVoice,
                -1, isVoice ? PRIORITY_VOICE_ACTION : PRIORITY_SFX);
    }

    /**
     * 服务端按体型自适应声学半径广播音效包（携带发声实体 ID 与人声优先级，供客户端实时追踪与单通道防叠音）。
     */
    public static void sendToNearby(
            ServerLevel level,
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float volume,
            float pitch,
            float giantessScale,
            boolean isVoice,
            int speakerEntityId,
            int voicePriority
    ) {
        if (channel == null || soundEvent == null || volume <= 0.001F) {
            return;
        }
        ResourceLocation soundId = ForgeRegistries.SOUND_EVENTS.getKey(soundEvent);
        if (soundId == null) {
            soundId = soundEvent.getLocation();
        }
        float clampedScale = Math.max(1.5F, giantessScale);
        // 巨大娘体型越大，低频传播与声场覆盖半径越广（与客户端声学与聊天范围保持一致，额外预留 8 格边界冗余）
        double radius = GiantessSoundResolver.computeHearingRadius(clampedScale, isVoice) + 8.0D;
        S2CAcousticSoundPacket packet = new S2CAcousticSoundPacket(
                soundId,
                source != null ? source : SoundSource.NEUTRAL,
                x, y, z,
                volume,
                pitch,
                clampedScale,
                isVoice,
                speakerEntityId,
                voicePriority
        );
        channel.send(
                PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(x, y, z, radius, level.dimension())),
                packet
        );
    }

    /**
     * S2C：携带巨大娘尺度、语音标记、发声实体 ID 与人声优先级的声学音效包。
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
            boolean isVoice,
            int speakerEntityId,
            int voicePriority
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
            buf.writeVarInt(msg.speakerEntityId);
            buf.writeByte(msg.voicePriority);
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
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readByte()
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
