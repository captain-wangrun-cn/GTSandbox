package work.wstudio.gtsandbox.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import work.wstudio.gtsandbox.client.gui.GiantessControlScreen;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.GiantessPhysicsEvents;

/**
 * 仅客户端执行的网络包处理器，确保服务端永不加载任何 net.minecraft.client.* 类。
 */
public final class ClientPacketHandler {

    private ClientPacketHandler() {
    }

    public static void handleGiantessList(ModNetwork.S2CGiantessListPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof GiantessControlScreen existing) {
            existing.updateSnapshot(msg.summaries(), msg.selectedUuid(), msg.quickMode(),
                    msg.throwFallDamage(), msg.stompRules(),
                    msg.visionEnabled(), msg.avoidanceModeId(),
                    msg.destructionLevelId(), msg.fullBodyDestruction(),
                    msg.directedStompFollowGlobal(), msg.protectBuildings(),
                    msg.survivalMode());
        } else if (msg.openGui()) {
            mc.setScreen(new GiantessControlScreen(
                    msg.summaries(), msg.selectedUuid(), msg.quickMode(),
                    msg.throwFallDamage(), msg.stompRules(),
                    msg.visionEnabled(), msg.avoidanceModeId(),
                    msg.destructionLevelId(), msg.fullBodyDestruction(),
                    msg.directedStompFollowGlobal(), msg.protectBuildings(),
                    msg.survivalMode()));
        }
    }

    public static void handleThrowLaunch(ModNetwork.S2CThrowLaunchPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        // 若玩家正处于创造悬停飞行态，抛出瞬间临时关闭悬停（随时可再双击空格恢复飞行），
        // 避免创造飞行 0.6/tick 超强空气阻尼把抛射初速度瞬间刹死！
        if (player.getAbilities().flying) {
            player.getAbilities().flying = false;
            player.onUpdateAbilities();
        }
        // 先授予 1200ms 巨娘自身 OBB 碰撞豁免（覆盖 100x~500x 抡圆挥臂收势），再立刻设置起飞点、初速度与自适应弹道参数！
        GiantessObbCollisionManager.grantThrowGrace(player, msg.giantessEntityId(), 1200L);
        Vec3 launchVel = new Vec3(msg.vx(), msg.vy(), msg.vz());
        GiantessPhysicsEvents.BallisticProfile profile = new GiantessPhysicsEvents.BallisticProfile(
                msg.horizDrag(), msg.effectiveGravity(), msg.vertDrag(), msg.ballisticTicks());
        player.setPos(msg.x(), msg.y(), msg.z());
        player.setDeltaMovement(launchVel);
        player.setOnGround(false);
        player.fallDistance = 0.0F;
        GiantessPhysicsEvents.activateBallisticFlight(player, profile, launchVel);
    }

    public static void handleArmPlaceGrace(ModNetwork.S2CArmPlaceGracePacket msg) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || msg.durationTicks() <= 0) {
            return;
        }
        GiantessObbCollisionManager.grantArmPlaceGrace(
                player, msg.giantessEntityId(), msg.durationTicks() * 50L, msg.fullBody());
    }
}
