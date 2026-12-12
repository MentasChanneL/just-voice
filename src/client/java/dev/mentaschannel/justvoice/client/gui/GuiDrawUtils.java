package dev.mentaschannel.justvoice.client.gui;

import net.minecraft.client.gui.GuiGraphics;

/** Small GUI drawing helpers shared by participant screens and the speaker HUD. */
public final class GuiDrawUtils {
    private GuiDrawUtils() {
    }

    public static void drawOutline(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            int color
    ) {
        if (width <= 0 || height <= 0) {
            return;
        }

        graphics.fill(x, y, x + width, y + 1, color);
        if (height > 1) {
            graphics.fill(x, y + height - 1, x + width, y + height, color);
        }
        if (height > 2) {
            graphics.fill(x, y + 1, x + 1, y + height - 1, color);
            if (width > 1) {
                graphics.fill(x + width - 1, y + 1, x + width, y + height - 1, color);
            }
        }
    }
}
