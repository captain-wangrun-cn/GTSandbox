package work.wstudio.gtsandbox.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Config;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.ActionClipCatalog;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.entity.FootstepSafetyAvoidance;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.registry.ModSounds;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.StompDamageRules;
import work.wstudio.gtsandbox.world.StoryStateSavedData;

import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * 调试与躯体测试指令：
 * - /gtsandbox scale <倍数> 实时切换附近巨大娘的体型（1.5 ~ 500，即 3 格 ～ 1000 格破云泰坦高）
 * - /gtsandbox sound [倍率] 查询或调整脚步声传播与音量倍率（默认 1.0，范围 0.0 ~ 5.0，0 为静音）
 * - /gtsandbox follow       切换附近巨大娘是否主动跟随你（宏观粗网格寻路 + 涉水跨坡）
 * - /gtsandbox goto         让巨大娘大步走到你准星瞄准的位置（最长 600 格，便于上帝视角观察翻山跨海）
 * - /gtsandbox rush         下达压迫感大步奔袭指令（最长 800 格）
 * - /gtsandbox vision       开关真实头骨视锥视觉或查询当前视野/记忆实况
 * - /gtsandbox avoid        切换落脚点实体避让模式（cautious / ally / unconscious）
 * - /gtsandbox destroy      配置 5 级分帧地形破坏与真实脚印引擎（off/soft/footprint/collapse/cataclysm/budget/debris）
 * - /gtsandbox climb        尝试让巨大娘向附近高处台沿/坑沿执行双手撑地攀爬脱困
 * - /gtsandbox grab         让附近最近的巨大娘伸手抓起你
 * - /gtsandbox release      让巨大娘温柔把你放回地面
 * - /gtsandbox throw        让巨大娘把你轻轻抛出去
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public class ModCommands {

    private static final double SEARCH_RADIUS = 1500.0D;             // 查找最近巨大娘的半径（兼容 500x 远眺观景）
    private static final String MSG_NO_GIANTESS_KEY = "gtsandbox.command.no_giantess";

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("gtsandbox")
                .then(Commands.literal("scale")
                        .then(Commands.argument("value", FloatArgumentType.floatArg(
                                GiantessDummyEntity.MIN_SCALE, GiantessDummyEntity.MAX_SCALE))
                                .executes(ctx -> {
                                    float scale = FloatArgumentType.getFloat(ctx, "value");
                                    return executeOnNearest(ctx.getSource(), (player, giantess) -> {
                                        giantess.setGiantessScale(scale);
                                        int blocksHigh = Math.round(scale * 2.0F);
                                        ctx.getSource().sendSuccess(() -> Component.translatable(
                                                "gtsandbox.command.scale.set",
                                                fmt(scale, "%.1f"),
                                                String.valueOf(blocksHigh),
                                                fmt(giantess.getFootstepHearingRadiusBlocks(), "%.0f")), false);
                                        return 1;
                                    });
                                })))
                .then(Commands.literal("sound")
                        .executes(ctx -> executeOnNearest(ctx.getSource(), (player, giantess) -> {
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.sound.query",
                                    fmt(giantess.getFootstepSoundScale(), "%.2f"),
                                    fmt(giantess.getGiantessScale(), "%.1f"),
                                    fmt(giantess.getFootstepHearingRadiusBlocks(), "%.0f")), false);
                            return 1;
                        }))
                        .then(Commands.argument("multiplier", FloatArgumentType.floatArg(
                                GiantessDummyEntity.MIN_FOOTSTEP_SOUND_SCALE,
                                GiantessDummyEntity.MAX_FOOTSTEP_SOUND_SCALE))
                                .executes(ctx -> {
                                    float multiplier = FloatArgumentType.getFloat(ctx, "multiplier");
                                    return executeOnNearest(ctx.getSource(), (player, giantess) -> {
                                        giantess.setFootstepSoundScale(multiplier);
                                        if (multiplier <= 0.001F) {
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.translatable("gtsandbox.command.sound.muted"),
                                                    false);
                                        } else {
                                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                                    "gtsandbox.command.sound.set",
                                                    fmt(multiplier, "%.2f"),
                                                    fmt(giantess.getGiantessScale(), "%.1f"),
                                                    fmt(giantess.getFootstepHearingRadiusBlocks(), "%.0f")), false);
                                        }
                                        return 1;
                                    });
                                })))
                .then(Commands.literal("follow").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            boolean following = giantess.toggleFollowPlayer(player);
                            ctx.getSource().sendSuccess(() -> Component.translatable(following
                                    ? "gtsandbox.command.follow.on"
                                    : "gtsandbox.command.follow.off"), false);
                            return 1;
                        })))
                .then(Commands.literal("goto").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            HitResult hit = player.pick(600.0D, 0.0F, false);
                            Vec3 dest = hit.getLocation();
                            giantess.setCommandGotoTarget(dest);
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.goto",
                                    fmt(dest.x, "%.0f"),
                                    fmt(dest.y, "%.0f"),
                                    fmt(dest.z, "%.0f")), false);
                            return 1;
                        })))
                .then(Commands.literal("rush").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            HitResult hit = player.pick(800.0D, 0.0F, false);
                            Vec3 dest = hit.getLocation();
                            giantess.setCommandRushTarget(dest);
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.rush",
                                    fmt(dest.x, "%.0f"),
                                    fmt(dest.y, "%.0f"),
                                    fmt(dest.z, "%.0f")), false);
                            return 1;
                        })))
                .then(Commands.literal("pace")
                        .then(Commands.literal("auto")
                                .executes(ctx -> setPaceCmd(ctx.getSource(), GiantessDummyEntity.PACE_AUTO)))
                        .then(Commands.literal("walk")
                                .executes(ctx -> setPaceCmd(ctx.getSource(), GiantessDummyEntity.PACE_WALK)))
                        .then(Commands.literal("jog")
                                .executes(ctx -> setPaceCmd(ctx.getSource(), GiantessDummyEntity.PACE_JOG)))
                        .then(Commands.literal("sprint")
                                .executes(ctx -> setPaceCmd(ctx.getSource(), GiantessDummyEntity.PACE_STRIDE_RUN))))
                .then(Commands.literal("pose")
                        .then(Commands.literal("stand")
                                .executes(ctx -> setPostureCmd(ctx.getSource(), GiantessDummyEntity.POSTURE_STANDING)))
                        .then(Commands.literal("sit")
                                .executes(ctx -> setPostureCmd(ctx.getSource(), GiantessDummyEntity.POSTURE_SITTING)))
                        .then(Commands.literal("kneel")
                                .executes(ctx -> setPostureCmd(ctx.getSource(), GiantessDummyEntity.POSTURE_KNEELING)))
                        .then(Commands.literal("lie")
                                .executes(ctx -> setPostureCmd(ctx.getSource(), GiantessDummyEntity.POSTURE_LYING)))
                        .then(Commands.literal("sleep")
                                .executes(ctx -> setPostureCmd(ctx.getSource(),
                                        GiantessDummyEntity.POSTURE_CURL_SLEEP)))
                        .then(Commands.literal("clip")
                                .then(Commands.argument("clipId", StringArgumentType.greedyString())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                ActionClipCatalog.getAll().stream().map(ActionClip::id), builder))
                                        .executes(ctx -> playActionClipCmd(
                                                ctx.getSource(), StringArgumentType.getString(ctx, "clipId")))))
                        .then(Commands.literal("stop")
                                .executes(ctx -> stopActionClipCmd(ctx.getSource()))))
                .then(Commands.literal("shoulder").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.startPlacingOnShoulder(player);
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("gtsandbox.command.shoulder"), false);
                            return 1;
                        })))
                .then(Commands.literal("fx")
                        .then(Commands.literal("shake")
                                .then(Commands.literal("on").executes(ctx -> toggleFx(ctx.getSource(), "shake", true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "shake", false))))
                        .then(Commands.literal("particles")
                                .then(Commands.literal("on")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "particles", true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "particles", false))))
                        .then(Commands.literal("trample")
                                .then(Commands.literal("on")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "trample", true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "trample", false))))
                        .then(Commands.literal("destroy")
                                .then(Commands.literal("on")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "destroy", true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "destroy", false))))
                        .then(Commands.literal("protect")
                                .then(Commands.literal("on")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "protect", true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> toggleFx(ctx.getSource(), "protect", false)))))
                .then(Commands.literal("vision")
                        .executes(ctx -> executeOnNearest(ctx.getSource(), (player, giantess) -> {
                            GiantessVisionSystem vs = giantess.getVisionSystem();
                            Component stateComp = Component.translatable(GiantessVisionSystem.enabled
                                    ? "gtsandbox.command.vision.state_on"
                                    : "gtsandbox.command.vision.state_off");
                            Component ownerVisComp = Component.translatable(vs.isOwnerVisible()
                                    ? "gtsandbox.command.vision.owner_yes"
                                    : (vs.isOwnerRecentlyLost()
                                            ? "gtsandbox.command.vision.owner_lost"
                                            : "gtsandbox.command.vision.owner_no"));
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.vision.query",
                                    stateComp,
                                    String.valueOf(vs.getVisibleEntities().size()),
                                    String.valueOf(vs.getRememberedEntities().size()),
                                    ownerVisComp), false);
                            return 1;
                        }))
                        .then(Commands.literal("on").executes(ctx -> {
                            Config.setVisionSystemEnabled(true);
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("gtsandbox.command.vision.on"), false);
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(ctx -> {
                            Config.setVisionSystemEnabled(false);
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("gtsandbox.command.vision.off"), false);
                            return 1;
                        })))
                .then(Commands.literal("avoid")
                        .executes(ctx -> {
                            FootstepSafetyAvoidance.AvoidanceMode cur = FootstepSafetyAvoidance.globalMode;
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.avoid.query",
                                    Component.translatable(cur.getTranslationKey()),
                                    Component.translatable(cur.getDescriptionKey())), false);
                            return 1;
                        })
                        .then(Commands.literal("cautious").executes(ctx -> setAvoidCmd(
                                ctx.getSource(), FootstepSafetyAvoidance.AvoidanceMode.CAUTIOUS)))
                        .then(Commands.literal("ally").executes(ctx -> setAvoidCmd(
                                ctx.getSource(), FootstepSafetyAvoidance.AvoidanceMode.ALLY_ONLY)))
                        .then(Commands.literal("unconscious").executes(ctx -> setAvoidCmd(
                                ctx.getSource(), FootstepSafetyAvoidance.AvoidanceMode.UNCONSCIOUS))))
                .then(Commands.literal("destroy")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.destroy.prefix",
                                    GiantessDestructionEngine.formatSummaryComponent()), false);
                            return 1;
                        })
                        .then(Commands.literal("off").executes(ctx -> setDestroyLevelCmd(
                                ctx.getSource(), GiantessDestructionEngine.DestructionLevel.OFF)))
                        .then(Commands.literal("soft").executes(ctx -> setDestroyLevelCmd(
                                ctx.getSource(), GiantessDestructionEngine.DestructionLevel.SOFT)))
                        .then(Commands.literal("footprint").executes(ctx -> setDestroyLevelCmd(
                                ctx.getSource(), GiantessDestructionEngine.DestructionLevel.FOOTPRINT)))
                        .then(Commands.literal("collapse").executes(ctx -> setDestroyLevelCmd(
                                ctx.getSource(), GiantessDestructionEngine.DestructionLevel.COLLAPSE)))
                        .then(Commands.literal("cataclysm").executes(ctx -> setDestroyLevelCmd(
                                ctx.getSource(), GiantessDestructionEngine.DestructionLevel.CATACLYSM)))
                        .then(Commands.literal("budget")
                                .then(Commands.argument("blocksPerTick", IntegerArgumentType.integer(
                                        GiantessDestructionEngine.MIN_BLOCKS_PER_TICK,
                                        GiantessDestructionEngine.MAX_BLOCKS_PER_TICK))
                                        .executes(ctx -> {
                                            int budget = IntegerArgumentType.getInteger(ctx, "blocksPerTick");
                                            Config.setDestructionMaxBlocksPerTick(budget);
                                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                                    "gtsandbox.command.destroy.budget",
                                                    String.valueOf(budget)), false);
                                            return 1;
                                        })))
                        .then(Commands.literal("debris")
                                .then(Commands.literal("on").executes(ctx -> {
                                    Config.setDebrisEntitiesEnabled(true);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.destroy.debris_on"),
                                            false);
                                    return 1;
                                }))
                                .then(Commands.literal("off").executes(ctx -> {
                                    Config.setDebrisEntitiesEnabled(false);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.destroy.debris_off"),
                                            false);
                                    return 1;
                                })))
                        .then(Commands.literal("body")
                                .then(Commands.literal("on").executes(ctx -> {
                                    Config.setFullBodyDestructionEnabled(true);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.destroy.body_on"),
                                            false);
                                    return 1;
                                }))
                                .then(Commands.literal("off").executes(ctx -> {
                                    Config.setFullBodyDestructionEnabled(false);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.destroy.body_off"),
                                            false);
                                    return 1;
                                })))
                        .then(Commands.literal("directed")
                                .then(Commands.literal("global").executes(ctx -> {
                                    Config.setDirectedStompFollowGlobal(true);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.destroy.directed_global"),
                                            false);
                                    return 1;
                                }))
                                .then(Commands.literal("force").executes(ctx -> {
                                    Config.setDirectedStompFollowGlobal(false);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.destroy.directed_force"),
                                            false);
                                    return 1;
                                }))))
                .then(Commands.literal("stomp")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.stomp.prefix",
                                    StompDamageRules.formatSummaryComponent()), false);
                            return 1;
                        })
                        .then(Commands.literal("target").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    GiantessControllerItem.issueDirectedAttackFromLook(
                                            player, giantess, GiantessControllerItem.formatLabel(giantess),
                                            GiantessDirectedAttackController.MODE_STOMP_SINGLE, 320.0D);
                                    return 1;
                                })))
                        .then(Commands.literal("crush").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    GiantessControllerItem.issueDirectedAttackFromLook(
                                            player, giantess, GiantessControllerItem.formatLabel(giantess),
                                            GiantessDirectedAttackController.MODE_STOMP_MULTI, 320.0D);
                                    return 1;
                                })))
                        .then(Commands.literal("slam").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    GiantessControllerItem.issueDirectedAttackFromLook(
                                            player, giantess, GiantessControllerItem.formatLabel(giantess),
                                            GiantessDirectedAttackController.MODE_PALM_SLAM, 320.0D);
                                    return 1;
                                })))
                        .then(Commands.literal("all")
                                .then(Commands.literal("on").executes(ctx -> toggleStompAll(ctx.getSource(), true)))
                                .then(Commands.literal("off").executes(ctx -> toggleStompAll(ctx.getSource(), false))))
                        .then(Commands.literal("owner")
                                .then(Commands.literal("on").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.OWNER, true)))
                                .then(Commands.literal("off").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.OWNER, false))))
                        .then(Commands.literal("friendly")
                                .then(Commands.literal("on").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.FRIENDLY, true)))
                                .then(Commands.literal("off").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.FRIENDLY, false))))
                        .then(Commands.literal("neutral")
                                .then(Commands.literal("on").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.NEUTRAL, true)))
                                .then(Commands.literal("off").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.NEUTRAL, false))))
                        .then(Commands.literal("hostile")
                                .then(Commands.literal("on").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.HOSTILE, true)))
                                .then(Commands.literal("off").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.HOSTILE, false))))
                        .then(Commands.literal("players")
                                .then(Commands.literal("on").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.OTHER_PLAYER, true)))
                                .then(Commands.literal("off").executes(ctx -> toggleStompCategory(
                                        ctx.getSource(), StompDamageRules.Category.OTHER_PLAYER, false))))
                        .then(Commands.literal("multiplier")
                                .executes(ctx -> {
                                    ctx.getSource().sendSuccess(() -> Component.translatable(
                                            "gtsandbox.command.stomp.multiplier_query",
                                            fmt(StompDamageRules.damageMultiplier, "%.2f")), false);
                                    return 1;
                                })
                                .then(Commands.argument("value", FloatArgumentType.floatArg(
                                        StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                                        StompDamageRules.MAX_DAMAGE_MULTIPLIER))
                                        .executes(ctx -> {
                                            float value = FloatArgumentType.getFloat(ctx, "value");
                                            Config.setStompDamageMultiplier(value);
                                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                                    "gtsandbox.command.stomp.multiplier_set",
                                                    fmt(StompDamageRules.damageMultiplier, "%.2f")), false);
                                            return 1;
                                        }))))
                .then(Commands.literal("owner")
                        .executes(ctx -> executeOnNearest(ctx.getSource(), (player, giantess) -> {
                            UUID ownerId = giantess.getOwnerUuid();
                            if (ownerId == null) {
                                ctx.getSource().sendSuccess(
                                        () -> Component.translatable("gtsandbox.command.owner.none"), false);
                            } else if (ownerId.equals(player.getUUID())) {
                                ctx.getSource().sendSuccess(
                                        () -> Component.translatable("gtsandbox.command.owner.self"), false);
                            } else {
                                ServerPlayer onlineOwner = ctx.getSource().getServer().getPlayerList().getPlayer(ownerId);
                                String ownerText = onlineOwner != null
                                        ? onlineOwner.getGameProfile().getName()
                                        : ownerId.toString();
                                ctx.getSource().sendSuccess(() -> Component.translatable(
                                        "gtsandbox.command.owner.other", ownerText), false);
                            }
                            return 1;
                        }))
                        .then(Commands.literal("claim").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    if (giantess.hasOwner() && !giantess.isOwner(player)
                                            && !ctx.getSource().hasPermission(2)) {
                                        ctx.getSource().sendFailure(
                                                Component.translatable("gtsandbox.command.owner.claim_denied"));
                                        return 0;
                                    }
                                    giantess.setOwnerUuid(player.getUUID());
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.owner.claimed"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("clear").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    if (giantess.hasOwner() && !giantess.isOwner(player)
                                            && !ctx.getSource().hasPermission(2)) {
                                        ctx.getSource().sendFailure(
                                                Component.translatable("gtsandbox.command.owner.clear_denied"));
                                        return 0;
                                    }
                                    giantess.setOwnerUuid(null);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("gtsandbox.command.owner.cleared"), false);
                                    return 1;
                                }))))
                .then(Commands.literal("climb").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            if (giantess.tryStartMantleClimb(giantess.yBodyRot)) {
                                ctx.getSource().sendSuccess(
                                        () -> Component.translatable("gtsandbox.command.climb.ok"), false);
                                return 1;
                            }
                            ctx.getSource().sendFailure(
                                    Component.translatable("gtsandbox.command.climb.fail"));
                            return 0;
                        })))
                .then(Commands.literal("grab").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.startGrabbing(player);
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("gtsandbox.command.grab"), false);
                            return 1;
                        })))
                .then(Commands.literal("release").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.startPlacingDown();
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("gtsandbox.command.release"), false);
                            return 1;
                        })))
                .then(Commands.literal("throw").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.releaseImmediately(true);
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("gtsandbox.command.throw"), false);
                            return 1;
                        })))
                .then(Commands.literal("model")
                        .then(Commands.literal("dummy").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setModelPreset(GiantessDummyEntity.MODEL_DUMMY);
                                    ctx.getSource().sendSuccess(() -> Component.translatable(
                                            "gtsandbox.command.model.switched",
                                            GiantessModelCatalog.getDisplayNameComponent(
                                                    GiantessDummyEntity.MODEL_DUMMY)), false);
                                    return 1;
                                })))
                        .then(Commands.literal("set")
                                .then(Commands.argument("modelId", StringArgumentType.greedyString())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                GiantessModelCatalog.getAllModelIds(), builder))
                                        .executes(ctx -> {
                                            String rawId = StringArgumentType.getString(ctx, "modelId");
                                            return executeOnNearest(ctx.getSource(), (player, giantess) -> {
                                                String normalized = GiantessModelCatalog.normalizeModelId(rawId);
                                                giantess.setModelPreset(normalized);
                                                ctx.getSource().sendSuccess(() -> Component.translatable(
                                                        "gtsandbox.command.model.set",
                                                        GiantessModelCatalog.getDisplayNameComponent(normalized),
                                                        normalized), false);
                                                return 1;
                                            });
                                        }))))
                .then(Commands.literal("story")
                        .then(Commands.literal("lock").executes(ctx -> {
                            StoryStateSavedData.get(ctx.getSource().getLevel()).setStoryLocked(true);
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.story.locked"), false);
                            return 1;
                        }))
                        .then(Commands.literal("unlock").executes(ctx -> {
                            StoryStateSavedData.get(ctx.getSource().getLevel()).setStoryLocked(false);
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.story.unlocked"), false);
                            return 1;
                        }))
                        .then(Commands.literal("mark").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setStoryProtagonist(true);
                                    ctx.getSource().sendSuccess(() -> Component.translatable(
                                            "gtsandbox.command.story.marked"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("unmark").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setStoryProtagonist(false);
                                    ctx.getSource().sendSuccess(() -> Component.translatable(
                                            "gtsandbox.command.story.unmarked"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("status").executes(ctx -> {
                            boolean locked = StoryStateSavedData.isStoryLocked(ctx.getSource().getLevel());
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    locked ? "gtsandbox.command.story.status_locked"
                                            : "gtsandbox.command.story.status_unlocked"), false);
                            return 1;
                        })))
                .then(Commands.literal("incapacitate").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.triggerIncapacitated(true);
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.survival.incapacitated"), false);
                            return 1;
                        })))
                .then(Commands.literal("revive").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.reviveFromIncapacitated(player);
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "gtsandbox.command.survival.revived"), false);
                            return 1;
                        })))
                .then(Commands.literal("voice")
                        .then(Commands.argument("soundKey", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        ModSounds.getAllShalinSoundKeys(), builder))
                                .executes(ctx -> playTestVoice(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "soundKey"),
                                        -1.0F))
                                .then(Commands.argument("scale", FloatArgumentType.floatArg(1.0F, 500.0F))
                                        .executes(ctx -> playTestVoice(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "soundKey"),
                                                FloatArgumentType.getFloat(ctx, "scale"))))))
        );
    }

    private static int playTestVoice(CommandSourceStack source, String soundKey, float scaleOverride)
            throws CommandSyntaxException {
        SoundEvent sound = ModSounds.findShalinSound(soundKey);
        if (sound == null) {
            source.sendFailure(Component.translatable("gtsandbox.command.voice.unknown", soundKey));
            return 0;
        }
        ServerPlayer player = source.getPlayerOrException();
        Optional<GiantessDummyEntity> nearest = findNearest(player);
        double x = nearest.map(GiantessDummyEntity::getX).orElse(player.getX());
        double y = nearest.map(GiantessDummyEntity::getEyeY).orElse(player.getEyeY());
        double z = nearest.map(GiantessDummyEntity::getZ).orElse(player.getZ());
        float effectiveScale = scaleOverride > 0.0F
                ? scaleOverride
                : nearest.map(GiantessDummyEntity::getGiantessScale).orElse(10.0F);
        GiantessSoundResolver.playVoiceScaled(
                source.getLevel(), sound, x, y, z, 1.0F, 1.0F, effectiveScale);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.voice.played",
                soundKey,
                fmt(effectiveScale, "%.1f")), false);
        return 1;
    }

    /**
     * 统一解析执行者玩家并定位 320 格内最近的巨大娘实体，避免各子指令重复样板代码。
     */
    private static int executeOnNearest(
            CommandSourceStack source,
            BiFunction<ServerPlayer, GiantessDummyEntity, Integer> action) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Optional<GiantessDummyEntity> nearest = findNearest(player);
        if (nearest.isEmpty()) {
            source.sendFailure(Component.translatable(MSG_NO_GIANTESS_KEY));
            return 0;
        }
        return action.apply(player, nearest.get());
    }

    private static int toggleFx(CommandSourceStack source, String key, boolean on) {
        String labelKey = switch (key) {
            case "shake" -> {
                Config.setCameraShakeEnabled(on);
                yield "gtsandbox.command.fx.shake";
            }
            case "particles" -> {
                Config.setStompParticlesEnabled(on);
                yield "gtsandbox.command.fx.particles";
            }
            case "trample" -> {
                Config.setFoliageTrampleEnabled(on);
                yield "gtsandbox.command.fx.trample";
            }
            case "destroy" -> {
                Config.setHeavyDestructionEnabled(on);
                yield "gtsandbox.command.fx.destroy";
            }
            case "protect" -> {
                Config.setProtectBuildings(on);
                yield "gtsandbox.command.fx.protect";
            }
            default -> key;
        };
        source.sendSuccess(() -> Component.translatable(
                on ? "gtsandbox.command.fx.toggled_on" : "gtsandbox.command.fx.toggled_off",
                Component.translatable(labelKey)), false);
        return 1;
    }

    private static int toggleStompAll(CommandSourceStack source, boolean on) {
        Config.setStompDamageEnabled(on);
        source.sendSuccess(() -> Component.translatable(on
                ? "gtsandbox.command.stomp.all_on"
                : "gtsandbox.command.stomp.all_off"), false);
        return 1;
    }

    private static int setAvoidCmd(CommandSourceStack source, FootstepSafetyAvoidance.AvoidanceMode mode) {
        Config.setFootstepAvoidanceMode(mode);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.avoid.set",
                Component.translatable(mode.getTranslationKey()),
                Component.translatable(mode.getDescriptionKey())), false);
        return 1;
    }

    private static int setDestroyLevelCmd(
            CommandSourceStack source,
            GiantessDestructionEngine.DestructionLevel level
    ) {
        Config.setDestructionLevel(level);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.destroy.set",
                Component.translatable(level.getTranslationKey()),
                Component.translatable(level.getDescriptionKey())), false);
        return 1;
    }

    private static int toggleStompCategory(
            CommandSourceStack source,
            StompDamageRules.Category category,
            boolean on
    ) {
        Config.setStompDamageCategory(category, on);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.stomp.category",
                Component.translatable(category.getTranslationKey()),
                Component.translatable(on
                        ? "gtsandbox.command.stomp.state_on"
                        : "gtsandbox.command.stomp.state_off")), false);
        return 1;
    }

    private static int setPostureCmd(CommandSourceStack source, int posture) {
        try {
            return executeOnNearest(source, (player, giantess) -> {
                giantess.setPosture(posture);
                source.sendSuccess(() -> Component.translatable(
                        "gtsandbox.command.posture.set",
                        Component.translatable(
                                work.wstudio.gtsandbox.entity.GiantessPostureController
                                        .getTranslationKey(posture))), false);
                return 1;
            });
        } catch (CommandSyntaxException ex) {
            source.sendFailure(Component.translatable("gtsandbox.command.player_only"));
            return 0;
        }
    }

    private static int playActionClipCmd(CommandSourceStack source, String clipId) {
        try {
            return executeOnNearest(source, (player, giantess) -> {
                ActionClip clip = ActionClipCatalog.get(clipId);
                if (clip == null) {
                    source.sendFailure(Component.literal("§c[GTSandbox] 未找到动作片段：" + clipId));
                    return 0;
                }
                giantess.getActionPlayer().playClip(clip, clip.loop(), false);
                source.sendSuccess(() -> Component.literal(
                        "§d[GTSandbox] 已播放动作：" + clip.displayName() + " §7(" + clip.id() + ")"), false);
                return 1;
            });
        } catch (CommandSyntaxException ex) {
            source.sendFailure(Component.translatable("gtsandbox.command.player_only"));
            return 0;
        }
    }

    private static int stopActionClipCmd(CommandSourceStack source) {
        try {
            return executeOnNearest(source, (player, giantess) -> {
                giantess.getActionPlayer().stop(true);
                giantess.getActionPlayer().setPoseStudioFrozen(false);
                source.sendSuccess(() -> Component.literal("§a[GTSandbox] 已停止当前动作并恢复自然行为"), false);
                return 1;
            });
        } catch (CommandSyntaxException ex) {
            source.sendFailure(Component.translatable("gtsandbox.command.player_only"));
            return 0;
        }
    }

    private static int setPaceCmd(CommandSourceStack source, int paceMode) {
        try {
            return executeOnNearest(source, (player, giantess) -> {
                giantess.setPaceMode(paceMode);
                source.sendSuccess(() -> Component.translatable(
                        "gtsandbox.command.pace.set",
                        Component.translatable(GiantessDummyEntity.getPaceModeTranslationKey(paceMode))), false);
                return 1;
            });
        } catch (CommandSyntaxException ex) {
            source.sendFailure(Component.translatable("gtsandbox.command.player_only"));
            return 0;
        }
    }

    private static String fmt(double value, String format) {
        return String.format(Locale.ROOT, format, value);
    }

    private static Optional<GiantessDummyEntity> findNearest(ServerPlayer player) {
        AABB searchBox = player.getBoundingBox().inflate(SEARCH_RADIUS);
        return player.level().getEntitiesOfClass(GiantessDummyEntity.class, searchBox)
                .stream()
                .min(Comparator.comparingDouble(entity -> entity.distanceToSqr(player)));
    }
}
