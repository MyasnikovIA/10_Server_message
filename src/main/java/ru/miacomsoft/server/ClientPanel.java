package ru.miacomsoft.server;

import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

public class ClientPanel extends JPanel {
    private String clientName;
    private ClientSession session;
    private JPanel entriesPanel;
    private JScrollPane scrollPane;
    private JLabel statusLabel;
    private JLabel partialLabel;
    private JButton selectAllButton;
    private JButton deselectAllButton;
    private JButton copySelectedButton;
    private JButton deleteSelectedButton;
    private JButton clearAllButton; // Новая кнопка
    private JLabel selectionOrderLabel;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private String lastCopiedText = "";

    public ClientPanel(String clientName, ClientSession session) {
        this.clientName = clientName;
        this.session = session;
        initUI();
        refresh();
    }

    private void initUI() {
        setLayout(new BorderLayout(5, 5));
        setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        // Верхняя панель с информацией
        JPanel topPanel = new JPanel(new BorderLayout(5, 5));
        topPanel.setBackground(new Color(240, 240, 240));
        topPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        JPanel leftInfoPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        leftInfoPanel.setBackground(new Color(240, 240, 240));

        statusLabel = new JLabel("Активен");
        statusLabel.setFont(new Font("Arial", Font.PLAIN, 11));
        statusLabel.setForeground(new Color(46, 125, 50));
        leftInfoPanel.add(statusLabel);

        partialLabel = new JLabel("");
        partialLabel.setFont(new Font("Arial", Font.ITALIC, 11));
        partialLabel.setForeground(new Color(255, 140, 0));
        leftInfoPanel.add(partialLabel);

        topPanel.add(leftInfoPanel, BorderLayout.WEST);

        // Панель с кнопками управления
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        buttonPanel.setBackground(new Color(240, 240, 240));

        selectAllButton = new JButton("☑ Выбрать все");
        selectAllButton.setFont(new Font("Arial", Font.PLAIN, 10));
        selectAllButton.addActionListener(e -> selectAllEntries(true));
        buttonPanel.add(selectAllButton);

        deselectAllButton = new JButton("☐ Снять все");
        deselectAllButton.setFont(new Font("Arial", Font.PLAIN, 10));
        deselectAllButton.addActionListener(e -> selectAllEntries(false));
        buttonPanel.add(deselectAllButton);

        copySelectedButton = new JButton("📋 Копировать выбранные");
        copySelectedButton.setFont(new Font("Arial", Font.PLAIN, 10));
        copySelectedButton.setBackground(new Color(46, 125, 50));
        copySelectedButton.setForeground(Color.WHITE);
        copySelectedButton.addActionListener(e -> copySelectedEntries());
        buttonPanel.add(copySelectedButton);

        deleteSelectedButton = new JButton("🗑 Удалить выбранные");
        deleteSelectedButton.setFont(new Font("Arial", Font.PLAIN, 10));
        deleteSelectedButton.setBackground(new Color(197, 32, 32));
        deleteSelectedButton.setForeground(Color.WHITE);
        deleteSelectedButton.addActionListener(e -> deleteSelectedEntries());
        buttonPanel.add(deleteSelectedButton);

        // Новая кнопка для очистки всей истории клиента
        clearAllButton = new JButton("🗑 Очистить всю историю");
        clearAllButton.setFont(new Font("Arial", Font.PLAIN, 10));
        clearAllButton.setBackground(new Color(200, 0, 0));
        clearAllButton.setForeground(Color.WHITE);
        clearAllButton.addActionListener(e -> clearAllHistory());
        buttonPanel.add(clearAllButton);

        topPanel.add(buttonPanel, BorderLayout.EAST);

        add(topPanel, BorderLayout.NORTH);

        // Панель с записями
        entriesPanel = new JPanel();
        entriesPanel.setLayout(new BoxLayout(entriesPanel, BoxLayout.Y_AXIS));
        entriesPanel.setBackground(Color.WHITE);
        entriesPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        scrollPane = new JScrollPane(entriesPanel);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());

        add(scrollPane, BorderLayout.CENTER);

        // Нижняя панель с порядком выбора
        JPanel bottomPanel = new JPanel(new BorderLayout());
        bottomPanel.setBackground(new Color(250, 250, 250));
        bottomPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        selectionOrderLabel = new JLabel("Порядок выбора: (нет выбранных)");
        selectionOrderLabel.setFont(new Font("Arial", Font.PLAIN, 11));
        selectionOrderLabel.setForeground(Color.GRAY);
        bottomPanel.add(selectionOrderLabel, BorderLayout.WEST);

        add(bottomPanel, BorderLayout.SOUTH);
    }

    public void refresh() {
        SwingUtilities.invokeLater(() -> {
            entriesPanel.removeAll();

            List<TranscriptEntry> entries = session.getEntries();

            if (entries.isEmpty()) {
                JLabel emptyLabel = new JLabel("Нет записей", SwingConstants.CENTER);
                emptyLabel.setFont(new Font("Arial", Font.ITALIC, 13));
                emptyLabel.setForeground(Color.GRAY);
                emptyLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
                entriesPanel.add(emptyLabel);
            } else {
                for (int i = 0; i < entries.size(); i++) {
                    TranscriptEntry entry = entries.get(i);
                    entriesPanel.add(createEntryComponent(entry, i));
                }
            }

            entriesPanel.revalidate();
            entriesPanel.repaint();

            // Автопрокрутка вниз
            SwingUtilities.invokeLater(() -> {
                JScrollBar verticalBar = scrollPane.getVerticalScrollBar();
                verticalBar.setValue(verticalBar.getMaximum());
            });

            // Обновляем статус
            int totalEntries = entries.size();
            long selectedCount = entries.stream()
                    .filter(TranscriptEntry::isSelected)
                    .count();

            statusLabel.setText("Активен | Записей: " + totalEntries +
                    (selectedCount > 0 ? " | Выбрано: " + selectedCount : ""));

            // Обновляем порядок выбора
            updateSelectionOrderDisplay();
        });
    }

    private JPanel createEntryComponent(TranscriptEntry entry, int index) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                BorderFactory.createEmptyBorder(5, 5, 5, 5)
        ));

        // Определяем цвет фона
        Color bgColor = Color.WHITE;
        if (entry.isPartial()) {
            bgColor = new Color(255, 255, 200); // Светло-желтый для частичных
        } else if (entry.isSelected()) {
            bgColor = new Color(240, 248, 255); // Светло-голубой для выбранных
        }
        panel.setBackground(bgColor);

        // Левая панель с чекбоксом и временем
        JPanel leftPanel = new JPanel(new BorderLayout(5, 0));
        leftPanel.setBackground(panel.getBackground());

        // Всегда показываем чекбокс, даже для частичных записей
        JCheckBox checkBox = new JCheckBox();
        checkBox.setSelected(entry.isSelected());
        checkBox.setBackground(panel.getBackground());
        checkBox.addActionListener(e -> {
            toggleEntrySelection(entry);
        });
        leftPanel.add(checkBox, BorderLayout.WEST);

        // Показываем номер порядка выбора
        JLabel orderLabel = new JLabel("");
        orderLabel.setFont(new Font("Monospaced", Font.BOLD, 10));
        orderLabel.setForeground(new Color(0, 100, 200));
        orderLabel.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 0));

        if (entry.isSelected()) {
            List<TranscriptEntry> selectedInOrder = session.getSelectedEntriesInOrder();
            int orderIndex = selectedInOrder.indexOf(entry);
            if (orderIndex != -1) {
                orderLabel.setText("#" + (orderIndex + 1));
            }
        }
        leftPanel.add(orderLabel, BorderLayout.CENTER);

        JLabel timeLabel = new JLabel(entry.getTimestamp());
        timeLabel.setFont(new Font("Monospaced", Font.PLAIN, 10));
        timeLabel.setForeground(Color.GRAY);
        timeLabel.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 0));
        leftPanel.add(timeLabel, BorderLayout.EAST);

        panel.add(leftPanel, BorderLayout.NORTH);

        // Текст
        JTextArea textArea = new JTextArea(entry.getText());
        textArea.setFont(new Font("Arial", Font.PLAIN, 13));
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(true);
        textArea.setEditable(false);
        textArea.setBackground(panel.getBackground());

        // Цвет текста
        if (entry.isPartial()) {
            textArea.setForeground(new Color(150, 100, 0)); // Темно-желтый для частичных
        } else if (entry.isSelected()) {
            textArea.setForeground(new Color(0, 0, 150)); // Синий для выбранных
        } else {
            textArea.setForeground(Color.BLACK);
        }

        textArea.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

        // Добавляем выделение при клике на текст или панель
        MouseAdapter selectionAdapter = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                toggleEntrySelection(entry);
            }
        };

        textArea.addMouseListener(selectionAdapter);
        panel.addMouseListener(selectionAdapter);

        // Устанавливаем размер
        int height = Math.min(200, Math.max(40, textArea.getPreferredSize().height + 10));
        textArea.setPreferredSize(new Dimension(0, height));

        panel.add(textArea, BorderLayout.CENTER);

        // Маркер для частичных результатов - оранжевая рамка слева
        if (entry.isPartial()) {
            panel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 4, 1, 0, new Color(255, 140, 0)),
                    BorderFactory.createEmptyBorder(5, 10, 5, 10)
            ));
            // Добавляем метку "В процессе..."
            JLabel partialLabel = new JLabel("⏳ В процессе...");
            partialLabel.setFont(new Font("Arial", Font.ITALIC, 10));
            partialLabel.setForeground(new Color(255, 140, 0));
            partialLabel.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            panel.add(partialLabel, BorderLayout.SOUTH);
        }

        return panel;
    }

    private void toggleEntrySelection(TranscriptEntry entry) {
        // Переключаем состояние
        session.toggleEntrySelection(entry);

        // Обновляем отображение
        refresh();

        // Автоматически копируем в буфер обмена
        copySelectedToClipboard();
    }

    private void copySelectedToClipboard() {
        String text = session.getSelectedTextWithPrefix(clientName);

        // Копируем только если текст изменился
        if (!text.isEmpty() && !text.equals(lastCopiedText)) {
            copyToClipboard(text);
            lastCopiedText = text;

            // Показываем уведомление в статусе
            int count = session.getSelectedEntriesInOrder().size();
            statusLabel.setText("Активен | Записей: " + session.getEntries().size() +
                    " | Выбрано: " + count + " | ✅ Буфер обновлен");

            // Сбрасываем статус через 2 секунды
            Timer timer = new Timer(2000, e -> {
                refresh();
            });
            timer.setRepeats(false);
            timer.start();
        }
    }

    private void updateSelectionOrderDisplay() {
        List<TranscriptEntry> selectedInOrder = session.getSelectedEntriesInOrder();
        if (selectedInOrder.isEmpty()) {
            selectionOrderLabel.setText("Порядок выбора: (нет выбранных)");
            selectionOrderLabel.setForeground(Color.GRAY);
        } else {
            StringBuilder sb = new StringBuilder("Порядок выбора: ");
            for (int i = 0; i < Math.min(5, selectedInOrder.size()); i++) {
                TranscriptEntry entry = selectedInOrder.get(i);
                String text = entry.getText();
                String shortText = text.length() > 20 ? text.substring(0, 20) + "..." : text;
                if (i > 0) sb.append(" → ");
                sb.append("#").append(i + 1).append(": \"").append(shortText).append("\"");
            }
            if (selectedInOrder.size() > 5) {
                sb.append(" ... (+").append(selectedInOrder.size() - 5).append(")");
            }
            selectionOrderLabel.setText(sb.toString());
            selectionOrderLabel.setForeground(new Color(0, 100, 200));
        }
    }

    private void selectAllEntries(boolean selected) {
        session.selectAllEntries(selected);
        refresh();

        // Если выбрали все, автоматически копируем
        if (selected) {
            copySelectedToClipboard();
        } else {
            lastCopiedText = "";
        }
    }

    private void copySelectedEntries() {
        String text = session.getSelectedTextWithPrefix(clientName);
        if (text.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных записей для копирования",
                    "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        copyToClipboard(text);
        lastCopiedText = text;
        long count = session.getEntries().stream()
                .filter(TranscriptEntry::isSelected)
                .count();
        JOptionPane.showMessageDialog(this,
                "Скопировано " + count + " записей в порядке выбора",
                "Успех",
                JOptionPane.INFORMATION_MESSAGE);
    }

    private void deleteSelectedEntries() {
        List<TranscriptEntry> selected = session.getEntries().stream()
                .filter(TranscriptEntry::isSelected)
                .collect(Collectors.toList());

        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных записей для удаления",
                    "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        int confirm = JOptionPane.showConfirmDialog(this,
                "Удалить " + selected.size() + " выбранных записей?",
                "Подтверждение",
                JOptionPane.YES_NO_OPTION);

        if (confirm == JOptionPane.YES_OPTION) {
            // Очищаем выбранные записи из порядка
            for (TranscriptEntry entry : selected) {
                session.getSelectedEntriesInOrder().remove(entry);
            }
            session.getEntries().removeAll(selected);

            // Если удалили текущую частичную запись, сбрасываем ее
            if (session.getCurrentPartialEntry() != null &&
                    selected.contains(session.getCurrentPartialEntry())) {
                session.setCurrentPartialEntry(null);
                partialLabel.setText("");
            }

            lastCopiedText = "";
            refresh();
        }
    }


    private void clearAllHistory() {
        int confirm = JOptionPane.showConfirmDialog(this,
                "Очистить всю историю клиента \"" + clientName + "\"?\n" +
                        "Все записи будут удалены без возможности восстановления.",
                "Подтверждение очистки",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE);

        if (confirm == JOptionPane.YES_OPTION) {
            // Очищаем все записи
            session.clearEntries();
            // Сбрасываем частичную запись
            session.setCurrentPartialEntry(null);
            partialLabel.setText("");
            // Очищаем кэш буфера
            lastCopiedText = "";
            // Обновляем отображение
            refresh();

            // Показываем уведомление
            statusLabel.setText("Активен | ✅ История очищена");
            Timer timer = new Timer(2000, e -> {
                refresh();
            });
            timer.setRepeats(false);
            timer.start();
        }
    }

    public void addFinalText(String text, String timestamp) {
        SwingUtilities.invokeLater(() -> {
            boolean wasPartialSelected = false;

            // Если есть частичная запись, заменяем ее на финальную
            if (session.getCurrentPartialEntry() != null) {
                TranscriptEntry partialEntry = session.getCurrentPartialEntry();
                int index = session.getEntries().indexOf(partialEntry);

                if (index != -1) {
                    // Запоминаем, была ли выбрана частичная запись
                    wasPartialSelected = partialEntry.isSelected();

                    // Создаем новую финальную запись
                    TranscriptEntry finalEntry = new TranscriptEntry(text, timestamp, false);

                    // Переносим состояние выбора с частичной на финальную
                    if (wasPartialSelected) {
                        finalEntry.setSelected(true);
                        session.getSelectedEntriesInOrder().remove(partialEntry);
                        session.getSelectedEntriesInOrder().add(finalEntry);
                    }

                    // Заменяем частичную запись на финальную
                    session.getEntries().set(index, finalEntry);
                    session.setCurrentPartialEntry(null);
                    partialLabel.setText("");
                } else {
                    // Если частичная запись не найдена в списке (ошибка), просто добавляем финальную
                    TranscriptEntry finalEntry = new TranscriptEntry(text, timestamp, false);
                    session.addEntry(finalEntry);
                    session.setCurrentPartialEntry(null);
                    partialLabel.setText("");
                }
            } else {
                // Если частичной записи нет, просто добавляем финальную
                TranscriptEntry finalEntry = new TranscriptEntry(text, timestamp, false);
                session.addEntry(finalEntry);
            }

            refresh();

            // Если частичная запись была выбрана, обновляем буфер обмена
            if (wasPartialSelected) {
                copySelectedToClipboard();
            }
        });
    }

    public void updatePartialText(String text) {
        SwingUtilities.invokeLater(() -> {
            boolean wasPartialSelected = false;

            // Если нет текущей частичной записи, создаем
            if (session.getCurrentPartialEntry() == null) {
                String timestamp = LocalDateTime.now().format(TIME_FORMATTER);
                TranscriptEntry partialEntry = new TranscriptEntry(text, timestamp, true);
                session.setCurrentPartialEntry(partialEntry);
                session.addEntry(partialEntry);
            } else {
                // Запоминаем, была ли выбрана частичная запись
                wasPartialSelected = session.getCurrentPartialEntry().isSelected();

                // Обновляем текст существующей частичной записи
                session.getCurrentPartialEntry().setText(text);
                // Если запись была выбрана, она остается выбранной
            }

            partialLabel.setText("⏳ Распознается: " +
                    (text.length() > 30 ? text.substring(0, 30) + "..." : text));
            refresh();

            // Если частичная запись выбрана, обновляем буфер обмена
            if (wasPartialSelected) {
                copySelectedToClipboard();
            }
        });
    }

    private void copyToClipboard(String text) {
        StringSelection selection = new StringSelection(text);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, null);
    }
}