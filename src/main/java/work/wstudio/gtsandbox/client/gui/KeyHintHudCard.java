package work.wstudio.gtsandbox.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.List;

/**
 * 右下角统一按键提示 HUD 卡片渲染器（供掌心互动、身体攀爬等状态共用，保持视觉语言一致）：
 * 半透明深色底板 + 左侧彩色强调条 + 自适应双列键帽排版 + 可选进度条。
 */
public final class KeyHintHudCard {

    private static final int PAD_X = 7;
    private static final int PAD_Y = 6;
    private static final int COL_GAP = 10;
    private static final int TITLE_HEIGHT = 13;
    private static final int ROW_HEIGHT = 14; // Silver 鼠标图标高 14px，留足行高避免上下贴边
    private static final int PROGRESS_BLOCK_HEIGHT = 8;
    private static final int PROGRESS_BAR_HEIGHT = 5;
    private static final int MARGIN_RIGHT = 10;
    private static final int MARGIN_BOTTOM = 36;

    /**
     * 单行按键提示项（左侧按键图标 + 右侧中文说明）。
     */
    public record KeyHintRow(Component key, Component desc) {
    }

    private KeyHintHudCard() {
    }

    /**
     * 在屏幕右下角（快捷栏上方）绘制按键提示卡片。
     */
    public static void render(GuiGraphics graphics,
                              int screenW,
                              int screenH,
                              String title,
                              int accentColor,
                              List<KeyHintRow> rows,
                              boolean showProgress,
                              float progress) {
        Font font = Minecraft.getInstance().font;
        int keyColW = 0;
        int descColW = 0;
        for (KeyHintRow row : rows) {
            keyColW = Math.max(keyColW, font.width(row.key()));
            descColW = Math.max(descColW, font.width(row.desc()));
        }

        int contentW = Math.max(font.width(title), keyColW + COL_GAP + descColW);
        int boxW = contentW + PAD_X * 2;
        int boxH = PAD_Y * 2 + TITLE_HEIGHT + rows.size() * ROW_HEIGHT
                + (showProgress ? PROGRESS_BLOCK_HEIGHT : 0);

        int boxX = screenW - boxW - MARGIN_RIGHT;
        int boxY = Math.max(10, screenH - boxH - MARGIN_BOTTOM);

        // 半透明深色卡片 + 外边框 + 左侧彩色强调条
        graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xB8141824);
        graphics.renderOutline(boxX, boxY, boxW, boxH, 0x904F5D7A);
        graphics.fill(boxX, boxY, boxX + 2, boxY + boxH, accentColor);

        int textX = boxX + PAD_X;
        int textY = boxY + PAD_Y;
        graphics.drawString(font, title, textX, textY, 0xFFFFFF);
        textY += TITLE_HEIGHT;

        for (KeyHintRow row : rows) {
            graphics.drawString(font, row.key(), textX, textY, 0xFFFFFF);
            graphics.drawString(font, row.desc(), textX + keyColW + COL_GAP, textY, 0xE6E6E6);
            textY += ROW_HEIGHT;
        }

        if (showProgress) {
            int barY = textY + 1;
            int barW = boxW - PAD_X * 2;
            graphics.fill(textX, barY, textX + barW, barY + PROGRESS_BAR_HEIGHT, 0xAA262E40);
            int filledW = Math.round(barW * Mth.clamp(progress, 0.0F, 1.0F));
            if (filledW > 0) {
                graphics.fill(textX, barY, textX + filledW, barY + PROGRESS_BAR_HEIGHT, accentColor);
            }
        }
    }
}
