package dev.aurora.client.hud;

import dev.aurora.client.theme.Theme;
import dev.aurora.client.util.ClickTracker;
import dev.aurora.client.util.RenderUtil;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Количество кликов в секунду (ЛКМ + ПКМ).
 */
public class CpsHud extends HudModule {

    public CpsHud() {
        super("CPS", "Клики в секунду", 0.005f, 0.300f);
    }

    @Override
    public int width() {
        // ширина — по фактической (закэшированной) строке «CPS: 12»
        return capsuleW("CPS: " + cpsText(), theme());
    }

    /** Та же закэшированная строка, что рисуется. */
    private String cpsText() {
        return cached("cps", 250, () -> String.valueOf(ClickTracker.leftCps() + ClickTracker.rightCps()));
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
        String cpsStr = cpsText();
        RenderUtil.drawText(g, font, "CPS: ", PAD, 3, theme.textSecondary(), theme);
        RenderUtil.drawText(g, font, cpsStr, PAD + RenderUtil.width(font, "CPS: ", theme), 3, theme.accentNow(), theme);
    }
}
