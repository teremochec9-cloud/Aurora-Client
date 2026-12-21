package dev.aurora.client.module;

import dev.aurora.client.module.settings.BindSetting;
import dev.aurora.client.module.settings.Setting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Базовый класс модуля. Наследники добавляют логику в onEnable/onDisable/onTick.
 */
public abstract class Module {
    private static final Logger LOG = LoggerFactory.getLogger("Aurora/Module");
    /** Максимум повторов отложенной очистки после сбоя onDisable. */
    private static final int ROLLBACK_ATTEMPTS = 5;

    public final String name;
    public final String description;
    public final Category category;
    private boolean enabled;
    private final List<Setting> settings = new ArrayList<>();
    /** Бинд вкл/выкл (0 — нет). */
    public final BindSetting bind = new BindSetting("Клавиша");
    /** Осталась незавершённая очистка: onDisable бросил исключение,
     *  довернём его в следующих тиках (заём ванильных опций должен вернуться). */
    private boolean cleanupPending;
    /** Счётчик повторов очистки (после ROLLBACK_ATTEMPTS сдаёмся). */
    private int cleanupAttempts;

    protected Module(String name, String description, Category category) {
        this.name = name;
        this.description = description;
        this.category = category;
    }

    protected void addSettings(Setting... list) {
        settings.addAll(Arrays.asList(list));
    }

    public List<Setting> settings() {
        return settings;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        if (enabled == value) {
            return;
        }
        enabled = value;
        cleanupPending = false;
        cleanupAttempts = 0;
        try {
            if (enabled) {
                onEnable();
            } else {
                onDisable();
            }
        } catch (Throwable t) {
            // никогда не роняем игру из-за модуля
            LOG.error("Aurora: сбой при {} модуля «{}»",
                    enabled ? "включении" : "выключении", name, t);
            if (enabled) {
                // включение сорвалось: модуль остаётся ВЫКЛЮЧЕННЫМ, а его
                // наполовину применённое состояние (одолженные ванильные
                // опции и т.п.) откатывается повторным onDisable()
                enabled = false;
                try {
                    onDisable();
                } catch (Throwable t2) {
                    LOG.error("Aurora: откат модуля «{}» после сбоя включения не удался", name, t2);
                }
            } else {
                // выключение сорвалось: onDisable у модулей идемпотентен,
                // попробуем довернуть очистку в следующих тиках
                cleanupPending = true;
                cleanupAttempts = 1;
            }
        }
    }

    public void toggle() {
        setEnabled(!enabled);
    }

    /** Вызывается при включении. */
    protected void onEnable() {
    }

    /** Вызывается при выключении. */
    protected void onDisable() {
    }

    /** Вызывается каждый клиентский тик, только когда модуль включён. */
    public void onTick() {
    }

    /**
     * Доворачивает очистку после сбоя onDisable. Вызывается каждый тик
     * из {@link ModuleManager#tick()} для всех модулей: onDisable у всех
     * реализаций идемпотентен (возвращает «одолженную» ванильную опцию,
     * если она ещё не возвращена), поэтому повторный вызов безопасен.
     */
    void tickRollback() {
        if (!cleanupPending) {
            return;
        }
        if (enabled) {
            // модуль успели включить обратно — чистить уже нечего
            cleanupPending = false;
            cleanupAttempts = 0;
            return;
        }
        if (cleanupAttempts >= ROLLBACK_ATTEMPTS) {
            cleanupPending = false;
            LOG.error("Aurora: не удалось корректно выключить модуль «{}» "
                    + "за {} попыток — проверьте его настройки в игре", name, ROLLBACK_ATTEMPTS);
            return;
        }
        cleanupAttempts++;
        try {
            onDisable();
            cleanupPending = false;
            LOG.info("Aurora: модуль «{}» корректно выключен с попытки {}", name, cleanupAttempts);
            cleanupAttempts = 0;
        } catch (Throwable t) {
            LOG.error("Aurora: попытка {} выключения модуля «{}» не удалась",
                    cleanupAttempts, name, t);
        }
    }
}
