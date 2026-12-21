package dev.aurora.client.hud;

import dev.aurora.client.theme.Theme;
import dev.aurora.client.util.ColorUtil;
import dev.aurora.client.util.RenderUtil;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Счётчик FPS.
 */
public class FpsHud extends HudModule {

    public FpsHud() {
        super("FPS", "Количество кадров в секунду", 0.005f, 0.075f);
    }

    @Override
    public int width() {
        // ширина — по фактической (закэшированной) строке: капсула
        // обнимает текст, отступы одинаковые с обеих сторон
        return capsuleW("FPS: " + fpsText(), theme());
    }

    /** Та же закэшированная строка, что рисуется (без «дыхания» ширины). */
    private String fpsText() {
        Minecraft mc = Minecraft.getInstance();
        return cached("fps", 250, () -> String.valueOf(mc.getFps()));
    }

    @Override
    public int height() {
        return 15;
    }

    private Theme theme() {
        return dev.aurora.client.AuroraClient.theme();
    }

    @Override
    protected void renderContent(GuiGraphics g, Font font, DeltaTracker dt, Theme theme, Minecraft mc) {
        String fpsStr = fpsText();
        int fps = mc.getFps();
        int color = fps >= 120 ? ColorUtil.rgb(134, 239, 172) : fps >= 60 ? theme.textPrimary() : ColorUtil.rgb(252, 165, 165);
        RenderUtil.drawText(g, font, "FPS: ", PAD, 3, theme.textSecondary(), theme);
        RenderUtil.drawText(g, font, fpsStr, PAD + RenderUtil.width(font, "FPS: ", theme), 3, color, theme);
    }
}
