package ru.miacomsoft.server.llm;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Хранилище пресетов промпта (программируемые кнопки).
 *
 * Файл: prompt_presets.json рядом с llm_config.json.
 * Формат: [ { "id": "...", "title": "...", "body": "..." }, ... ]
 *
 * Уведомляет слушателей об изменении списка (добавление/редактирование/удаление),
 * чтобы GUI мог перерисовать панель кнопок.
 */
public final class PromptPresetStore {

    private static final Path FILE = Paths.get("prompt_presets.json");

    private static volatile PromptPresetStore instance;

    private final List<PromptPreset> presets = new ArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private PromptPresetStore() {
        load();
    }

    public static synchronized PromptPresetStore getInstance() {
        if (instance == null) {
            instance = new PromptPresetStore();
        }
        return instance;
    }

    // ------------------------------------------------------------
    //  Чтение / запись
    // ------------------------------------------------------------

    private void load() {
        presets.clear();
        if (!Files.exists(FILE)) return;
        try {
            String raw = Files.readString(FILE, StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id    = o.optString("id", "");
                String title = o.optString("title", "");
                String body  = o.optString("body", "");
                presets.add(new PromptPreset(id, title, body));
            }
        } catch (Exception e) {
            System.err.println("Ошибка загрузки prompt_presets.json: " + e.getMessage());
        }
    }

    private void save() {
        try {
            JSONArray arr = new JSONArray();
            for (PromptPreset p : presets) {
                JSONObject o = new JSONObject();
                o.put("id", p.getId());
                o.put("title", p.getTitle());
                o.put("body", p.getBody());
                arr.put(o);
            }
            Files.writeString(FILE, arr.toString(2), StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("Ошибка сохранения prompt_presets.json: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------
    //  CRUD
    // ------------------------------------------------------------

    public List<PromptPreset> getAll() {
        return new ArrayList<>(presets);
    }

    public PromptPreset add(PromptPreset p) {
        if (p == null) return null;
        presets.add(p);
        save();
        notifyChanged();
        return p;
    }

    public void update(PromptPreset p) {
        if (p == null) return;
        for (int i = 0; i < presets.size(); i++) {
            if (presets.get(i).getId().equals(p.getId())) {
                presets.set(i, p);
                save();
                notifyChanged();
                return;
            }
        }
    }

    public void delete(PromptPreset p) {
        if (p == null) return;
        if (presets.removeIf(x -> x.getId().equals(p.getId()))) {
            save();
            notifyChanged();
        }
    }

    // ------------------------------------------------------------
    //  Слушатели
    // ------------------------------------------------------------

    public void addChangeListener(Runnable listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void notifyChanged() {
        for (Runnable l : listeners) {
            try { l.run(); } catch (Throwable ignored) {}
        }
    }
}