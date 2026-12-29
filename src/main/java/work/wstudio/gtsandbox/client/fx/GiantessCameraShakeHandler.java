package work.wstudio.gtsandbox.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Gtsandbox;

import java.util.Random;

/**
 * 仅客户端运行的电影级低频地面微震处理器：
 * - 距离衰减采用 (1 - dist / radius)^1.8，远近层次分明；
 * - 使用低频叠加正弦波 (sin(t * 1.9), sin(t * 3.1)) 模拟厚重地动而非眩晕式高频抖动；
 * - 严格钳制最大俯仰/偏航/滚转偏移 <= 3.5 度，即便贴近 500x 巨人全力冲刺脚边依然观感舒适；
 * - 暂停游戏时冻结当前震动相位与角度，切换/退出世界自动清零。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessCameraShakeHandler {

    public static final float MIN_MULTIPLIER = 0.0F;
    public static final float MAX_MULTIPLIER = 3.0F;
    public static final float DEFAULT_MULTIPLIER = 1.5F;

    public static volatile boolean enabled = true;
    public static volatile float globalMultiplier = DEFAULT_MULTIPLIER;

    private static final float MAX_ANGLE_DEG = 3.5F;
    private static final float MAX_PITCH_DEG = 3.3F;
    private static final float MAX_ROLL_DEG = 2.15F;
    private static final float MAX_YAW_DEG = 1.05F;
    private static final float MAX_SHAKE_ENERGY = 3.5F;

    private static final Random RANDOM = new Random();

    private static float currentEnergy = 0.0F;
    private static float prevEnergy = 0.0F;
    private static int remainingTicks = 0;
    private static int totalDurationTicks = 1;
    private static float waveTimeTicks = 0.0F;
    private static float rollPolarity = 1.0F;

    private static float lastPitchOffset = 0.0F;
    private static float lastYawOffset = 0.0F;
    private static float lastRollOffset = 0.0F;

    private GiantessCameraShakeHandler() {
    }

    /**
     * 触发一次来自世界坐标 (ox, oy, oz) 的巨足地动冲击。
     */
    public static void triggerShake(double ox, double oy, double oz, float intensity, float radiusBlocks, int durationTicks) {
        if (!enabled || globalMultiplier <= 0.001F || intensity <= 0.001F || radiusBlocks <= 0.1F || durationTicks <= 0) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        Entity viewer = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
        if (viewer == null) {
            return;
        }

        Vec3 viewerPos = viewer.getEyePosition();
        double dist = viewerPos.distanceTo(new Vec3(ox, oy, oz));
        if (dist >= radiusBlocks) {
            return;
        }

        double linear = Mth.clamp(1.0D - (dist / radiusBlocks), 0.0D, 1.0D);
        float attenuation = (float) Math.pow(linear, 1.8D);
        float impulse = intensity * attenuation;
        float effectiveMult = Mth.clamp(globalMultiplier, MIN_MULTIPLIER, MAX_MULTIPLIER);
        if (impulse * Math.max(1.0F, effectiveMult) <= 0.003F) {
            return;
        }

        int clampedDuration = Mth.clamp(durationTicks, 4, 40);
        // 阻尼叠加以防多只巨人连续踏步导致振幅失控
        float saturationHeadroom = 1.0F - Mth.clamp(currentEnergy / (MAX_SHAKE_ENERGY * 1.12F), 0.0F, 0.85F);
        float nextEnergy = Mth.clamp(currentEnergy + impulse * saturationHeadroom, 0.0F, MAX_SHAKE_ENERGY);

        if (remainingTicks <= 0 && currentEnergy <= 0.01F) {
            waveTimeTicks = 0.0F;
            rollPolarity = RANDOM.nextBoolean() ? 1.0F : -1.0F;
            prevEnergy = 0.0F;
            currentEnergy = nextEnergy;
            remainingTicks = clampedDuration;
            totalDurationTicks = clampedDuration;
        } else {
            currentEnergy = Math.max(currentEnergy, nextEnergy);
            remainingTicks = Math.max(remainingTicks, clampedDuration);
            totalDurationTicks = Math.max(totalDurationTicks, remainingTicks);
        }
    }

    /**
     * 立即清空所有活跃的相机震动状态。
     */
    public static void reset() {
        currentEnergy = 0.0F;
        prevEnergy = 0.0F;
        remainingTicks = 0;
        totalDurationTicks = 1;
        waveTimeTicks = 0.0F;
        lastPitchOffset = 0.0F;
        lastYawOffset = 0.0F;
        lastRollOffset = 0.0F;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !enabled || globalMultiplier <= 0.001F) {
            if (currentEnergy != 0.0F || prevEnergy != 0.0F || remainingTicks != 0) {
                reset();
            }
            return;
        }
        if (mc.isPaused()) {
            return;
        }

        if (remainingTicks <= 0 && currentEnergy <= 0.002F) {
            if (currentEnergy != 0.0F || prevEnergy != 0.0F) {
                reset();
            }
            return;
        }

        prevEnergy = currentEnergy;
        waveTimeTicks += 1.0F;

        if (remainingTicks > 0) {
            remainingTicks--;
            float decay = (float) Math.exp(-2.65D / Math.max(4, totalDurationTicks));
            currentEnergy *= decay;
        } else {
            currentEnergy *= 0.62F;
        }

        if (currentEnergy < 0.002F && prevEnergy < 0.002F) {
            reset();
        }
    }

    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        float multiplier = Mth.clamp(globalMultiplier, MIN_MULTIPLIER, MAX_MULTIPLIER);
        if (!enabled || multiplier <= 0.001F) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        if (currentEnergy <= 0.001F && prevEnergy <= 0.001F) {
            return;
        }

        if (mc.isPaused()) {
            event.setPitch(Mth.clamp(event.getPitch() + lastPitchOffset, -90.0F, 90.0F));
            event.setYaw(event.getYaw() + lastYawOffset);
            event.setRoll(event.getRoll() + lastRollOffset);
            return;
        }

        float partialTick = Mth.clamp((float) event.getPartialTick(), 0.0F, 1.0F);
        float env = Mth.lerp(partialTick, prevEnergy, currentEnergy);
        if (env <= 0.001F) {
            return;
        }

        float t = waveTimeTicks + partialTick;

        // 低频叠加正弦波：主震 (1.9 rad/tick) + 次级地鸣 (3.1 rad/tick)
        float primary = Mth.sin(t * 1.9F);
        float secondary = Mth.sin(t * 3.1F + 0.65F);

        float pitchWave = primary * 0.72F + secondary * 0.28F;
        float rollWave = rollPolarity * (Mth.sin(t * 1.9F + 1.15F) * 0.68F + Mth.sin(t * 3.1F + 2.05F) * 0.32F);
        float yawWave = rollPolarity * (Mth.sin(t * 1.9F + 2.25F) * 0.64F + Mth.sin(t * 3.1F + 0.35F) * 0.36F);

        // 平滑饱和曲线，确保超大体型叠加下振幅自然封顶，并按全局晃动程度设置线性缩放
        float strength = (float) Math.tanh(env / 1.95F) * multiplier;
        float maxAngle = MAX_ANGLE_DEG * Math.max(1.0F, multiplier);

        float pitchOffset = Mth.clamp(pitchWave * strength * MAX_PITCH_DEG, -maxAngle, maxAngle);
        float rollOffset = Mth.clamp(rollWave * strength * MAX_ROLL_DEG, -maxAngle, maxAngle);
        float yawOffset = Mth.clamp(yawWave * strength * MAX_YAW_DEG, -maxAngle, maxAngle);

        lastPitchOffset = pitchOffset;
        lastYawOffset = yawOffset;
        lastRollOffset = rollOffset;

        event.setPitch(Mth.clamp(event.getPitch() + pitchOffset, -90.0F, 90.0F));
        event.setYaw(event.getYaw() + yawOffset);
        event.setRoll(event.getRoll() + rollOffset);
    }
}
