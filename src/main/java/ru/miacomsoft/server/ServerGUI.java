package ru.miacomsoft.server;

import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;
import ru.miacomsoft.server.vk.VirtualKeyboardService;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;

public class ServerGUI extends JFrame {
    private TranscriptServer server;
    private JTabbedPane tabbedPane;
    private JButton clearAllButton;
    private JButton refreshButton;
    private JLabel statusLabel;
    private JPopupMenu clientPopupMenu;
    private String selectedClientName;

    private final LlmPanel llmPanel;
    private static final String LLM_TAB_TITLE = "🤖 LLM";

    // ---- Панель ВК ----
    private JLabel vkStatusLabel;
    private JLabel vkEtaLabel;
    private JProgressBar vkProgressBar;
    private JButton vkPauseResumeBtn;
    private JButton vkStopBtn;
    private JButton vkOpenWindowBtn; // NEW
    private Timer vkUiTimer;

    public ServerGUI(TranscriptServer server) {
        this.server = server;
        this.llmPanel = new LlmPanel(server);
        initUI();
        refreshAllPanels();
        startVkUiTimer();
    }

    private void initUI() {
        setTitle("Стенограф - Серверная панель");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1300, 900);
        setLocationRelativeTo(null);

        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topPanel = createTopPanel();
        mainPanel.add(topPanel, BorderLayout.NORTH);

        tabbedPane = new JTabbedPane();
        tabbedPane.setFont(new Font("Arial", Font.BOLD, 12));
        mainPanel.add(tabbedPane, BorderLayout.CENTER);

        JPanel bottomContainer = new JPanel(new BorderLayout(5, 5));
        bottomContainer.add(createVkPanel(), BorderLayout.NORTH);
        bottomContainer.add(createBottomPanel(), BorderLayout.SOUTH);
        mainPanel.add(bottomContainer, BorderLayout.SOUTH);

        add(mainPanel);

        setupContextMenu();

        Timer timer = new Timer(5000, e -> updateStatus());
        timer.start();
    }

    // ============================================================
    //  Верхняя панель
    // ============================================================

    private JPanel createTopPanel() {
        JPanel panel = new JPanel(new BorderLayout(10, 5));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY),
                BorderFactory.createEmptyBorder(5, 5, 5, 5)
        ));

        JPanel leftPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        statusLabel = new JLabel("🟢 Сервер активен");
        statusLabel.setFont(new Font("Arial", Font.BOLD, 12));
        leftPanel.add(statusLabel);

        JLabel portLabel = new JLabel("Порт: " + 8080);
        portLabel.setFont(new Font("Arial", Font.PLAIN, 11));
        portLabel.setForeground(Color.GRAY);
        leftPanel.add(portLabel);

        JPanel rightPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        refreshButton = new JButton("🔄 Обновить");
        refreshButton.addActionListener(e -> refreshAllPanels());
        rightPanel.add(refreshButton);

        JButton copyAllSelectedOrderButton = new JButton("📋 Копировать выбранное (порядок)");
        copyAllSelectedOrderButton.setBackground(new Color(0, 150, 100));
        copyAllSelectedOrderButton.setForeground(Color.WHITE);
        copyAllSelectedOrderButton.addActionListener(e -> copyAllSelectedFromAllClientsInOrder());
        rightPanel.add(copyAllSelectedOrderButton);

        JButton copyAllSelectedOrderVkButton = new JButton("📤 На ВК (порядок)");
        copyAllSelectedOrderVkButton.setBackground(new Color(0, 120, 200));
        copyAllSelectedOrderVkButton.setForeground(Color.WHITE);
        copyAllSelectedOrderVkButton.addActionListener(e -> sendSelectedOrderToVk());
        rightPanel.add(copyAllSelectedOrderVkButton);

        JButton copyAllSelectedButton = new JButton("📋 Копировать выбранное со всех");
        copyAllSelectedButton.setBackground(new Color(0, 100, 200));
        copyAllSelectedButton.setForeground(Color.WHITE);
        copyAllSelectedButton.addActionListener(e -> copyAllSelectedFromAllClients());
        rightPanel.add(copyAllSelectedButton);

        JButton copyAllSelectedVkButton = new JButton("📤 На ВК");
        copyAllSelectedVkButton.setBackground(new Color(0, 120, 200));
        copyAllSelectedVkButton.setForeground(Color.WHITE);
        copyAllSelectedVkButton.addActionListener(e -> sendSelectedToVk());
        rightPanel.add(copyAllSelectedVkButton);

        clearAllButton = new JButton("🗑 Очистить всех");
        clearAllButton.setBackground(new Color(197, 32, 32));
        clearAllButton.setForeground(Color.WHITE);
        clearAllButton.addActionListener(e -> clearAllClients());
        rightPanel.add(clearAllButton);

        JButton settingsBtn = new JButton("⚙ Настройки");
        settingsBtn.setToolTipText("Настройки Ollama, озвучки и виртуальной клавиатуры");
        settingsBtn.addActionListener(e -> openSettings());
        rightPanel.add(settingsBtn);

        panel.add(leftPanel, BorderLayout.WEST);
        panel.add(rightPanel, BorderLayout.EAST);

        return panel;
    }

    // ============================================================
    //  Нижняя панель ВК
    // ============================================================

    private JPanel createVkPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 4));
        panel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(100, 150, 200)),
                "Виртуальная клавиатура",
                TitledBorder.LEFT, TitledBorder.TOP,
                new Font("Arial", Font.PLAIN, 10), new Color(50, 90, 130)));

        JPanel leftRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        vkStatusLabel = new JLabel("ВК: не запущена");
        vkStatusLabel.setFont(new Font("Arial", Font.BOLD, 11));
        vkStatusLabel.setForeground(new Color(100, 100, 100));
        leftRow.add(vkStatusLabel);

        vkEtaLabel = new JLabel("—");
        vkEtaLabel.setFont(new Font("Arial", Font.PLAIN, 11));
        vkEtaLabel.setForeground(new Color(0, 100, 200));
        leftRow.add(vkEtaLabel);

        panel.add(leftRow, BorderLayout.WEST);

        JPanel rightRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));

        // NEW: кнопка открытия окна ВК
        vkOpenWindowBtn = new JButton("🎹 Окно ВК");
        vkOpenWindowBtn.setToolTipText(
                "Открыть окно виртуальной клавиатуры (не блокирует основное окно)");
        vkOpenWindowBtn.addActionListener(e -> openVkWindow());
        rightRow.add(vkOpenWindowBtn);

        vkPauseResumeBtn = new JButton("⏸ Пауза");
        vkPauseResumeBtn.setEnabled(false);
        vkPauseResumeBtn.addActionListener(e -> onVkPauseResume());
        rightRow.add(vkPauseResumeBtn);

        vkStopBtn = new JButton("■ Стоп");
        vkStopBtn.setBackground(new Color(197, 32, 32));
        vkStopBtn.setForeground(Color.WHITE);
        vkStopBtn.setEnabled(false);
        vkStopBtn.addActionListener(e -> onVkStop());
        rightRow.add(vkStopBtn);

        panel.add(rightRow, BorderLayout.EAST);

        vkProgressBar = new JProgressBar(0, 1000);
        vkProgressBar.setStringPainted(true);
        vkProgressBar.setString("");
        vkProgressBar.setPreferredSize(new Dimension(0, 16));
        panel.add(vkProgressBar, BorderLayout.SOUTH);

        return panel;
    }

    private void openVkWindow() {
        server.showVkWindow(this);
    }

    private void startVkUiTimer() {
        vkUiTimer = new Timer(200, e -> updateVkUi());
        vkUiTimer.start();
    }

    private void updateVkUi() {
        VirtualKeyboardService vk = server.getVkService();
        if (vk == null) return;

        boolean running = vk.isRunning();
        boolean paused  = vk.isPaused();

        if (running) {
            int total = vk.getTotalChars();
            int sent  = vk.getSentChars();
            int permille = total > 0 ? (int) Math.min(1000, Math.max(0, (sent * 1000L) / total)) : 0;

            vkProgressBar.setValue(permille);
            vkProgressBar.setString((permille / 10) + "%  (" + sent + "/" + total + " симв.)");

            long remainingMs = vk.getRemainingMs();
            String prefix = paused ? "⏸ Пауза | осталось: " : "Осталось: ";
            vkEtaLabel.setText(prefix + formatDuration(remainingMs)
                    + " | Символов: " + total);

            vkStatusLabel.setText(paused ? "ВК: пауза" : "ВК: печать…");
            vkStatusLabel.setForeground(paused
                    ? new Color(200, 120, 0)
                    : new Color(46, 125, 50));

            vkPauseResumeBtn.setEnabled(true);
            vkPauseResumeBtn.setText(paused ? "▶ Продолжить" : "⏸ Пауза");
            vkStopBtn.setEnabled(true);
        } else {
            if ("ВК: печать…".equals(vkStatusLabel.getText())
                    || "ВК: пауза".equals(vkStatusLabel.getText())) {
                vkStatusLabel.setText("ВК: не запущена");
                vkStatusLabel.setForeground(new Color(100, 100, 100));
                vkEtaLabel.setText("—");
                vkProgressBar.setValue(0);
                vkProgressBar.setString("");
            }
            vkPauseResumeBtn.setEnabled(false);
            vkStopBtn.setEnabled(false);
            vkPauseResumeBtn.setText("⏸ Пауза");
        }
    }

    private void onVkPauseResume() {
        VirtualKeyboardService vk = server.getVkService();
        if (vk == null) return;
        if (vk.isPaused()) {
            vk.resume();
        } else if (vk.isRunning()) {
            vk.pause();
        }
        updateVkUi();
    }

    private void onVkStop() {
        VirtualKeyboardService vk = server.getVkService();
        if (vk == null) return;
        vk.stop();
        updateVkUi();
    }

    // ---- Единое окно настроек ----

    private void openSettings() {
        openSettings(SettingsDialog.TAB_OLLAMA);
    }

    // NEW: public — вызывается из других панелей (например, при ошибке COM)
    public void openSettings(String initialTab) {
        SettingsDialog dlg = new SettingsDialog(this, server, initialTab);
        dlg.setVisible(true);
        if (dlg.isConfirmed()) {
            llmPanel.onExternalSettingsChanged();
        }
    }

    // ---- Уведомления от VirtualKeyboardService ----

    public void onVkStateChanged() {
        SwingUtilities.invokeLater(this::updateVkUi);
    }

    public void onVkError(String message) {
        SwingUtilities.invokeLater(() ->
                JOptionPane.showMessageDialog(this,
                        "Ошибка виртуальной клавиатуры:\n" + message,
                        "Ошибка ВК", JOptionPane.ERROR_MESSAGE));
    }

    // ============================================================
    //  Информационная панель
    // ============================================================

    private JPanel createBottomPanel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 15, 5));
        panel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(Color.LIGHT_GRAY),
                "Информация",
                TitledBorder.LEFT,
                TitledBorder.TOP,
                new Font("Arial", Font.PLAIN, 10),
                Color.GRAY
        ));

        JLabel infoLabel = new JLabel("🔵 [PARTIAL] - частичный результат (перезаписывается)  |  🟢 [RECOGNIZED] - финальный результат");
        infoLabel.setFont(new Font("Arial", Font.PLAIN, 11));
        panel.add(infoLabel);

        JLabel selectInfo = new JLabel("  |  ☑ Выберите сообщения галочками для копирования/отправки");
        selectInfo.setFont(new Font("Arial", Font.PLAIN, 11));
        selectInfo.setForeground(new Color(0, 100, 200));
        panel.add(selectInfo);

        return panel;
    }

    // ============================================================
    //  Контекстное меню
    // ============================================================

    private void setupContextMenu() {
        clientPopupMenu = new JPopupMenu();

        JMenuItem copyItem = new JMenuItem("📋 Копировать текст клиента");
        copyItem.addActionListener(e -> copyClientText());
        clientPopupMenu.add(copyItem);

        JMenuItem copyClientToVkItem = new JMenuItem("📤 Отправить текст клиента на ВК");
        copyClientToVkItem.addActionListener(e -> sendClientTextToVk());
        clientPopupMenu.add(copyClientToVkItem);

        JMenuItem copySelectedItem = new JMenuItem("📋 Копировать выбранные сообщения клиента");
        copySelectedItem.addActionListener(e -> copySelectedClientEntries());
        clientPopupMenu.add(copySelectedItem);

        JMenuItem copySelectedVkItem = new JMenuItem("📤 Отправить выбранные сообщения клиента на ВК");
        copySelectedVkItem.addActionListener(e -> sendSelectedClientEntriesToVk());
        clientPopupMenu.add(copySelectedVkItem);

        JMenuItem copyAllItem = new JMenuItem("📄 Копировать всех клиентов");
        copyAllItem.addActionListener(e -> copyAllClientsText());
        clientPopupMenu.add(copyAllItem);

        JMenuItem copyAllVkItem = new JMenuItem("📤 Отправить всех клиентов на ВК");
        copyAllVkItem.addActionListener(e -> sendAllClientsTextToVk());
        clientPopupMenu.add(copyAllVkItem);

        clientPopupMenu.addSeparator();

        JMenuItem selectAllItem = new JMenuItem("☑ Выбрать все сообщения клиента");
        selectAllItem.addActionListener(e -> selectAllClientEntries(true));
        clientPopupMenu.add(selectAllItem);

        JMenuItem deselectAllItem = new JMenuItem("☐ Снять выделение со всех");
        deselectAllItem.addActionListener(e -> selectAllClientEntries(false));
        clientPopupMenu.add(deselectAllItem);

        clientPopupMenu.addSeparator();

        JMenuItem clearItem = new JMenuItem("🗑 Очистить клиента");
        clearItem.addActionListener(e -> clearSelectedClient());
        clientPopupMenu.add(clearItem);

        JMenuItem clearAllItem = new JMenuItem("🗑 Очистить всех");
        clearAllItem.addActionListener(e -> clearAllClients());
        clientPopupMenu.add(clearAllItem);

        tabbedPane.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int index = tabbedPane.indexAtLocation(e.getX(), e.getY());
                if (index != -1) {
                    String title = tabbedPane.getTitleAt(index);
                    if (LLM_TAB_TITLE.equals(title)) {
                        selectedClientName = null;
                        return;
                    }
                    selectedClientName = title;
                    if (SwingUtilities.isRightMouseButton(e)) {
                        clientPopupMenu.show(tabbedPane, e.getX(), e.getY());
                    }
                }
            }
        });
    }

    // ============================================================
    //  Обновление панелей
    // ============================================================

    public void updateClientPanel(String clientName) {
        SwingUtilities.invokeLater(() -> {
            int index = tabbedPane.indexOfTab(clientName);
            if (index != -1) {
                Component component = tabbedPane.getComponentAt(index);
                if (component instanceof ClientPanel) {
                    ((ClientPanel) component).refresh();
                }
            }
        });
    }

    public void refreshAllPanels() {
        SwingUtilities.invokeLater(() -> {
            tabbedPane.removeAll();

            tabbedPane.addTab(LLM_TAB_TITLE, llmPanel);

            Map<String, ClientSession> clients = server.getClients();

            if (clients.isEmpty()) {
                JPanel emptyPanel = new JPanel(new BorderLayout());
                JLabel label = new JLabel("Нет подключенных клиентов", SwingConstants.CENTER);
                label.setFont(new Font("Arial", Font.BOLD, 16));
                label.setForeground(Color.GRAY);
                emptyPanel.add(label, BorderLayout.CENTER);
                tabbedPane.addTab("Нет клиентов", emptyPanel);
            } else {
                for (String clientName : clients.keySet()) {
                    ClientSession session = clients.get(clientName);
                    ClientPanel panel = new ClientPanel(clientName, session, server);
                    tabbedPane.addTab(clientName, panel);
                }
            }

            tabbedPane.revalidate();
            tabbedPane.repaint();
            updateStatus();
        });
    }

    public void addFinalTextWithEntry(String clientName, TranscriptEntry finalEntry) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> addFinalTextWithEntry(clientName, finalEntry));
            return;
        }

        int index = tabbedPane.indexOfTab(clientName);
        if (index == -1) {
            ClientSession session = server.getClient(clientName);
            if (session == null) return;

            ClientPanel panel = new ClientPanel(clientName, session, server);
            tabbedPane.addTab(clientName, panel);
            tabbedPane.revalidate();
            tabbedPane.repaint();
            panel.addFinalText(finalEntry);
        } else {
            Component component = tabbedPane.getComponentAt(index);
            if (component instanceof ClientPanel) {
                ((ClientPanel) component).addFinalText(finalEntry);
            }
        }
    }

    public void updatePartialText(String clientName, String text) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> updatePartialText(clientName, text));
            return;
        }

        int index = tabbedPane.indexOfTab(clientName);
        if (index == -1) {
            ClientSession session = server.getClient(clientName);
            if (session == null) return;

            ClientPanel panel = new ClientPanel(clientName, session, server);
            tabbedPane.addTab(clientName, panel);
            tabbedPane.revalidate();
            tabbedPane.repaint();
            panel.updatePartialText(text);
        } else {
            Component component = tabbedPane.getComponentAt(index);
            if (component instanceof ClientPanel) {
                ((ClientPanel) component).updatePartialText(text);
            }
        }
    }

    // ============================================================
    //  Действия
    // ============================================================

    private void clearAllClients() {
        int confirm = JOptionPane.showConfirmDialog(this,
                "Очистить историю всех клиентов?",
                "Подтверждение", JOptionPane.YES_NO_OPTION);

        if (confirm == JOptionPane.YES_OPTION) {
            server.clearAllClients();
            refreshAllPanels();
        }
    }

    private void clearSelectedClient() {
        if (selectedClientName != null) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Очистить историю клиента \"" + selectedClientName + "\"?",
                    "Подтверждение", JOptionPane.YES_NO_OPTION);

            if (confirm == JOptionPane.YES_OPTION) {
                server.clearClient(selectedClientName);
                updateClientPanel(selectedClientName);
            }
        }
    }

    private void copyClientText() {
        if (selectedClientName != null) {
            ClientSession session = server.getClient(selectedClientName);
            if (session != null) {
                String text = session.getFullText();
                if (!text.isEmpty()) {
                    copyToClipboard(text);
                    JOptionPane.showMessageDialog(this,
                            "Текст клиента \"" + selectedClientName + "\" скопирован",
                            "Успех", JOptionPane.INFORMATION_MESSAGE);
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Нет текста для копирования",
                            "Информация", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        }
    }

    private void sendClientTextToVk() {
        if (selectedClientName != null) {
            ClientSession session = server.getClient(selectedClientName);
            if (session != null) {
                String text = session.getFullText();
                if (!text.isEmpty()) {
                    sendTextToVk(text);
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Нет текста для отправки на ВК",
                            "Информация", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        }
    }

    private void copySelectedClientEntries() {
        if (selectedClientName != null) {
            ClientSession session = server.getClient(selectedClientName);
            if (session != null) {
                String text = session.getSelectedTextWithPrefix(selectedClientName);
                if (!text.isEmpty()) {
                    copyToClipboard(text);
                    long count = session.getEntries().stream()
                            .filter(e -> !e.isPartial() && e.isSelected())
                            .count();
                    JOptionPane.showMessageDialog(this,
                            "Скопировано " + count + " выбранных сообщений от \"" + selectedClientName + "\"",
                            "Успех", JOptionPane.INFORMATION_MESSAGE);
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Нет выбранных сообщений для копирования",
                            "Информация", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        }
    }

    private void sendSelectedClientEntriesToVk() {
        if (selectedClientName != null) {
            ClientSession session = server.getClient(selectedClientName);
            if (session != null) {
                String text = session.getSelectedTextWithPrefix(selectedClientName);
                if (!text.isEmpty()) {
                    sendTextToVk(text);
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Нет выбранных сообщений для отправки на ВК",
                            "Информация", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        }
    }

    private void copyAllClientsText() {
        StringBuilder sb = new StringBuilder();
        Map<String, ClientSession> clients = server.getClients();

        for (Map.Entry<String, ClientSession> clientEntry : clients.entrySet()) {
            String clientName = clientEntry.getKey();
            String text = clientEntry.getValue().getFullText();

            if (!text.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                    sb.append("=".repeat(50));
                    sb.append("\n\n");
                }
                sb.append("=== Клиент: ").append(clientName).append(" ===\n\n");
                sb.append(text);
            }
        }

        if (sb.length() > 0) {
            copyToClipboard(sb.toString());
            JOptionPane.showMessageDialog(this,
                    "Текст всех клиентов скопирован",
                    "Успех", JOptionPane.INFORMATION_MESSAGE);
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет текста для копирования",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void sendAllClientsTextToVk() {
        StringBuilder sb = new StringBuilder();
        Map<String, ClientSession> clients = server.getClients();

        for (Map.Entry<String, ClientSession> clientEntry : clients.entrySet()) {
            String clientName = clientEntry.getKey();
            String text = clientEntry.getValue().getFullText();

            if (!text.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                    sb.append("=".repeat(50));
                    sb.append("\n\n");
                }
                sb.append("=== Клиент: ").append(clientName).append(" ===\n\n");
                sb.append(text);
            }
        }

        if (sb.length() > 0) {
            sendTextToVk(sb.toString());
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет текста для отправки на ВК",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void selectAllClientEntries(boolean selected) {
        if (selectedClientName != null) {
            ClientSession session = server.getClient(selectedClientName);
            if (session != null) {
                session.selectAllEntries(selected);
                updateClientPanel(selectedClientName);
            }
        }
    }

    private void copyToClipboard(String text) {
        StringSelection selection = new StringSelection(text);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, null);
    }

    private void updateStatus() {
        int count = server.getClients().size();
        statusLabel.setText("🟢 Сервер активен | Клиентов: " + count);
    }

    private void copyAllSelectedFromAllClients() {
        StringBuilder sb = new StringBuilder();
        Map<String, ClientSession> clients = server.getClients();
        int totalSelected = 0;

        for (Map.Entry<String, ClientSession> clientEntry : clients.entrySet()) {
            String clientName = clientEntry.getKey();
            String text = clientEntry.getValue().getSelectedTextWithPrefix(clientName);

            if (!text.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(text);

                long count = clientEntry.getValue().getEntries().stream()
                        .filter(e -> !e.isPartial() && e.isSelected())
                        .count();
                totalSelected += count;
            }
        }

        if (sb.length() > 0) {
            copyToClipboard(sb.toString());
            JOptionPane.showMessageDialog(this,
                    "Скопировано " + totalSelected + " выбранных сообщений со всех клиентов",
                    "Успех", JOptionPane.INFORMATION_MESSAGE);
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для копирования",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void sendSelectedToVk() {
        StringBuilder sb = new StringBuilder();
        Map<String, ClientSession> clients = server.getClients();

        for (Map.Entry<String, ClientSession> clientEntry : clients.entrySet()) {
            String clientName = clientEntry.getKey();
            String text = clientEntry.getValue().getSelectedTextWithPrefix(clientName);

            if (!text.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(text);
            }
        }

        if (sb.length() > 0) {
            sendTextToVk(sb.toString());
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для отправки на ВК",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void copyAllSelectedFromAllClientsInOrder() {
        StringBuilder sb = new StringBuilder();
        Map<String, ClientSession> clients = server.getClients();
        int totalSelected = 0;

        for (Map.Entry<String, ClientSession> clientEntry : clients.entrySet()) {
            String clientName = clientEntry.getKey();
            ClientSession session = clientEntry.getValue();
            List<TranscriptEntry> selectedInOrder = session.getSelectedEntriesInOrder();

            if (!selectedInOrder.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }

                sb.append("=== Клиент: ").append(clientName).append(" ===\n\n");

                for (int i = 0; i < selectedInOrder.size(); i++) {
                    TranscriptEntry transcriptEntry = selectedInOrder.get(i);
                    sb.append("[").append(clientName).append("]: ").append(transcriptEntry.getText());
                    if (i < selectedInOrder.size() - 1) {
                        sb.append("\n\n");
                    }
                }
                totalSelected += selectedInOrder.size();
            }
        }

        if (sb.length() > 0) {
            copyToClipboard(sb.toString());
            JOptionPane.showMessageDialog(this,
                    "Скопировано " + totalSelected + " выбранных сообщений со всех клиентов (в порядке выбора)",
                    "Успех", JOptionPane.INFORMATION_MESSAGE);
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для копирования",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void sendSelectedOrderToVk() {
        StringBuilder sb = new StringBuilder();
        Map<String, ClientSession> clients = server.getClients();
        int totalSelected = 0;

        for (Map.Entry<String, ClientSession> clientEntry : clients.entrySet()) {
            String clientName = clientEntry.getKey();
            ClientSession session = clientEntry.getValue();
            List<TranscriptEntry> selectedInOrder = session.getSelectedEntriesInOrder();

            if (!selectedInOrder.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }

                sb.append("=== Клиент: ").append(clientName).append(" ===\n\n");

                for (int i = 0; i < selectedInOrder.size(); i++) {
                    TranscriptEntry transcriptEntry = selectedInOrder.get(i);
                    sb.append("[").append(clientName).append("]: ").append(transcriptEntry.getText());
                    if (i < selectedInOrder.size() - 1) {
                        sb.append("\n\n");
                    }
                }
                totalSelected += selectedInOrder.size();
            }
        }

        if (sb.length() > 0) {
            sendTextToVk(sb.toString());
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для отправки на ВК",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    // ============================================================
    //  ВК — единая точка отправки
    // ============================================================

    /**
     * Вся отправка текста на виртуальную клавиатуру идёт через окно ВК
     * (TranscriptServer.sendTextToVk). Здесь только показываем пользователю
     * предупреждение/открываем настройки при проблемах конфигурации.
     */
    private void sendTextToVk(String text) {
        if (text == null || text.trim().isEmpty()) return;

        TranscriptServer.VkSendStatus status = server.sendTextToVk(text, this);

        switch (status) {
            case OK:
                vkStatusLabel.setText("ВК: печать…");
                vkStatusLabel.setForeground(new Color(46, 125, 50));
                break;

            case CONFIG_INVALID: {
                String msg;
                if ("COM".equalsIgnoreCase(server.getVkTransportType())) {
                    msg = "COM порт не настроен. Откройте «⚙ Настройки» → «Виртуальная клавиатура».";
                } else {
                    msg = "WiFi (IP/порт) не настроен. Откройте «⚙ Настройки» → «Виртуальная клавиатура».";
                }
                JOptionPane.showMessageDialog(this,
                        msg, "Настройки ВК", JOptionPane.WARNING_MESSAGE);
                openSettings(SettingsDialog.TAB_VK);
                break;
            }

            case NO_SERVICE:
                JOptionPane.showMessageDialog(this,
                        "Сервис виртуальной клавиатуры не инициализирован",
                        "Ошибка", JOptionPane.ERROR_MESSAGE);
                break;

            case EMPTY_TEXT:
            default:
                break;
        }
    }

    private static String formatDuration(long ms) {
        if (ms <= 0) return "0 сек";
        long totalSec = (ms + 500) / 1000;
        if (totalSec < 1) totalSec = 1;
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) return String.format("%d ч %d мин %d сек", h, m, s);
        if (m > 0) return String.format("%d мин %d сек", m, s);
        return s + " сек";
    }
}