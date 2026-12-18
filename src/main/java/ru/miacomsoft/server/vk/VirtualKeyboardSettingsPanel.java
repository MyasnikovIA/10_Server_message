package ru.miacomsoft.server.vk;

import com.fazecast.jSerialComm.SerialPort;
import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

/**
 * Панель настроек виртуальной клавиатуры для SettingsDialog (вкладка «Виртуальная клавиатура»).
 *
 * Логика совпадает с VirtualKeyboardSettingsDialog, но без кнопок OK/Отмена.
 * Применяется через applySettings() при нажатии OK в SettingsDialog.
 */
public final class VirtualKeyboardSettingsPanel extends JPanel {

    private final TranscriptServer server;

    // ---- Транспорт ----
    private final JRadioButton comRadio  = new JRadioButton("COM-порт", true);
    private final JRadioButton wifiRadio = new JRadioButton("WiFi (TCP)");
    private final JPanel paramsPanel = new JPanel(new CardLayout());

    // ---- COM ----
    private final JComboBox<String> portCombo = new JComboBox<>();
    private final JButton refreshPortsBtn = new JButton("Обновить");

    // ---- WiFi ----
    private final JTextField wifiIpField   = new JTextField(18);
    private final JTextField wifiPortField = new JTextField(6);

    // ---- Общее ----
    private final JSpinner speedSpinner = new JSpinner(new SpinnerNumberModel(70, 1, 1000, 1));
    private final JCheckBox homeAfterEnterCheck = new JCheckBox("Home после Enter");
    private final JCheckBox ideModeCheck        = new JCheckBox("IDE-режим (пропуск автозакрытия)");
    private final JCheckBox humanTypingCheck    = new JCheckBox("Живой набор (задержки человека)");

    private final JLabel statusLabel = new JLabel(" ");

    public VirtualKeyboardSettingsPanel(TranscriptServer server) {
        this.server = server;
        setLayout(new BorderLayout());
        setBorder(new EmptyBorder(8, 8, 8, 8));

        // ---- начальные значения ----
        String tr = server.getVkTransportType();
        if ("WIFI".equalsIgnoreCase(tr)) wifiRadio.setSelected(true);
        else comRadio.setSelected(true);

        String comPort = server.getVkComPort();
        refreshPorts();
        if (comPort != null && !comPort.isEmpty()) {
            boolean found = false;
            for (int i = 0; i < portCombo.getItemCount(); i++) {
                if (comPort.equals(portCombo.getItemAt(i))) {
                    portCombo.setSelectedIndex(i);
                    found = true;
                    break;
                }
            }
            if (!found) portCombo.addItem(comPort);
        }

        wifiIpField.setText(server.getVkWifiIp());
        wifiPortField.setText(String.valueOf(server.getVkWifiPort()));
        speedSpinner.setValue(server.getVkSpeed());
        homeAfterEnterCheck.setSelected(server.isVkHomeAfterEnter());
        ideModeCheck.setSelected(server.isVkIdeMode());
        humanTypingCheck.setSelected(server.isVkHumanTyping());

        initUI();
        initListeners();
        updateTransportPanel();
    }

    private void initUI() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(new EmptyBorder(12, 12, 12, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.WEST;

        int row = 0;

        // ---- Транспорт ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Транспорт:"), c);

        JPanel trPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        ButtonGroup bg = new ButtonGroup();
        bg.add(comRadio);
        bg.add(wifiRadio);
        trPanel.add(comRadio);
        trPanel.add(wifiRadio);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(trPanel, c);
        row++;

        // ---- Параметры (CardLayout) ----
        JPanel comPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        comPanel.add(new JLabel("COM порт:"));
        comPanel.add(portCombo);
        comPanel.add(refreshPortsBtn);

        JPanel wifiPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        wifiPanel.add(new JLabel("IP:"));
        wifiPanel.add(wifiIpField);
        wifiPanel.add(new JLabel("Порт:"));
        wifiPanel.add(wifiPortField);

        paramsPanel.add(comPanel,  "COM");
        paramsPanel.add(wifiPanel, "WIFI");

        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(paramsPanel, c);
        row++;

        // ---- Скорость ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Скорость (мс между байтами):"), c);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(speedSpinner, c);
        row++;

        // ---- Опции ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        JPanel optPanel = new JPanel(new GridLayout(3, 1, 0, 3));
        optPanel.add(homeAfterEnterCheck);
        optPanel.add(ideModeCheck);
        optPanel.add(humanTypingCheck);
        form.add(optPanel, c);
        row++;

        // ---- Статус ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 11f));
        statusLabel.setForeground(Color.GRAY);
        form.add(statusLabel, c);
        row++;

        // ---- Подсказка ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel("<html><i>"
                + "COM-порт: ESP8266 подключён по USB. WiFi: ESP8266 в той же сети, "
                + "порт TCP (по умолчанию 8200). "
                + "IDE-режим: закрывающие скобки/кавычки заменяются на ←, чтобы "
                + "пропустить автозакрытие. Живой набор: случайные задержки, "
                + "имитирующие печать человека."
                + "</i></html>");
        hint.setForeground(new Color(120, 120, 120));
        form.add(hint, c);

        add(form, BorderLayout.CENTER);
    }

    private void initListeners() {
        comRadio.addActionListener(e  -> updateTransportPanel());
        wifiRadio.addActionListener(e -> updateTransportPanel());
        refreshPortsBtn.addActionListener(e -> refreshPorts());
    }

    private void updateTransportPanel() {
        ((CardLayout) paramsPanel.getLayout()).show(
                paramsPanel,
                wifiRadio.isSelected() ? "WIFI" : "COM"
        );
    }

    private void refreshPorts() {
        Object selected = portCombo.getSelectedItem();
        portCombo.removeAllItems();
        for (SerialPort p : SerialPort.getCommPorts()) {
            portCombo.addItem(p.getSystemPortName());
        }
        if (selected != null) {
            portCombo.setSelectedItem(selected);
        }
    }

    // ============================================================
    //  Применение
    // ============================================================

    /**
     * Валидирует поля и применяет настройки к серверу.
     * Возвращает true при успехе; при ошибке — показывает сообщение в statusLabel.
     */
    public boolean applySettings() {
        String transport = wifiRadio.isSelected() ? "WIFI" : "COM";

        String comPort = (String) portCombo.getSelectedItem();
        if ("COM".equals(transport) && (comPort == null || comPort.isEmpty())) {
            setStatus("✗ Выберите COM порт", new Color(180, 0, 0));
            return false;
        }

        String ip = wifiIpField.getText() == null ? "" : wifiIpField.getText().trim();
        int port = 0;
        if ("WIFI".equals(transport)) {
            if (ip.isEmpty()) {
                setStatus("✗ Укажите IP адрес WiFi-сервера", new Color(180, 0, 0));
                return false;
            }
            try {
                port = Integer.parseInt(wifiPortField.getText().trim());
                if (port < 1 || port > 65535) throw new NumberFormatException();
            } catch (Exception ex) {
                setStatus("✗ Порт должен быть числом 1..65535", new Color(180, 0, 0));
                return false;
            }
        }

        server.setVkConfig(
                transport,
                comPort == null ? "" : comPort,
                ip,
                port,
                (Integer) speedSpinner.getValue(),
                homeAfterEnterCheck.isSelected(),
                ideModeCheck.isSelected(),
                humanTypingCheck.isSelected());

        setStatus("✓ Настройки виртуальной клавиатуры сохранены", new Color(46, 125, 50));
        return true;
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }
}