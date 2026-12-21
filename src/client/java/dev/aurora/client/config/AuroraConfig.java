package dev.aurora.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aurora.client.AuroraClient;
import dev.aurora.client.hud.HudModule;
import dev.aurora.client.module.Module;
import dev.aurora.client.module.ModuleManager;
import dev.aurora.client.module.settings.BindSetting;
import dev.aurora.client.module.settings.BooleanSetting;
import dev.aurora.client.module.settings.ColorSetting;
import dev.aurora.client.module.settings.ModeSetting;
import dev.aurora.client.module.settings.NumberSetting;
import dev.aurora.client.module.settings.Setting;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Сохранение и загрузка настроек в config/aurora.json.
 *
 * <p><b>Защита от битых конфигов (1.0.7.1):</b> запись атомарна (временный
 * файл + rename — краш посреди записи не оставляет обрезанный JSON),
 * загрузка толерантна: битый файл сохраняется рядом как
 * {@code aurora.json.corrupt} (ручной ремонт возможен), один битый модуль
 * или настройка не роняет весь конфиг, значения проходят проверку типов
 * и диапазонов (NaN/Infinity, доля экрана, якоря).</p>
 */
public final class AuroraConfig {
    private static final Logger LOG = LoggerFactory.getLogger("Aurora/Config");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** Есть несохранённые изменения. */
    private static volatile boolean dirty;
    /** Счётчик тиков для отложенной записи. */
    private static int dirtyTicks;
    /** Кастомный никнейм профиля (пустая строка — не задан). */
    public static String nickname = "";
    /** Суффикс резервной копии битого конфига. */
    private static final String CORRUPT_SUFFIX = ".corrupt";
    /** Суффикс временного файла атомарной записи. */
    private static final String TMP_SUFFIX = ".tmp";

    private AuroraConfig() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("aurora.json");
    }

    /** Помечает конфиг изменённым — запись произойдёт через 2 секунды или при flush(). */
    public static void markDirty() {
        dirty = true;
    }

    /** Немедленная запись, если есть изменения. */
    public static synchronized void flush() {
        if (dirty) {
            save();
        }
    }

    /** Вызывается каждый клиентский тик: раз в 2 секунды сбрасывает изменения на диск. */
    public static void tick() {
        if (dirty && ++dirtyTicks >= 40) {
            dirtyTicks = 0;
            save();
        }
    }

    public static synchronized void save() {
        dirty = false;
        dirtyTicks = 0;
        try {
            JsonObject root = new JsonObject();
            root.add("theme", AuroraClient.theme().save());
            root.addProperty("nickname", nickname);

            JsonArray modules = new JsonArray();
            for (Module m : ModuleManager.all()) {
                JsonObject mo = new JsonObject();
                mo.addProperty("name", m.name);
                mo.addProperty("enabled", m.isEnabled());
                mo.addProperty("bind", m.bind.get());
                if (m instanceof HudModule hud) {
                    mo.addProperty("x", hud.x);
                    mo.addProperty("y", hud.y);
                    mo.addProperty("scale", hud.scale.get());
                    mo.addProperty("bg", hud.background.get());
                    mo.addProperty("ax", hud.anchorX);
                    mo.addProperty("ay", hud.anchorY);
                }
                JsonObject settings = new JsonObject();
                for (Setting s : m.settings()) {
                    if (s instanceof BooleanSetting bs) {
                        settings.addProperty(s.name, bs.get());
                    } else if (s instanceof NumberSetting ns) {
                        settings.addProperty(s.name, ns.get());
                    } else if (s instanceof ColorSetting cs) {
                        settings.addProperty(s.name, Integer.toHexString(cs.get()));
                    } else if (s instanceof ModeSetting ms) {
                        settings.addProperty(s.name, ms.get());
                    }
                }
                mo.add("settings", settings);
                modules.add(mo);
            }
            root.add("modules", modules);

            // Атомарная запись: сначала во временный файл, затем rename.
            // Прямой Files.writeString при краше/отключении питания
            // оставлял бы ОБРЕЗАННЫЙ json — и юзер терял бы все настройки.
            Path target = file();
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + TMP_SUFFIX);
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                // файловая система без атомарного rename (редкость) —
                // обычный move тоже лучше прямой перезаписи
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            LOG.error("Aurora: не удалось сохранить конфиг", e);
        }
    }

    public static synchronized void load() {
        Path f = file();
        if (!Files.exists(f)) {
            firstRunDefaults();
            return;
        }
        JsonObject root = parse(f);
        if (root == null) {
            return; // битый конфиг: резервная копия сохранена, дефолты записаны
        }
        loadTheme(root);
        loadNickname(root);
        LOG.info("Aurora: конфиг загружен ({} модулей применено)", loadModules(root));
    }

    /**
     * Читает и парсит конфиг. При повреждении сохраняет оригинал в
     * {@code aurora.json.corrupt}, стартует с дефолтов и возвращает null.
     */
    private static JsonObject parse(Path f) {
        String raw;
        try {
            raw = Files.readString(f, StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOG.error("Aurora: конфиг не читается ({}), стартуем с дефолтов", e.getMessage());
            backupCorrupt(f);
            firstRunDefaults();
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed.isJsonObject()) {
                return parsed.getAsJsonObject();
            }
            LOG.warn("Aurora: в конфиге {} вместо объекта — стартуем с дефолтов",
                    parsed.isJsonNull() ? "null" : parsed.getClass().getSimpleName());
        } catch (Exception e) {
            LOG.warn("Aurora: конфиг повреждён ({}), стартуем с дефолтов", e.getMessage());
        }
        backupCorrupt(f);
        firstRunDefaults();
        return null;
    }

    /** Сохраняет битый конфиг рядом — ручной ремонт и восстановление возможны. */
    private static void backupCorrupt(Path f) {
        try {
            if (Files.exists(f)) {
                Files.move(f, f.resolveSibling(f.getFileName() + CORRUPT_SUFFIX),
                        StandardCopyOption.REPLACE_EXISTING);
                LOG.warn("Aurora: битый конфиг сохранён как {}{}", f.getFileName(), CORRUPT_SUFFIX);
            }
        } catch (Exception e) {
            LOG.error("Aurora: не удалось сохранить резервную копию битого конфига", e);
        }
    }

    private static void loadTheme(JsonObject root) {
        try {
            if (root.has("theme") && root.get("theme").isJsonObject()) {
                AuroraClient.theme().load(root.getAsJsonObject("theme"));
            }
        } catch (Exception e) {
            LOG.warn("Aurora: секция theme повреждена — тема сброшена к дефолту", e);
        }
    }

    private static void loadNickname(JsonObject root) {
        try {
            if (root.has("nickname") && root.get("nickname").isJsonPrimitive()) {
                String nick = root.get("nickname").getAsString();
                nickname = nick;
                if (dev.aurora.client.profile.ProfileManager.isValid(nick)) {
                    dev.aurora.client.profile.ProfileManager.setPending(nick);
                }
            }
        } catch (Exception e) {
            LOG.warn("Aurora: поле nickname повреждено — пропущено", e);
        }
    }

    /** Загружает модули; одна битая запись пропускается, остальные применяются. */
    private static int loadModules(JsonObject root) {
        if (!root.has("modules")) {
            return 0;
        }
        JsonElement arr = root.get("modules");
        if (!arr.isJsonArray()) {
            LOG.warn("Aurora: секция modules повреждена (не массив) — пропущена");
            return 0;
        }
        int applied = 0;
        for (JsonElement el : arr.getAsJsonArray()) {
            if (el == null || !el.isJsonObject()) {
                continue; // битая запись — остальные не трогаем
            }
            try {
                if (loadModule(el.getAsJsonObject())) {
                    applied++;
                }
            } catch (Exception e) {
                LOG.warn("Aurora: битая запись модуля в конфиге пропущена", e);
            }
        }
        return applied;
    }

    /** Загружает один модуль. Возвращает true, если запись кому-то соответствовала. */
    private static boolean loadModule(JsonObject mo) {
        if (!mo.has("name") || !mo.get("name").isJsonPrimitive()) {
            return false;
        }
        Module m = ModuleManager.byName(mo.get("name").getAsString());
        if (m == null) {
            return false; // модуль из другой версии — просто пропускаем
        }
        if (mo.has("bind")) {
            m.bind.set(mo.get("bind").getAsInt());
        }
        if (m instanceof HudModule hud) {
            if (mo.has("x")) {
                hud.x = clampFraction(mo.get("x").getAsFloat());
            }
            if (mo.has("y")) {
                hud.y = clampFraction(mo.get("y").getAsFloat());
            }
            if (mo.has("scale")) {
                hud.scale.set(mo.get("scale").getAsFloat());
            }
            if (mo.has("bg")) {
                hud.background.set(mo.get("bg").getAsBoolean());
            }
            // якоря должны персиститься: без них элемент после
            // перезапуска «прыгал» к другому краю экрана (баг 1.0.5)
            if (mo.has("ax")) {
                hud.anchorX = Math.max(0, Math.min(2, mo.get("ax").getAsInt()));
            }
            if (mo.has("ay")) {
                hud.anchorY = Math.max(0, Math.min(2, mo.get("ay").getAsInt()));
            }
        }
        if (mo.has("settings")) {
            JsonElement st = mo.get("settings");
            if (st.isJsonObject()) {
                JsonObject settings = st.getAsJsonObject();
                for (Setting s : m.settings()) {
                    if (!settings.has(s.name)) {
                        continue;
                    }
                    try {
                        if (s instanceof BooleanSetting bs) {
                            bs.set(settings.get(s.name).getAsBoolean());
                        } else if (s instanceof NumberSetting ns) {
                            ns.set(settings.get(s.name).getAsFloat());
                        } else if (s instanceof ColorSetting cs) {
                            cs.set((int) (0xFF000000L | Long.parseLong(settings.get(s.name).getAsString(), 16)));
                        } else if (s instanceof ModeSetting ms) {
                            String v = settings.get(s.name).getAsString();
                            for (int i = 0; i < ms.modes.length; i++) {
                                if (ms.modes[i].equals(v)) {
                                    ms.setIndex(i);
                                    break;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                        // одно битое значение настройки не роняет модуль
                    }
                }
            }
        }
        if (mo.has("enabled") && mo.get("enabled").getAsBoolean()) {
            m.setEnabled(true);
        }
        return true;
    }

    /** Доля экрана 0..1 без NaN/Infinity (битые значения прижимаются к границе). */
    private static float clampFraction(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, v));
    }

    /** Приятные значения по умолчанию при первом запуске. */
    private static void firstRunDefaults() {
        Module watermark = ModuleManager.byName("Водяной знак");
        Module keystrokes = ModuleManager.byName("Клавиши");
        Module fps = ModuleManager.byName("FPS");
        if (watermark != null) {
            watermark.setEnabled(true);
        }
        if (keystrokes != null) {
            keystrokes.setEnabled(true);
        }
        if (fps != null) {
            fps.setEnabled(true);
        }
        save();
    }
}
