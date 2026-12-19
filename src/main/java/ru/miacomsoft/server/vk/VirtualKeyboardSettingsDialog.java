package ru.miacomsoft.server.vk;

import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import java.awt.*;

public final class VirtualKeyboardSettingsDialog extends JDialog {

    private final JRadioButton comRadio  = new JRadioButton("COM-порт", true);
    private final JRadioButton wifiRadio = new JRadioButton("WiFi (TCP)");
    private final JPanel paramsPanel = new JPanel(new CardLayout());

    private final JComboBox<String> portCombo = new JComboBox<>();
    private final JButton refreshPortsBtn = new JButton("Обновить");

    private final JTextField wifiIpField   = new JTextField(18);
    private final JTextField wifiPortField = new JTextField(6);

    private final JSpinner speedSpinner = new JSpinner(new SpinnerNumberModel(70, 1, 1000, 1));
    private final JCheckBox homeAfterEnterCheck = new JCheckBox("Home после Enter");
    private final JCheckBox ideModeCheck        = new JCheckBox("IDE-режим (пропуск автозакрытия)");
    private final JCheckBox humanTypingCheck    = new JCheckBox("Живой набор (задержки человека)");

    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel hintLabel = new JLabel(" ");

    private boolean confirmed = false;
    private String  resultTransport;
    private String  resultComPort;
    private String  resultWifiIp;
    private int     resultWifiPort;
    private int     resultSpeed;
    private boolean resultHomeAfterEnter;
    private boolean resultIdeMode;
    private boolean resultHumanTyping;

    public VirtualKeyboardSettingsDialog(Window owner, TranscriptServer server) {
        super(owner, "Настройки виртуальной клавиатуры", ModalityType.APPLICATION_MODAL);
        setSize(620, 500);
        setLocationRelativeTo(owner);

        String tr = server.getVkTransportType();
        if ("WIFI".equalsIgnoreCase(tr)) wifiRadio.setSelected(true);
        else comRadio.setSelected(true);

        String comPort = server.getVkComPort();
        refreshPorts();
        if (comPort != null && !comPort.isEmpty()) {
            boolean found = false;
            for (int i = 0; i < portCombo.getItemCount(); i++) {
                if (comPort.equalsIgnoreCase(portCombo.getItemAt(i))) {
                    portCombo.setSelectedIndex(i);
                    found = true;
                    break;
                }
            }
            if (!found) portCombo.addItem(comPort);
        } else if (portCombo.getItemCount() > 0) {
            portCombo.setSelectedIndex(0);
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

        if (portCombo.getItemCount() == 0) {
            setStatus("⚠ COM порты не обнаружены. Проверьте USB-кабель/драйвер или используйте WiFi (TCP).",
                    new Color(180, 0, 0));
        }
    }

    private void initUI() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.WEST;

        int row = 0;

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

        c.gridx = 0; c.gridy = row; c.gridwidth = 1;
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Скорость (мс между байтами):"), c);

        c.gridx = 1; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(speedSpinner, c);
        row++;

        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        JPanel optPanel = new JPanel(new GridLayout(3, 1, 0, 3));
        optPanel.add(homeAfterEnterCheck);
        optPanel.add(ideModeCheck);
        optPanel.add(humanTypingCheck);
        form.add(optPanel, c);
        row++;

        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 11f));
        statusLabel.setForeground(Color.GRAY);
        form.add(statusLabel, c);
        row++;

        c.gridx = 0; c.gridy = row; c.gridwidth = 3;
        c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        hintLabel.setFont(hintLabel.getFont().deriveFont(Font.PLAIN, 11f));
        hintLabel.setForeground(new Color(120, 120, 120));
        hintLabel.setText("<html><i>" +
                "COM-порт: ESP8266 подключён по USB (закройте Serial Monitor в Arduino IDE, " +
                "иначе порт занят). WiFi: ESP8266 в той же сети, порт TCP (по умолчанию 8200). " +
                "IDE-режим: закрывающие скобки/кавычки заменяются на ←. Живой набор: случайные задержки.</i></html>");
        form.add(hintLabel, c);

        add(form, BorderLayout.CENTER);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton okBtn = new JButton("OK");
        JButton cancelBtn = new JButton("Отмена");
        okBtn.addActionListener(e -> onOk());
        cancelBtn.addActionListener(e -> { confirmed = false; dispose(); });
        btnPanel.add(cancelBtn);
        btnPanel.add(okBtn);
        add(btnPanel, BorderLayout.SOUTH);

        getRootPane().setDefaultButton(okBtn);
    }

    private void initListeners() {
        comRadio.addActionListener(e  -> updateTransportPanel());
        wifiRadio.addActionListener(e -> updateTransportPanel());
        refreshPortsBtn.addActionListener(e -> refreshPorts());
    }

    private void updateTransportPanel() {
        ((CardLayout) paramsPanel.getLayout()).show(paramsPanel,
                wifiRadio.isSelected() ? "WIFI" : "COM");
    }

    private void refreshPorts() {
        Object selected = portCombo.getSelectedItem();
        portCombo.removeAllItems();

        SerialPorts.Result r = SerialPorts.getPorts();
        if (!r.isOk()) {
            setStatus("⚠ " + r.error, new Color(180, 0, 0));
            if (selected != null) portCombo.setSelectedItem(selected);
            return;
        }

        for (String name : r.names) {
            portCombo.addItem(name);
        }
        if (selected != null) {
            portCombo.setSelectedItem(selected);
        } else if (portCombo.getItemCount() > 0) {
            portCombo.setSelectedIndex(0);
        }

        if (r.names.isEmpty()) {
            setStatus("⚠ COM порты не найдены (закройте Arduino Serial Monitor или проверьте USB)",
                    new Color(180, 0, 0));
        } else {
            setStatus("Найдено COM-портов: " + r.names.size(), new Color(46, 125, 50));
        }
    }

    private void onOk() {
        String transport = wifiRadio.isSelected() ? "WIFI" : "COM";

        String comPort = (String) portCombo.getSelectedItem();
        if ("COM".equals(transport)) {
            if (comPort == null || comPort.isEmpty()) {
                SerialPorts.Result r = SerialPorts.getPorts();
                if (r.isOk() && !r.names.isEmpty()) {
                    comPort = r.names.get(0);
                    portCombo.setSelectedItem(comPort);
                }
            }
            if (comPort == null || comPort.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Выберите COM порт (список пуст — проверьте подключение/Arduino Serial Monitor)",
                        "Внимание", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        String ip = wifiIpField.getText() == null ? "" : wifiIpField.getText().trim();
        int port = 0;
        if ("WIFI".equals(transport)) {
            if (ip.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Укажите IP адрес WiFi-сервера", "Внимание", JOptionPane.WARNING_MESSAGE);
                return;
            }
            try {
                port = Integer.parseInt(wifiPortField.getText().trim());
                if (port < 1 || port > 65535) throw new NumberFormatException();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this,
                        "Порт должен быть числом 1..65535", "Внимание", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        resultTransport      = transport;
        resultComPort        = comPort == null ? "" : comPort;
        resultWifiIp         = ip;
        resultWifiPort       = port;
        resultSpeed          = (Integer) speedSpinner.getValue();
        resultHomeAfterEnter = homeAfterEnterCheck.isSelected();
        resultIdeMode        = ideModeCheck.isSelected();
        resultHumanTyping    = humanTypingCheck.isSelected();

        confirmed = true;
        dispose();
    }

    private void setStatus(String text, Color color) {
        statusLabel.setForeground(color);
        if (text == null) text = " ";
        if (text.length() > 70 || text.contains("\n")) {
            String esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            statusLabel.setText("<html>" + esc + "</html>");
        } else {
            statusLabel.setText(text);
        }
        statusLabel.setToolTipText(text);
    }

    public boolean isConfirmed()             { return confirmed; }
    public String  getResultTransport()      { return resultTransport; }
    public String  getResultComPort()        { return resultComPort; }
    public String  getResultWifiIp()         { return resultWifiIp; }
    public int     getResultWifiPort()       { return resultWifiPort; }
    public int     getResultSpeed()          { return resultSpeed; }
    public boolean getResultHomeAfterEnter() { return resultHomeAfterEnter; }
    public boolean getResultIdeMode()        { return resultIdeMode; }
    public boolean getResultHumanTyping()    { return resultHumanTyping; }
}