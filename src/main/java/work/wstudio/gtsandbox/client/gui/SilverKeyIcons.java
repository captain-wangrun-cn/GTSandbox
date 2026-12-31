package work.wstudio.gtsandbox.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.Gtsandbox;

/**
 * 键位图标工具类（仅客户端使用）：
 * <ul>
 *     <li>鼠标按键图标（左键 / 右键 / 滚轮中性鼠标 + ↕）来自 {@code assets/gtsandbox/font/silver.ttf}；</li>
 *     <li>其余键盘键帽（SHIFT / CTRL / ALT / ESC / TAB / SPACE / ENTER / 方向键 / A-Z / 0-9）
 *     统一使用自绘 Silver 风格立体托盘图集 {@code assets/gtsandbox/textures/font/keycaps.png}。</li>
 * </ul>
 * 均以独立字体命名空间 {@code gtsandbox:silver} 加载，不覆盖原版 {@code default} 字体。
 */
public final class SilverKeyIcons {

    /** 独立 Silver + 自绘键帽字体资源路径 */
    public static final ResourceLocation SILVER_FONT = ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, "silver");

    /** 仅切换字体到 gtsandbox:silver 的基础样式 */
    public static final Style SILVER_STYLE = Style.EMPTY.withFont(SILVER_FONT);

    /** 显式切回原版默认字体，避免后续中文/ASCII 继续沿用图标字体 */
    public static final Style DEFAULT_STYLE = Style.EMPTY.withFont(Minecraft.DEFAULT_FONT);

    // ==================== 鼠标图标（来自 Silver.ttf，9x14px，已按轮廓实测核对） ====================
    /** 中性鼠标（左右键均为空心，搭配 ↕ 表示滚轮） */
    public static final String MOUSE_NEUTRAL = "\u2474";
    /** 鼠标左键（左键区域实心填充） */
    public static final String MOUSE_LEFT = "\u2475";
    /** 鼠标右键（右键区域实心填充） */
    public static final String MOUSE_RIGHT = "\u2476";
    /** Silver 上下箭头（用于搭配中性鼠标表示滚轮） */
    public static final String ARROW_UP_DOWN = "\u2195";

    // ==================== 自绘键盘键帽（来自 textures/font/keycaps.png，高 8px） ====================
    public static final String KEY_SHIFT = "\uE100";  // SHIFT（21x8px）
    public static final String KEY_CTRL = "\uE101";   // CTRL（19x8px）
    public static final String KEY_ALT = "\uE102";    // ALT（15x8px）
    public static final String KEY_ESC = "\uE103";    // ESC（15x8px）
    public static final String KEY_TAB = "\uE104";    // TAB（15x8px）
    public static final String KEY_SPACE = "\uE105";  // SPACE（21x8px）
    public static final String KEY_ENTER = "\uE106";  // ENTER 回车箭头（15x8px）
    public static final String ARROW_LEFT = "\uE107"; // ← 方向键帽（9x8px）
    public static final String ARROW_UP = "\uE108";   // ↑ 方向键帽（9x8px）
    public static final String ARROW_RIGHT = "\uE109";// → 方向键帽（9x8px）
    public static final String ARROW_DOWN = "\uE10A"; // ↓ 方向键帽（9x8px）

    // 图集行起点：第 1 行 A-M，第 2 行 N-Z，第 3 行 0-9
    private static final int LETTER_A_M_BASE = 0xE110;
    private static final int LETTER_N_Z_BASE = 0xE120;
    private static final int DIGIT_BASE = 0xE130;

    private SilverKeyIcons() {
    }

    /**
     * 构造使用 {@code gtsandbox:silver} 字体的图标文本组件。
     */
    public static MutableComponent icon(String glyph) {
        return Component.literal(glyph).withStyle(SILVER_STYLE);
    }

    /**
     * 构造指定 ChatFormatting 颜色的图标文本组件。
     */
    public static MutableComponent icon(String glyph, ChatFormatting color) {
        return Component.literal(glyph).withStyle(SILVER_STYLE.withColor(color));
    }

    /**
     * 构造指定 RGB 颜色（不含 Alpha）的图标文本组件。
     */
    public static MutableComponent icon(String glyph, int rgbColor) {
        return Component.literal(glyph).withStyle(SILVER_STYLE.withColor(rgbColor & 0xFFFFFF));
    }

    /**
     * 构造显式切回原版默认字体的普通文本组件。
     */
    public static MutableComponent text(String plain) {
        return Component.literal(plain).withStyle(DEFAULT_STYLE);
    }

    /**
     * 构造指定颜色的原版默认字体普通文本组件。
     */
    public static MutableComponent text(String plain, ChatFormatting color) {
        return Component.literal(plain).withStyle(DEFAULT_STYLE.withColor(color));
    }

    /**
     * 构造显式切回原版默认字体的本地化文本组件。
     */
    public static MutableComponent translatable(String key, Object... args) {
        return Component.translatable(key, args).withStyle(DEFAULT_STYLE);
    }

    /**
     * 构造指定颜色的原版默认字体本地化文本组件。
     */
    public static MutableComponent translatable(String key, ChatFormatting color, Object... args) {
        return Component.translatable(key, args).withStyle(DEFAULT_STYLE.withColor(color));
    }

    /**
     * 获取大写英文字母或数字对应的自绘立体键帽字符（A-Z / 0-9）。
     */
    public static String letterKey(char ch) {
        char upper = Character.toUpperCase(ch);
        if (upper >= 'A' && upper <= 'M') {
            return String.valueOf((char) (LETTER_A_M_BASE + (upper - 'A')));
        }
        if (upper >= 'N' && upper <= 'Z') {
            return String.valueOf((char) (LETTER_N_Z_BASE + (upper - 'N')));
        }
        if (upper >= '0' && upper <= '9') {
            return String.valueOf((char) (DIGIT_BASE + (upper - '0')));
        }
        return String.valueOf(ch);
    }

    /**
     * 构造字母或数字自绘键帽图标组件。
     */
    public static MutableComponent letterKeyCap(char ch) {
        return icon(letterKey(ch));
    }

    /**
     * 构造鼠标滚轮组合图标（Silver 中性鼠标 + 青色上下箭头）。
     */
    public static MutableComponent mouseScroll() {
        return Component.empty()
                .append(icon(MOUSE_NEUTRAL, ChatFormatting.WHITE))
                .append(icon(ARROW_UP_DOWN, ChatFormatting.AQUA));
    }

    /**
     * 构造鼠标左键图标组件（Silver 字体）。
     */
    public static MutableComponent mouseLeft() {
        return icon(MOUSE_LEFT, ChatFormatting.WHITE);
    }

    /**
     * 构造鼠标右键图标组件（Silver 字体）。
     */
    public static MutableComponent mouseRight() {
        return icon(MOUSE_RIGHT, ChatFormatting.WHITE);
    }

    /**
     * 构造「2× 按键」双击提示组件。
     */
    public static MutableComponent doubleTap(Component keyIcon) {
        return Component.empty()
                .append(text("2×", ChatFormatting.YELLOW))
                .append(keyIcon);
    }

    /**
     * 构造「长按 + 按键」提示组件。
     */
    public static MutableComponent holdKey(Component keyIcon) {
        return Component.empty()
                .append(translatable("gtsandbox.hud.key.hold", ChatFormatting.GRAY))
                .append(text(" "))
                .append(keyIcon);
    }

    /**
     * 构造两个按键图标的组合键（如 SHIFT+右键）。
     */
    public static MutableComponent combo(Component first, Component second) {
        return Component.empty()
                .append(first)
                .append(text("+", ChatFormatting.DARK_GRAY))
                .append(second);
    }

    /**
     * 构造「左/右」并列键位提示（如 LMB/RMB 或 ←/→）。
     */
    public static MutableComponent pair(Component first, Component second) {
        return Component.empty()
                .append(first)
                .append(text("/", ChatFormatting.DARK_GRAY))
                .append(second);
    }

    /**
     * 根据玩家当前真实按键绑定生成按键图标组件；未收录按键自动回退为方括号文字。
     */
    public static MutableComponent keyCapForMapping(KeyMapping mapping) {
        return keyCapForInput(mapping.getKey());
    }

    /**
     * 将 MC 的 {@link InputConstants.Key} 映射到对应图标（鼠标走 Silver TTF，键盘走自绘图集）。
     */
    public static MutableComponent keyCapForInput(InputConstants.Key key) {
        if (key == InputConstants.UNKNOWN) {
            return text(I18n.get("gtsandbox.hud.key.unbound"), ChatFormatting.GRAY);
        }

        int value = key.getValue();
        if (key.getType() == InputConstants.Type.MOUSE) {
            return switch (value) {
                case GLFW.GLFW_MOUSE_BUTTON_LEFT -> mouseLeft();
                case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> mouseRight();
                case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> mouseScroll();
                default -> text("[M" + (value + 1) + "]", ChatFormatting.AQUA);
            };
        }

        if (key.getType() == InputConstants.Type.KEYSYM) {
            if (value >= GLFW.GLFW_KEY_A && value <= GLFW.GLFW_KEY_Z) {
                return letterKeyCap((char) ('A' + (value - GLFW.GLFW_KEY_A)));
            }
            if (value >= GLFW.GLFW_KEY_0 && value <= GLFW.GLFW_KEY_9) {
                return letterKeyCap((char) ('0' + (value - GLFW.GLFW_KEY_0)));
            }
            return switch (value) {
                case GLFW.GLFW_KEY_LEFT_SHIFT, GLFW.GLFW_KEY_RIGHT_SHIFT -> icon(KEY_SHIFT, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_LEFT_CONTROL, GLFW.GLFW_KEY_RIGHT_CONTROL -> icon(KEY_CTRL, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_LEFT_ALT, GLFW.GLFW_KEY_RIGHT_ALT -> icon(KEY_ALT, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_SPACE -> icon(KEY_SPACE, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_TAB -> icon(KEY_TAB, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> icon(KEY_ENTER, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_ESCAPE -> icon(KEY_ESC, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_LEFT -> icon(ARROW_LEFT, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_RIGHT -> icon(ARROW_RIGHT, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_UP -> icon(ARROW_UP, ChatFormatting.WHITE);
                case GLFW.GLFW_KEY_DOWN -> icon(ARROW_DOWN, ChatFormatting.WHITE);
                default -> text("[" + key.getDisplayName().getString() + "]", ChatFormatting.AQUA);
            };
        }

        return text("[" + key.getDisplayName().getString() + "]", ChatFormatting.AQUA);
    }
}
