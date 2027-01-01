package work.wstudio.gtsandbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 玩家攀爬巨娘身体时的第三人称曲面贴合渲染器（纯客户端）：
 * <ul>
 *   <li>对每名攀爬玩家维护帧间连续插值的 {@link RenderClimbPose}，消除 20 TPS 离散顿挫，并实现进出攀爬丝滑淡入淡出；</li>
 *   <li>在 {@link RenderPlayerEvent.Pre} 中绕胸腹中心按表面倾角倾斜整个玩家模型，使玩家顺着巨娘腿部、裙摆、胸口、后背与挑檐的真实弧度贴面爬行；</li>
 *   <li>在 {@link RenderPlayerEvent.Post} 中严格配对出栈，绝不污染后续渲染矩阵。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessBodyClimbRenderHandler {

    /**
     * 单帧平滑后的攀爬渲染姿态（供 {@code HumanoidModelClimbMixin} 与矩阵倾斜共用）。
     */
    public record RenderClimbPose(
            float blend,
            float phase,
            float surfaceYawDeg,
            float surfacePitchDeg,
            float moveIntensity,
            float lateralRatio
    ) {
    }

    private static final class SmoothedState {
        float blend = 0.0F;
        float phase = 0.0F;
        float surfaceYawDeg = 0.0F;
        float surfacePitchDeg = 0.0F;
        float moveIntensity = 0.0F;
        float lateralRatio = 0.0F;
        long lastFrameNs = 0L;
        boolean initialized = false;
    }

    private static final Map<UUID, SmoothedState> RENDER_STATES = new HashMap<>();
    private static final Set<UUID> PUSHED_IN_FRAME = new HashSet<>();

    private GiantessBodyClimbRenderHandler() {
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        RENDER_STATES.clear();
        PUSHED_IN_FRAME.clear();
    }

    /**
     * 获取指定玩家当前帧的平滑攀爬渲染姿态（未处于攀爬或已淡出时返回 {@code null}）。
     */
    @Nullable
    public static RenderClimbPose getRenderPose(Player player) {
        if (player == null) {
            return null;
        }
        SmoothedState st = RENDER_STATES.get(player.getUUID());
        if (st == null || st.blend <= 0.005F) {
            return null;
        }
        return new RenderClimbPose(
                st.blend,
                st.phase,
                st.surfaceYawDeg,
                st.surfacePitchDeg,
                st.moveIntensity,
                st.lateralRatio);
    }

    @SubscribeEvent
    public static void onRenderPlayerPre(RenderPlayerEvent.Pre event) {
        Player player = event.getEntity();
        UUID uuid = player.getUUID();
        PUSHED_IN_FRAME.remove(uuid);

        BodyClimbStateRegistry.ClimbVisualState raw = BodyClimbStateRegistry.getClientState(player);
        SmoothedState st = RENDER_STATES.get(uuid);
        if (!raw.climbing() && st == null) {
            return;
        }

        long nowNs = System.nanoTime();
        if (st == null) {
            st = new SmoothedState();
            st.lastFrameNs = nowNs;
            RENDER_STATES.put(uuid, st);
        }

        float dt = (nowNs - st.lastFrameNs) * 1.0E-9F;
        st.lastFrameNs = nowNs;
        dt = Mth.clamp(dt, 0.001F, 0.08F);

        if (raw.climbing()) {
            if (!st.initialized) {
                st.initialized = true;
                st.phase = raw.phase();
                st.surfaceYawDeg = raw.surfaceYawDeg();
                st.surfacePitchDeg = raw.surfacePitchDeg();
                st.moveIntensity = raw.moveIntensity();
                st.lateralRatio = raw.lateralRatio();
            } else {
                float posRate = 1.0F - (float) Math.exp(-16.0D * dt);
                float rotRate = 1.0F - (float) Math.exp(-14.0D * dt);
                st.phase = Mth.lerp(posRate, st.phase, raw.phase());
                st.surfaceYawDeg = lerpAngleDeg(st.surfaceYawDeg, raw.surfaceYawDeg(), rotRate);
                st.surfacePitchDeg = Mth.lerp(rotRate, st.surfacePitchDeg, raw.surfacePitchDeg());
                st.moveIntensity = Mth.lerp(posRate, st.moveIntensity, raw.moveIntensity());
                st.lateralRatio = Mth.lerp(posRate, st.lateralRatio, raw.lateralRatio());
            }
            float blendRate = 1.0F - (float) Math.exp(-14.0D * dt);
            st.blend = Mth.lerp(blendRate, st.blend, 1.0F);
        } else {
            float fadeRate = 1.0F - (float) Math.exp(-16.0D * dt);
            st.blend = Mth.lerp(fadeRate, st.blend, 0.0F);
            st.moveIntensity = Mth.lerp(fadeRate, st.moveIntensity, 0.0F);
            if (st.blend <= 0.005F) {
                RENDER_STATES.remove(uuid);
                return;
            }
        }

        if (st.blend <= 0.005F) {
            return;
        }

        // 对非本地联机玩家也在渲染端平滑对齐躯干朝向，确保始终面向巨娘表面爬行
        if (raw.climbing() && !player.isLocalPlayer()) {
            float alignRate = 1.0F - (float) Math.exp(-14.0D * dt);
            player.yBodyRot = lerpAngleDeg(player.yBodyRot, st.surfaceYawDeg, alignRate);
            player.yBodyRotO = player.yBodyRot;
        }

        // 1. 计算面向壁面的水平单位向量 intoWall 及水平左轴 wallLeft（右手系绕 wallLeft 正转 = 头顶朝 wall 前倾）
        Vec3 intoWall = Vec3.directionFromRotation(0.0F, st.surfaceYawDeg);
        double leftX = intoWall.z;
        double leftZ = -intoWall.x;
        double leftLen = Math.hypot(leftX, leftZ);
        if (leftLen < 1.0E-4D) {
            return;
        }
        float axisX = (float) (leftX / leftLen);
        float axisZ = (float) (leftZ / leftLen);

        // 2. 表面倾角叠加轻微贴壁前倾（+5°）与重心起伏，让身体顺着曲面弧度牢牢贴合
        float targetPitchDeg = st.surfacePitchDeg + 5.0F;
        float pitchRad = targetPitchDeg * Mth.DEG_TO_RAD * st.blend;
        float climbBob = Mth.sin(st.phase * 2.0F) * 0.026F * st.moveIntensity * st.blend;
        double surfaceHug = (0.06D + Math.max(0.0D, Math.sin(pitchRad)) * 0.07D) * st.blend;
        double pivotY = player.getBbHeight() * 0.50D;

        PoseStack poseStack = event.getPoseStack();
        poseStack.pushPose();
        PUSHED_IN_FRAME.add(uuid);

        poseStack.translate(intoWall.x * surfaceHug, pivotY + climbBob, intoWall.z * surfaceHug);
        poseStack.mulPose(new Quaternionf().fromAxisAngleRad(axisX, 0.0F, axisZ, pitchRad));
        poseStack.translate(0.0D, -pivotY, 0.0D);
    }

    @SubscribeEvent
    public static void onRenderPlayerPost(RenderPlayerEvent.Post event) {
        UUID uuid = event.getEntity().getUUID();
        if (PUSHED_IN_FRAME.remove(uuid)) {
            event.getPoseStack().popPose();
        }
    }

    private static float lerpAngleDeg(float current, float target, float t) {
        float delta = Mth.wrapDegrees(target - current);
        return current + delta * t;
    }
}
