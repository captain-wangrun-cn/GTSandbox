package work.wstudio.gtsandbox.command;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

import java.util.Comparator;
import java.util.Optional;

/**
 * 调试指令：
 * - /gtsandbox grab    让附近最近的巨大娘伸手抓起你
 * - /gtsandbox release 让巨大娘温柔把你放回地面
 * - /gtsandbox throw   让巨大娘把你轻轻抛出去
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public class ModCommands {

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("gtsandbox")
                .then(Commands.literal("grab").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    Optional<GiantessDummyEntity> nearest = findNearest(player);
                    if (nearest.isEmpty()) {
                        ctx.getSource().sendFailure(Component.literal("附近 48 格内没有巨大娘实体"));
                        return 0;
                    }
                    nearest.get().startGrabbing(player);
                    ctx.getSource().sendSuccess(() -> Component.literal("§e[GTSandbox] 已触发右臂 IK 抓取"), false);
                    return 1;
                }))
                .then(Commands.literal("release").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    Optional<GiantessDummyEntity> nearest = findNearest(player);
                    if (nearest.isEmpty()) {
                        ctx.getSource().sendFailure(Component.literal("附近 48 格内没有巨大娘实体"));
                        return 0;
                    }
                    nearest.get().startPlacingDown();
                    ctx.getSource().sendSuccess(() -> Component.literal("§a[GTSandbox] 正在温柔放下"), false);
                    return 1;
                }))
                .then(Commands.literal("throw").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    Optional<GiantessDummyEntity> nearest = findNearest(player);
                    if (nearest.isEmpty()) {
                        ctx.getSource().sendFailure(Component.literal("附近 48 格内没有巨大娘实体"));
                        return 0;
                    }
                    nearest.get().releaseImmediately(true);
                    ctx.getSource().sendSuccess(() -> Component.literal("§b[GTSandbox] 已抛出！"), false);
                    return 1;
                }))
        );
    }

    private static Optional<GiantessDummyEntity> findNearest(ServerPlayer player) {
        AABB searchBox = player.getBoundingBox().inflate(48.0D);
        return player.level().getEntitiesOfClass(GiantessDummyEntity.class, searchBox)
                .stream()
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)));
    }
}
