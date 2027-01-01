package work.wstudio.gtsandbox.api.dialogue;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;
import work.wstudio.gtsandbox.network.AcousticSoundPackets;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 巨大娘统一台词与语音调度中心（服务端权威，双端安全）：
 * <ul>
 *   <li><b>情境强门控</b>：严格校验巨大娘当前物理与情绪状态——倒地休眠、闭眼睡眠、低血量虚弱或刚受击期间，
 *       绝不触发违和的轻快/日常发现台词；</li>
 *   <li><b>统一节奏与自然留白</b>：按发声实体统一追踪「正在说话窗口（{@code speakingUntilTick}）」与分级冷却，
 *       消除主动指令、受伤/恢复情绪语音与被动视野事件互相抢麦叠播、连珠炮刷屏的问题；</li>
 *   <li><b>声画同域广播</b>：聊天框文字按 {@link GiantessSoundResolver#computeHearingRadius} 精准发送给声音范围内玩家，
 *       同时向客户端附带发声实体 ID 与语音优先级，支持客户端实时 3D 追踪与单通道防叠音。</li>
 * </ul>
 */
public final class GiantessDialogueDispatcher {

    /** 关键状态（倒地/起身/紧急缩尺）最小防抖冷却（ticks，1.0 秒） */
    private static final int CRITICAL_COOLDOWN_TICKS = 20;
    /** 关键状态发言后保护期（ticks，2.5 秒内禁止普通指令顶掉刚说出的倒地/起身台词） */
    private static final int CRITICAL_PROTECT_TICKS = 50;
    /** 常规主动指令间最小间隔（ticks，2.0 秒） */
    private static final int ACTION_COOLDOWN_TICKS = 40;
    /** 连贯快动作（如刚准备抛掷立刻抛出、或刚抓起立刻放下）允许的较短衔接间隔（ticks，1.2 秒） */
    private static final int FAST_CHAIN_ACTION_COOLDOWN_TICKS = 24;
    /** 常规受伤吃痛冷却（ticks，6.0 秒） */
    private static final int HURT_COOLDOWN_TICKS = 120;
    /** 倒地态受击吃痛冷却（ticks，9.0 秒） */
    private static final int HURT_INCAPACITATED_COOLDOWN_TICKS = 180;
    /** 喂食恢复语音冷却（ticks，5.0 秒，防止连点蛋糕反复叠播） */
    private static final int FED_COOLDOWN_TICKS = 100;
    /** 被动视野发现/丢失冷却（ticks，24.0 秒，彻底消除绕腿来回刷屏） */
    private static final int VISION_COOLDOWN_TICKS = 480;
    /** 任意发言结束后触发被动视野台词前必须保持的静默空挡（ticks，5.0 秒） */
    private static final int PASSIVE_QUIET_GAP_TICKS = 100;
    /** 刚挨打后抑制轻快被动视野台词的观察窗口（ticks，10.0 秒） */
    private static final int RECENT_HURT_SUPPRESS_VISION_TICKS = 200;
    /** 虚弱血量阈值（低于 45% 最大生命值时不再说轻快的被动视野台词） */
    private static final float LOW_HEALTH_RATIO = 0.45F;

    private static final Map<UUID, SpeechState> SPEECH_STATES = new ConcurrentHashMap<>();

    private GiantessDialogueDispatcher() {
    }

    /**
     * 尝试触发一次符合当前情境与节奏要求的台词及语音播放。
     *
     * @param speaker 巨大娘实体
     * @param modelId 当前模型 ID
     * @param target  交互目标实体（可为空；聊天框文字始终按声音传播半径广播给范围内全部玩家）
     * @param trigger 触发时机
     * @return 若实际播报了台词或语音返回 {@code true}；若被情境/冷却拦截或未配置该触发器返回 {@code false}
     */
    public static boolean tryTrigger(
            LivingEntity speaker,
            @Nullable String modelId,
            @Nullable Entity target,
            GiantessDialogueTrigger trigger
    ) {
        if (speaker == null || speaker.level().isClientSide() || trigger == null) {
            return false;
        }
        // 1. 情境强门控：确保沙林说的话与当前所处境况 100% 相符
        if (!isContextAllowed(speaker, trigger)) {
            return false;
        }

        GiantessDialogueSet set = resolveDialogueSet(modelId);
        if (set == null) {
            return false;
        }
        List<GiantessDialogueLine> lines = set.getLines(trigger);
        if (lines.isEmpty()) {
            return false;
        }

        // 2. 统一节奏与静默空挡判定
        long now = speaker.level().getGameTime();
        SpeechState state = SPEECH_STATES.computeIfAbsent(speaker.getUUID(), k -> new SpeechState());
        if (!checkPacingAllowed(speaker, state, trigger, now)) {
            return false;
        }

        GiantessDialogueLine chosen = pickWeightedLine(lines, speaker.getRandom());
        if (chosen == null) {
            return false;
        }

        // 3. 记录发言时长与各分类时间戳，保证自然空挡
        int estimatedTicks = estimateLineDurationTicks(chosen);
        recordSpeech(state, trigger, now, estimatedTicks);

        float scale = speaker instanceof GiantessDummyEntity giantess ? giantess.getGiantessScale() : 10.0F;
        double voiceX = speaker.getX();
        double voiceY = speaker.getEyeY();
        double voiceZ = speaker.getZ();
        double hearingRadius = GiantessSoundResolver.computeHearingRadius(scale, true);
        double hearingRadiusSq = hearingRadius * hearingRadius;

        // 4. 聊天框广播：与声音传播范围严格一致，声音范围内的所有玩家均可看到台词，超出范围则静默
        if (speaker.level() instanceof ServerLevel serverLevel) {
            Component textComponent = chosen.toComponent();
            for (ServerPlayer listener : serverLevel.players()) {
                double dx = listener.getX() - voiceX;
                double dy = listener.getEyeY() - voiceY;
                double dz = listener.getZ() - voiceZ;
                if (dx * dx + dy * dy + dz * dz <= hearingRadiusSq) {
                    listener.sendSystemMessage(textComponent);
                }
            }
        } else if (target instanceof ServerPlayer serverPlayer) {
            serverPlayer.sendSystemMessage(chosen.toComponent());
        }

        // 5. 尺度驱动 3D 空间语音播报（附带实体 ID 与语音优先级，供客户端实时追踪防淡出与单通道防叠音）
        if (chosen.voiceSound() != null) {
            int priority = resolveVoicePriority(trigger);
            if (speaker instanceof GiantessDummyEntity) {
                GiantessSoundResolver.playVoiceScaled(
                        speaker.level(),
                        chosen.voiceSound(),
                        voiceX, voiceY, voiceZ,
                        chosen.voiceVolume(),
                        chosen.voicePitch(),
                        scale,
                        speaker.getId(),
                        priority
                );
            } else {
                speaker.level().playSound(
                        null,
                        voiceX, voiceY, voiceZ,
                        chosen.voiceSound(),
                        SoundSource.NEUTRAL,
                        chosen.voiceVolume(),
                        chosen.voicePitch()
                );
            }
        }
        return true;
    }

    /**
     * 检查当前模型是否已为指定触发器配置了台词条目（供回退音效逻辑判断是否需要走无字幕兜底）。
     */
    public static boolean hasConfiguredTrigger(@Nullable String modelId, GiantessDialogueTrigger trigger) {
        if (trigger == null) {
            return false;
        }
        GiantessDialogueSet set = resolveDialogueSet(modelId);
        return set != null && !set.getLines(trigger).isEmpty();
    }

    /**
     * 供未配置情绪台词的模型包在回退播放 {@code VOICE_*} 情绪音效时共享同一套发言节奏与防叠音锁。
     */
    public static boolean tryAcquireFallbackVoiceSlot(LivingEntity speaker, GiantessDialogueTrigger trigger) {
        if (speaker == null || speaker.level().isClientSide() || trigger == null) {
            return false;
        }
        if (!isContextAllowed(speaker, trigger)) {
            return false;
        }
        long now = speaker.level().getGameTime();
        SpeechState state = SPEECH_STATES.computeIfAbsent(speaker.getUUID(), k -> new SpeechState());
        if (!checkPacingAllowed(speaker, state, trigger, now)) {
            return false;
        }
        recordSpeech(state, trigger, now, 60);
        return true;
    }

    /**
     * 清理已移除实体的语音状态记录，避免长期运行产生内存残留。
     */
    public static void forget(UUID entityUuid) {
        if (entityUuid != null) {
            SPEECH_STATES.remove(entityUuid);
        }
    }

    @Nullable
    private static GiantessDialogueSet resolveDialogueSet(@Nullable String modelId) {
        GiantessDialogueSet set = ModelPackRegistry.getInstance().getDialogueSetForModel(modelId);
        if (set == null) {
            set = GtsandboxAddonRegistry.getInstance().getDialogueSetForModel(modelId);
        }
        return set;
    }

    /**
     * 情境合理性校验：确保台词情绪与角色当下物理/状态严格一致。
     */
    private static boolean isContextAllowed(LivingEntity speaker, GiantessDialogueTrigger trigger) {
        if (!(speaker instanceof GiantessDummyEntity giantess)) {
            return true;
        }
        boolean incapacitated = giantess.isIncapacitated();
        boolean isSurvivalTrigger = isSurvivalTrigger(trigger);

        // 倒地休眠态：只允许倒地/吃痛/喂食/起身/紧急缩尺语音，彻底禁止所有日常互动与欢快的视野发现台词
        if (incapacitated && !isSurvivalTrigger) {
            return false;
        }

        // 被动视野发现/丢失：在闭眼、睡眠、抓取互动中、定点攻击中、低血量虚弱或刚挨打后一律禁用
        if (trigger == GiantessDialogueTrigger.VISION_SPOTTED || trigger == GiantessDialogueTrigger.VISION_LOST) {
            if (giantess.areEyesClosed()
                    || giantess.getPosture() == GiantessDummyEntity.POSTURE_CURL_SLEEP
                    || giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    || giantess.isDirectedAttackActive()
                    || giantess.wasRecentlyHurt(RECENT_HURT_SUPPRESS_VISION_TICKS)) {
                return false;
            }
            float maxHp = giantess.getMaxHealth();
            if (maxHp > 0.0F && (giantess.getHealth() / maxHp) < LOW_HEALTH_RATIO) {
                return false;
            }
        }
        return true;
    }

    /**
     * 分级节奏与静默空挡检查：彻底消除连珠炮式连续触发与多条语音叠加。
     */
    private static boolean checkPacingAllowed(
            LivingEntity speaker,
            SpeechState state,
            GiantessDialogueTrigger trigger,
            long now
    ) {
        if (isCriticalTrigger(trigger)) {
            return (now - state.lastCriticalTick) >= CRITICAL_COOLDOWN_TICKS;
        }

        // 刚说完倒地/起身/缩尺关键语音后保留短保护期，避免瞬间被其他事件覆盖
        if ((now - state.lastCriticalTick) < CRITICAL_PROTECT_TICKS) {
            return false;
        }

        if (trigger == GiantessDialogueTrigger.VISION_SPOTTED || trigger == GiantessDialogueTrigger.VISION_LOST) {
            if (now < state.speakingUntilTick + PASSIVE_QUIET_GAP_TICKS) {
                return false;
            }
            return (now - state.lastVisionTick) >= VISION_COOLDOWN_TICKS;
        }

        if (trigger == GiantessDialogueTrigger.SURVIVAL_HURT) {
            if (now < state.speakingUntilTick + 20) {
                return false;
            }
            boolean incapacitated = speaker instanceof GiantessDummyEntity g && g.isIncapacitated();
            int cd = incapacitated ? HURT_INCAPACITATED_COOLDOWN_TICKS : HURT_COOLDOWN_TICKS;
            return (now - state.lastHurtTick) >= cd;
        }

        if (trigger == GiantessDialogueTrigger.SURVIVAL_FED) {
            if (now < state.speakingUntilTick + 10) {
                return false;
            }
            return (now - state.lastFedTick) >= FED_COOLDOWN_TICKS;
        }

        // 主动玩家指令（抓取/放下/放肩/投掷/踩踏/掌拍/跟随/姿态）
        boolean fastChain = trigger == GiantessDialogueTrigger.THROW_LAUNCH
                || trigger == GiantessDialogueTrigger.PLACE_DOWN
                || trigger == GiantessDialogueTrigger.PLACE_SHOULDER;
        int minActionGap = fastChain ? FAST_CHAIN_ACTION_COOLDOWN_TICKS : ACTION_COOLDOWN_TICKS;
        if ((now - state.lastActionTick) < minActionGap) {
            return false;
        }
        // 非快链指令需等上一句基本播完并留出短促呼吸间隙
        return fastChain || now >= state.speakingUntilTick + 8;
    }

    private static void recordSpeech(SpeechState state, GiantessDialogueTrigger trigger, long now, int durationTicks) {
        state.lastAnySpeechTick = now;
        state.speakingUntilTick = now + durationTicks;
        if (isCriticalTrigger(trigger)) {
            state.lastCriticalTick = now;
        } else if (trigger == GiantessDialogueTrigger.VISION_SPOTTED || trigger == GiantessDialogueTrigger.VISION_LOST) {
            state.lastVisionTick = now;
        } else if (trigger == GiantessDialogueTrigger.SURVIVAL_HURT) {
            state.lastHurtTick = now;
        } else if (trigger == GiantessDialogueTrigger.SURVIVAL_FED) {
            state.lastFedTick = now;
        } else {
            state.lastActionTick = now;
        }
    }

    private static int estimateLineDurationTicks(GiantessDialogueLine line) {
        String text = line.textOrKey();
        if (text == null || text.isBlank()) {
            return 60;
        }
        // 翻译键无法按字符数估算，统一按中等时长处理
        if (line.translatable()) {
            return 64;
        }
        // 去掉 "<沙林> " 名字前缀，按中文句长估算自然语音播报时长（约 1.8s ~ 4.2s）
        int idx = text.indexOf('>');
        int contentLen = idx >= 0 ? Math.max(2, text.length() - idx - 1) : text.length();
        return Mth.clamp(28 + contentLen * 3, 36, 86);
    }

    private static boolean isSurvivalTrigger(GiantessDialogueTrigger trigger) {
        return trigger == GiantessDialogueTrigger.SURVIVAL_HURT
                || trigger == GiantessDialogueTrigger.SURVIVAL_INCAPACITATED
                || trigger == GiantessDialogueTrigger.SURVIVAL_FED
                || trigger == GiantessDialogueTrigger.SURVIVAL_REVIVED
                || trigger == GiantessDialogueTrigger.SURVIVAL_SHRINK;
    }

    private static boolean isCriticalTrigger(GiantessDialogueTrigger trigger) {
        return trigger == GiantessDialogueTrigger.SURVIVAL_INCAPACITATED
                || trigger == GiantessDialogueTrigger.SURVIVAL_REVIVED
                || trigger == GiantessDialogueTrigger.SURVIVAL_SHRINK;
    }

    private static int resolveVoicePriority(GiantessDialogueTrigger trigger) {
        if (isCriticalTrigger(trigger)) {
            return AcousticSoundPackets.PRIORITY_VOICE_CRITICAL;
        }
        if (trigger == GiantessDialogueTrigger.VISION_SPOTTED || trigger == GiantessDialogueTrigger.VISION_LOST) {
            return AcousticSoundPackets.PRIORITY_VOICE_PASSIVE;
        }
        return AcousticSoundPackets.PRIORITY_VOICE_ACTION;
    }

    @Nullable
    private static GiantessDialogueLine pickWeightedLine(List<GiantessDialogueLine> lines, RandomSource random) {
        int totalWeight = 0;
        for (GiantessDialogueLine line : lines) {
            totalWeight += Math.max(0, line.weight());
        }
        if (totalWeight <= 0) {
            return null;
        }
        int roll = random.nextInt(totalWeight);
        int cursor = 0;
        for (GiantessDialogueLine line : lines) {
            cursor += Math.max(0, line.weight());
            if (roll < cursor) {
                return line;
            }
        }
        return lines.get(0);
    }

    private static final class SpeechState {
        long speakingUntilTick = Long.MIN_VALUE / 2;
        long lastAnySpeechTick = Long.MIN_VALUE / 2;
        long lastCriticalTick = Long.MIN_VALUE / 2;
        long lastActionTick = Long.MIN_VALUE / 2;
        long lastVisionTick = Long.MIN_VALUE / 2;
        long lastHurtTick = Long.MIN_VALUE / 2;
        long lastFedTick = Long.MIN_VALUE / 2;
    }
}
