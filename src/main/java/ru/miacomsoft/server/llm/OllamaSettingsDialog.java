package ru.miacomsoft.server.llm;

import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * Модальное окно настроек Ollama:
 *   • URL (откуда загружать список моделей);
 *   • выбор модели (editable JComboBox — можно вписать имя вручную);
 *   • галочка «Держать модель загруженной (keep-alive)».
 *
 * Результат читается через геттеры после закрытия:
 *   if (dlg.isConfirmed()) { dlg.getResultUrl(); dlg.getResultModel(); dlg.getResultKeepAlive(); }
 */
public final class OllamaSettingsDialog extends JDialog {

    private final JTextField urlField = new JTextField();
    private final JComboBox<String> modelCombo = new JComboBox<>();
    private final JButton loadModelsBtn = new JButton("🔄 Загрузить список");
    private final JCheckBox keepAliveCheck =
            new JCheckBox("Держать модель загруженной (keep-alive)");
    private final JLabel statusLabel = new JLabel(" ");

    private boolean confirmed = false;
    private String resultUrl = null;
    private String resultModel = null;
    private boolean resultKeepAlive = false;

    public OllamaSettingsDialog(Window owner, TranscriptServer server) {
        super(owner, "Настройки Ollama", ModalityType.APPLICATION_MODAL);

        setSize(620, 300);
        setLocationRelativeTo(owner);

        modelCombo.setEditable(true);
        modelCombo.setFont(new Font("Monospaced", Font.PLAIN, 13));

        urlField.setText(server.getOllamaUrl());
        modelCombo.setSelectedItem(server.getOllamaModel());
        keepAliveCheck.setSelected(server.isOllamaKeepAlive());

        initUI();
        initListeners();
    }

    private void initUI() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.WEST;

        // ---- URL ----
        c.gridx = 0; c.gridy = 0; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Адрес Ollama:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(urlField, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(loadModelsBtn, c);

        // ---- Модель ----
        c.gridx = 0; c.gridy = 1; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Модель:"), c);

        c.gridx = 1; c.gridy = 1; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(modelCombo, c);

        // ---- Статус ----
        c.gridx = 1; c.gridy = 2; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 11f));
        statusLabel.setForeground(Color.GRAY);
        form.add(statusLabel, c);

        // ---- KeepAlive ----
        c.gridx = 0; c.gridy = 3; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        keepAliveCheck.setToolTipText(
                "При включении модель сразу загружается в память и удерживается "
                        + "(периодические пустые запросы).");
        form.add(keepAliveCheck, c);

        // ---- Подсказка ----
        c.gridx = 0; c.gridy = 4; c.gridwidth = 3;
        JLabel hint = new JLabel(
                "<html><i>Список моделей загружается с /api/tags. "
                        + "Можно также вписать имя модели вручную, например qwen2.5:3b.</i></html>");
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

    private void initListeners() {
        loadModelsBtn.addActionListener(e -> loadModels());
    }

    private void loadModels() {
        final String url = urlField.getText().trim();
        if (url.isEmpty()) {
            setStatus("✗ Укажите адрес Ollama", new Color(180, 0, 0));
            return;
        }

        setStatus("⏳ Загрузка списка моделей…", new Color(200, 120, 0));
        loadModelsBtn.setEnabled(false);

        new SwingWorker<List<String>, Void>() {
            @Override
            protected List<String> doInBackground() throws Exception {
                return OllamaClient.listModels(url);
            }

            @Override
            protected void done() {
                loadModelsBtn.setEnabled(true);
                try {
                    List<String> models = get();
                    String selected = (String) modelCombo.getSelectedItem();
                    modelCombo.removeAllItems();
                    for (String m : models) {
                        modelCombo.addItem(m);
                    }
                    if (selected != null && !selected.isEmpty()) {
                        modelCombo.setSelectedItem(selected);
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

    private void onOk() {
        String url = urlField.getText().trim();
        if (url.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Укажите адрес Ollama", "Внимание",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        Object modelObj = modelCombo.getSelectedItem();
        String model = modelObj == null ? "" : modelObj.toString().trim();
        if (model.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Выберите или введите модель", "Внимание",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        resultUrl = url;
        resultModel = model;
        resultKeepAlive = keepAliveCheck.isSelected();
        confirmed = true;
        dispose();
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    // ------------------------------------------------------------
    //  Результат
    // ------------------------------------------------------------

    public boolean isConfirmed() { return confirmed; }
    public String getResultUrl() { return resultUrl; }
    public String getResultModel() { return resultModel; }
    public boolean getResultKeepAlive() { return resultKeepAlive; }
}