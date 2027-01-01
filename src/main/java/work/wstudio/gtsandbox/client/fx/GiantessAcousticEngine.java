package work.wstudio.gtsandbox.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.network.AcousticSoundPackets;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * 客户端尺度驱动声学引擎：
 * <p>
 * 1. 按巨大娘体型进行对数降调（语音克制保真，脚步/重击深度低沉）；
 * 2. 按听者距离模拟空气高频衰减（轻微降调与平滑距离音量曲线）；
 * 3. 当尺度超过 {@code 20x} 时调度 1~2 拍衰减回声队列，营造巨型空旷声场。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class GiantessAcousticEngine {

    /** 启用回声的最小巨大娘尺度 */
    private static final float ECHO_MIN_SCALE = 20.0F;
    /** 触发双拍回声的尺度阈值 */
    private static final float DOUBLE_ECHO_SCALE = 80.0F;
    /** 回声队列容量上限，防止高频率连续重踏导致音轨堆积 */
    private static final int MAX_PENDING_ECHOES = 48;

    private static final Deque<PendingEcho> PENDING_ECHOES = new ArrayDeque<>();

    private GiantessAcousticEngine() {
    }

    /**
     * 处理服务端下发的尺度声学音效包（仅客户端调用）。
     */
    public static void handleSoundPacket(AcousticSoundPackets.S2CAcousticSoundPacket msg) {
        SoundEvent soundEvent = ForgeRegistries.SOUND_EVENTS.getValue(msg.soundId());
        if (soundEvent == null) {
            return;
        }
        playLocalScaled(
                soundEvent,
                msg.source(),
                msg.x(), msg.y(), msg.z(),
                msg.baseVolume(),
                msg.basePitch(),
                msg.giantessScale(),
                msg.isVoice()
        );
    }

    /**
     * 在客户端本地播放带尺度降调、远距低通近似与巨型回声的音效。
     */
    public static void playLocalScaled(
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float baseVolume,
            float basePitch,
            float giantessScale,
            boolean isVoice
    ) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null || soundEvent == null || baseVolume <= 0.001F) {
            return;
        }

        float scale = Math.max(1.5F, giantessScale);
        double dx = x - player.getX();
        double dy = y - player.getEyeY();
        double dz = z - player.getZ();
        float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);

        // 1. 对数降调：2x 为基准 1.0，20x/200x/500x 平滑下探；语音保持克制避免变成怪兽低吼
        float scaleRatio = Math.max(1.0F, scale / 2.0F);
        float logScale = (float) (Math.log(scaleRatio) / Math.log(10.0D));
        float scalePitchFactor = isVoice
                ? Mth.clamp(1.0F - 0.085F * logScale, 0.78F, 1.0F)
                : Mth.clamp(1.0F - 0.19F * logScale, 0.52F, 1.0F);

        // 2. 远距空气低通近似：超过 24 格后逐步略微沉闷，并按体型扩展可听声场半径
        float maxHearingDist = Math.max(32.0F, 32.0F + scale * (isVoice ? 2.2F : 3.2F));
        float distRatio = Mth.clamp((dist - 24.0F) / Math.max(16.0F, maxHearingDist - 24.0F), 0.0F, 1.0F);
        float distanceDullFactor = 1.0F - distRatio * (isVoice ? 0.06F : 0.10F);

        float finalPitch = Mth.clamp(basePitch * scalePitchFactor * distanceDullFactor, 0.42F, 2.0F);
        float distanceVolFactor = 1.0F - 0.55F * distRatio * distRatio;
        float finalVolume = Mth.clamp(baseVolume * distanceVolFactor, 0.0F, 4.0F);
        if (finalVolume <= 0.005F) {
            return;
        }

        level.playLocalSound(x, y, z, soundEvent, source, finalVolume, finalPitch, false);

        // 3. 巨型回声队列：scale > 20x 时追加 1~2 拍衰减回声
        if (scale > ECHO_MIN_SCALE && finalVolume >= 0.22F) {
            int delay1 = Mth.clamp(Math.round(5.0F + scale * 0.04F), 6, 18);
            float echo1Vol = finalVolume * (isVoice ? 0.30F : 0.36F);
            float echo1Pitch = Mth.clamp(finalPitch * 0.94F, 0.40F, 2.0F);
            enqueueEcho(new PendingEcho(soundEvent, source, x, y, z, echo1Vol, echo1Pitch, delay1));

            if (scale >= DOUBLE_ECHO_SCALE && finalVolume >= 0.40F) {
                int delay2 = delay1 * 2 + 2;
                float echo2Vol = finalVolume * (isVoice ? 0.15F : 0.19F);
                float echo2Pitch = Mth.clamp(finalPitch * 0.89F, 0.38F, 2.0F);
                enqueueEcho(new PendingEcho(soundEvent, source, x, y, z, echo2Vol, echo2Pitch, delay2));
            }
        }
    }

    private static void enqueueEcho(PendingEcho echo) {
        if (echo.volume <= 0.02F) {
            return;
        }
        while (PENDING_ECHOES.size() >= MAX_PENDING_ECHOES) {
            PENDING_ECHOES.pollFirst();
        }
        PENDING_ECHOES.addLast(echo);
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || PENDING_ECHOES.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            PENDING_ECHOES.clear();
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        Iterator<PendingEcho> iterator = PENDING_ECHOES.iterator();
        while (iterator.hasNext()) {
            PendingEcho echo = iterator.next();
            echo.remainingTicks--;
            if (echo.remainingTicks <= 0) {
                level.playLocalSound(
                        echo.x, echo.y, echo.z,
                        echo.soundEvent, echo.source,
                        echo.volume, echo.pitch, false
                );
                iterator.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        PENDING_ECHOES.clear();
    }

    private static final class PendingEcho {
        private final SoundEvent soundEvent;
        private final SoundSource source;
        private final double x;
        private final double y;
        private final double z;
        private final float volume;
        private final float pitch;
        private int remainingTicks;

        private PendingEcho(
                SoundEvent soundEvent,
                SoundSource source,
                double x, double y, double z,
                float volume,
                float pitch,
                int remainingTicks
        ) {
            this.soundEvent = soundEvent;
            this.source = source;
            this.x = x;
            this.y = y;
            this.z = z;
            this.volume = volume;
            this.pitch = pitch;
            this.remainingTicks = remainingTicks;
        }
    }
}
