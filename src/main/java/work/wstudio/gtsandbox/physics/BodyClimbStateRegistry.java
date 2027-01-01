package work.wstudio.gtsandbox.physics;

import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 双端安全的玩家攀爬巨娘身体状态注册表（零客户端类引用）：
 * - 供 {@link GiantessObbCollisionManager} 在玩家攀爬时豁免普通站立叠推；
 * - 供客户端 {@code HumanoidModelClimbMixin} 驱动第三人称攀爬手脚交替动画；
 * - 供服务端在玩家攀爬时清零摔伤与滞空防踢计数，并同步给周围可见玩家。
 */
public final class BodyClimbStateRegistry {

    public record ClimbVisualState(
            boolean climbing,
            float phase,
            float surfaceYawDeg,
            float surfacePitchDeg,
            float moveIntensity,
            float lateralRatio,
            long lastUpdateMs
    ) {
        public static final ClimbVisualState IDLE = new ClimbVisualState(
                false, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0L);
    }

    private static final Map<UUID, ClimbVisualState> CLIENT_STATES = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> SERVER_CLIMBING_MS = new ConcurrentHashMap<>();
    /** 服务端退出攀爬/翻越后的短暂在途包豁免窗口（防止最后 1~2 帧移动包被服务端 OBB 截停触发 moved wrongly 拉回） */
    private static final Map<UUID, Long> SERVER_POST_CLIMB_GRACE_UNTIL_MS = new ConcurrentHashMap<>();
    private static final long POST_CLIMB_GRACE_MS = 280L;

    private BodyClimbStateRegistry() {
    }

    public static void setClientState(UUID playerUuid, boolean climbing, float phase, float surfaceYawDeg) {
        setClientState(playerUuid, climbing, phase, surfaceYawDeg, 0.0F, 0.0F, 0.0F);
    }

    public static void setClientState(
            UUID playerUuid,
            boolean climbing,
            float phase,
            float surfaceYawDeg,
            float surfacePitchDeg,
            float moveIntensity,
            float lateralRatio
    ) {
        if (!climbing) {
            CLIENT_STATES.remove(playerUuid);
        } else {
            CLIENT_STATES.put(playerUuid, new ClimbVisualState(
                    true,
                    phase,
                    surfaceYawDeg,
                    surfacePitchDeg,
                    moveIntensity,
                    lateralRatio,
                    System.currentTimeMillis()));
        }
    }

    public static void setServerClimbing(UUID playerUuid, boolean climbing) {
        long now = System.currentTimeMillis();
        if (!climbing) {
            if (SERVER_CLIMBING_MS.remove(playerUuid) != null) {
                SERVER_POST_CLIMB_GRACE_UNTIL_MS.put(playerUuid, now + POST_CLIMB_GRACE_MS);
            }
        } else {
            SERVER_CLIMBING_MS.put(playerUuid, now);
            SERVER_POST_CLIMB_GRACE_UNTIL_MS.remove(playerUuid);
        }
    }

    public static boolean isClimbing(Player player) {
        if (player == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (player.level().isClientSide) {
            ClimbVisualState st = CLIENT_STATES.get(player.getUUID());
            return st != null && st.climbing() && (now - st.lastUpdateMs()) < 1500L;
        } else {
            Long ts = SERVER_CLIMBING_MS.get(player.getUUID());
            return ts != null && (now - ts) < 1500L;
        }
    }

    /**
     * 碰撞解算豁免判定：客户端仅攀爬中豁免；服务端额外包含退出/翻越后 280ms 的在途包宽限期，
     * 防止客户端已翻越站上顶沿而在途旧包被服务端 OBB 挡停触发 {@code moved wrongly!} 强行拉回地面。
     */
    public static boolean isClimbCollisionExempt(Player player) {
        if (isClimbing(player)) {
            return true;
        }
        if (player == null || player.level().isClientSide) {
            return false;
        }
        Long until = SERVER_POST_CLIMB_GRACE_UNTIL_MS.get(player.getUUID());
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() <= until) {
            return true;
        }
        SERVER_POST_CLIMB_GRACE_UNTIL_MS.remove(player.getUUID());
        return false;
    }

    public static ClimbVisualState getClientState(Player player) {
        if (player == null) {
            return ClimbVisualState.IDLE;
        }
        ClimbVisualState st = CLIENT_STATES.get(player.getUUID());
        if (st == null || !st.climbing() || (System.currentTimeMillis() - st.lastUpdateMs()) >= 1500L) {
            return ClimbVisualState.IDLE;
        }
        return st;
    }

    public static void clearClient() {
        CLIENT_STATES.clear();
    }
}
