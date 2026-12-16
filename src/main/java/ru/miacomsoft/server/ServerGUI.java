package ru.miacomsoft.server;

import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;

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

    public ServerGUI(TranscriptServer server) {
        this.server = server;
        this.llmPanel = new LlmPanel(server);
        initUI();
        refreshAllPanels();
    }

    private void initUI() {
        setTitle("Стенограф - Серверная панель");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1300, 850);
        setLocationRelativeTo(null);

        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topPanel = createTopPanel();
        mainPanel.add(topPanel, BorderLayout.NORTH);

        tabbedPane = new JTabbedPane();
        tabbedPane.setFont(new Font("Arial", Font.BOLD, 12));
        mainPanel.add(tabbedPane, BorderLayout.CENTER);

        JPanel bottomPanel = createBottomPanel();
        mainPanel.add(bottomPanel, BorderLayout.SOUTH);

        add(mainPanel);

        setupContextMenu();

        Timer timer = new Timer(5000, e -> updateStatus());
        timer.start();
    }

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

        JButton copyAllSelectedButton = new JButton("📋 Копировать выбранное со всех");
        copyAllSelectedButton.setBackground(new Color(0, 100, 200));
        copyAllSelectedButton.setForeground(Color.WHITE);
        copyAllSelectedButton.addActionListener(e -> copyAllSelectedFromAllClients());
        rightPanel.add(copyAllSelectedButton);

        clearAllButton = new JButton("🗑 Очистить всех");
        clearAllButton.setBackground(new Color(197, 32, 32));
        clearAllButton.setForeground(Color.WHITE);
        clearAllButton.addActionListener(e -> clearAllClients());
        rightPanel.add(clearAllButton);

        panel.add(leftPanel, BorderLayout.WEST);
        panel.add(rightPanel, BorderLayout.EAST);

        return panel;
    }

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

        JLabel selectInfo = new JLabel("  |  ☑ Выберите сообщения галочками для копирования");
        selectInfo.setFont(new Font("Arial", Font.PLAIN, 11));
        selectInfo.setForeground(new Color(0, 100, 200));
        panel.add(selectInfo);

        return panel;
    }

    private void setupContextMenu() {
        clientPopupMenu = new JPopupMenu();

        JMenuItem copyItem = new JMenuItem("📋 Копировать текст клиента");
        copyItem.addActionListener(e -> copyClientText());
        clientPopupMenu.add(copyItem);

        JMenuItem copySelectedItem = new JMenuItem("📋 Копировать выбранные сообщения клиента");
        copySelectedItem.addActionListener(e -> copySelectedClientEntries());
        clientPopupMenu.add(copySelectedItem);

        JMenuItem copyAllItem = new JMenuItem("📄 Копировать всех клиентов");
        copyAllItem.addActionListener(e -> copyAllClientsText());
        clientPopupMenu.add(copyAllItem);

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

            // Постоянная вкладка LLM — всегда первая.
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
                    ClientPanel panel = new ClientPanel(clientName, session);
                    tabbedPane.addTab(clientName, panel);
                }
            }

            tabbedPane.revalidate();
            tabbedPane.repaint();
            updateStatus();
        });
    }

    /**
     * Финальная запись приходит из TranscriptServer.
     * Тот же самый объект finalEntry уходит в ClientPanel.addFinalText(...)
     * — ClientPanel кладёт его в session и обновляет UI.
     */
    public void addFinalTextWithEntry(String clientName, TranscriptEntry finalEntry) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> addFinalTextWithEntry(clientName, finalEntry));
            return;
        }

        int index = tabbedPane.indexOfTab(clientName);
        if (index == -1) {
            // Новый клиент — создаём вкладку синхронно, чтобы не потерять запись
            ClientSession session = server.getClient(clientName);
            if (session == null) return;

            ClientPanel panel = new ClientPanel(clientName, session);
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
            // Новый клиент — создаём вкладку синхронно
            ClientSession session = server.getClient(clientName);
            if (session == null) return;

            ClientPanel panel = new ClientPanel(clientName, session);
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

    private void clearAllClients() {
        int confirm = JOptionPane.showConfirmDialog(this,
                "Очистить историю всех клиентов?",
                "Подтверждение",
                JOptionPane.YES_NO_OPTION);

        if (confirm == JOptionPane.YES_OPTION) {
            server.clearAllClients();
            refreshAllPanels();
        }
    }

    private void clearSelectedClient() {
        if (selectedClientName != null) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Очистить историю клиента \"" + selectedClientName + "\"?",
                    "Подтверждение",
                    JOptionPane.YES_NO_OPTION);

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
                            "Успех",
                            JOptionPane.INFORMATION_MESSAGE);
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Нет текста для копирования",
                            "Информация",
                            JOptionPane.INFORMATION_MESSAGE);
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
                            "Успех",
                            JOptionPane.INFORMATION_MESSAGE);
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Нет выбранных сообщений для копирования",
                            "Информация",
                            JOptionPane.INFORMATION_MESSAGE);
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
                    "Успех",
                    JOptionPane.INFORMATION_MESSAGE);
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет текста для копирования",
                    "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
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
                    "Успех",
                    JOptionPane.INFORMATION_MESSAGE);
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для копирования",
                    "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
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
                    "Успех",
                    JOptionPane.INFORMATION_MESSAGE);
        } else {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для копирования",
                    "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
        }
    }
}