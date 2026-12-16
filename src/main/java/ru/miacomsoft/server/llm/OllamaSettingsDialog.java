package ru.miacomsoft.server.llm;

import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.List;

/**
 * Модальное окно настроек Ollama.
 *
 * Две независимые группы:
 *   1. ЧАТ (ответы):
 *        • адрес Ollama;
 *        • модель (editable JComboBox);
 *   2. ПЕРЕФРАЗИРОВАНИЕ / ОБЪЕДИНЕНИЕ:
 *        • галочка «Тот же адрес, что и для чата»;
 *        • свой адрес (disabled, если галочка включена);
 *        • галочка «Та же модель, что и для чата»;
 *        • своя модель (disabled, если галочка включена).
 *
 * Плюс общие настройки:
 *   • «Держать модель загруженной (keep-alive)».
 *
 * Результат читается через геттеры после закрытия:
 *   if (dlg.isConfirmed()) {
 *       String  url               = dlg.getResultUrl();
 *       String  chatModel         = dlg.getResultChatModel();
 *       String  rephraseUrl       = dlg.getResultRephraseUrl();
 *       boolean rephraseSameUrl   = dlg.getResultRephraseSameUrl();
 *       String  rephraseModel     = dlg.getResultRephraseModel();
 *       boolean rephraseSameModel = dlg.getResultRephraseSameModel();
 *       boolean keepAlive         = dlg.getResultKeepAlive();
 *   }
 */
public final class OllamaSettingsDialog extends JDialog {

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

    // ---- Результат ----
    private boolean confirmed = false;
    private String  resultUrl = null;
    private String  resultChatModel = null;
    private String  resultRephraseUrl = null;
    private boolean resultRephraseSameUrl = true;
    private String  resultRephraseModel = null;
    private boolean resultRephraseSameModel = true;
    private boolean resultKeepAlive = false;

    public OllamaSettingsDialog(Window owner, TranscriptServer server) {
        super(owner, "Настройки Ollama", ModalityType.APPLICATION_MODAL);

        setSize(760, 520);
        setLocationRelativeTo(owner);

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
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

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

        // Адрес чата
        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Адрес Ollama:"), c);

        c.gridx = 1; c.gridy = row; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(chatUrlField, c);

        c.gridx = 2; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        loadChatModelsBtn.setToolTipText("Загрузить список моделей с адреса чата");
        form.add(loadChatModelsBtn, c);
        row++;

        // Модель чата
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Модель:"), c);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(chatModelCombo, c);
        row++;

        // Разделитель
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(new JSeparator(), c);

        // ===== Группа «Перефразирование» =====
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        JLabel rephraseHeader = new JLabel("Перефразирование / объединение");
        rephraseHeader.setFont(rephraseHeader.getFont().deriveFont(Font.BOLD, 13f));
        form.add(rephraseHeader, c);

        // Галочка «тот же адрес»
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseSameUrlCheck, c);

        // Адрес перефразирования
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

        // Галочка «та же модель»
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseSameModelCheck, c);

        // Модель перефразирования
        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Модель:"), c);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(rephraseModelCombo, c);
        row++;

        // Разделитель
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(new JSeparator(), c);

        // ===== Статус =====
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 11f));
        statusLabel.setForeground(Color.GRAY);
        form.add(statusLabel, c);

        // ===== Keep-alive =====
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        keepAliveCheck.setToolTipText(
                "При включении модель чата сразу загружается в память и удерживается "
                        + "(периодические пустые запросы).");
        form.add(keepAliveCheck, c);

        // ===== Подсказка =====
        c.gridx = 0; c.gridy = row++; c.gridwidth = 3;
        JLabel hint = new JLabel(
                "<html><i>Список моделей загружается с /api/tags. "
                        + "Можно также вписать имя модели вручную, например qwen2.5:3b. "
                        + "Если галочка «Тот же адрес/модель» включена — используется "
                        + "адрес/модель из блока «Чат».</i></html>");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        hint.setForeground(new Color(120, 120, 120));
        form.add(hint, c);

        add(form, BorderLayout.CENTER);

        // ---- Кнопки ----
        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton okBtn = new JButton("OK");
        JButton cancelBtn = new JButton("Отмена");

        okBtn.addActionListener(e -> onOk());
        cancelBtn.addActionListener(e -> {
            confirmed = false;
            dispose();
        });

        btnPanel.add(cancelBtn);
        btnPanel.add(okBtn);
        add(btnPanel, BorderLayout.SOUTH);

        getRootPane().setDefaultButton(okBtn);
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
        });
        chatModelCombo.getEditor().getEditorComponent().addKeyListener(new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent e) {
                if (rephraseSameModelCheck.isSelected()) syncRephraseModelWithChat();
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

        final String current = selectedString(targetCombo);

        new SwingWorker<List<String>, Void>() {
            @Override
            protected List<String> doInBackground() throws Exception {
                return OllamaClient.listModels(url);
            }

            @Override
            protected void done() {
                loadChatModelsBtn.setEnabled(!rephraseSameUrlCheck.isSelected()
                        || true);
                updateRephraseFieldsEnabled();

                try {
                    List<String> models = get();
                    targetCombo.removeAllItems();
                    for (String m : models) {
                        targetCombo.addItem(m);
                    }
                    if (current != null && !current.isEmpty()) {
                        targetCombo.setSelectedItem(current);
                    }
                    if (targetCombo == chatModelCombo
                            && rephraseSameModelCheck.isSelected()) {
                        syncRephraseModelWithChat();
                    }

                    if (models.isEmpty()) {
                        setStatus("⚠ Моделей не найдено на " + url, new Color(200, 120, 0));
                    } else {
                        setStatus("✓ Загружено моделей: " + models.size(),
                                new Color(46, 125, 50));
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    setStatus("✗ Ошибка: " + cause.getMessage(), new Color(180, 0, 0));
                }
            }
        }.execute();
    }

    private static String selectedString(JComboBox<String> combo) {
        Object o = combo.getSelectedItem();
        return o == null ? "" : o.toString().trim();
    }

    // ============================================================
    //  OK
    // ============================================================

    private void onOk() {
        String chatUrl = chatUrlField.getText().trim();
        if (chatUrl.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Укажите адрес Ollama (чат)", "Внимание",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        String chatModel = selectedString(chatModelCombo);
        if (chatModel.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Выберите или введите модель для чата", "Внимание",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        boolean sameUrl = rephraseSameUrlCheck.isSelected();
        String rephraseUrl = sameUrl ? chatUrl : rephraseUrlField.getText().trim();
        if (!sameUrl && rephraseUrl.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Укажите адрес Ollama для перефразирования", "Внимание",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        boolean sameModel = rephraseSameModelCheck.isSelected();
        String rephraseModel = sameModel ? chatModel : selectedString(rephraseModelCombo);
        if (!sameModel && rephraseModel.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Выберите или введите модель для перефразирования", "Внимание",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        resultUrl = chatUrl;
        resultChatModel = chatModel;
        resultRephraseUrl = rephraseUrl;
        resultRephraseSameUrl = sameUrl;
        resultRephraseModel = rephraseModel;
        resultRephraseSameModel = sameModel;
        resultKeepAlive = keepAliveCheck.isSelected();
        confirmed = true;
        dispose();
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    // ============================================================
    //  Результат
    // ============================================================

    public boolean isConfirmed()             { return confirmed; }
    public String  getResultUrl()            { return resultUrl; }
    public String  getResultChatModel()      { return resultChatModel; }
    public String  getResultRephraseUrl()    { return resultRephraseUrl; }
    public boolean getResultRephraseSameUrl(){ return resultRephraseSameUrl; }
    public String  getResultRephraseModel()  { return resultRephraseModel; }
    public boolean getResultRephraseSameModel(){ return resultRephraseSameModel; }
    public boolean getResultKeepAlive()      { return resultKeepAlive; }
}