package work.wstudio.gtsandbox.item;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeSpawnEggItem;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * 巨大娘专用刷怪蛋：在服务端生成实体瞬间记录放置者 UUID，
 * 以便 {@code finalizeSpawn} 精确绑定主人，区分踩踏“主人”与“其他玩家”。
 */
public class GiantessSpawnEggItem extends ForgeSpawnEggItem {

    private static final ThreadLocal<UUID> PENDING_SPAWN_OWNER = new ThreadLocal<>();

    public GiantessSpawnEggItem(
            Supplier<? extends EntityType<? extends Mob>> type,
            int backgroundColor,
            int highlightColor,
            Item.Properties properties
    ) {
        super(type, backgroundColor, highlightColor, properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        if (context.getLevel().isClientSide || player == null) {
            return super.useOn(context);
        }
        PENDING_SPAWN_OWNER.set(player.getUUID());
        try {
            return super.useOn(context);
        } finally {
            PENDING_SPAWN_OWNER.remove();
        }
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (level.isClientSide || player == null) {
            return super.use(level, player, hand);
        }
        PENDING_SPAWN_OWNER.set(player.getUUID());
        try {
            return super.use(level, player, hand);
        } finally {
            PENDING_SPAWN_OWNER.remove();
        }
    }

    /**
     * 读取并消费当前线程正在由刷怪蛋生成的实体主人 UUID（无则返回 {@code null}）。
     */
    @Nullable
    public static UUID consumePendingOwner() {
        UUID owner = PENDING_SPAWN_OWNER.get();
        if (owner != null) {
            PENDING_SPAWN_OWNER.remove();
        }
        return owner;
    }
}
