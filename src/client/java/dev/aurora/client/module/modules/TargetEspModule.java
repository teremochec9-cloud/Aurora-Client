package dev.aurora.client.module.modules;

import dev.aurora.client.hud.HudEditorScreen;
import dev.aurora.client.module.Category;
import dev.aurora.client.module.Module;
import dev.aurora.client.module.settings.BooleanSetting;
import dev.aurora.client.module.settings.ColorSetting;
import dev.aurora.client.module.settings.ModeSetting;
import dev.aurora.client.module.settings.NumberSetting;
import dev.aurora.client.theme.Theme;
import dev.aurora.client.util.Animation;
import dev.aurora.client.util.ColorUtil;
import dev.aurora.client.util.FrameClock;
import dev.aurora.client.util.GfxEngine;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Target ESP: подсветка целей в мире. Сущности проецируются на экран
 * (ванильный {@link GameRenderer#projectPointToScreen(Vec3)} с учётом FOV
 * и зума Aurora), поверх прямоугольника цели NanoVG рисует стиль.
 *
 * <p>Стиль «Круг» (по умолчанию) — фирменная подсветка: большой мягкий
 * круг, моб целиком сидит внутри с «воздухом» (радиус от экранной высоты
 * цели, а не от диагонали рамки). Круг плавно «дышит» и летит вверх-вниз
 * по синусоиде от абсолютного времени, край — гауссов: три слоя штрихов
 * всё уже и всё ярче плюс радиальное пятно. Внутри летают две дуги-«кометы»
 * навстречу друг другу, у ног цели — светящееся кольцо-якорь в мировой
 * проекции, под кругом — плавная полоска здоровья.</p>
 *
 * <p>Стиль «Призрак» — квадрат-подложка, два вращающихся ромба навстречу
 * друг другу, кольцо вдоль тела цели, светящийся диск под ногами и три
 * «призрака», кружащих вокруг противника. Все углы — от абсолютного
 * времени {@link FrameClock}: движение идеально плавное и не зависит
 * от тиков.</p>
 */
public class TargetEspModule extends Module {
    /** Максимум целей в режиме «Ближайшие». */
    private static final int MAX_TARGETS = 6;
    /** Отладка подбора целей (AURORA_ESP_DEBUG=1). */
    private static final boolean DEBUG = System.getenv("AURORA_ESP_DEBUG") != null;
    private long lastDebugLog;
    private long lastBboxLog;

    public final ModeSetting mode = new ModeSetting("Режим",
            new String[]{"Под прицелом", "Ближайшие"}, 0, "Кого подсвечивать");
    public final NumberSetting range = new NumberSetting("Дальность", 8.0f, 3.0f, 32.0f, 1.0f, 0,
            "Радиус поиска целей в блоках");
    public final ModeSetting style = new ModeSetting("Стиль",
            new String[]{"Круг", "Призрак", "Рамка", "Уголки", "Свечение"}, 0, "Как рисовать подсветку");
    public final NumberSetting circleRadius = new NumberSetting("Радиус круга", 1.05f, 0.9f, 1.8f, 0.05f, 2,
            "Насколько круг больше цели");
    public final NumberSetting speed = new NumberSetting("Скорость", 1.0f, 0.2f, 3.0f, 0.1f, 1,
            "Скорость полёта круга и дуг");
    public final BooleanSetting glow = new BooleanSetting("Свечение", true,
            "Мягкое размытое свечение вокруг круга");
    public final BooleanSetting customColor = new BooleanSetting("Свой цвет", false,
            "Использовать свой цвет вместо акцента темы");
    public final ColorSetting color = new ColorSetting("Цвет", 0xFF8B5CF6, "Цвет подсветки в стиле «Круг»");
    public final BooleanSetting playersOnly = new BooleanSetting("Только игроки", true,
            "В режиме «Ближайшие» показывать лишь игроков");
    public final BooleanSetting health = new BooleanSetting("Здоровье", true,
            "Полоска здоровья под рамкой");

    public TargetEspModule() {
        super("Target ESP", "Подсветка цели: круг с дугами, призраки, рамка, уголки", Category.VISUAL);
        addSettings(mode, range, style, circleRadius, speed, glow, customColor, color, playersOnly, health);
    }

    /** Состояние одной цели: альфа появления, сглаженное здоровье и
     *  сглаженный экранный прямоугольник (анти-дёргание 3D→2D). */
    private static final class Target {
        final Animation alpha = new Animation(0f, 12);
        Animation hp;
        /** «Хвост» урона: догоняет здоровье медленнее самой полоски. */
        Animation hpGhost;
        /** Сглаженный прямоугольник на экране (gui-px). */
        boolean rectInit;
        float x0, y0, x1, y1;
    }

    private final Map<Integer, Target> states = new HashMap<>();
    /** Список целей переиспользуется между кадрами (без аллокаций в кадре). */
    private final List<Entity> targets = new ArrayList<>();
    private static final Comparator<Entity> DIST_ORDER =
            Comparator.comparingDouble(e -> e.position().distanceToSqr(Minecraft.getInstance().player.position()));
    /** Время прошлого кадра (мс, FrameClock) — для сглаживания bbox. */
    private long lastFrameMs;

    /* Пул векторной математики: ноль аллокаций на цель за кадр. */
    private final Vector3f relV = new Vector3f();
    private final Vector3f viewV = new Vector3f();
    private final Quaternionf invRotQ = new Quaternionf();
    private final float[] diamond = new float[8];
    private final float[] diamond2 = new float[8];
    private final float[] ghostPts = new float[GHOST.length];
    /** Буфер дуг стиля «Круг» (до 34 точек). */
    private final float[] arcPts = new float[68];
    private float projX, projY;
    private Vec3 camPos;
    private float guiW, guiH;

    /** Силуэт призрака: купол + волнистый «хвост» (нормированные координаты). */
    private static final float[] GHOST = {
            -0.50f, 0.45f, -0.50f, -0.10f, -0.42f, -0.35f, -0.25f, -0.52f,
            0.00f, -0.58f, 0.25f, -0.52f, 0.42f, -0.35f, 0.50f, -0.10f,
            0.50f, 0.45f, 0.375f, 0.36f, 0.25f, 0.50f, 0.125f, 0.36f,
            0.00f, 0.50f, -0.125f, 0.36f, -0.25f, 0.50f, -0.375f, 0.36f
    };

    /**
     * Отрисовка подсветки. Вызывается из HUD-слоя Aurora каждый кадр.
     */
    public void renderTargets(GuiGraphics g, DeltaTracker dt, Theme theme, Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.screen instanceof HudEditorScreen) {
            return;
        }
        float pt = dt.getGameTimeDeltaPartialTick(!mc.isPaused());
        // ориентация камеры одна на кадр: инверсия в пуленепробиваемый вектор
        GameRenderer gr = mc.gameRenderer;
        camPos = gr.getMainCamera().position();
        gr.getMainCamera().rotation().conjugate(invRotQ);
        guiW = g.guiWidth();
        guiH = g.guiHeight();

        List<Entity> list = collectTargets(mc, pt);

        // дельта кадра для сглаживания bbox (кадронезависимая экспонента)
        long nowMs = FrameClock.now();
        float dtSec = Math.max(0.001f, Math.min(0.1f, (nowMs - lastFrameMs) / 1000.0f));
        lastFrameMs = nowMs;

        // альфа: цели из текущего набора плавно появляются,
        // выпавшие — плавно гаснут, затем удаляются из карты
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (Entity e : list) {
            seen.add(e.getId());
            states.computeIfAbsent(e.getId(), k -> new Target()).alpha.to(1f);
        }
        states.entrySet().removeIf(entry -> {
            Target t = entry.getValue();
            if (!seen.contains(entry.getKey())) {
                t.alpha.to(0f);
                if (t.alpha.isDone()) {
                    return true;
                }
            }
            t.alpha.update();
            return false;
        });

        float tSec = FrameClock.now() / 1000.0f;
        for (Entity e : list) {
            try {
                drawTarget(g, e, pt, tSec, dtSec, theme, mc);
            } catch (Exception ignored) {
                // проекция у края экрана/за камерой не должна ронять HUD
            }
        }
        if (DEBUG && FrameClock.now() - lastDebugLog > 2000) {
            lastDebugLog = FrameClock.now();
            org.slf4j.LoggerFactory.getLogger("Aurora/Test")
                    .info("AURORA_ESP_DEBUG: целей={}", list.size());
            if (!list.isEmpty()) {
                Entity e0 = list.get(0);
                org.slf4j.LoggerFactory.getLogger("Aurora/Test").info(
                        "AURORA_ESP_DEBUG: цель#0={} pos=({},{},{}) cam=({},{},{}) rot=({},{},{},{}) gui={}x{}",
                        e0.getName().getString(),
                        String.format("%.1f", e0.getX()), String.format("%.1f", e0.getY()),
                        String.format("%.1f", e0.getZ()),
                        String.format("%.1f", camPos.x), String.format("%.1f", camPos.y),
                        String.format("%.1f", camPos.z),
                        String.format("%.2f", mc.gameRenderer.getMainCamera().rotation().x),
                        String.format("%.2f", mc.gameRenderer.getMainCamera().rotation().y),
                        String.format("%.2f", mc.gameRenderer.getMainCamera().rotation().z),
                        String.format("%.2f", mc.gameRenderer.getMainCamera().rotation().w),
                        (int) guiW, (int) guiH);
            }
        }
    }

    /** Сбор целей по режиму (список переиспользуется). */
    private List<Entity> collectTargets(Minecraft mc, float pt) {
        double r2 = range.get() * range.get();
        targets.clear();
        if (mode.get().equals("Под прицелом")) {
            Entity e = mc.crosshairPickEntity;
            if (e instanceof LivingEntity le && le.isAlive() && !le.isSpectator()
                    && e != mc.player && e.position().distanceToSqr(mc.player.position()) <= r2) {
                targets.add(e);
            }
            return targets;
        }
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity le) || !le.isAlive() || le.isSpectator() || e == mc.player) {
                continue;
            }
            if (playersOnly.get() && !(e instanceof Player)) {
                continue;
            }
            if (e.position().distanceToSqr(mc.player.position()) > r2) {
                continue;
            }
            targets.add(e);
        }
        targets.sort(DIST_ORDER);
        while (targets.size() > MAX_TARGETS) {
            targets.remove(targets.size() - 1);
        }
        return targets;
    }

    /**
     * Проекция мировой точки на экран. Пишет в projX/projY, возвращает
     * видимость (перед камерой и в пределах экрана с запасом).
     */
    private boolean project(GameRenderer gr, double wx, double wy, double wz) {
        relV.set((float) (wx - camPos.x), (float) (wy - camPos.y), (float) (wz - camPos.z));
        invRotQ.transform(relV, viewV);
        if (viewV.z > 0) {
            return false; // точка за камерой
        }
        Vec3 ndc = gr.projectPointToScreen(new Vec3(wx, wy, wz));
        projX = (float) ((ndc.x + 1.0) * 0.5 * guiW);
        projY = (float) ((1.0 - ndc.y) * 0.5 * guiH);
        return projX > -80 && projX < guiW + 80 && projY > -80 && projY < guiH + 80;
    }

    /** Проекция AABB цели на экран и отрисовка подсветки.
     *  Прямоугольник на экране сглаживается по кадрам (экспонента,
     *  кадронезависимая) — резкие щелчки округления и «дыхание»
     *  bbox при повороте камеры превращаются в плавное движение. */
    private void drawTarget(GuiGraphics g, Entity e, float pt, float tSec, float dtSec,
                            Theme theme, Minecraft mc) {
        // интерполированный bbox: текущий AABB, доезжающий к позиции в кадре
        Vec3 interp = e.getPosition(pt);
        AABB bb = e.getBoundingBox().move(interp.subtract(e.position()));

        GameRenderer gr = mc.gameRenderer;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        int frontCorners = 0;
        for (double cx = bb.minX; ; cx = bb.maxX) {
            for (double cy = bb.minY; ; cy = bb.maxY) {
                for (double cz = bb.minZ; ; cz = bb.maxZ) {
                    relV.set((float) (cx - camPos.x), (float) (cy - camPos.y), (float) (cz - camPos.z));
                    invRotQ.transform(relV, viewV);
                    if (viewV.z <= 0) {
                        frontCorners++;
                        Vec3 ndc = gr.projectPointToScreen(new Vec3(cx, cy, cz));
                        float sx = (float) ((ndc.x + 1.0) * 0.5 * guiW);
                        float sy = (float) ((1.0 - ndc.y) * 0.5 * guiH);
                        minX = Math.min(minX, sx);
                        maxX = Math.max(maxX, sx);
                        minY = Math.min(minY, sy);
                        maxY = Math.max(maxY, sy);
                    }
                    if (cz == bb.maxZ) {
                        break;
                    }
                }
                if (cy == bb.maxY) {
                    break;
                }
            }
            if (cx == bb.maxX) {
                break;
            }
        }
        // если ни один угол не впереди — цель за камерой
        if (frontCorners == 0) {
            return;
        }

        // ===== сглаживание прямоугольника: float без округлений =====
        float pad = 3;
        float rawX0 = minX - pad;
        float rawY0 = minY - pad;
        float rawX1 = maxX + pad;
        float rawY1 = maxY + pad;
        Target st = states.get(e.getId());
        if (st == null) {
            return;
        }
        if (!st.rectInit) {
            st.x0 = rawX0;
            st.y0 = rawY0;
            st.x1 = rawX1;
            st.y1 = rawY1;
            st.rectInit = true;
        } else {
            // телепорт/резкая смена положения — без сглаживания
            float jump = Math.abs(rawX0 - st.x0) + Math.abs(rawY0 - st.y0)
                    + Math.abs(rawX1 - st.x1) + Math.abs(rawY1 - st.y1);
            float k = jump > 90f ? 1f : 1f - (float) Math.exp(-18f * dtSec);
            st.x0 += (rawX0 - st.x0) * k;
            st.y0 += (rawY0 - st.y0) * k;
            st.x1 += (rawX1 - st.x1) * k;
            st.y1 += (rawY1 - st.y1) * k;
        }
        float x0 = st.x0;
        float y0 = st.y0;
        float x1 = st.x1;
        float y1 = st.y1;

        if (DEBUG && FrameClock.now() - lastBboxLog > 2000) {
            lastBboxLog = FrameClock.now();
            org.slf4j.LoggerFactory.getLogger("Aurora/Test").info(
                    "AURORA_ESP_BBOX: {} corners={} bbox=({},{})-({},{})",
                    e.getName().getString(), frontCorners,
                    String.format("%.1f", x0), String.format("%.1f", y0),
                    String.format("%.1f", x1), String.format("%.1f", y1));
        }
        float bw = x1 - x0;
        float bh = y1 - y0;
        if (bw < 4 || bh < 6) {
            return;
        }
        if (x1 < 0 || x0 > guiW || y1 < 0 || y0 > guiH) {
            return; // целиком вне экрана
        }
        // ЦЕЛЬ ЗАПОЛНЯЕТ ЭКРАН — проекция мусорная: сущность вплотную к
        // камере (овца/свинья под ногами игрока) либо пересекает near-plane.
        // У такой цели все углы «взрываются» в стороны и ESP рисовал
        // огромные пустые круги на пол-экрана (замечено на скриншоте).
        if (bw > guiW * 0.72f || bh > guiH * 0.72f) {
            return;
        }
        // сущность ВПЛОТНУЮ к камере — проекция недостоверна, пропускаем
        if (e.position().distanceToSqr(camPos) < 1.6) {
            return;
        }

        float alpha = Animation.smooth(Math.max(0f, Math.min(1f, st.alpha.get())));
        if (alpha < 0.02f) {
            return;
        }
        int A = Math.round(alpha * 255f);
        int accent = theme.accentNow();
        int accent2 = theme.accent(1.0f);

        switch (style.get()) {
            case "Круг" -> drawCircleStyle(g, e, bb, x0, y0, bw, bh, accent, accent2, A, tSec, gr);
            case "Уголки" -> drawCorners(g, x0, y0, bw, bh, accent, accent2, A, tSec);
            case "Свечение" -> drawGlow(g, x0, y0, bw, bh, accent, accent2, A, tSec);
            case "Рамка" -> drawFrame(g, x0, y0, bw, bh, accent, A);
            default -> drawGhostStyle(g, e, bb, x0, y0, bw, bh, accent, accent2, A, tSec, gr);
        }
        if (health.get() && e instanceof LivingEntity le) {
            drawHealth(g, st, le, x0, y0, bw, y1, accent, A);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Стиль «Круг»: большой мягкий круг, моб целиком внутри. Круг        */
    /*  плавно летит вверх-вниз, край — гауссов (размытые слои штрихов)   */
    /* ------------------------------------------------------------------ */

    /** Геометрия круга для полоски здоровья (центр, низ круга, радиус). */
    private float healthCx, healthCyBottom, healthR;

    private void drawCircleStyle(GuiGraphics g, Entity e, AABB bb, float x, float y, float w, float h,
                                 int accent, int accent2, int A, float t, GameRenderer gr) {
        float k = A / 255f;
        int col = customColor.get() ? color.get() : accent;
        int col2 = customColor.get()
                ? ColorUtil.lerp(color.get(), ColorUtil.rgb(255, 255, 255), 0.30f)
                : accent2;
        float spd = Math.max(0.1f, speed.get());

        float cx = x + w / 2f;
        float cy = y + h / 2f;
        float halfDiag = (float) Math.sqrt(w * (float) w + h * (float) h) * 0.5f;

        // РАДИУС: круг щедрый — моб сидит внутри с «воздухом». Раньше R
        // прижимался к halfDiag и кольцо обнимало моба, читаясь как овал.
        // База — высота цели на экране: даже широкий моб остаётся внутри.
        float baseR = Math.max(h * 0.95f, w * 0.62f);
        float R = baseR * 1.15f * Math.max(0.9f, circleRadius.get());

        // плавный полёт вверх-вниз (чистый синус абсолютного времени):
        // амплитуда заметная, но круг никогда не отрывается от цели
        float amp = Math.max(1.5f, h * 0.16f);
        amp = Math.max(0f, Math.min(amp, R - halfDiag - 3f));
        float bob = (float) Math.sin(t * 1.55f * spd) * amp;
        float rcy = cy + bob;
        // лёгкое «дыхание» радиуса — круг живой
        R *= 1f + 0.02f * (float) Math.sin(t * 2.1f * spd);

        // ===== размытое свечение: радиальное пятно + широкие мягкие кольца =====
        if (glow.get()) {
            GfxEngine.radial(g, cx, rcy, R * 2.7f, ColorUtil.alpha(col, (int) (30 * k)), ColorUtil.alpha(col, 0));
            GfxEngine.ring(g, cx, rcy, (R + 9) * 2, ColorUtil.alpha(col, (int) (22 * k)), 5.5f);
            GfxEngine.ring(g, cx, rcy, (R + 4.5f) * 2, ColorUtil.alpha(col, (int) (44 * k)), 3.5f);
        }

        // ===== основной контур: три слоя всё уже и всё ярче — размытый
        // гауссов край вместо резкой линии =====
        GfxEngine.ring(g, cx, rcy, R * 2, ColorUtil.alpha(col, (int) (40 * k)), 8f);
        GfxEngine.ring(g, cx, rcy, R * 2, ColorUtil.alpha(col, (int) (85 * k)), 4.5f);
        GfxEngine.ring(g, cx, rcy, R * 2, ColorUtil.alpha(col, (int) (205 * k)), 2.2f);
        // внутренняя окантовка вторым цветом — объём
        GfxEngine.ring(g, cx, rcy, (R - 4.5f) * 2, ColorUtil.alpha(col2, (int) (80 * k)), 1f);
        // едва заметная заливка — внутренность читается как зона
        GfxEngine.circle(g, cx, rcy, R * 1.8f, ColorUtil.alpha(col, (int) (8 * k)));

        // ===== две дуги-«кометы», летящие по кругу навстречу друг другу =====
        float arcR = Math.max(6f, R - 6f);
        float headA = t * 1.9f * spd;
        float tailA = headA - 2.2f; // ~126°
        drawArc(g, cx, rcy, arcR, headA, tailA, ColorUtil.alpha(col, (int) (205 * k)), 2f);
        float headB = -t * 1.35f * spd + 2.4f;
        float tailB = headB - 1.45f;
        drawArc(g, cx, rcy, arcR * 0.99f, headB, tailB, ColorUtil.alpha(col2, (int) (150 * k)), 1.3f);
        // светящиеся «головки» комет
        GfxEngine.circle(g, cx + (float) Math.cos(headA) * arcR, rcy + (float) Math.sin(headA) * arcR,
                4f, ColorUtil.alpha(col, (int) (220 * k)));
        GfxEngine.circle(g, cx + (float) Math.cos(headA) * arcR, rcy + (float) Math.sin(headA) * arcR,
                1.8f, ColorUtil.rgba(255, 255, 255, (int) (215 * k)));
        GfxEngine.circle(g, cx + (float) Math.cos(headB) * arcR, rcy + (float) Math.sin(headB) * arcR,
                2.6f, ColorUtil.alpha(col2, (int) (185 * k)));

        // ===== кольцо-якорь у ног цели (мировая проекция): крупная
        // «подставка», а не мелкая клякса. Центр — из ИНТЕРПОЛИРОВАННОГО
        // bbox: сырые e.getX()/e.getZ() прыгают тиками (20 Гц) — дёрганье =====
        float bcx = (float) ((bb.minX + bb.maxX) / 2.0);
        float bcz = (float) ((bb.minZ + bb.maxZ) / 2.0);
        if (project(gr, bcx, bb.minY + 0.03, bcz)) {
            float rx = Math.max(w * 0.55f, R * 0.48f);
            float ry = rx * 0.30f;
            GfxEngine.ellipse(g, projX, projY, rx * 1.45f, ry * 1.45f, ColorUtil.alpha(col, (int) (34 * k)), 3f);
            GfxEngine.ellipse(g, projX, projY, rx, ry, ColorUtil.alpha(col, (int) (140 * k)), 1.2f);
        }

        // запоминаем геометрию для полоски здоровья (под кругом, по центру)
        healthCx = cx;
        healthCyBottom = rcy + R;
        healthR = R;
    }

    /**
     * Дуга по окружности (по часовой при sweep &lt; 0). Точки пишутся в буфер
     * {@code arcPts} — без аллокаций.
     */
    private void drawArc(GuiGraphics g, float cx, float cy, float r, float headA, float tailA,
                         int argb, float thickness) {
        float sweep = tailA - headA;
        int n = Math.min(arcPts.length / 2, Math.max(6, (int) (Math.abs(sweep) / 0.22f) + 2));
        for (int i = 0; i < n; i++) {
            float f = i / (float) (n - 1);
            float a = headA + sweep * f;
            arcPts[i * 2] = cx + (float) Math.cos(a) * r;
            arcPts[i * 2 + 1] = cy + (float) Math.sin(a) * r;
        }
        GfxEngine.pathStroke(g, arcPts, n, argb, thickness, false);
    }

    /* ------------------------------------------------------------------ */
    /*  Стиль «Призрак»: ромбы + кольцо + орбитальные призраки            */
    /* ------------------------------------------------------------------ */

    private void drawGhostStyle(GuiGraphics g, Entity e, AABB bb, float x, float y, float w, float h,
                                int accent, int accent2, int A, float t, GameRenderer gr) {
        float k = A / 255f;
        float cx = x + w / 2f;
        float cy = y + h / 2f;
        // центр цели из интерполированного bbox — призраки не дёргаются тиками
        float bcx = (float) ((bb.minX + bb.maxX) / 2.0);
        float bcz = (float) ((bb.minZ + bb.maxZ) / 2.0);

        // амбиентная аура вокруг цели
        GfxEngine.glow(g, x - 3, y - 3, w + 6, h + 6, 8, 10f, ColorUtil.alpha(accent, (int) (70 * k)));

        // квадрат-подложка (как на референсе) — тихий белый контур и заливка
        GfxEngine.rounded(g, x, y, w, h, 4, ColorUtil.alpha(accent, (int) (16 * k)));
        GfxEngine.outline(g, x, y, w, h, 4, ColorUtil.rgba(255, 255, 255, (int) (46 * k)), 1.2f);

        // два вращающихся ромба: внешний по часовой, внутренний против
        float diag = (float) Math.sqrt(w * (float) w + h * (float) h) * 0.5f;
        float pulse = (float) Math.sin(t * 2.6) * 2.2f;
        fillDiamond(diamond, cx, cy, diag + 6 + pulse, t * 0.9f);
        fillDiamond(diamond2, cx, cy, (diag + 6) * 0.62f + pulse * 0.6f, -t * 1.4f + 0.7f);
        GfxEngine.pathStroke(g, diamond, 4, ColorUtil.alpha(accent, (int) (215 * k)), 1.6f, true);
        GfxEngine.pathStroke(g, diamond2, 4, ColorUtil.alpha(accent2, (int) (135 * k)), 1.1f, true);
        // вершины ромбов — светящиеся точки
        GfxEngine.circle(g, diamond[0], diamond[1], 3.4f, ColorUtil.alpha(accent, (int) (200 * k)));
        GfxEngine.circle(g, diamond2[0], diamond2[1], 2.6f, ColorUtil.alpha(accent2, (int) (170 * k)));

        // кольцо, летящее вверх-вниз вдоль тела цели (мировая проекция)
        float bodyH = (float) (bb.maxY - bb.minY);
        float cycle = 0.5f + 0.5f * (float) Math.sin(t * 1.9);
        float worldY = (float) bb.minY + 0.08f * bodyH + cycle * 0.84f * bodyH;
        if (project(gr, bcx, worldY, bcz)) {
            float rx = w * 0.46f;
            float ry = rx * 0.30f;
            GfxEngine.ellipse(g, projX, projY, rx * 1.3f, ry * 1.3f, ColorUtil.alpha(accent, (int) (60 * k)), 1f);
            GfxEngine.ellipse(g, projX, projY, rx, ry, ColorUtil.alpha(accent, (int) (225 * k)), 1.8f);
        }
        // светящийся диск под ногами (референс: кольцо у стоп)
        if (project(gr, bcx, bb.minY + 0.03, bcz)) {
            float rx = w * 0.36f;
            float ry = rx * 0.30f;
            GfxEngine.ellipse(g, projX, projY, rx * 1.35f, ry * 1.35f, ColorUtil.alpha(accent, (int) (55 * k)), 2.6f);
            GfxEngine.ellipse(g, projX, projY, rx, ry, ColorUtil.alpha(accent, (int) (150 * k)), 1.2f);
        }

        // три призрака кружат вокруг противника
        float rWorld = (float) Math.max(0.8, e.getBbWidth() * 0.55 + 0.45);
        float midY = (float) ((bb.minY + bb.maxY) / 2.0);
        for (int i = 0; i < 3; i++) {
            float a = t * 1.35f + i * 2.094f;
            float bob = (float) Math.sin(t * 2.4 + i * 1.7) * 0.16f;
            double wx = bcx + Math.cos(a) * rWorld;
            double wz = bcz + Math.sin(a) * rWorld;
            double wy = midY + bob;
            if (!project(gr, wx, wy, wz)) {
                continue;
            }
            float pulseG = 0.55f + 0.45f * (float) Math.sin(t * 3.1 + i * 2.1);
            drawGhost(g, projX, projY - w * 0.09f, w, accent, accent2, k * pulseG);
        }
    }

    /** Один призрак: аура, силуэт и глазки. s — масштаб в gui-пикселях. */
    private void drawGhost(GuiGraphics g, float gx, float gy, float rectW, int accent, int accent2, float k) {
        float s = Math.max(4.5f, Math.min(10f, rectW * 0.17f));
        // мягкая аура
        GfxEngine.circle(g, gx, gy, s * 2.2f, ColorUtil.alpha(accent, (int) (48 * k)));
        // силуэт
        for (int i = 0; i < GHOST.length; i += 2) {
            ghostPts[i] = gx + GHOST[i] * s;
            ghostPts[i + 1] = gy + GHOST[i + 1] * s;
        }
        int body = ColorUtil.lerp(ColorUtil.rgb(255, 255, 255), accent, 0.30f);
        GfxEngine.pathFill(g, ghostPts, GHOST.length / 2, ColorUtil.alpha(body, (int) (215 * k)));
        // глазки
        int eye = ColorUtil.rgba(14, 15, 24, (int) (235 * k));
        GfxEngine.circle(g, gx - s * 0.17f, gy - s * 0.12f, Math.max(1.1f, s * 0.15f), eye);
        GfxEngine.circle(g, gx + s * 0.17f, gy - s * 0.12f, Math.max(1.1f, s * 0.15f), eye);
    }

    /** Заполняет 4 вершины ромба с центром (cx,cy), радиусом r и поворотом rot. */
    private static void fillDiamond(float[] out, float cx, float cy, float r, float rot) {
        for (int i = 0; i < 4; i++) {
            float a = rot + i * 1.5707964f; // π/2
            out[i * 2] = cx + (float) Math.cos(a) * r;
            out[i * 2 + 1] = cy + (float) Math.sin(a) * r;
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Статические стили                                                 */
    /* ------------------------------------------------------------------ */

    /** Стиль «Рамка»: скруглённый контур с заливкой и мягким свечением. */
    private void drawFrame(GuiGraphics g, float x, float y, float w, float h, int accent, int A) {
        GfxEngine.glow(g, x - 4, y - 4, w + 8, h + 8, 6, 8f, ColorUtil.alpha(accent, (int) (60 * A / 255f)));
        GfxEngine.rounded(g, x, y, w, h, 5, ColorUtil.alpha(accent, (int) (24 * A / 255f)));
        GfxEngine.outline(g, x, y, w, h, 5, ColorUtil.alpha(accent, (int) (235 * A / 255f)), 1.5f);
    }

    /**
     * Стиль «Уголки»: четыре уголка-капсулы с мягким свечением.
     * Свечение и длина уголков плавно «дышат» (синус абсолютного времени),
     * цвет стекает по уголкам от акцента к акценту-2.
     */
    private void drawCorners(GuiGraphics g, float x, float y, float w, float h,
                             int accent, int accent2, int A, float t) {
        float k = A / 255f;
        // тихий контур-подложка
        GfxEngine.outline(g, x, y, w, h, 5, ColorUtil.rgba(255, 255, 255, (int) (36 * k)), 1f);
        // мягкое свечение за уголками — дышит в такт с их длиной
        float pulse = 0.82f + 0.18f * (float) Math.sin(t * 2.3f);
        GfxEngine.glow(g, x - 3, y - 3, w + 6, h + 6, 7, 9f,
                ColorUtil.alpha(accent, (int) (46 * k * pulse)));
        float len = Math.max(6f, Math.min(w, h) * 0.3f) * (0.94f + 0.06f * (float) Math.sin(t * 2.3f));
        float th = 2.2f;
        int a2 = Math.round(255f * k);
        // цвет стекает от уголка к уголку
        corner(g, x - 1, y - 1, len, th, false, false, ColorUtil.alpha(accent, a2));
        corner(g, x + w + 1, y - 1, len, th, true, false,
                ColorUtil.alpha(ColorUtil.lerp(accent, accent2, 0.34f), a2));
        corner(g, x - 1, y + h + 1, len, th, false, true,
                ColorUtil.alpha(ColorUtil.lerp(accent, accent2, 0.67f), a2));
        corner(g, x + w + 1, y + h + 1, len, th, true, true, ColorUtil.alpha(accent2, a2));
    }

    /**
     * Одна Г-образная скобка уголка: две капсулы (пилюли) со скруглением
     * на концах. (ex, ey) — наружная точка уголка; horizFlip/vertFlip —
     * растут ли пилюли влево/вверх (правые и нижние уголки).
     */
    private static void corner(GuiGraphics g, float ex, float ey, float len, float th,
                                boolean horizFlip, boolean vertFlip, int argb) {
        float r = th / 2f;
        float hx = horizFlip ? ex - len + th : ex;
        float vy = vertFlip ? ey - len + th : ey;
        GfxEngine.rounded(g, hx, ey, len, th, r, argb);
        GfxEngine.rounded(g, ex, vy, th, len, r, argb);
    }

    /** Стиль «Свечение»: мягкое акцентное облако вокруг цели,
     *  яркость плавно пульсирует (синус абсолютного времени). */
    private void drawGlow(GuiGraphics g, float x, float y, float w, float h,
                          int accent, int accent2, int A, float t) {
        float k = A / 255f;
        float pulse = 0.86f + 0.14f * (float) Math.sin(t * 2.0f);
        GfxEngine.glow(g, x - 8, y - 8, w + 16, h + 16, 10, 12f,
                ColorUtil.alpha(accent, (int) (110 * k * pulse)));
        GfxEngine.roundedGradient(g, x, y, w, h, 7,
                ColorUtil.alpha(accent, (int) (34 * k)), ColorUtil.alpha(accent2, (int) (18 * k)));
        GfxEngine.outline(g, x, y, w, h, 7, ColorUtil.rgba(255, 255, 255, (int) (70 * k)), 1f);
    }

    /** Полоска здоровья: значение доезжает плавно, а «хвост» урона
     *  (красный сегмент) догоняет медленнее — классика современных клиентов.
     *  В стиле «Круг» рисуется под кругом по центру (следует за полётом);
     *  в остальных — под рамкой цели. */
    private void drawHealth(GuiGraphics g, Target st, LivingEntity le, float x, float y, float w, float yBottom,
                            int accent, int A) {
        float frac = Math.max(0f, Math.min(1f, le.getHealth() / Math.max(1f, le.getMaxHealth())));
        if (st.hp == null) {
            st.hp = new Animation(frac, 10);
            st.hpGhost = new Animation(frac, 3f);
        }
        float shown = st.hp.apply(frac);
        float ghost = st.hpGhost.apply(frac);
        boolean circle = "Круг".equals(style.get());
        float barW = circle
                ? Math.max(26, Math.min(64, Math.round(healthR * 0.9f)))
                : Math.min(54, Math.max(24, w / 2));
        float bx = circle
                ? healthCx - barW / 2f
                : x + (w - barW) / 2f;
        float by = circle
                ? healthCyBottom + 6
                : yBottom + 4;
        GfxEngine.rounded(g, bx, by, barW, 3.5f, 1.75f, ColorUtil.rgba(5, 6, 10, (int) (165 * A / 255f)));
        // мягкое свечение под полоской — читается даже на светлом фоне
        GfxEngine.rounded(g, bx - 1, by - 1, barW + 2, 5.5f, 2.75f,
                ColorUtil.rgba(5, 6, 10, (int) (70 * A / 255f)));
        // «хвост» урона: красный сегмент от текущего значения до догоняющего
        if (ghost > shown + 0.004f) {
            float ghostW = Math.max(1f, barW * (ghost - shown));
            GfxEngine.rounded(g, bx + barW * shown, by, ghostW, 3.5f, 1.75f,
                    ColorUtil.rgba(248, 113, 113, (int) (150 * A / 255f)));
        }
        float fillW = Math.max(3, barW * shown);
        // цвет: зелёный при полном здоровье -> акцент -> красный на минимуме
        int col;
        if (shown > 0.5f) {
            col = ColorUtil.lerp(accent, ColorUtil.rgb(134, 239, 172), (shown - 0.5f) * 2f);
        } else {
            col = ColorUtil.lerp(ColorUtil.rgb(248, 113, 113), accent, shown * 2f);
        }
        GfxEngine.rounded(g, bx, by, fillW, 3.5f, 1.75f, ColorUtil.alpha(col, A));
    }
}
