package dev.aurora.client.theme;

import com.google.gson.JsonObject;
import dev.aurora.client.util.ColorUtil;
import dev.aurora.client.util.FrameClock;

/**
 * Тема оформления клиента: цвета, прозрачность, блюр, анимации.
 * Сохраняется и загружается вместе с конфигом модулей.
 */
public class Theme {
    public static final String CLIENT_NAME = "Aurora";
    public static final String CLIENT_VERSION = "1.0.7.1";
    public static final String MC_VERSION = "1.21.11";

    /** Основной акцентный цвет (по умолчанию — фиолетовый, как на референсе). */
    public int accent = ColorUtil.rgb(139, 92, 246);
    /** Второй цвет градиента. */
    public int accent2 = ColorUtil.rgb(99, 102, 241);
    /** Радужный режим акцента. */
    public boolean rainbow = false;
    /** Прозрачность панелей (0..1) — стиль Wexside/Delta: rgba(15, 16, 22, 0.82). */
    public float backgroundAlpha = 0.82f;
    /** Сила блюра за меню (0..10). */
    public int blurStrength = 10;
    /** Включить блюр за меню. */
    public boolean blur = true;
    /** Плавные анимации интерфейса. */
    public boolean animations = true;
    /** Использовать кастомный шрифт Inter. */
    public boolean customFont = true;
    /** Клавиша открытия меню (GLFW-код, по умолчанию — левый Ctrl). */
    public int menuKey = 341;
    /** Сетка и привязка в HUD-редакторе. */
    public boolean hudGrid = true;

    /** Пресеты акцента: name -> [accent, accent2]. */
    public static final String[][] PRESETS = {
            {"Фиалка", "8B5CF6", "6366F1"},
            {"Закат", "F97316", "EC4899"},
            {"Океан", "06B6D4", "3B82F6"},
            {"Изумруд", "10B981", "84CC16"},
            {"Рубин", "EF4444", "F43F5E"},
            {"Золото", "F59E0B", "FDE047"},
            {"Роза", "EC4899", "F472B6"},
            {"Аметист", "A78BFA", "C084FC"},
            {"Лайм", "A3E635", "22C55E"},
            {"Магма", "F43F5E", "FB923C"},
            {"Ночь", "38BDF8", "818CF8"},
            {"Мята", "2DD4BF", "34D399"},
    };

    public int accent(float t) {
        if (rainbow) {
            return ColorUtil.rainbow(3.5f, 0.72f, 1.0f, (long) (t * 3000));
        }
        return ColorUtil.lerp(accent, accent2, t);
    }

    /** Кэш акцента на текущий кадр: accentNow() вызывается десятки раз за кадр. */
    private long accentCacheAt = Long.MIN_VALUE;
    private int accentCache = 0;

    /** Акцентный цвет с учётом времени (кэшируется на кадр). */
    public int accentNow() {
        long now = FrameClock.now();
        if (now != accentCacheAt) {
            accentCache = accent((float) (Math.sin(now / 2000.0) * 0.5 + 0.5));
            accentCacheAt = now;
        }
        return accentCache;
    }

    /** Радиус скругления панелей, карточек и кнопок (Wexside/Delta — 8px). */
    public static final float PANEL_RADIUS = 8f;

    public int panelColor() {
        return ColorUtil.alpha(ColorUtil.rgb(15, 16, 22), (int) (backgroundAlpha * 255));
    }

    /** Плотная подложка модальных окон и пипетки цвета — почти непрозрачная. */
    public int modalColor() {
        return ColorUtil.alpha(ColorUtil.rgb(11, 12, 18), 243);
    }

    public int borderColor() {
        return ColorUtil.rgba(255, 255, 255, 26);
    }

    public int textPrimary() {
        return ColorUtil.rgb(242, 243, 247);
    }

    public int textSecondary() {
        return ColorUtil.rgba(235, 236, 244, 145);
    }

    /* ------------------------------------------------------------------ */
    /*  Сохранение / загрузка                                             */
    /* ------------------------------------------------------------------ */

    /** Сброс темы к значениям по умолчанию. */
    public void resetToDefault() {
        accent = ColorUtil.rgb(139, 92, 246);
        accent2 = ColorUtil.rgb(99, 102, 241);
        rainbow = false;
        backgroundAlpha = 0.82f;
        blurStrength = 10;
        blur = true;
        animations = true;
        customFont = true;
        menuKey = 341;
        hudGrid = true;
    }

    public JsonObject save() {
        JsonObject o = new JsonObject();
        o.addProperty("accent", Integer.toHexString(accent));
        o.addProperty("accent2", Integer.toHexString(accent2));
        o.addProperty("rainbow", rainbow);
        o.addProperty("backgroundAlpha", backgroundAlpha);
        o.addProperty("blurStrength", blurStrength);
        o.addProperty("blur", blur);
        o.addProperty("animations", animations);
        o.addProperty("customFont", customFont);
        o.addProperty("menuKey", menuKey);
        o.addProperty("hudGrid", hudGrid);
        return o;
    }

    public void load(JsonObject o) {
        if (o == null) {
            return;
        }
        try {
            if (o.has("accent")) {
                accent = (int) (0xFF000000L | Long.parseLong(o.get("accent").getAsString(), 16));
            }
            if (o.has("accent2")) {
                accent2 = (int) (0xFF000000L | Long.parseLong(o.get("accent2").getAsString(), 16));
            }
            rainbow = o.has("rainbow") && o.get("rainbow").getAsBoolean();
            if (o.has("backgroundAlpha")) {
                // битые значения (отрицательные, NaN) не должны ломать рендер
                backgroundAlpha = clampFraction(o.get("backgroundAlpha").getAsFloat());
            }
            if (o.has("blurStrength")) {
                blurStrength = (int) clampRange(o.get("blurStrength").getAsInt(), 0, 10);
            }
            blur = !o.has("blur") || o.get("blur").getAsBoolean();
            animations = !o.has("animations") || o.get("animations").getAsBoolean();
            customFont = !o.has("customFont") || o.get("customFont").getAsBoolean();
            if (o.has("menuKey")) {
                menuKey = (int) clampRange(o.get("menuKey").getAsInt(), 0, 348);
            }
            hudGrid = !o.has("hudGrid") || o.get("hudGrid").getAsBoolean();
        } catch (Exception ignored) {
        }
    }

    /** 0..1 без NaN/Infinity. */
    private static float clampFraction(float v) {
        return Float.isFinite(v) ? Math.max(0f, Math.min(1f, v)) : 0f;
    }

    /** Диапазон int с защитой от мусора из конфига. */
    private static long clampRange(long v, long min, long max) {
        return Math.max(min, Math.min(max, v));
    }
}
