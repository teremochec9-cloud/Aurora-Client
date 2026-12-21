package dev.aurora.client.hud;

import dev.aurora.client.AuroraClient;
import dev.aurora.client.module.Module;
import dev.aurora.client.module.ModuleManager;
import dev.aurora.client.theme.Theme;
import dev.aurora.client.util.Animation;
import dev.aurora.client.util.ColorUtil;
import dev.aurora.client.util.GfxEngine;
import dev.aurora.client.util.RenderUtil;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ArrayList — вертикальный список включённых модулей у правого края
 * (стиль Wexside / Delta).
 *
 * <p>Каждая запись — отдельная капсула с динамической шириной от ширины
 * текста + ровные отступы (как у остальных HUD-элементов). Записи
 * отсортированы по ширине по убыванию — список читается как «пирамида».
 * Цвет текста плавно стекает от акцента к акценту-2 по списку. Новая
 * запись влетает справа с затуханием (появление — slide-in).</p>
 *
 * <p>Список пересобирается только при смене набора включённых модулей:
 * в кадре нет ни аллокаций, ни измерений текста.</p>
 */
public class ArrayListHud extends HudModule {
    /** Высота одной записи. */
    private static final int LINE_H = 12;
    /** Скругление капсулы записи. */
    private static final int RADIUS = 4;
    /** Сколько пикселей записи «влетают» справа. */
    private static final float SLIDE = 18f;

    /** Одна запись: имя модуля и анимация появления. */
    private static final class Entry {
        final String name;
        final Animation appear = new Animation(0f, 14);
        /** Запись есть в текущем списке (для slide-in при повторном вкл.). */
        boolean listed;

        Entry(String name) {
            this.name = name;
        }
    }

    /** Живые записи в порядке отрисовки (пересобираются по сигнатуре). */
    private final List<Entry> entries = new ArrayList<>();
    /** Анимации по имени: у выключенной записи состояние сохраняется. */
    private final Map<String, Entry> known = new HashMap<>();
    /** Ширины записей по имени (меряются только при пересборке). */
    private final Map<String, Integer> widthByName = new HashMap<>();
    /** Сигнатура набора включённых модулей (0 — ещё не собран). */
    private int signature;

    public ArrayListHud() {
        super("Модули", "Список включённых модулей (ArrayList)", 0.995f, 0.075f);
        anchorX = 2; // правый край
        // у ArrayList своя подложка на каждую запись — общая капсула не нужна
        background.set(false);
    }

    /** Сигнатура включённых модулей: меняется — пересобираем список. */
    private static int enabledSignature() {
        int sig = 1;
        for (Module m : ModuleManager.all()) {
            sig = sig * 31 + (m.isEnabled() ? 1 : 0);
        }
        return sig;
    }

    /** Пересборка записей при смене набора включённых модулей. */
    private void rebuild(Theme theme) {
        int sig = enabledSignature();
        if (sig == signature) {
            return;
        }
        signature = sig;
        Font font = Minecraft.getInstance().font;
        // прошлый набор помечаем «выбывшим» — вернувшиеся записи снова
        // влетают справа (slide-in), а не появляются мгновенно
        for (Entry e : entries) {
            e.listed = false;
        }
        entries.clear();
        widthByName.clear();
        for (Module m : ModuleManager.all()) {
            if (m == this || !m.isEnabled()) {
                continue;
            }
            Entry e = known.computeIfAbsent(m.name, Entry::new);
            if (!e.listed) {
                e.appear.snap(0f);
                e.listed = true;
            }
            e.appear.to(1f);
            entries.add(e);
            widthByName.put(e.name, RenderUtil.width(font, e.name, theme));
        }
        // «пирамида»: широкие записи сверху
        entries.sort(Comparator.comparingInt((Entry e) -> widthByName.get(e.name)).reversed());
    }

    @Override
    public int width() {
        rebuild(AuroraClient.theme());
        int w = 0;
        for (Entry e : entries) {
            w = Math.max(w, widthByName.get(e.name));
        }
        // даже пустой список имеет вменяемый bbox для редактора
        return Math.max(40, w + PAD * 2);
    }

    @Override
    public int height() {
        rebuild(AuroraClient.theme());
        return Math.max(LINE_H, entries.size() * LINE_H);
    }

    @Override
    protected void renderContent(GuiGraphics g, Font font, DeltaTracker dt, Theme theme, Minecraft mc) {
        rebuild(theme);
        int n = entries.size();
        if (n == 0) {
            return;
        }
        int accentA = theme.accentNow();
        int accentB = theme.accent(1.0f);
        int totalW = width();
        for (int i = 0; i < n; i++) {
            Entry e = entries.get(i);
            float a = Animation.smooth(Math.max(0f, Math.min(1f, e.appear.update())));
            if (a <= 0.01f) {
                e.appear.snap(1f);
                a = 1f;
            }
            float slide = (1f - a) * SLIDE;
            int textW = widthByName.get(e.name);
            float capW = textW + PAD * 2;
            // запись прижата к правому краю элемента, слева — «влетает»
            float x = totalW - capW - slide;
            float y = i * (float) LINE_H;
            // цвет текста стекает по списку от акцента к акценту-2
            int tint = n == 1 ? accentA
                    : ColorUtil.lerp(accentA, accentB, i / (float) (n - 1));
            // капсула записи: динамическая ширина от текста + ровные отступы
            RenderUtil.rounded(g, x, y, capW, LINE_H, RADIUS,
                    ColorUtil.rgba(10, 11, 18, (int) (150 * a)));
            GfxEngine.roundedGradient(g, x, y, capW, LINE_H, RADIUS,
                    ColorUtil.rgba(255, 255, 255, (int) (14 * a)),
                    ColorUtil.rgba(255, 255, 255, (int) (2 * a)));
            RenderUtil.roundedOutline(g, x, y, capW, LINE_H, RADIUS,
                    ColorUtil.rgba(255, 255, 255, (int) (26 * a)));
            RenderUtil.drawText(g, font, e.name, x + PAD, y + (LINE_H - RenderUtil.fontHeight(font)) / 2f + 0.5f,
                    ColorUtil.alpha(tint, (int) (255 * a)), theme);
        }
    }
}
