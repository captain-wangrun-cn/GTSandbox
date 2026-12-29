package work.wstudio.gtsandbox.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

/**
 * 深色扁平控制终端自绘按钮（替代厚重的原版灰色石质按钮）。
 * <p>
 * 支持常规操作、分段选中态、语义强调色、危险操作、标签页、左侧列表项与右上角关闭按钮，
 * 全部与 {@link GiantessControlScreen} 的深蓝灰卡片视觉体系保持一致。
 */
public class TerminalButton extends Button {

    /** 按钮视觉语义变体 */
    public enum Variant {
        NORMAL,
        OPTION,
        OPTION_ACTIVE,
        ACCENT_AQUA,
        ACCENT_GOLD,
        ACCENT_PURPLE,
        DANGER,
        DANGER_CONFIRM,
        TAB,
        TAB_ACTIVE,
        LIST_ITEM,
        LIST_ITEM_SELECTED,
        CLOSE
    }

    private Variant variant;
    private boolean alignLeft;
    private float barRatio = -1.0F;                                 // 底部进度条比例（<0 表示不绘制）
    private int barColor = 0xFF38D996;                              // 底部进度条填充色

    public TerminalButton(int x, int y, int width, int height,
                          Component message, OnPress onPress,
                          Variant variant, boolean alignLeft,
                          @Nullable Tooltip tooltip) {
        super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        this.variant = variant;
        this.alignLeft = alignLeft;
        if (tooltip != null) {
            this.setTooltip(tooltip);
        }
    }

    public static TerminalButton of(int x, int y, int width, int height,
                                    Component message, OnPress onPress,
                                    Variant variant) {
        return new TerminalButton(x, y, width, height, message, onPress, variant, false, null);
    }

    public static TerminalButton of(int x, int y, int width, int height,
                                    Component message, OnPress onPress,
                                    Variant variant, @Nullable Tooltip tooltip) {
        return new TerminalButton(x, y, width, height, message, onPress, variant, false, tooltip);
    }

    public static TerminalButton listItem(int x, int y, int width, int height,
                                          Component message, OnPress onPress,
                                          boolean selected, @Nullable Tooltip tooltip) {
        Variant v = selected ? Variant.LIST_ITEM_SELECTED : Variant.LIST_ITEM;
        return new TerminalButton(x, y, width, height, message, onPress, v, true, tooltip);
    }

    public void setVariant(Variant variant) {
        this.variant = variant;
    }

    /**
     * 设置按钮底部 2px 数值进度条（传负数则关闭绘制，不会遮挡 Tooltip）。
     */
    public void setProgressBar(float ratio, int color) {
        this.barRatio = Mth.clamp(ratio, 0.0F, 1.0F);
        this.barColor = color;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int x = this.getX();
        int y = this.getY();
        int w = this.getWidth();
        int h = this.getHeight();
        boolean hovered = this.isActive() && this.isHoveredOrFocused();

        int bg = this.resolveBackground(hovered);
        int border = this.resolveBorder(hovered);

        // 1. 主体填充与 1px 清晰边框
        if (bg != 0) {
            graphics.fill(x, y, x + w, y + h, bg);
        }
        if (border != 0) {
            graphics.renderOutline(x, y, w, h, border);
        }

        // 2. 语义强调条（进度条优先替代默认底条，选中态底部亮条 / 列表选中态左侧亮条 / 标签页底部连接指示）
        if (this.barRatio >= 0.0F && w > 8) {
            int barX = x + 2;
            int barW = w - 4;
            int barY = y + h - 3;
            graphics.fill(barX, barY, barX + barW, barY + 2, 0x660C111C);
            int fillW = Math.round(barW * this.barRatio);
            if (fillW > 0) {
                graphics.fill(barX, barY, barX + fillW, barY + 2, this.barColor);
            }
        } else if (this.variant == Variant.LIST_ITEM_SELECTED) {
            graphics.fill(x, y + 1, x + 2, y + h - 1, 0xFF45E6A8);
        } else if (this.variant == Variant.TAB_ACTIVE) {
            graphics.fill(x + 1, y + h - 2, x + w - 1, y + h, 0xFF55C2FF);
            // 抹平底部边框，使激活标签页与下方内容区自然衔接
            graphics.fill(x + 1, y + h - 1, x + w - 1, y + h, 0xFF55C2FF);
        } else if (this.variant == Variant.OPTION_ACTIVE && this.isActive()) {
            graphics.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, 0xFF45E6A8);
        }

        // 3. 文字绘制（禁用态自动降对比度，单行垂直居中）
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        int textColor = this.resolveTextColor(hovered);
        Component msg = this.getMessage();
        int textW = font.width(msg);
        int textY = y + (h - 8) / 2;
        int textX = this.alignLeft
                ? x + 5
                : x + Math.max(2, (w - textW) / 2);

        if (this.variant == Variant.LIST_ITEM_SELECTED && this.alignLeft) {
            textX = x + 6;
        }

        // 防止极端窄屏溢出控件右边缘
        graphics.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
        graphics.drawString(font, msg, textX, textY, textColor | Mth.ceil(this.alpha * 255.0F) << 24);
        graphics.disableScissor();
    }

    private int resolveBackground(boolean hovered) {
        if (!this.isActive()) {
            return switch (this.variant) {
                case TAB, LIST_ITEM -> 0x20151B28;
                default -> 0x80181F2E;
            };
        }
        return switch (this.variant) {
            case NORMAL -> hovered ? 0xFF2D3852 : 0xFF21293C;
            case OPTION -> hovered ? 0xFF283249 : 0xFF1D2435;
            case OPTION_ACTIVE -> hovered ? 0xFF214D43 : 0xFF1A3B34;
            case ACCENT_AQUA -> hovered ? 0xFF1F4257 : 0xFF1A3244;
            case ACCENT_GOLD -> hovered ? 0xFF4A3A1E : 0xFF362B18;
            case ACCENT_PURPLE -> hovered ? 0xFF3E2952 : 0xFF2E203D;
            case DANGER -> hovered ? 0xFF522530 : 0xFF361B23;
            case DANGER_CONFIRM -> hovered ? 0xFF7A2634 : 0xFF5E1D28;
            case TAB -> hovered ? 0x90253047 : 0x55181F2F;
            case TAB_ACTIVE -> 0xFF232D44;
            case LIST_ITEM -> hovered ? 0xB0253047 : 0x401A2132;
            case LIST_ITEM_SELECTED -> hovered ? 0xFF243A3A : 0xFF1D3033;
            case CLOSE -> hovered ? 0xFF8C2D3B : 0x00000000;
        };
    }

    private int resolveBorder(boolean hovered) {
        if (!this.isActive()) {
            return switch (this.variant) {
                case TAB, LIST_ITEM, CLOSE -> 0x00000000;
                default -> 0x552B364E;
            };
        }
        return switch (this.variant) {
            case NORMAL -> hovered ? 0xFF6278A6 : 0xFF3B4866;
            case OPTION -> hovered ? 0xFF52668F : 0xFF323E58;
            case OPTION_ACTIVE -> hovered ? 0xFF55F0B5 : 0xFF38C98E;
            case ACCENT_AQUA -> hovered ? 0xFF5CC8FF : 0xFF388EB8;
            case ACCENT_GOLD -> hovered ? 0xFFFFC14D : 0xFFC28E30;
            case ACCENT_PURPLE -> hovered ? 0xFFD08CFF : 0xFF935FB8;
            case DANGER -> hovered ? 0xFFE65C6E : 0xFFA63E4C;
            case DANGER_CONFIRM -> 0xFFFF5566;
            case TAB -> hovered ? 0x8046587D : 0x40303C56;
            case TAB_ACTIVE -> 0xFF566E9E;
            case LIST_ITEM -> hovered ? 0x9046587D : 0x352B364E;
            case LIST_ITEM_SELECTED -> 0xFF38B886;
            case CLOSE -> hovered ? 0xFFFF6B7D : 0x00000000;
        };
    }

    private int resolveTextColor(boolean hovered) {
        if (!this.isActive()) {
            return 0x6C758C;
        }
        return switch (this.variant) {
            case CLOSE -> hovered ? 0xFFFFFF : 0xA0AABF;
            case TAB -> hovered ? 0xE6ECFA : 0x9CA8C2;
            case TAB_ACTIVE -> 0xFFFFFF;
            default -> hovered ? 0xFFFFFF : 0xE6EBF5;
        };
    }
}
