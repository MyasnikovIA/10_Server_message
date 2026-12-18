package ru.miacomsoft.server.llm;

import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.List;

/**
 * Панель настроек Ollama для SettingsDialog (вкладка «Ollama»).
 *
 * В выпадающих списках моделей показываются теги возможностей:
 *    qwen3-coder:30b   [txt, tools]
 *    qwen2.5vl:7b      [txt, img]
 *    nomic-embed-text  [emb]
 *
 * Пользователь может как выбрать модель из списка, так и вписать имя
 * вручную (combo editable). В конфиг сохраняется чистое имя модели.
 */
public final class OllamaSettingsPanel extends JPanel {

    private final TranscriptServer server;

    // ---- Чат ----
    private final JTextField chatUrlField = new JTextField();
    private final JComboBox<String> chatModelCombo = new JComboBox<>();
    private final JButton loadChatModelsBtn = new JButton("🔄");

    // ---- Перефразирование ----
    private final JCheckBox rephraseSameUrlCheck =
            new JCheckBox("Тот же адрес, что и для чата");
    private final JTextField rephraseUrlField = new JTextField();
    private final JButton loadRephraseModelsBtn = new JButton("🔄");

    private final JCheckBox rephraseSameModelCheck =
            new JCheckBox("Та же модель, что и для чата");
    private final JComboBox<String> rephraseModelCombo = new JComboBox<>();

    // ---- Общее ----
    private final JCheckBox keepAliveCheck =
            new JCheckBox("Держать модель загруженной (keep-alive)");
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel chatCapabilitiesLabel = new JLabel(" ");
    private final JLabel rephraseCapabilitiesLabel = new JLabel(" ");

    public OllamaSettingsPanel(TranscriptServer server) {
        this.server = server;
        setLayout(new BorderLayout());
        setBorder(new EmptyBorder(8, 8, 8, 8));

        chatModelCombo.setEditable(true);
        chatModelCombo.setFont(new Font("Monospaced", Font.PLAIN, 13));

        rephraseModelCombo.setEditable(true);
        rephraseModelCombo.setFont(new Font("Monospaced", Font.PLAIN, 13));

        // ---- начальные значения ----
        chatUrlField.setText(server.getOllamaUrl());
        chatModelCombo.setSelectedItem(server.getOllamaModel());

        boolean sameUrl = server.isOllamaRephraseSameUrl();
        rephraseSameUrlCheck.setSelected(sameUrl);
        String rephraseUrl = server.getRawOllamaRephraseUrl();
        if (rephraseUrl == null || rephraseUrl.trim().isEmpty()) {
            rephraseUrl = server.getOllamaUrl();
        }
        rephraseUrlField.setText(rephraseUrl);

        boolean sameModel = server.isOllamaRephraseSameModel();
        rephraseSameModelCheck.setSelected(sameModel);
        String rephraseModel = server.getRawOllamaRephraseModel();
        if (rephraseModel == null || rephraseModel.trim().isEmpty()) {
            rephraseModel = server.getOllamaModel();
        }
        rephraseModelCombo.setSelectedItem(rephraseModel);

        keepAliveCheck.setSelected(server.isOllamaKeepAlive());

        initUI();
        initListeners();
        updateRephraseFieldsEnabled();
        updateCapabilitiesLabels();
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(new EmptyBorder(12, 12, 12, 12));

        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 5, 4, 5);
        c.anchor = GridBagConstraints.WEST;

        int row = 0;

        // ===== Группа «Чат» =====
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        JLabel chatHeader = new JLabel("Чат (ответы)");
        chatHeader.setFont(chatHeader.getFont().deriveFont(Font.BOLD, 13f));
        form.add(chatHeader, c);

        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Адрес Ollama:"), c);

        c.gridx = 1; c.gridy = row; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(chatUrlField, c);

        c.gridx = 2; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        loadChatModelsBtn.setToolTipText("Загрузить список моделей с адреса чата");
        form.add(loadChatModelsBtn, c);
        row++;

        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Модель:"), c);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(chatModelCombo, c);
        row++;

        // Строка возможностей выбранной модели чата
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        chatCapabilitiesLabel.setFont(chatCapabilitiesLabel.getFont().deriveFont(Font.PLAIN, 11f));
        chatCapabilitiesLabel.setForeground(new Color(90, 90, 90));
        form.add(chatCapabilitiesLabel, c);

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(new JSeparator(), c);

        // ===== Группа «Перефразирование» =====
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        JLabel rephraseHeader = new JLabel("Перефразирование / объединение");
        rephraseHeader.setFont(rephraseHeader.getFont().deriveFont(Font.BOLD, 13f));
        form.add(rephraseHeader, c);

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseSameUrlCheck, c);

        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Адрес Ollama:"), c);

        c.gridx = 1; c.gridy = row; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseUrlField, c);

        c.gridx = 2; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        loadRephraseModelsBtn.setToolTipText(
                "Загрузить список моделей с адреса перефразирования");
        form.add(loadRephraseModelsBtn, c);
        row++;

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseSameModelCheck, c);

        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Модель:"), c);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseModelCombo, c);
        row++;

        // Строка возможностей выбранной модели перефразирования
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        rephraseCapabilitiesLabel.setFont(rephraseCapabilitiesLabel.getFont().deriveFont(Font.PLAIN, 11f));
        rephraseCapabilitiesLabel.setForeground(new Color(90, 90, 90));
        form.add(rephraseCapabilitiesLabel, c);

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(new JSeparator(), c);

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 11f));
        statusLabel.setForeground(Color.GRAY);
        form.add(statusLabel, c);

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        keepAliveCheck.setToolTipText(
                "При включении модель чата сразу загружается в память и удерживается "
                        + "(периодические пустые запросы).");
        form.add(keepAliveCheck, c);

        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        JLabel hint = new JLabel(
                "<html><i>Список моделей загружается с /api/tags; теги [txt], [img], [emb], [tools] " +
                        "определяются по /api/show (capabilities). Можно также вписать имя модели " +
                        "вручную, например qwen2.5:3b. Если галочка «Тот же адрес/модель» включена — " +
                        "используется адрес/модель из блока «Чат».</i></html>");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        hint.setForeground(new Color(120, 120, 120));
        form.add(hint, c);

        add(form, BorderLayout.CENTER);
    }

    // ============================================================
    //  Слушатели
    // ============================================================

    private void initListeners() {
        loadChatModelsBtn.addActionListener(e ->
                loadModels(chatUrlField.getText(), chatModelCombo));

        loadRephraseModelsBtn.addActionListener(e ->
                loadModels(rephraseUrlField.getText(), rephraseModelCombo));

        rephraseSameUrlCheck.addActionListener(e -> updateRephraseFieldsEnabled());
        rephraseSameModelCheck.addActionListener(e -> updateRephraseFieldsEnabled());

        chatUrlField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent e) {
                if (rephraseSameUrlCheck.isSelected()) {
                    syncRephraseUrlWithChat();
                }
            }
        });
        chatUrlField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) {
                if (rephraseSameUrlCheck.isSelected()) syncRephraseUrlWithChat();
            }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) {
                if (rephraseSameUrlCheck.isSelected()) syncRephraseUrlWithChat();
            }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) {
                if (rephraseSameUrlCheck.isSelected()) syncRephraseUrlWithChat();
            }
        });

        chatModelCombo.addActionListener(e -> {
            if (rephraseSameModelCheck.isSelected()) syncRephraseModelWithChat();
            updateCapabilitiesLabels();
        });
        chatModelCombo.getEditor().getEditorComponent().addKeyListener(new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent e) {
                if (rephraseSameModelCheck.isSelected()) syncRephraseModelWithChat();
                updateCapabilitiesLabels();
            }
        });

        rephraseModelCombo.addActionListener(e -> updateCapabilitiesLabels());
        rephraseModelCombo.getEditor().getEditorComponent().addKeyListener(new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent e) {
                updateCapabilitiesLabels();
            }
        });
    }

    private void updateRephraseFieldsEnabled() {
        boolean sameUrl = rephraseSameUrlCheck.isSelected();
        rephraseUrlField.setEnabled(!sameUrl);
        loadRephraseModelsBtn.setEnabled(!sameUrl);
        if (sameUrl) syncRephraseUrlWithChat();

        boolean sameModel = rephraseSameModelCheck.isSelected();
        rephraseModelCombo.setEnabled(!sameModel);
        if (sameModel) syncRephraseModelWithChat();

        updateCapabilitiesLabels();
    }

    private void syncRephraseUrlWithChat() {
        String chatUrl = chatUrlField.getText() == null ? "" : chatUrlField.getText().trim();
        rephraseUrlField.setText(chatUrl);
    }

    private void syncRephraseModelWithChat() {
        Object chat = chatModelCombo.getSelectedItem();
        String chatStr = chat == null ? "" : chat.toString();
        rephraseModelCombo.setSelectedItem(chatStr);
    }

    // ============================================================
    //  Загрузка списка моделей
    // ============================================================

    private void loadModels(String urlRaw, JComboBox<String> targetCombo) {
        final String url = urlRaw == null ? "" : urlRaw.trim();
        if (url.isEmpty()) {
            setStatus("✗ Укажите адрес Ollama", new Color(180, 0, 0));
            return;
        }

        setStatus("⏳ Загрузка списка моделей с " + url + "…", new Color(200, 120, 0));
        loadChatModelsBtn.setEnabled(false);
        loadRephraseModelsBtn.setEnabled(false);

        final String current = selectedModelName(targetCombo);

        new SwingWorker<List<OllamaClient.ModelInfo>, Void>() {
            @Override
            protected List<OllamaClient.ModelInfo> doInBackground() throws Exception {
                return OllamaClient.listModelInfos(url);
            }

            @Override
            protected void done() {
                loadChatModelsBtn.setEnabled(true);
                updateRephraseFieldsEnabled();

                try {
                    List<OllamaClient.ModelInfo> models = get();
                    targetCombo.removeAllItems();

                    int visionCount = 0;
                    for (OllamaClient.ModelInfo info : models) {
                        targetCombo.addItem(info.displayName());
                        if (info.img) visionCount++;
                    }

                    // Восстановить выбор: ищем строку, начинающуюся с "<current>   ["
                    if (current != null && !current.isEmpty()) {
                        boolean restored = false;
                        for (int i = 0; i < targetCombo.getItemCount(); i++) {
                            String item = targetCombo.getItemAt(i);
                            if (item == null) continue;
                            if (item.equals(current)
                                    || item.startsWith(current + "   [")) {
                                targetCombo.setSelectedIndex(i);
                                restored = true;
                                break;
                            }
                        }
                        if (!restored) {
                            targetCombo.setSelectedItem(current);
                        }
                    }

                    if (targetCombo == chatModelCombo
                            && rephraseSameModelCheck.isSelected()) {
                        syncRephraseModelWithChat();
                    }

                    updateCapabilitiesLabels();

                    if (models.isEmpty()) {
                        setStatus("⚠ Моделей не найдено на " + url, new Color(200, 120, 0));
                    } else {
                        setStatus("✓ Загружено моделей: " + models.size()
                                        + " (vision: " + visionCount + ")",
                                new Color(46, 125, 50));
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    setStatus("✗ Ошибка: " + cause.getMessage(), new Color(180, 0, 0));
                }
            }
        }.execute();
    }

    // ============================================================
    //  Возможности выбранных моделей
    // ============================================================

    private void updateCapabilitiesLabels() {
        updateOneCapabilityLabel(chatCapabilitiesLabel, chatModelCombo,
                "Чат", rephraseSameModelCheck.isSelected());
        updateOneCapabilityLabel(rephraseCapabilitiesLabel, rephraseModelCombo,
                "Перефразирование", false);
    }

    private void updateOneCapabilityLabel(JLabel label,
                                          JComboBox<String> combo,
                                          String role,
                                          boolean inherited) {
        if (label == null) return;

        String name = selectedModelName(combo);
        if (name.isEmpty()) {
            label.setText(" ");
            label.setForeground(new Color(90, 90, 90));
            return;
        }

        String tags = parseTagsFromDisplay(combo);
        if (tags == null || tags.isEmpty()) {
            label.setText(role + ": " + name
                    + "   (нажмите 🔄, чтобы узнать возможности)");
            label.setForeground(new Color(90, 90, 90));
            return;
        }

        String suffix = inherited ? " (унаследовано от чата)" : "";
        boolean hasImg = tags.contains("img");

        if (hasImg) {
            label.setText(role + ": " + name + "   [" + tags + "]" + suffix);
            label.setForeground(new Color(46, 125, 50));
        } else {
            label.setText(role + ": " + name + "   [" + tags + "]" + suffix
                    + "  —  ⚠ без поддержки изображений");
            label.setForeground(new Color(180, 100, 0));
        }
    }

    private static String parseTagsFromDisplay(JComboBox<String> combo) {
        Object o = combo.getSelectedItem();
        if (o == null) return null;
        String s = o.toString().trim();
        int start = s.indexOf("   [");
        if (start < 0) return null;
        int end = s.indexOf(']', start + 4);
        if (end < 0) return null;
        return s.substring(start + 4, end).trim();
    }

    // ============================================================
    //  Применение
    // ============================================================

    public boolean applySettings() {
        String chatUrl = chatUrlField.getText().trim();
        if (chatUrl.isEmpty()) {
            setStatus("✗ Укажите адрес Ollama (чат)", new Color(180, 0, 0));
            return false;
        }

        String chatModel = selectedModelName(chatModelCombo);
        if (chatModel.isEmpty()) {
            setStatus("✗ Выберите или введите модель для чата", new Color(180, 0, 0));
            return false;
        }

        boolean sameUrl = rephraseSameUrlCheck.isSelected();
        String rephraseUrl = sameUrl ? chatUrl : rephraseUrlField.getText().trim();
        if (!sameUrl && rephraseUrl.isEmpty()) {
            setStatus("✗ Укажите адрес Ollama для перефразирования", new Color(180, 0, 0));
            return false;
        }

        boolean sameModel = rephraseSameModelCheck.isSelected();
        String rephraseModel = sameModel ? chatModel : selectedModelName(rephraseModelCombo);
        if (!sameModel && rephraseModel.isEmpty()) {
            setStatus("✗ Выберите или введите модель для перефразирования", new Color(180, 0, 0));
            return false;
        }

        server.setOllamaConfig(chatUrl, chatModel,
                rephraseUrl, sameUrl,
                rephraseModel, sameModel,
                server.getOllamaSystemPrompt(), keepAliveCheck.isSelected());

        // Прогреем кеш capabilities для сохранённой модели, чтобы LlmPanel
        // смог быстро проверить поддержку img перед отправкой картинок.
        warmupCapabilitiesAsync(chatUrl, chatModel);

        setStatus("✓ Настройки Ollama сохранены", new Color(46, 125, 50));
        return true;
    }

    private void warmupCapabilitiesAsync(String url, String model) {
        if (url == null || url.isEmpty() || model == null || model.isEmpty()) return;
        new Thread(() -> {
            try {
                OllamaClient.fetchModelInfo(url, model);
            } catch (Exception ignored) {}
        }, "ollama-capabilities-warmup").start();
    }

    /**
     * Достаёт чистое имя модели из выбранного элемента combo:
     *   "qwen3-coder:30b   [txt, tools]" -> "qwen3-coder:30b"
     *   "my-manual-model"                -> "my-manual-model"
     */
    private static String selectedModelName(JComboBox<String> combo) {
        Object o = combo.getSelectedItem();
        if (o == null) return "";
        String s = o.toString().trim();
        int idx = s.indexOf("   [");
        if (idx > 0) {
            return s.substring(0, idx).trim();
        }
        return s;
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }
}