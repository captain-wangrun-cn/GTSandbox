package work.wstudio.gtsandbox.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.AcousticSoundPackets;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 客户端尺度驱动声学引擎：
 * <p>
 * 1. 按巨大娘体型进行对数降调（语音克制保真，脚步/重击深度低沉）；
 * 2. 角色语音使用 {@link GiantessVoiceSoundInstance} 逐帧动态追踪发声实体与听者耳位，
 *    将 3D 播放点稳定投影在玩家耳畔 {@code 0.85m} 球面上，既完整保留左右/上下立体声定位，
 *    又彻底根治玩家走动/绕行时因原版 16 格静态点衰减导致的提前淡出或截断；
 * 3. 为每个巨大娘实体维护单声道人声通道，按优先级严格防叠音、防低优先级语音打断当前话语；
 * 4. 当尺度超过 {@code 20x} 时调度 1~2 拍衰减回声队列，营造巨型空旷声场。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class GiantessAcousticEngine {

    /** 启用回声的最小巨大娘尺度 */
    private static final float ECHO_MIN_SCALE = 20.0F;
    /** 触发双拍回声的尺度阈值 */
    private static final float DOUBLE_ECHO_SCALE = 80.0F;
    /** 回声队列容量上限，防止高频率连续重踏导致音轨堆积 */
    private static final int MAX_PENDING_ECHOES = 48;
    /** 虚拟 3D 耳畔球面投影半径（米）：保留精准 3D 立体声定位且 OpenAL 线性滚降损失极微（<6%） */
    private static final double VOICE_SPHERE_RADIUS = 0.85D;
    /** 同级交互指令打断旧语音前需保证旧语音至少已播出的最小 tick 数 */
    private static final int MIN_PREEMPT_PLAYED_TICKS = 18;

    private static final Deque<PendingEcho> PENDING_ECHOES = new ArrayDeque<>();
    /** 按发声实体 ID 追踪当前活跃人声（实现单实体单语音通道，杜绝多句叠播与互相抢麦） */
    private static final Map<Integer, ActiveVoiceEntry> ACTIVE_VOICES = new HashMap<>();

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
                msg.isVoice(),
                msg.speakerEntityId(),
                msg.voicePriority()
        );
    }

    /**
     * 在客户端本地播放带尺度降调、远距低通近似与巨型回声的音效（兼容旧签名）。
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
        playLocalScaled(soundEvent, source, x, y, z, baseVolume, basePitch, giantessScale, isVoice,
                -1, isVoice ? AcousticSoundPackets.PRIORITY_VOICE_ACTION : AcousticSoundPackets.PRIORITY_SFX);
    }

    /**
     * 在客户端本地播放带尺度降调、实时位置追踪与单通道防叠音控制的音效/人声。
     */
    public static void playLocalScaled(
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float baseVolume,
            float basePitch,
            float giantessScale,
            boolean isVoice,
            int speakerEntityId,
            int voicePriority
    ) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null || soundEvent == null || baseVolume <= 0.001F) {
            return;
        }

        float scale = Math.max(1.5F, giantessScale);
        AcousticSample sample = evaluateAcoustics(
                player.getX(), player.getEyeY(), player.getZ(),
                x, y, z,
                baseVolume, basePitch, scale, isVoice
        );
        if (sample == null) {
            return;
        }

        if (isVoice) {
            playTrackedVoice(
                    mc, soundEvent, source,
                    x, y, z,
                    baseVolume, basePitch, scale,
                    speakerEntityId, voicePriority,
                    sample
            );
            return;
        }

        // 非人声短音效（脚步/踩踏/震动等）：沿真实方向投影至耳畔 2.0 格内播放
        playProjected3D(level, player, x, y, z, soundEvent, source, sample.volume, sample.pitch);

        if (scale > ECHO_MIN_SCALE && sample.volume >= 0.16F) {
            enqueueScaleEchoes(soundEvent, source, x, y, z, scale, sample.volume, sample.pitch, false, speakerEntityId);
        }
    }

    private static void playTrackedVoice(
            Minecraft mc,
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float baseVolume,
            float basePitch,
            float scale,
            int speakerEntityId,
            int voicePriority,
            AcousticSample initialSample
    ) {
        SoundManager soundManager = mc.getSoundManager();
        if (speakerEntityId >= 0) {
            ActiveVoiceEntry existing = ACTIVE_VOICES.get(speakerEntityId);
            if (existing != null) {
                boolean stillActive = !existing.instance.isStopped() && soundManager.isActive(existing.instance);
                if (stillActive) {
                    boolean canPreempt = voicePriority > existing.priority
                            || (voicePriority == existing.priority
                            && voicePriority >= AcousticSoundPackets.PRIORITY_VOICE_ACTION
                            && existing.instance.getPlayedTicks() >= MIN_PREEMPT_PLAYED_TICKS);
                    if (!canPreempt) {
                        return;
                    }
                    soundManager.stop(existing.instance);
                    cancelEchoesForSpeaker(speakerEntityId);
                }
                ACTIVE_VOICES.remove(speakerEntityId);
            }
        }

        GiantessVoiceSoundInstance voiceInstance = new GiantessVoiceSoundInstance(
                soundEvent,
                source,
                speakerEntityId,
                x, y, z,
                baseVolume,
                basePitch,
                scale,
                initialSample.volume,
                initialSample.pitch
        );
        soundManager.play(voiceInstance);
        if (speakerEntityId >= 0) {
            ACTIVE_VOICES.put(speakerEntityId, new ActiveVoiceEntry(voiceInstance, voicePriority));
        }

        if (scale > ECHO_MIN_SCALE && initialSample.volume >= 0.18F) {
            enqueueScaleEchoes(soundEvent, source, x, y, z, scale, initialSample.volume, initialSample.pitch,
                    true, speakerEntityId);
        }
    }

    private static void enqueueScaleEchoes(
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float scale,
            float finalVolume,
            float finalPitch,
            boolean isVoice,
            int speakerEntityId
    ) {
        int delay1 = Mth.clamp(Math.round(5.0F + scale * 0.04F), 6, 18);
        float echo1Vol = finalVolume * (isVoice ? 0.28F : 0.36F);
        float echo1Pitch = Mth.clamp(finalPitch * 0.94F, 0.40F, 2.0F);
        enqueueEcho(new PendingEcho(soundEvent, source, x, y, z, echo1Vol, echo1Pitch, delay1, speakerEntityId, isVoice));

        if (scale >= DOUBLE_ECHO_SCALE && finalVolume >= 0.30F) {
            int delay2 = delay1 * 2 + 2;
            float echo2Vol = finalVolume * (isVoice ? 0.14F : 0.19F);
            float echo2Pitch = Mth.clamp(finalPitch * 0.89F, 0.38F, 2.0F);
            enqueueEcho(new PendingEcho(soundEvent, source, x, y, z, echo2Vol, echo2Pitch, delay2, speakerEntityId, isVoice));
        }
    }

    private static void cancelEchoesForSpeaker(int speakerEntityId) {
        if (speakerEntityId < 0 || PENDING_ECHOES.isEmpty()) {
            return;
        }
        PENDING_ECHOES.removeIf(echo -> echo.isVoice && echo.speakerEntityId == speakerEntityId);
    }

    private static AcousticSample evaluateAcoustics(
            double listenerX, double listenerY, double listenerZ,
            double srcX, double srcY, double srcZ,
            float baseVolume, float basePitch,
            float scale, boolean isVoice
    ) {
        double dx = srcX - listenerX;
        double dy = srcY - listenerY;
        double dz = srcZ - listenerZ;
        float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);

        float maxHearingDist = GiantessSoundResolver.computeHearingRadius(scale, isVoice);
        if (dist > maxHearingDist) {
            return null;
        }

        // 1. 对数降调：2x 为基准 1.0，20x/200x/500x 平滑下探；语音克制保真避免变成低吼
        float scaleRatio = Math.max(1.0F, scale / 2.0F);
        float logScale = (float) (Math.log(scaleRatio) / Math.log(10.0D));
        float scalePitchFactor = isVoice
                ? Mth.clamp(1.0F - 0.085F * logScale, 0.78F, 1.0F)
                : Mth.clamp(1.0F - 0.19F * logScale, 0.52F, 1.0F);

        // 2. 体型自适应距离衰减：近距核心区内饱满清晰，超出核心区后平滑衰减至 0
        float closeCore = Math.min(maxHearingDist * 0.45F, scale * 1.4F);
        float falloffSpan = Math.max(12.0F, maxHearingDist - closeCore);
        float distRatio = Mth.clamp((dist - closeCore) / falloffSpan, 0.0F, 1.0F);
        float distanceDullFactor = 1.0F - distRatio * (isVoice ? 0.06F : 0.10F);

        float finalPitch = Mth.clamp(basePitch * scalePitchFactor * distanceDullFactor, 0.42F, 2.0F);
        float distanceVolFactor = (1.0F - distRatio) * (1.0F - 0.30F * distRatio);
        float finalVolume = Mth.clamp(baseVolume * distanceVolFactor, 0.0F, 1.0F);
        if (finalVolume <= 0.01F) {
            return null;
        }
        return new AcousticSample(finalVolume, finalPitch);
    }

    private static void playProjected3D(
            ClientLevel level,
            LocalPlayer player,
            double srcX, double srcY, double srcZ,
            SoundEvent soundEvent,
            SoundSource source,
            float volume,
            float pitch
    ) {
        double px = player.getX();
        double py = player.getEyeY();
        double pz = player.getZ();
        double dx = srcX - px;
        double dy = srcY - py;
        double dz = srcZ - pz;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

        double playX = srcX;
        double playY = srcY;
        double playZ = srcZ;
        if (dist > 2.0D) {
            double inv = 2.0D / dist;
            playX = px + dx * inv;
            playY = py + dy * inv;
            playZ = pz + dz * inv;
        }
        level.playLocalSound(playX, playY, playZ, soundEvent, source, volume, pitch, false);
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
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            PENDING_ECHOES.clear();
            ACTIVE_VOICES.clear();
            return;
        }
        if (mc.isPaused()) {
            return;
        }

        // 清理已播完的活跃人声记录
        if (!ACTIVE_VOICES.isEmpty()) {
            SoundManager sm = mc.getSoundManager();
            ACTIVE_VOICES.entrySet().removeIf(e -> e.getValue().instance.isStopped() || !sm.isActive(e.getValue().instance));
        }

        if (PENDING_ECHOES.isEmpty()) {
            return;
        }
        Iterator<PendingEcho> iterator = PENDING_ECHOES.iterator();
        while (iterator.hasNext()) {
            PendingEcho echo = iterator.next();
            echo.remainingTicks--;
            if (echo.remainingTicks <= 0) {
                double ex = echo.x;
                double ey = echo.y;
                double ez = echo.z;
                if (echo.speakerEntityId >= 0) {
                    Entity entity = level.getEntity(echo.speakerEntityId);
                    if (entity != null && entity.isAlive()) {
                        ex = entity.getX();
                        ey = entity.getEyeY();
                        ez = entity.getZ();
                    }
                }
                playProjected3D(
                        level, mc.player,
                        ex, ey, ez,
                        echo.soundEvent, echo.source,
                        echo.volume, echo.pitch
                );
                iterator.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        PENDING_ECHOES.clear();
        ACTIVE_VOICES.clear();
    }

    private record AcousticSample(float volume, float pitch) {
    }

    private record ActiveVoiceEntry(GiantessVoiceSoundInstance instance, int priority) {
    }

    /**
     * 实时追踪发声巨娘与听者耳位的 3D 语音实例：
     * 每 tick 刷新球面 3D 投影坐标与尺度距离音量，彻底消除玩家走动导致的提前淡出与截断。
     */
    private static final class GiantessVoiceSoundInstance extends AbstractTickableSoundInstance {

        private final int speakerEntityId;
        private final float baseVolume;
        private final float basePitch;
        private double lastSrcX;
        private double lastSrcY;
        private double lastSrcZ;
        private float liveScale;
        private int playedTicks;

        private GiantessVoiceSoundInstance(
                SoundEvent soundEvent,
                SoundSource source,
                int speakerEntityId,
                double srcX, double srcY, double srcZ,
                float baseVolume,
                float basePitch,
                float initialScale,
                float initialVolume,
                float initialPitch
        ) {
            super(soundEvent, source, SoundInstance.createUnseededRandom());
            this.speakerEntityId = speakerEntityId;
            this.baseVolume = baseVolume;
            this.basePitch = basePitch;
            this.lastSrcX = srcX;
            this.lastSrcY = srcY;
            this.lastSrcZ = srcZ;
            this.liveScale = initialScale;
            this.looping = false;
            this.delay = 0;
            this.relative = false;
            this.attenuation = SoundInstance.Attenuation.LINEAR;
            this.volume = initialVolume;
            this.pitch = initialPitch;
            this.updateSpatialState();
        }

        public int getPlayedTicks() {
            return this.playedTicks;
        }

        @Override
        public boolean canStartSilent() {
            return true;
        }

        @Override
        public void tick() {
            this.playedTicks++;
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) {
                this.stop();
                return;
            }
            this.updateSpatialState();
        }

        private void updateSpatialState() {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            LocalPlayer player = mc.player;
            if (level == null || player == null) {
                return;
            }
            if (this.speakerEntityId >= 0) {
                Entity speaker = level.getEntity(this.speakerEntityId);
                if (speaker != null && speaker.isAlive()) {
                    this.lastSrcX = speaker.getX();
                    this.lastSrcY = speaker.getEyeY();
                    this.lastSrcZ = speaker.getZ();
                    if (speaker instanceof GiantessDummyEntity giantess) {
                        this.liveScale = Math.max(1.5F, giantess.getGiantessScale());
                    }
                }
            }

            double px = player.getX();
            double py = player.getEyeY();
            double pz = player.getZ();
            double dx = this.lastSrcX - px;
            double dy = this.lastSrcY - py;
            double dz = this.lastSrcZ - pz;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

            // 将声源投影至听者耳畔 0.85m 球面，既保留精准 3D 左右/上下立体声方向，又绝不因走动而触发 16 格静态点衰减
            if (dist > VOICE_SPHERE_RADIUS) {
                double inv = VOICE_SPHERE_RADIUS / dist;
                this.x = px + dx * inv;
                this.y = py + dy * inv;
                this.z = pz + dz * inv;
            } else {
                this.x = this.lastSrcX;
                this.y = this.lastSrcY;
                this.z = this.lastSrcZ;
            }

            AcousticSample sample = evaluateAcoustics(
                    px, py, pz,
                    this.lastSrcX, this.lastSrcY, this.lastSrcZ,
                    this.baseVolume, this.basePitch,
                    this.liveScale, true
            );
            if (sample == null) {
                // 走出声场半径后平滑衰减为静音，不粗暴硬切，若玩家折返仍可自然听见后半句
                this.volume = 0.0F;
            } else {
                this.volume = sample.volume;
                this.pitch = sample.pitch;
            }
        }
    }

    private static final class PendingEcho {
        private final SoundEvent soundEvent;
        private final SoundSource source;
        private final double x;
        private final double y;
        private final double z;
        private final float volume;
        private final float pitch;
        private final int speakerEntityId;
        private final boolean isVoice;
        private int remainingTicks;

        private PendingEcho(
                SoundEvent soundEvent,
                SoundSource source,
                double x, double y, double z,
                float volume,
                float pitch,
                int remainingTicks,
                int speakerEntityId,
                boolean isVoice
        ) {
            this.soundEvent = soundEvent;
            this.source = source;
            this.x = x;
            this.y = y;
            this.z = z;
            this.volume = volume;
            this.pitch = pitch;
            this.remainingTicks = remainingTicks;
            this.speakerEntityId = speakerEntityId;
            this.isVoice = isVoice;
        }
    }
}
