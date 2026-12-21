package dev.aurora.client.hud;

import dev.aurora.client.theme.Theme;
import dev.aurora.client.util.ColorUtil;
import dev.aurora.client.util.RenderUtil;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Пинг до сервера.
 */
public class PingHud extends HudModule {

    public PingHud() {
        super("Пинг", "Задержка до сервера в миллисекундах", 0.005f, 0.150f);
    }

    @Override
    public int width() {
        // ширина — по фактической (закэшированной) строке «Пинг: 123 ms»
        return capsuleW("Пинг: " + pingText(), theme());
    }

    /** Та же закэшированная строка, что рисуется. */
    private String pingText() {
        Minecraft mc = Minecraft.getInstance();
        return cached("ping", 500, () -> {
            int p = WatermarkHud.ping(mc);
            return p < 0 ? "—" : p + " ms";
        });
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
        String value = pingText();
        int ping = WatermarkHud.ping(mc);
        int color = ping < 0 ? theme.textSecondary() : ping < 80 ? ColorUtil.rgb(134, 239, 172)
                : ping < 160 ? ColorUtil.rgb(253, 224, 71) : ColorUtil.rgb(252, 165, 165);
        RenderUtil.drawText(g, font, "Пинг: ", PAD, 3, theme.textSecondary(), theme);
        RenderUtil.drawText(g, font, value, PAD + RenderUtil.width(font, "Пинг: ", theme), 3, color, theme);
    }
}
