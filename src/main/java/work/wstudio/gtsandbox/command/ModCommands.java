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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Config;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.FootstepSafetyAvoidance;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.StompDamageRules;

import java.util.Comparator;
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
    private static final String MSG_NO_GIANTESS = "附近 1500 格内没有巨大娘实体";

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
                                        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                                "§d[GTSandbox] 体型已调整为 %.1fx（约 %d 格高，脚步声半径约 %.0f 格）",
                                                scale, blocksHigh, giantess.getFootstepHearingRadiusBlocks())), false);
                                        return 1;
                                    });
                                })))
                .then(Commands.literal("sound")
                        .executes(ctx -> executeOnNearest(ctx.getSource(), (player, giantess) -> {
                            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                    "§e[GTSandbox] 当前脚步声倍率 %.2fx（当前 %.1fx 体型下有效可闻半径约 %.0f 格，默认 1.0）",
                                    giantess.getFootstepSoundScale(),
                                    giantess.getGiantessScale(),
                                    giantess.getFootstepHearingRadiusBlocks())), false);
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
                                                    () -> Component.literal("§7[GTSandbox] 已将脚步声静音"), false);
                                        } else {
                                            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                                    "§a[GTSandbox] 脚步声倍率已调整为 %.2fx（当前 %.1fx 体型下可闻半径约 %.0f 格）",
                                                    multiplier,
                                                    giantess.getGiantessScale(),
                                                    giantess.getFootstepHearingRadiusBlocks())), false);
                                        }
                                        return 1;
                                    });
                                })))
                .then(Commands.literal("follow").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            boolean following = giantess.toggleFollowPlayer(player);
                            ctx.getSource().sendSuccess(() -> Component.literal(following
                                    ? "§a[GTSandbox] 已开启宏观跟随（涉水跨坡模式）"
                                    : "§7[GTSandbox] 已关闭跟随模式"), false);
                            return 1;
                        })))
                .then(Commands.literal("goto").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            HitResult hit = player.pick(600.0D, 0.0F, false);
                            Vec3 dest = hit.getLocation();
                            giantess.setCommandGotoTarget(dest);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    String.format("§b[GTSandbox] 正在前往 (%.0f, %.0f, %.0f)",
                                            dest.x, dest.y, dest.z)), false);
                            return 1;
                        })))
                .then(Commands.literal("rush").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            HitResult hit = player.pick(800.0D, 0.0F, false);
                            Vec3 dest = hit.getLocation();
                            giantess.setCommandRushTarget(dest);
                            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                    "§6[GTSandbox] 已下达压迫感大步奔袭指令 -> (%.0f, %.0f, %.0f)（抵达后自动恢复日常模式）",
                                    dest.x, dest.y, dest.z)), false);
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
                                        GiantessDummyEntity.POSTURE_CURL_SLEEP))))
                .then(Commands.literal("shoulder").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.startPlacingOnShoulder(player);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§d[GTSandbox] 正在将你温柔放到肩膀上（非骑乘，可自由活动）"), false);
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
                            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                    "§b[GTSandbox][视觉] 状态：%s | 当前可见实体：%d | 记忆实体：%d | 主人可见：%s",
                                    GiantessVisionSystem.enabled ? "§a开启（真实头骨视锥）" : "§7关闭",
                                    vs.getVisibleEntities().size(),
                                    vs.getRememberedEntities().size(),
                                    vs.isOwnerVisible() ? "§a是" : (vs.isOwnerRecentlyLost() ? "§e刚丢失在找你" : "§7否"))), false);
                            return 1;
                        }))
                        .then(Commands.literal("on").executes(ctx -> {
                            Config.setVisionSystemEnabled(true);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§a[GTSandbox][视觉] 真实头骨视锥视觉已开启（F3+B 可查看梯台视锥线框）"), false);
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(ctx -> {
                            Config.setVisionSystemEnabled(false);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§7[GTSandbox][视觉] 真实视觉已关闭（回退旧全图雷达注视）"), false);
                            return 1;
                        })))
                .then(Commands.literal("avoid")
                        .executes(ctx -> {
                            FootstepSafetyAvoidance.AvoidanceMode cur = FootstepSafetyAvoidance.globalMode;
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§b[GTSandbox][避让] 当前模式：" + cur.getDisplayName()
                                            + " §7（" + cur.getDescription() + "）"), false);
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
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§6[GTSandbox][破坏] " + GiantessDestructionEngine.formatSummary()), false);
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
                                            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                                    "§6[GTSandbox][破坏] 每 tick 分帧破坏预算已设为 %d 格", budget)), false);
                                            return 1;
                                        })))
                        .then(Commands.literal("debris")
                                .then(Commands.literal("on").executes(ctx -> {
                                    Config.setDebrisEntitiesEnabled(true);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§6[GTSandbox][破坏] 崩塌飞溅碎块已开启"), false);
                                    return 1;
                                }))
                                .then(Commands.literal("off").executes(ctx -> {
                                    Config.setDebrisEntitiesEnabled(false);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§7[GTSandbox][破坏] 崩塌飞溅碎块已关闭"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("body")
                                .then(Commands.literal("on").executes(ctx -> {
                                    Config.setFullBodyDestructionEnabled(true);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§6[GTSandbox][破坏] 全身破坏扩展已开启（全身 OBB 扫掠 / 姿态压痕 / 攀爬抓岩 / 高空重坠）"), false);
                                    return 1;
                                }))
                                .then(Commands.literal("off").executes(ctx -> {
                                    Config.setFullBodyDestructionEnabled(false);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§7[GTSandbox][破坏] 全身破坏扩展已关闭（仅保留脚印破坏）"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("directed")
                                .then(Commands.literal("global").executes(ctx -> {
                                    Config.setDirectedStompFollowGlobal(true);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§b[GTSandbox][破坏] 定点重踏/连踩/掌拍已设为：沿用全局破坏等级与建筑保护"), false);
                                    return 1;
                                }))
                                .then(Commands.literal("force").executes(ctx -> {
                                    Config.setDirectedStompFollowGlobal(false);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§c[GTSandbox][破坏] 定点重踏/连踩/掌拍已设为：强力拆迁（无视日常建筑保护与低档位）"), false);
                                    return 1;
                                }))))
                .then(Commands.literal("stomp")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§b[GTSandbox] 踩踏伤害 -> " + StompDamageRules.formatSummary()), false);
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
                                    ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                            "§b[GTSandbox] 当前踩踏伤害倍率：%.2fx（默认 1.0，范围 0.0 ~ 5.0）",
                                            StompDamageRules.damageMultiplier)), false);
                                    return 1;
                                })
                                .then(Commands.argument("value", FloatArgumentType.floatArg(
                                        StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                                        StompDamageRules.MAX_DAMAGE_MULTIPLIER))
                                        .executes(ctx -> {
                                            float value = FloatArgumentType.getFloat(ctx, "value");
                                            Config.setStompDamageMultiplier(value);
                                            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                                                    "§b[GTSandbox] 踩踏伤害倍率已设为 %.2fx",
                                                    StompDamageRules.damageMultiplier)), false);
                                            return 1;
                                        }))))
                .then(Commands.literal("owner")
                        .executes(ctx -> executeOnNearest(ctx.getSource(), (player, giantess) -> {
                            UUID ownerId = giantess.getOwnerUuid();
                            if (ownerId == null) {
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                        "§7[GTSandbox] 当前巨大娘尚未绑定主人（可用 /gtsandbox owner claim 认领）"), false);
                            } else if (ownerId.equals(player.getUUID())) {
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                        "§a[GTSandbox] 你是当前巨大娘的主人"), false);
                            } else {
                                ServerPlayer onlineOwner = ctx.getSource().getServer().getPlayerList().getPlayer(ownerId);
                                String ownerText = onlineOwner != null
                                        ? onlineOwner.getGameProfile().getName()
                                        : ownerId.toString();
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                        "§b[GTSandbox] 当前巨大娘的主人：" + ownerText), false);
                            }
                            return 1;
                        }))
                        .then(Commands.literal("claim").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    if (giantess.hasOwner() && !giantess.isOwner(player)
                                            && !ctx.getSource().hasPermission(2)) {
                                        ctx.getSource().sendFailure(Component.literal("该巨大娘已绑定其他主人（需 OP 权限转让）"));
                                        return 0;
                                    }
                                    giantess.setOwnerUuid(player.getUUID());
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§a[GTSandbox] 已将你设为当前巨大娘的主人"), false);
                                    return 1;
                                })))
                        .then(Commands.literal("clear").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    if (giantess.hasOwner() && !giantess.isOwner(player)
                                            && !ctx.getSource().hasPermission(2)) {
                                        ctx.getSource().sendFailure(Component.literal("仅主人或 OP 可清除绑定"));
                                        return 0;
                                    }
                                    giantess.setOwnerUuid(null);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§e[GTSandbox] 已清除当前巨大娘的主人绑定"), false);
                                    return 1;
                                }))))
                .then(Commands.literal("climb").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            if (giantess.tryStartMantleClimb(giantess.yBodyRot)) {
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                        "§6[GTSandbox] 已触发双手撑地爬出高台/深坑"), false);
                                return 1;
                            }
                            ctx.getSource().sendFailure(Component.literal(
                                    "周围未找到手臂可达的高处实心台沿（需高于脚底且在肩臂可达高度内）"));
                            return 0;
                        })))
                .then(Commands.literal("grab").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.startGrabbing(player);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§e[GTSandbox] 已触发右臂 IK 抓取"), false);
                            return 1;
                        })))
                .then(Commands.literal("release").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.startPlacingDown();
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§a[GTSandbox] 正在温柔放下"), false);
                            return 1;
                        })))
                .then(Commands.literal("throw").executes(ctx -> executeOnNearest(ctx.getSource(),
                        (player, giantess) -> {
                            giantess.releaseImmediately(true);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§b[GTSandbox] 已抛出！"), false);
                            return 1;
                        })))
                .then(Commands.literal("model")
                        .then(Commands.literal("dummy").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setModelPreset(GiantessDummyEntity.MODEL_DUMMY);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§d[GTSandbox] 已切换为："
                                                    + GiantessModelCatalog.getDisplayName(GiantessDummyEntity.MODEL_DUMMY)), false);
                                    return 1;
                                })))
                        .then(Commands.literal("anime").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setModelPreset(GiantessDummyEntity.MODEL_ANIME);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§d[GTSandbox] 已切换为："
                                                    + GiantessModelCatalog.getDisplayName(GiantessDummyEntity.MODEL_ANIME)), false);
                                    return 1;
                                })))
                        .then(Commands.literal("aileen_coat").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setModelPreset(GiantessDummyEntity.MODEL_AILEEN_COAT);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§d[GTSandbox] 已切换为："
                                                    + GiantessModelCatalog.getDisplayName(GiantessDummyEntity.MODEL_AILEEN_COAT)), false);
                                    return 1;
                                })))
                        .then(Commands.literal("aileen_nocoat").executes(ctx -> executeOnNearest(ctx.getSource(),
                                (player, giantess) -> {
                                    giantess.setModelPreset(GiantessDummyEntity.MODEL_AILEEN_NOCOAT);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "§d[GTSandbox] 已切换为："
                                                    + GiantessModelCatalog.getDisplayName(GiantessDummyEntity.MODEL_AILEEN_NOCOAT)), false);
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
                                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                        "§d[GTSandbox] 已将模型切换为："
                                                                + GiantessModelCatalog.getDisplayName(normalized)
                                                                + " §7(" + normalized + ")"), false);
                                                return 1;
                                            });
                                        }))))
        );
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
            source.sendFailure(Component.literal(MSG_NO_GIANTESS));
            return 0;
        }
        return action.apply(player, nearest.get());
    }

    private static int toggleFx(CommandSourceStack source, String key, boolean on) {
        String label = switch (key) {
            case "shake" -> {
                Config.setCameraShakeEnabled(on);
                yield "脚步镜头微震";
            }
            case "particles" -> {
                Config.setStompParticlesEnabled(on);
                yield "踩踏尘土/水花粒子";
            }
            case "trample" -> {
                Config.setFoliageTrampleEnabled(on);
                yield "草花/雪层自然压痕";
            }
            case "destroy" -> {
                Config.setHeavyDestructionEnabled(on);
                yield "重踏地形压陷破坏";
            }
            case "protect" -> {
                Config.setProtectBuildings(on);
                yield "人工建筑严格保护";
            }
            default -> key;
        };
        source.sendSuccess(() -> Component.literal(
                "§b[GTSandbox] " + label + "已" + (on ? "§a开启" : "§7关闭")), false);
        return 1;
    }

    private static int toggleStompAll(CommandSourceStack source, boolean on) {
        Config.setStompDamageEnabled(on);
        source.sendSuccess(() -> Component.literal(
                "§b[GTSandbox] 踩踏伤害总开关已" + (on ? "§c开启" : "§a关闭（全部免伤）")), false);
        return 1;
    }

    private static int setAvoidCmd(CommandSourceStack source, FootstepSafetyAvoidance.AvoidanceMode mode) {
        Config.setFootstepAvoidanceMode(mode);
        source.sendSuccess(() -> Component.literal(
                "§b[GTSandbox][避让] 落脚点实体避让已设为：" + mode.getDisplayName()
                        + " §7（" + mode.getDescription() + "）"), false);
        return 1;
    }

    private static int setDestroyLevelCmd(
            CommandSourceStack source,
            GiantessDestructionEngine.DestructionLevel level
    ) {
        Config.setDestructionLevel(level);
        source.sendSuccess(() -> Component.literal(
                "§6[GTSandbox][破坏] 地形破坏等级已设为：" + level.getDisplayName()
                        + " §7（" + level.getDescription() + "）"), false);
        return 1;
    }

    private static int toggleStompCategory(
            CommandSourceStack source,
            StompDamageRules.Category category,
            boolean on
    ) {
        Config.setStompDamageCategory(category, on);
        source.sendSuccess(() -> Component.literal(String.format(
                "§b[GTSandbox] 踩踏伤害 · %s：%s",
                category.getDisplayName(),
                on ? "§c开启（造成伤害）" : "§a关闭（免伤保护）")), false);
        return 1;
    }

    private static int setPostureCmd(CommandSourceStack source, int posture) {
        try {
            return executeOnNearest(source, (player, giantess) -> {
                giantess.setPosture(posture);
                source.sendSuccess(() -> Component.literal(
                        "§d[GTSandbox] 姿态已切换为：" + GiantessDummyEntity.getPostureDisplayName(posture)), false);
                return 1;
            });
        } catch (CommandSyntaxException ex) {
            source.sendFailure(Component.literal("仅限玩家执行该指令"));
            return 0;
        }
    }

    private static int setPaceCmd(CommandSourceStack source, int paceMode) {
        try {
            return executeOnNearest(source, (player, giantess) -> {
                giantess.setPaceMode(paceMode);
                source.sendSuccess(() -> Component.literal(
                        "§b[GTSandbox] 步伐模式已切换为：" + GiantessDummyEntity.getPaceModeDisplayName(paceMode)), false);
                return 1;
            });
        } catch (CommandSyntaxException ex) {
            source.sendFailure(Component.literal("仅限玩家执行该指令"));
            return 0;
        }
    }

    private static Optional<GiantessDummyEntity> findNearest(ServerPlayer player) {
        AABB searchBox = player.getBoundingBox().inflate(SEARCH_RADIUS);
        return player.level().getEntitiesOfClass(GiantessDummyEntity.class, searchBox)
                .stream()
                .min(Comparator.comparingDouble(entity -> entity.distanceToSqr(player)));
    }
}
