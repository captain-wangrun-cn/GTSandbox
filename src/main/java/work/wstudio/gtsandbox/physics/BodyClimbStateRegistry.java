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
            long lastUpdateMs
    ) {
        public static final ClimbVisualState IDLE = new ClimbVisualState(false, 0.0F, 0.0F, 0L);
    }

    private static final Map<UUID, ClimbVisualState> CLIENT_STATES = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> SERVER_CLIMBING_MS = new ConcurrentHashMap<>();

    private BodyClimbStateRegistry() {
    }

    public static void setClientState(UUID playerUuid, boolean climbing, float phase, float surfaceYawDeg) {
        if (!climbing) {
            CLIENT_STATES.remove(playerUuid);
        } else {
            CLIENT_STATES.put(playerUuid, new ClimbVisualState(true, phase, surfaceYawDeg, System.currentTimeMillis()));
        }
    }

    public static void setServerClimbing(UUID playerUuid, boolean climbing) {
        if (!climbing) {
            SERVER_CLIMBING_MS.remove(playerUuid);
        } else {
            SERVER_CLIMBING_MS.put(playerUuid, System.currentTimeMillis());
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
