package work.wstudio.gtsandbox.world;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ambient.AmbientCreature;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.WaterAnimal;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.AbstractGolem;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonEvents;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.List;

/**
 * 巨足踩踏伤害判定与分类开关（纯服务端逻辑，零客户端引用）。
 * 区分：主人、友好生物、中立生物、敌对生物、其他玩家。
 */
public final class StompDamageRules {

    /**
     * 踩踏伤害目标分类。
     */
    public enum Category {
        OWNER("owner", "主人", "该巨大娘的主人玩家（生成蛋放置或认领绑定）"),
        FRIENDLY("friendly", "友好生物", "村民、动物、宠物、水生生物、悦灵等非敌对生物"),
        NEUTRAL("neutral", "中立生物", "狼、蜜蜂、北极熊、铁傀儡、末影人、僵尸猪灵等"),
        HOSTILE("hostile", "敌对生物", "僵尸、骷髅、苦力怕、史莱姆等敌对怪物"),
        OTHER_PLAYER("players", "其他玩家", "除主人外的其他在线玩家");

        public static final Category[] VALUES = values();

        private final String commandKey;
        private final String displayName;
        private final String description;

        Category(String commandKey, String displayName, String description) {
            this.commandKey = commandKey;
            this.displayName = displayName;
            this.description = description;
        }

        public String getCommandKey() {
            return this.commandKey;
        }

        public String getDisplayName() {
            return this.displayName;
        }

        public String getDescription() {
            return this.description;
        }

        /** 返回踩踏目标分类显示名的本地化键。 */
        public String getTranslationKey() {
            return "gtsandbox.stomp_target." + this.commandKey + ".name";
        }

        /** 返回踩踏目标分类说明文本的本地化键。 */
        public String getDescriptionKey() {
            return "gtsandbox.stomp_target." + this.commandKey + ".desc";
        }

        public static Category byCommandKey(String key) {
            for (Category category : VALUES) {
                if (category.commandKey.equalsIgnoreCase(key)) {
                    return category;
                }
            }
            return null;
        }
    }

    /**
     * 用于双端网络同步的踩踏伤害规则快照。
     */
    public record Snapshot(
            boolean enabled,
            boolean owner,
            boolean friendly,
            boolean neutral,
            boolean hostile,
            boolean otherPlayers,
            float damageMultiplier
    ) {
        public boolean isCategoryEnabled(Category category) {
            return switch (category) {
                case OWNER -> this.owner;
                case FRIENDLY -> this.friendly;
                case NEUTRAL -> this.neutral;
                case HOSTILE -> this.hostile;
                case OTHER_PLAYER -> this.otherPlayers;
            };
        }

        public Snapshot withEnabled(boolean nextEnabled) {
            return new Snapshot(nextEnabled, this.owner, this.friendly,
                    this.neutral, this.hostile, this.otherPlayers, this.damageMultiplier);
        }

        public Snapshot withCategory(Category category, boolean nextValue) {
            return switch (category) {
                case OWNER -> new Snapshot(this.enabled, nextValue, this.friendly,
                        this.neutral, this.hostile, this.otherPlayers, this.damageMultiplier);
                case FRIENDLY -> new Snapshot(this.enabled, this.owner, nextValue,
                        this.neutral, this.hostile, this.otherPlayers, this.damageMultiplier);
                case NEUTRAL -> new Snapshot(this.enabled, this.owner, this.friendly,
                        nextValue, this.hostile, this.otherPlayers, this.damageMultiplier);
                case HOSTILE -> new Snapshot(this.enabled, this.owner, this.friendly,
                        this.neutral, nextValue, this.otherPlayers, this.damageMultiplier);
                case OTHER_PLAYER -> new Snapshot(this.enabled, this.owner, this.friendly,
                        this.neutral, this.hostile, nextValue, this.damageMultiplier);
            };
        }

        public Snapshot withDamageMultiplier(float nextMultiplier) {
            return new Snapshot(this.enabled, this.owner, this.friendly,
                    this.neutral, this.hostile, this.otherPlayers,
                    Mth.clamp(nextMultiplier, MIN_DAMAGE_MULTIPLIER, MAX_DAMAGE_MULTIPLIER));
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeBoolean(this.enabled);
            buf.writeBoolean(this.owner);
            buf.writeBoolean(this.friendly);
            buf.writeBoolean(this.neutral);
            buf.writeBoolean(this.hostile);
            buf.writeBoolean(this.otherPlayers);
            buf.writeFloat(this.damageMultiplier);
        }

        public static Snapshot read(FriendlyByteBuf buf) {
            return new Snapshot(
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readFloat()
            );
        }
    }

    public static final float DEFAULT_DAMAGE_MULTIPLIER = 1.0F;
    public static final float MIN_DAMAGE_MULTIPLIER = 0.0F;
    public static final float MAX_DAMAGE_MULTIPLIER = 5.0F;

    public static volatile boolean enableStompDamage = true;      // 踩踏伤害总开关
    public static volatile boolean damageOwner = false;           // 主人（默认保护）
    public static volatile boolean damageFriendly = false;        // 友好生物（默认保护）
    public static volatile boolean damageNeutral = false;         // 中立生物（默认保护）
    public static volatile boolean damageHostile = true;          // 敌对生物（默认造成伤害）
    public static volatile boolean damageOtherPlayers = false;    // 其他玩家（默认保护）
    public static volatile float damageMultiplier = DEFAULT_DAMAGE_MULTIPLIER;

    private StompDamageRules() {
    }

    public static Snapshot snapshot() {
        return new Snapshot(
                enableStompDamage,
                damageOwner,
                damageFriendly,
                damageNeutral,
                damageHostile,
                damageOtherPlayers,
                damageMultiplier
        );
    }

    public static boolean isCategoryEnabled(Category category) {
        return switch (category) {
            case OWNER -> damageOwner;
            case FRIENDLY -> damageFriendly;
            case NEUTRAL -> damageNeutral;
            case HOSTILE -> damageHostile;
            case OTHER_PLAYER -> damageOtherPlayers;
        };
    }

    public static void setCategoryEnabled(Category category, boolean enabled) {
        switch (category) {
            case OWNER -> damageOwner = enabled;
            case FRIENDLY -> damageFriendly = enabled;
            case NEUTRAL -> damageNeutral = enabled;
            case HOSTILE -> damageHostile = enabled;
            case OTHER_PLAYER -> damageOtherPlayers = enabled;
        }
    }

    public static boolean canDamageCategory(Category category) {
        return enableStompDamage && isCategoryEnabled(category);
    }

    public static boolean hasAnyCategoryEnabled() {
        return damageOwner || damageFriendly || damageNeutral || damageHostile || damageOtherPlayers;
    }

    /**
     * 将存活实体归类为 5 个踩踏目标分类之一。
     * 优先判定玩家（区分主人与其他玩家），再优先判定 NeutralMob（避免末影人/僵尸猪灵被误归为敌对）。
     */
    public static Category classify(LivingEntity target, GiantessDummyEntity giantess) {
        if (target instanceof Player player) {
            return giantess.isOwner(player) ? Category.OWNER : Category.OTHER_PLAYER;
        }
        if (target instanceof NeutralMob) {
            return Category.NEUTRAL;
        }
        if (target instanceof Enemy) {
            return Category.HOSTILE;
        }
        if (target instanceof Animal
                || target instanceof WaterAnimal
                || target instanceof AmbientCreature
                || target instanceof AbstractVillager
                || target instanceof AbstractGolem
                || target instanceof Allay
                || target instanceof AgeableMob) {
            return Category.FRIENDLY;
        }
        return target.getType().getCategory() == MobCategory.MONSTER
                ? Category.HOSTILE
                : Category.FRIENDLY;
    }

    private static final float BASE_SCALE = 10.0F;                 // 基准参考体型（10x = 20 格高）
    private static final double REF_FOOT_AREA = 7.84D;             // 10x 基准单脚底接触面积 (2.8 × 2.8 格²)
    private static final double REF_TARGET_VOLUME = 0.65D;         // 参考标准人形目标体积 (0.6² × 1.8)
    private static final double BASE_IMPACT_DAMAGE = 26.0D;        // 10x 满覆盖标准步行基准伤害（约 29.9 HP）
    private static final double FOOT_EDGE_PAD = 0.45D;             // 脚底边缘接触容差（补偿下落前 1 tick OBB 微推）
    private static final float MAX_STOMP_DAMAGE = 2000.0F;         // 物理动能踩踏单次伤害安全上限（有限非无穷）
    private static final double MIN_SQUASH_COVERAGE = 0.10D;       // 触发明显压扁形变的最低脚底覆盖比
    /** 压迫接触伤害冷却表（防止脚底 OBB 持续压顶时每 tick 疯狂扣血，单位：ms） */
    private static final java.util.Map<java.util.UUID, Long> UNDERFOOT_CRUSH_COOLDOWN = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long UNDERFOOT_CRUSH_INTERVAL_MS = 450L;

    /**
     * 实时脚底 OBB 压顶挤压判定（由 {@code GiantessObbCollisionManager} 在把地面目标从脚底弹出之前调用）：
     * 解决脚掌下落途中或大体型脚底贴地瞬间，OBB 防穿透先把玩家滑出脚印导致落脚事件漏判的问题。
     */
    public static void applyUnderfootObbCrush(
            ServerLevel level,
            GiantessDummyEntity giantess,
            LivingEntity target,
            OrientedBox footObb,
            double penetrationDepth
    ) {
        if (level == null || giantess == null || target == null || footObb == null
                || target == giantess
                || target instanceof GiantessDummyEntity
                || target instanceof ArmorStand
                || target == giantess.getGrabbedEntity()
                || !giantess.isAlive()
                || !target.isAlive()
                || target.isSpectator()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        Long lastMs = UNDERFOOT_CRUSH_COOLDOWN.get(target.getUUID());
        if (lastMs != null && (nowMs - lastMs) < UNDERFOOT_CRUSH_INTERVAL_MS) {
            return;
        }
        UNDERFOOT_CRUSH_COOLDOWN.put(target.getUUID(), nowMs);

        float scale = Math.max(1.0F, giantess.getGiantessScale());
        double volumeMass = Math.pow(scale / BASE_SCALE, 3.0D);
        double footArea = Math.max(0.04D, 4.0D * footObb.hx * footObb.hz);
        double footAreaNorm = Math.max(0.04D, footArea / REF_FOOT_AREA);
        double speed = Math.max(1.0D, 1.0D + giantess.getDeltaMovement().horizontalDistance() * 1.6D);
        double pressure = (volumeMass * speed) / footAreaNorm;
        double kineticEnergy = volumeMass * speed * speed;
        double impactIntensity = 0.45D * pressure + 0.55D * kineticEnergy;
        double coverage = Mth.clamp(0.45D + penetrationDepth * 1.2D, 0.45D, 1.0D);

        float squashRatio = computeSquashRatio(impactIntensity, coverage, scale);
        int squashTicks = computeSquashDuration(impactIntensity, coverage);
        Vec3 impactPos = new Vec3(target.getX(), target.getY(), target.getZ());

        Category category = classify(target, giantess);
        boolean globalDamageActive = enableStompDamage && damageMultiplier > 0.001F && hasAnyCategoryEnabled();
        boolean canHarmTarget = globalDamageActive
                && canDamageCategory(category)
                && !target.isInvulnerable();

        if (!canHarmTarget) {
            StompSquashState.applySquash(level, target, squashRatio, squashTicks, false, impactPos);
            return;
        }

        double sizeFactor = computeTargetSizeFactor(target);
        double rawDamage = impactIntensity * (0.35D + 0.65D * coverage)
                * BASE_IMPACT_DAMAGE * sizeFactor * damageMultiplier;
        float finalDamage = (float) Mth.clamp(rawDamage, 1.0D, MAX_STOMP_DAMAGE);
        DamageSource source = level.damageSources().mobAttack(giantess);
        if (hurtStompTarget(target, source, finalDamage)) {
            boolean killed = !target.isAlive();
            float appliedSquash = killed ? Math.max(squashRatio, 0.88F) : squashRatio;
            StompSquashState.applySquash(level, target, appliedSquash, squashTicks, killed, impactPos);
            dispatchStompEntityEvent(
                    level, giantess, target, GtsandboxAddonEvents.StompKind.FOOTSTEP, impactPos,
                    scale, (float) Math.hypot(footObb.hx, footObb.hz),
                    finalDamage, killed, giantess.isInWater(), false
            );
        } else {
            StompSquashState.applySquash(level, target, squashRatio, squashTicks, false, impactPos);
        }
    }

    /**
     * 巨足踩实瞬间按体积质量（scale³）、真实脚掌 OBB 接触面积与落脚冲击力度结算伤害与轻微径向推离。
     */
    public static void applyFootStompDamage(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            float footR,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater
    ) {
        applyFootStompDamage(level, giantess, footPos, scale, footR, isJog, isStrideRun, isWater, 1.0D);
    }

    /**
     * 巨足踩实瞬间按体积质量（scale³）、真实脚掌 OBB 接触面积与真实动能系数结算伤害与轻微径向推离。
     */
    public static void applyFootStompDamage(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            float footR,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater,
            double kineticBoost
    ) {
        applyFootStompDamage(
                level, giantess, footPos, scale, footR, isJog, isStrideRun, isWater,
                kineticBoost, GtsandboxAddonEvents.StompKind.FOOTSTEP
        );
    }

    /**
     * 巨足踩实瞬间按体积质量（scale³）、真实脚掌 OBB 接触面积与真实动能系数结算伤害、推离并派发扩展包事件。
     */
    public static void applyFootStompDamage(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 footPos,
            float scale,
            float footR,
            boolean isJog,
            boolean isStrideRun,
            boolean isWater,
            double kineticBoost,
            GtsandboxAddonEvents.StompKind stompKind
    ) {
        if (giantess == null || !giantess.isAlive()) {
            return;
        }
        boolean globalDamageActive = enableStompDamage && damageMultiplier > 0.001F && hasAnyCategoryEnabled();

        // 1. 解析本次落脚对应的实际脚掌 OBB 投影尺寸与总面积（无独立脚掌时回退脚印半径）
        FootFootprint footprint = resolveFootFootprint(giantess, footPos, footR);
        double searchRadius = Math.hypot(footprint.hx, footprint.hz) + 1.5D;
        double minY = footPos.y - 1.25D;
        double maxY = footPos.y + Mth.clamp(scale * 0.16D, 1.5D, 6.0D);
        AABB searchBox = new AABB(
                footprint.centerX - searchRadius, minY, footprint.centerZ - searchRadius,
                footprint.centerX + searchRadius, maxY, footprint.centerZ + searchRadius
        );

        List<LivingEntity> candidates = level.getEntitiesOfClass(LivingEntity.class, searchBox);
        if (candidates.isEmpty()) {
            return;
        }

        // 2. 计算四维物理量：质量 (∝ scale³)、等效冲击速度 (步态 + 下坠 + 动能倍率)、动能 (∝ m·v²) 与压强 (P = F / A)
        double volumeMass = Math.pow(Math.max(1.0F, scale) / BASE_SCALE, 3.0D);
        double paceSpeed = isStrideRun ? 1.80D : (isJog ? 1.35D : 1.0D);
        double fallSpeed = Math.abs(Math.min(0.0D, giantess.getDeltaMovement().y));
        double fallBoost = 1.0D + Mth.clamp(fallSpeed * 1.35D, 0.0D, 1.25D);
        double clampedKinetic = Mth.clamp(kineticBoost, 0.45D, 3.6D);
        double waterDamp = isWater ? 0.50D : 1.0D;
        double effectiveSpeed = paceSpeed * fallBoost * Math.sqrt(clampedKinetic);
        double kineticEnergy = volumeMass * effectiveSpeed * effectiveSpeed * waterDamp;

        double footArea = Math.max(0.04D, 4.0D * footprint.hx * footprint.hz);
        double footAreaNorm = Math.max(0.04D, footArea / REF_FOOT_AREA);
        double pressure = (volumeMass * effectiveSpeed * waterDamp) / footAreaNorm;
        double impactIntensity = 0.45D * pressure + 0.55D * kineticEnergy;

        DamageSource source = level.damageSources().mobAttack(giantess);
        Entity grabbed = giantess.getGrabbedEntity();

        // 3. 逐个计算目标水平投影与脚掌 OBB 的真实接触重叠面积与中心受力系数
        for (LivingEntity target : candidates) {
            if (target == giantess
                    || target instanceof GiantessDummyEntity
                    || target instanceof ArmorStand
                    || target == grabbed
                    || !target.isAlive()
                    || target.isSpectator()) {
                continue;
            }

            double dx = target.getX() - footprint.centerX;
            double dz = target.getZ() - footprint.centerZ;
            // 投影到脚掌水平局部坐标系（匹配旋转后的脚尖/脚跟朝向）
            double localU = dx * footprint.axisUx + dz * footprint.axisUz;
            double localV = dx * footprint.axisVx + dz * footprint.axisVz;

            double targetWidth = Math.max(0.2D, target.getBbWidth());
            double targetHalf = targetWidth * 0.5D;
            double effHx = footprint.hx + FOOT_EDGE_PAD;
            double effHz = footprint.hz + FOOT_EDGE_PAD;

            double overlapU = Math.max(0.0D, Math.min(localU + targetHalf, effHx) - Math.max(localU - targetHalf, -effHx));
            double overlapV = Math.max(0.0D, Math.min(localV + targetHalf, effHz) - Math.max(localV - targetHalf, -effHz));
            double contactArea = overlapU * overlapV;
            if (contactArea <= 1.0E-4D) {
                continue;
            }

            double targetArea = Math.max(0.04D, targetWidth * targetWidth);
            double coverageRatio = Mth.clamp(contactArea / targetArea, 0.0D, 1.0D);

            // 归一化脚心偏离度（0 = 正中脚心，1 = 脚掌边缘）
            double normU = Math.abs(localU) / Math.max(0.05D, effHx);
            double normV = Math.abs(localV) / Math.max(0.05D, effHz);
            double edgeRatio = Mth.clamp(Math.hypot(normU, normV), 0.0D, 1.0D);
            double centerFocus = Mth.lerp(edgeRatio, 1.15D, 0.75D);

            // 计算压扁形变强度与持续时间（免伤或未开伤害时同样触发全年龄压扁，但不会致死）
            float squashRatio = computeSquashRatio(impactIntensity, coverageRatio, scale);
            int squashTicks = computeSquashDuration(impactIntensity, coverageRatio);

            Category category = classify(target, giantess);
            boolean canHarmTarget = globalDamageActive
                    && canDamageCategory(category)
                    && !target.isInvulnerable();

            if (!canHarmTarget) {
                // 免伤开启 / 伤害关闭：只扁一会不死，随后弹性回弹
                if (coverageRatio >= MIN_SQUASH_COVERAGE) {
                    StompSquashState.applySquash(level, target, squashRatio, squashTicks, false, footPos);
                }
                continue;
            }

            // 物理伤害 = (压强 + 动能) × 覆盖率 × 脚心集中 × 目标体格抗压系数 × 伤害倍率
            double sizeFactor = computeTargetSizeFactor(target);
            double rawDamage = impactIntensity * (0.28D + 0.72D * coverageRatio)
                    * BASE_IMPACT_DAMAGE * centerFocus * sizeFactor * damageMultiplier;
            float finalDamage = (float) Mth.clamp(rawDamage, 1.0D, MAX_STOMP_DAMAGE);

            if (hurtStompTarget(target, source, finalDamage)) {
                boolean killed = !target.isAlive();
                if (killed || coverageRatio >= MIN_SQUASH_COVERAGE) {
                    float appliedSquash = killed ? Math.max(squashRatio, 0.88F) : squashRatio;
                    StompSquashState.applySquash(level, target, appliedSquash, squashTicks, killed, footPos);
                }
                if (!killed) {
                    double horizDist = Math.hypot(dx, dz);
                    applyStompKnockback(target, dx, dz, horizDist, scale, isStrideRun);
                }
                dispatchStompEntityEvent(
                        level, giantess, target, stompKind, footPos,
                        scale, (float) Math.hypot(footprint.hx, footprint.hz),
                        finalDamage, killed, isWater, isStrideRun
                );
            } else if (coverageRatio >= MIN_SQUASH_COVERAGE) {
                StompSquashState.applySquash(level, target, squashRatio, squashTicks, false, footPos);
            }
        }
    }

    /**
     * 玩家明确下达「指哪踩哪 / 连续踩扁 / 俯身掌拍」时的强化冲击伤害结算：
     * - 周围普通实体遵循常规踩踏分类规则，且伤害倍率随蓄力力度放大；
     * - 玩家明确指认锁定的非玩家生物目标（{@code priorityTarget}）无视友好/中立保护开关直接受击，
     *   避免玩家点名踩某个生物却踩不死；若锁定目标为玩家则仍遵守主人/其他玩家保护开关防误伤。
     */
    public static void applyDirectedImpactDamage(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 impactPos,
            float scale,
            float impactRadius,
            float forceMultiplier,
            boolean isWater,
            @Nullable Entity priorityTarget
    ) {
        applyDirectedImpactDamage(
                level, giantess, impactPos, scale, impactRadius, forceMultiplier, isWater,
                priorityTarget, GtsandboxAddonEvents.StompKind.DIRECTED_STOMP
        );
    }

    /**
     * 定点重踏 / 连续踩扁 / 俯身掌拍强化伤害结算并派发扩展包 {@link GtsandboxAddonEvents.StompEntityEvent}。
     */
    public static void applyDirectedImpactDamage(
            ServerLevel level,
            GiantessDummyEntity giantess,
            Vec3 impactPos,
            float scale,
            float impactRadius,
            float forceMultiplier,
            boolean isWater,
            @Nullable Entity priorityTarget,
            GtsandboxAddonEvents.StompKind stompKind
    ) {
        if (giantess == null || !giantess.isAlive()) {
            return;
        }
        float effectiveMult = Math.max(0.5F, damageMultiplier > 0.001F ? damageMultiplier : 1.0F);
        double searchR = Math.max(1.5D, impactRadius + 1.2D);
        double minY = impactPos.y - Math.max(2.0D, scale * 0.14D);
        double maxY = impactPos.y + Math.max(2.8D, scale * 0.24D);
        AABB box = new AABB(
                impactPos.x - searchR, minY, impactPos.z - searchR,
                impactPos.x + searchR, maxY, impactPos.z + searchR
        );

        List<LivingEntity> candidates = level.getEntitiesOfClass(LivingEntity.class, box);
        if (candidates.isEmpty()) {
            return;
        }

        double volumeMass = Math.pow(Math.max(1.0F, scale) / BASE_SCALE, 3.0D);
        double waterDamp = isWater ? 0.65D : 1.0D;
        double effectiveSpeed = Mth.clamp(forceMultiplier, 0.7D, 3.2D) * 1.25D;
        double kineticEnergy = volumeMass * effectiveSpeed * effectiveSpeed * waterDamp;
        double footAreaNorm = Math.max(0.18D, (Math.PI * impactRadius * impactRadius) / REF_FOOT_AREA);
        double pressure = (volumeMass * effectiveSpeed * waterDamp) / Math.max(0.35D, Math.sqrt(footAreaNorm));
        double impactIntensity = 0.42D * pressure + 0.58D * kineticEnergy;
        DamageSource source = level.damageSources().mobAttack(giantess);
        Entity grabbed = giantess.getGrabbedEntity();

        for (LivingEntity target : candidates) {
            if (target == giantess
                    || target instanceof GiantessDummyEntity
                    || target instanceof ArmorStand
                    || target == grabbed
                    || !target.isAlive()
                    || target.isSpectator()) {
                continue;
            }

            double dx = target.getX() - impactPos.x;
            double dz = target.getZ() - impactPos.z;
            double horizDist = Math.hypot(dx, dz);
            double edgeRatio = Mth.clamp(horizDist / Math.max(0.5D, impactRadius + target.getBbWidth() * 0.5D), 0.0D, 1.0D);
            boolean isExplicitTarget = priorityTarget != null && target.getUUID().equals(priorityTarget.getUUID());
            if (edgeRatio >= 1.0D && !isExplicitTarget) {
                continue;
            }

            double coverageApprox = isExplicitTarget ? 1.0D : Mth.clamp(1.0D - edgeRatio * 0.85D, 0.15D, 1.0D);
            float squashRatio = computeSquashRatio(impactIntensity * 1.25D, coverageApprox, scale);
            int squashTicks = computeSquashDuration(impactIntensity * 1.25D, coverageApprox);

            Category category = classify(target, giantess);
            boolean categoryAllowed = (isExplicitTarget && !(target instanceof Player))
                    ? (enableStompDamage || damageMultiplier > 0.001F)
                    : (enableStompDamage && damageMultiplier > 0.001F && canDamageCategory(category));
            boolean canHarmTarget = categoryAllowed
                    && !target.isInvulnerable();

            if (!canHarmTarget) {
                StompSquashState.applySquash(level, target, squashRatio, squashTicks, false, impactPos);
                continue;
            }

            double focus = isExplicitTarget ? 1.35D : Mth.lerp(edgeRatio, 1.25D, 0.55D);
            double sizeFactor = computeTargetSizeFactor(target);
            double rawDamage = impactIntensity * BASE_IMPACT_DAMAGE * focus * sizeFactor * effectiveMult;
            float finalDamage = (float) Mth.clamp(rawDamage, isExplicitTarget ? 8.0D : 2.0D, MAX_STOMP_DAMAGE);
            if (hurtStompTarget(target, source, finalDamage)) {
                boolean killed = !target.isAlive();
                float appliedSquash = killed ? Math.max(squashRatio, 0.90F) : squashRatio;
                StompSquashState.applySquash(level, target, appliedSquash, squashTicks, killed, impactPos);
                if (!killed) {
                    applyStompKnockback(target, dx, dz, horizDist, scale, true);
                }
                dispatchStompEntityEvent(
                        level, giantess, target, stompKind, impactPos,
                        scale, impactRadius, finalDamage, killed, isWater, true
                );
            } else {
                StompSquashState.applySquash(level, target, squashRatio, squashTicks, false, impactPos);
            }
        }
    }

    /**
     * 目标体格抗压系数：小体型生物（鸡/兔）更脆弱，巨型 Boss（劫掠兽/监守者等）具备一定结构抗压。
     */
    private static double computeTargetSizeFactor(LivingEntity target) {
        double w = Math.max(0.2D, target.getBbWidth());
        double h = Math.max(0.2D, target.getBbHeight());
        double targetVolume = w * w * h;
        return Mth.clamp(Math.pow(REF_TARGET_VOLUME / Math.max(0.05D, targetVolume), 0.18D), 0.55D, 1.25D);
    }

    /** 根据物理冲击强度、脚底覆盖率与巨大娘体型计算压扁程度 [0.35, 0.94]。 */
    private static float computeSquashRatio(double impactIntensity, double coverageRatio, float scale) {
        double scaleFactor = Mth.clamp((scale - 2.0D) / 8.0D, 0.15D, 1.0D);
        double energyTerm = Mth.clamp(Math.log1p(Math.max(0.0D, impactIntensity) * 2.2D) / 1.85D, 0.20D, 1.0D);
        double raw = 0.35D + 0.59D * energyTerm * (0.45D + 0.55D * coverageRatio) * (0.65D + 0.35D * scaleFactor);
        return (float) Mth.clamp(raw, 0.35D, 0.94F);
    }

    /** 根据冲击强度与覆盖率计算非致死压扁持续时长（tick）。 */
    private static int computeSquashDuration(double impactIntensity, double coverageRatio) {
        double t = Mth.clamp(Math.log1p(Math.max(0.0D, impactIntensity)) / 2.2D, 0.0D, 1.0D);
        double span = StompSquashState.MAX_SQUASH_TICKS - StompSquashState.MIN_SQUASH_TICKS;
        return (int) Math.round(StompSquashState.MIN_SQUASH_TICKS + span * t * (0.5D + 0.5D * coverageRatio));
    }

    private static void dispatchStompEntityEvent(
            ServerLevel level,
            GiantessDummyEntity giantess,
            LivingEntity target,
            GtsandboxAddonEvents.StompKind stompKind,
            Vec3 impactPos,
            float scale,
            float impactRadius,
            float finalDamage,
            boolean killed,
            boolean isWater,
            boolean isStrideRun
    ) {
        MinecraftForge.EVENT_BUS.post(new GtsandboxAddonEvents.StompEntityEvent(
                level,
                giantess,
                target,
                stompKind,
                impactPos,
                scale,
                impactRadius,
                finalDamage,
                killed,
                isWater,
                isStrideRun
        ));
    }

    /**
     * 结算一次踩踏伤害。创造模式玩家的 {@code abilities.invulnerable} 会让原版 {@link LivingEntity#hurt} 直接返回 false，
     * 因此在该玩家所属分类的伤害开关已明确放行时，临时解除创造无敌完成结算，随后立即还原（不触发能力同步）。
     */
    private static boolean hurtStompTarget(LivingEntity target, DamageSource source, float amount) {
        if (target instanceof Player player && player.getAbilities().invulnerable) {
            player.getAbilities().invulnerable = false;
            try {
                return target.hurt(source, amount);
            } finally {
                player.getAbilities().invulnerable = true;
            }
        }
        return target.hurt(source, amount);
    }

    /**
     * 脚掌水平投影矩形（世界中心、两个水平正交单位轴及半尺寸）。
     */
    private record FootFootprint(
            double centerX,
            double centerZ,
            double axisUx,
            double axisUz,
            double axisVx,
            double axisVz,
            double hx,
            double hz
    ) {
    }

    /**
     * 从巨大娘当前 OBB 骨架查找距离落脚点最近的 FOOT 部件并提取其水平投影脚印；
     * 若未初始化或无可用部件，则按体表朝向与脚印半径构建等效矩形脚印。
     */
    private static FootFootprint resolveFootFootprint(GiantessDummyEntity giantess, Vec3 footPos, float footR) {
        GiantessObbRig rig = giantess.getObbRig();
        OrientedBox bestFoot = null;
        double bestDistSq = Double.MAX_VALUE;
        if (rig.isInitialized()) {
            for (OrientedBox box : rig.getCurrentBoxes()) {
                if (box.region != OrientedBox.BodyRegion.FOOT) {
                    continue;
                }
                double dx = box.center.x - footPos.x;
                double dz = box.center.z - footPos.z;
                double dSq = dx * dx + dz * dz;
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    bestFoot = box;
                }
            }
        }

        double maxMatchDist = Math.max(2.0D, footR * 2.4D);
        if (bestFoot != null && bestDistSq <= maxMatchDist * maxMatchDist) {
            // 优先锁定独立脚掌，并以 footPos 为中心（落脚瞬间 OBB 仍处于上一帧过渡位）
            double centerX = Mth.lerp(0.35D, footPos.x, bestFoot.center.x);
            double centerZ = Mth.lerp(0.35D, footPos.z, bestFoot.center.z);
            // 取脚掌 OBB 的水平局部 X/Z 轴在 XZ 平面的投影，构造精确朝向的脚印矩形
            double ux = bestFoot.axisX.x;
            double uz = bestFoot.axisX.z;
            double uLen = Math.hypot(ux, uz);
            if (uLen > 1.0E-4D) {
                ux /= uLen;
                uz /= uLen;
                double vx = -uz;
                double vz = ux;
                // 按水平三轴投影绝对值计算脚掌在该水平基下的精确外包半宽/半长（兼顾倾斜落脚）
                double hx = bestFoot.hx * Math.abs(bestFoot.axisX.x * ux + bestFoot.axisX.z * uz)
                        + bestFoot.hy * Math.abs(bestFoot.axisY.x * ux + bestFoot.axisY.z * uz)
                        + bestFoot.hz * Math.abs(bestFoot.axisZ.x * ux + bestFoot.axisZ.z * uz);
                double hz = bestFoot.hx * Math.abs(bestFoot.axisX.x * vx + bestFoot.axisX.z * vz)
                        + bestFoot.hy * Math.abs(bestFoot.axisY.x * vx + bestFoot.axisY.z * vz)
                        + bestFoot.hz * Math.abs(bestFoot.axisZ.x * vx + bestFoot.axisZ.z * vz);
                return new FootFootprint(
                        centerX, centerZ,
                        ux, uz, vx, vz,
                        Math.max(0.25D, hx), Math.max(0.25D, hz)
                );
            }
        }

        float yawRad = giantess.yBodyRot * Mth.DEG_TO_RAD;
        double ux = Mth.cos(yawRad);
        double uz = Mth.sin(yawRad);
        return new FootFootprint(
                footPos.x, footPos.z,
                ux, uz, -uz, ux,
                Math.max(0.35D, footR * 0.78D),
                Math.max(0.42D, footR * 1.05D)
        );
    }

    private static void applyStompKnockback(
            LivingEntity target,
            double dx,
            double dz,
            double horizDist,
            float scale,
            boolean isStrideRun
    ) {
        double nx;
        double nz;
        if (horizDist > 1.0E-4D) {
            nx = dx / horizDist;
            nz = dz / horizDist;
        } else {
            // 正踩中心时随机挑一个水平方向推开，避免实体一直卡在正脚底
            double angle = target.getRandom().nextDouble() * Math.PI * 2.0D;
            nx = Math.cos(angle);
            nz = Math.sin(angle);
        }

        double push = Mth.clamp(0.28D + scale * 0.008D, 0.30D, 0.72D) * (isStrideRun ? 1.35D : 1.0D);
        double lift = Mth.clamp(0.18D + scale * 0.004D, 0.20D, 0.42D);
        target.push(nx * push, lift, nz * push);
        if (target instanceof ServerPlayer serverPlayer) {
            serverPlayer.hurtMarked = true;
        }
    }

    /**
     * 返回双端安全的踩踏规则汇总组件（供指令查询使用）。
     */
    public static Component formatSummaryComponent() {
        return Component.translatable(
                "gtsandbox.command.stomp.summary",
                flagComponent(enableStompDamage),
                String.format(java.util.Locale.ROOT, "%.2fx", damageMultiplier),
                flagComponent(damageOwner),
                flagComponent(damageFriendly),
                flagComponent(damageNeutral),
                flagComponent(damageHostile),
                flagComponent(damageOtherPlayers)
        );
    }

    private static Component flagComponent(boolean on) {
        return Component.translatable(on ? "gtsandbox.common.on_red" : "gtsandbox.common.off_green");
    }

    /**
     * 安全格式化当前规则汇总文本（供指令查询使用）。
     */
    public static String formatSummary() {
        return String.format(
                "总开关：%s | 倍率：%.2fx | 主人：%s | 友好：%s | 中立：%s | 敌对：%s | 其他玩家：%s",
                flagText(enableStompDamage),
                damageMultiplier,
                flagText(damageOwner),
                flagText(damageFriendly),
                flagText(damageNeutral),
                flagText(damageHostile),
                flagText(damageOtherPlayers)
        );
    }

    private static String flagText(boolean on) {
        return on ? "§c开§r" : "§a关§r";
    }
}
