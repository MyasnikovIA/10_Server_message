package ru.miacomsoft.server;

import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class ClientPanel extends JPanel {

    private static final int THUMB_MAX_W = 500;
    private static final int THUMB_MAX_H = 350;
    private static final int ATTACHED_THUMB_MAX_W = 220;
    private static final int ATTACHED_THUMB_MAX_H = 160;

    private final TranscriptServer server;
    private String clientName;
    private ClientSession session;
    private JPanel entriesPanel;
    private JScrollPane scrollPane;
    private JLabel statusLabel;
    private JLabel partialLabel;
    private JButton selectAllButton;
    private JButton deselectAllButton;
    private JButton copySelectedButton;
    private JButton copySelectedToVkButton;
    private JButton speakSelectedButton;
    private JButton deleteSelectedButton;
    private JButton clearAllButton;
    private JLabel selectionOrderLabel;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private String lastCopiedText = "";

    private final Map<String, ImageIcon> imageThumbCache = new HashMap<>();
    private final Map<String, ImageIcon> attachedThumbCache = new HashMap<>();

    public ClientPanel(String clientName, ClientSession session, TranscriptServer server) {
        this.clientName = clientName;
        this.session = session;
        this.server = server;
        initUI();
        refresh();
    }

    private void initUI() {
        setLayout(new BorderLayout(5, 5));
        setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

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

        copySelectedToVkButton = new JButton("📤 На ВК");
        copySelectedToVkButton.setFont(new Font("Arial", Font.PLAIN, 10));
        copySelectedToVkButton.setBackground(new Color(0, 120, 200));
        copySelectedToVkButton.setForeground(Color.WHITE);
        copySelectedToVkButton.addActionListener(e -> sendSelectedToVk());
        buttonPanel.add(copySelectedToVkButton);

        speakSelectedButton = new JButton("🔊 Озвучить");
        speakSelectedButton.setFont(new Font("Arial", Font.PLAIN, 10));
        speakSelectedButton.addActionListener(e -> speakSelected());
        buttonPanel.add(speakSelectedButton);

        deleteSelectedButton = new JButton("🗑 Удалить выбранные");
        deleteSelectedButton.setFont(new Font("Arial", Font.PLAIN, 10));
        deleteSelectedButton.setBackground(new Color(197, 32, 32));
        deleteSelectedButton.setForeground(Color.WHITE);
        deleteSelectedButton.addActionListener(e -> deleteSelectedEntries());
        buttonPanel.add(deleteSelectedButton);

        clearAllButton = new JButton("🗑 Очистить всю историю");
        clearAllButton.setFont(new Font("Arial", Font.PLAIN, 10));
        clearAllButton.setBackground(new Color(200, 0, 0));
        clearAllButton.setForeground(Color.WHITE);
        clearAllButton.addActionListener(e -> clearAllHistory());
        buttonPanel.add(clearAllButton);

        topPanel.add(buttonPanel, BorderLayout.EAST);
        add(topPanel, BorderLayout.NORTH);

        entriesPanel = new JPanel();
        entriesPanel.setLayout(new BoxLayout(entriesPanel, BoxLayout.Y_AXIS));
        entriesPanel.setBackground(Color.WHITE);
        entriesPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        scrollPane = new JScrollPane(entriesPanel);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        add(scrollPane, BorderLayout.CENTER);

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

            SwingUtilities.invokeLater(() -> {
                JScrollBar verticalBar = scrollPane.getVerticalScrollBar();
                verticalBar.setValue(verticalBar.getMaximum());
            });

            int totalEntries = entries.size();
            long selectedCount = entries.stream()
                    .filter(TranscriptEntry::isSelected)
                    .count();

            statusLabel.setText("Активен | Записей: " + totalEntries +
                    (selectedCount > 0 ? " | Выбрано: " + selectedCount : ""));
            updateSelectionOrderDisplay();
        });
    }

    private JPanel createEntryComponent(TranscriptEntry entry, int index) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                BorderFactory.createEmptyBorder(5, 5, 5, 5)
        ));

        Color bgColor = Color.WHITE;
        if (entry.isPartial()) bgColor = new Color(255, 255, 200);
        else if (entry.isSelected()) bgColor = new Color(240, 248, 255);
        panel.setBackground(bgColor);

        JPanel leftPanel = new JPanel(new BorderLayout(5, 0));
        leftPanel.setBackground(panel.getBackground());

        JCheckBox checkBox = new JCheckBox();
        checkBox.setSelected(entry.isSelected());
        checkBox.setBackground(panel.getBackground());
        checkBox.addActionListener(e -> toggleEntrySelection(entry));
        leftPanel.add(checkBox, BorderLayout.WEST);

        JLabel orderLabel = new JLabel("");
        orderLabel.setFont(new Font("Monospaced", Font.BOLD, 10));
        orderLabel.setForeground(new Color(0, 100, 200));
        orderLabel.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 0));

        if (entry.isSelected()) {
            List<TranscriptEntry> selectedInOrder = session.getSelectedEntriesInOrder();
            int orderIndex = selectedInOrder.indexOf(entry);
            if (orderIndex != -1) orderLabel.setText("#" + (orderIndex + 1));
        }
        leftPanel.add(orderLabel, BorderLayout.CENTER);

        if (entry.isImage()) {
            JLabel imgBadge = new JLabel("🖼");
            imgBadge.setForeground(new Color(0, 100, 200));
            imgBadge.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
            leftPanel.add(imgBadge, BorderLayout.EAST);
        } else if (entry.hasAttachedImages()) {
            JLabel richBadge = new JLabel("🖼×" + entry.getAttachedImages().size());
            richBadge.setForeground(new Color(0, 100, 200));
            richBadge.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
            leftPanel.add(richBadge, BorderLayout.EAST);
        }

        JLabel timeLabel = new JLabel(entry.getTimestamp());
        timeLabel.setFont(new Font("Monospaced", Font.PLAIN, 10));
        timeLabel.setForeground(Color.GRAY);
        timeLabel.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 0));

        JPanel leftWrapper = new JPanel(new BorderLayout(5, 0));
        leftWrapper.setBackground(panel.getBackground());
        leftWrapper.add(leftPanel, BorderLayout.WEST);
        leftWrapper.add(timeLabel, BorderLayout.CENTER);

        JPanel actionsPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        actionsPanel.setBackground(panel.getBackground());

        JButton copyBtn = new JButton("📋");
        copyBtn.setToolTipText("Копировать текст (или файл для одиночной картинки)");
        copyBtn.setFont(new Font("SansSerif", Font.PLAIN, 11));
        copyBtn.setFocusPainted(false);
        copyBtn.setContentAreaFilled(false);
        copyBtn.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        copyBtn.setForeground(new Color(80, 80, 80));
        copyBtn.addActionListener(e -> copyEntryToClipboard(entry));
        actionsPanel.add(copyBtn);

        JButton vkBtn = new JButton("📤");
        vkBtn.setFont(new Font("SansSerif", Font.PLAIN, 11));
        vkBtn.setFocusPainted(false);
        vkBtn.setContentAreaFilled(false);
        vkBtn.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        vkBtn.setForeground(new Color(0, 120, 200));
        if (entry.isImage()) {
            vkBtn.setEnabled(false);
            vkBtn.setToolTipText("Изображение нельзя отправить на виртуальную клавиатуру");
        } else {
            vkBtn.setToolTipText("Отправить текст записи на виртуальную клавиатуру");
            vkBtn.setEnabled(!entry.isPartial());
            vkBtn.addActionListener(e -> sendEntryToVk(entry));
        }
        actionsPanel.add(vkBtn);

        JButton speakBtn = new JButton("🔊");
        speakBtn.setFont(new Font("SansSerif", Font.PLAIN, 11));
        speakBtn.setFocusPainted(false);
        speakBtn.setContentAreaFilled(false);
        speakBtn.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        speakBtn.setForeground(new Color(46, 125, 50));
        if (entry.isImage()) {
            speakBtn.setEnabled(false);
            speakBtn.setToolTipText("Изображение нельзя озвучить");
        } else {
            speakBtn.setToolTipText("Озвучить текст записи");
            speakBtn.setEnabled(!entry.isPartial());
            speakBtn.addActionListener(e -> speakText(entry.getText()));
        }
        actionsPanel.add(speakBtn);

        JPanel topPanel = new JPanel(new BorderLayout(5, 0));
        topPanel.setBackground(panel.getBackground());
        topPanel.add(leftWrapper, BorderLayout.CENTER);
        topPanel.add(actionsPanel, BorderLayout.EAST);
        panel.add(topPanel, BorderLayout.NORTH);

        if (entry.isImage()) {
            panel.add(createImagePreview(entry, panel.getBackground()), BorderLayout.CENTER);
        } else if (entry.hasAttachedImages()) {
            panel.add(createRichPreview(entry, panel.getBackground()), BorderLayout.CENTER);
        } else {
            JTextArea textArea = new JTextArea(entry.getText());
            textArea.setFont(new Font("Arial", Font.PLAIN, 13));
            textArea.setLineWrap(true);
            textArea.setWrapStyleWord(true);
            textArea.setEditable(false);
            textArea.setBackground(panel.getBackground());

            if (entry.isPartial()) textArea.setForeground(new Color(150, 100, 0));
            else if (entry.isSelected()) textArea.setForeground(new Color(0, 0, 150));
            else textArea.setForeground(Color.BLACK);

            textArea.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

            MouseAdapter selectionAdapter = new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { toggleEntrySelection(entry); }
            };
            textArea.addMouseListener(selectionAdapter);
            panel.addMouseListener(selectionAdapter);

            int height = Math.min(200, Math.max(40, textArea.getPreferredSize().height + 10));
            textArea.setPreferredSize(new Dimension(0, height));
            panel.add(textArea, BorderLayout.CENTER);
        }

        if (entry.isPartial()) {
            panel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 4, 1, 0, new Color(255, 140, 0)),
                    BorderFactory.createEmptyBorder(5, 10, 5, 10)));
            JLabel partialLabel = new JLabel("⏳ В процессе...");
            partialLabel.setFont(new Font("Arial", Font.ITALIC, 10));
            partialLabel.setForeground(new Color(255, 140, 0));
            partialLabel.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            panel.add(partialLabel, BorderLayout.SOUTH);
        }

        return panel;
    }

    private JComponent createImagePreview(TranscriptEntry entry, Color bg) {
        JPanel wrapper = new JPanel(new BorderLayout(5, 5));
        wrapper.setBackground(bg);
        wrapper.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

        ImageIcon icon = getImageThumbnail(entry);
        if (icon != null) {
            JLabel picLabel = new JLabel(icon);
            picLabel.setHorizontalAlignment(SwingConstants.LEFT);
            picLabel.setBorder(BorderFactory.createLineBorder(new Color(200, 200, 200)));
            picLabel.setOpaque(true);
            picLabel.setBackground(Color.WHITE);
            picLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            picLabel.setToolTipText("Клик — копировать файл в буфер обмена");
            picLabel.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1) {
                        copyEntryToClipboard(entry);
                    }
                }
            });
            wrapper.add(picLabel, BorderLayout.CENTER);
        } else {
            JLabel errLabel = new JLabel("🖼 [Изображение недоступно]");
            errLabel.setForeground(Color.GRAY);
            errLabel.setFont(new Font("Arial", Font.ITALIC, 12));
            wrapper.add(errLabel, BorderLayout.CENTER);
            MouseAdapter selectionAdapter = new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { toggleEntrySelection(entry); }
            };
            errLabel.addMouseListener(selectionAdapter);
        }

        StringBuilder info = new StringBuilder(entry.getText());
        if (entry.getImageWidth() > 0 && entry.getImageHeight() > 0) {
            info.append("  ·  ").append(entry.getImageWidth())
                    .append("×").append(entry.getImageHeight()).append(" px");
        }
        JLabel infoLabel = new JLabel(info.toString());
        infoLabel.setFont(new Font("Arial", Font.PLAIN, 11));
        infoLabel.setForeground(Color.GRAY);
        infoLabel.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        wrapper.add(infoLabel, BorderLayout.SOUTH);
        return wrapper;
    }

    private JComponent createRichPreview(TranscriptEntry entry, Color bg) {
        JPanel wrapper = new JPanel(new BorderLayout(5, 6));
        wrapper.setBackground(bg);
        wrapper.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

        JTextArea textArea = new JTextArea(entry.getText());
        textArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(true);
        textArea.setEditable(false);
        textArea.setBackground(bg);
        textArea.setForeground(entry.isSelected() ? new Color(0, 0, 150) : Color.BLACK);
        textArea.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

        int textLen = entry.getText() == null ? 0 : entry.getText().length();
        int approxRows = Math.max(3, Math.min(18, entry.getText().split("\n").length + textLen / 90));
        textArea.setRows(approxRows);

        JScrollPane textScroll = new JScrollPane(textArea);
        textScroll.setBorder(BorderFactory.createLineBorder(new Color(230, 230, 230)));
        textScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        textScroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        wrapper.add(textScroll, BorderLayout.CENTER);

        JPanel thumbsPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 6));
        thumbsPanel.setBackground(bg);
        for (TranscriptEntry.AttachedImage img : entry.getAttachedImages()) {
            ImageIcon thumb = getAttachedThumbnail(entry, img);
            if (thumb == null) continue;

            JPanel cell = new JPanel(new BorderLayout(2, 2));
            cell.setBackground(bg);

            JLabel picLabel = new JLabel(thumb);
            picLabel.setBorder(BorderFactory.createLineBorder(new Color(200, 200, 200)));
            picLabel.setOpaque(true);
            picLabel.setBackground(Color.WHITE);
            picLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            String fileName = (img.getPath() != null && !img.getPath().isEmpty())
                    ? new File(img.getPath()).getName()
                    : img.getId();
            picLabel.setToolTipText("Клик — копировать файл: " + fileName
                    + (img.getAlt().isEmpty() ? "" : " (" + img.getAlt() + ")"));
            picLabel.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1) {
                        copyAttachedImageFile(img);
                    }
                }
            });
            cell.add(picLabel, BorderLayout.CENTER);

            JPanel bottom = new JPanel(new BorderLayout(2, 0));
            bottom.setBackground(bg);

            String caption = img.getId()
                    + (img.getWidth() > 0 ? " · " + img.getWidth() + "×" + img.getHeight() : "");
            JLabel cap = new JLabel(caption);
            cap.setFont(new Font("SansSerif", Font.PLAIN, 10));
            cap.setForeground(Color.GRAY);
            cap.setToolTipText(fileName);
            bottom.add(cap, BorderLayout.CENTER);

            JPanel imgButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            imgButtons.setBackground(bg);

            JButton copyImgBtn = new JButton("📋");
            copyImgBtn.setToolTipText("Копировать файл: " + fileName);
            copyImgBtn.setFont(new Font("SansSerif", Font.PLAIN, 10));
            copyImgBtn.setFocusPainted(false);
            copyImgBtn.setContentAreaFilled(false);
            copyImgBtn.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 2));
            copyImgBtn.setMargin(new Insets(0, 2, 0, 2));
            copyImgBtn.addActionListener(ev -> copyAttachedImageFile(img));
            imgButtons.add(copyImgBtn);

            JButton deleteImgBtn = new JButton("🗑");
            deleteImgBtn.setToolTipText("Удалить картинку и ссылку на неё из текста");
            deleteImgBtn.setFont(new Font("SansSerif", Font.PLAIN, 10));
            deleteImgBtn.setFocusPainted(false);
            deleteImgBtn.setContentAreaFilled(false);
            deleteImgBtn.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 2));
            deleteImgBtn.setMargin(new Insets(0, 2, 0, 2));
            deleteImgBtn.addActionListener(ev ->
                    deleteAttachedImage(entry, img, cell, thumbsPanel, textArea));
            imgButtons.add(deleteImgBtn);

            bottom.add(imgButtons, BorderLayout.EAST);

            cell.add(bottom, BorderLayout.SOUTH);
            thumbsPanel.add(cell);
        }
        if (thumbsPanel.getComponentCount() > 0) {
            wrapper.add(thumbsPanel, BorderLayout.SOUTH);
        } else {
            thumbsPanel.setVisible(false);
        }

        MouseAdapter selectionAdapter = new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { toggleEntrySelection(entry); }
        };
        textArea.addMouseListener(selectionAdapter);

        return wrapper;
    }

    private void deleteAttachedImage(TranscriptEntry entry,
                                     TranscriptEntry.AttachedImage img,
                                     JPanel cell,
                                     JPanel thumbsPanel,
                                     JTextArea textArea) {
        if (entry == null || img == null) return;
        String fileName = (img.getPath() != null && !img.getPath().isEmpty())
                ? new File(img.getPath()).getName()
                : img.getId();

        server.removeAttachedImage(clientName, entry, img);
        attachedThumbCache.remove(entry.getId() + "|" + img.getId());

        if (thumbsPanel != null) {
            thumbsPanel.remove(cell);
            if (thumbsPanel.getComponentCount() == 0) {
                thumbsPanel.setVisible(false);
            }
            thumbsPanel.revalidate();
            thumbsPanel.repaint();
        }
        if (textArea != null) {
            textArea.setText(entry.getText());
            int textLen = entry.getText() == null ? 0 : entry.getText().length();
            int approxRows = Math.max(3, Math.min(18,
                    entry.getText().split("\n").length + textLen / 90));
            textArea.setRows(approxRows);
        }
        revalidate();
        repaint();

        statusLabel.setText("Активен | 🗑 Картинка удалена: " + fileName);
    }

    private void copyAttachedImageFile(TranscriptEntry.AttachedImage img) {
        if (img == null) return;
        File file = null;
        if (img.getPath() != null && !img.getPath().isEmpty()) {
            File f = new File(img.getPath());
            if (f.exists() && f.isFile()) file = f;
        }
        String fallbackName = null;
        if (file == null && img.getPath() != null && !img.getPath().isEmpty()) {
            fallbackName = new File(img.getPath()).getName();
        }
        ClipboardUtils.copyFile(file, img.getAlt(), fallbackName);
        String name = file != null ? file.getName() : fallbackName;
        statusLabel.setText("Активен | 📋 Файл скопирован: " + (name == null ? "?" : name));
    }

    private ImageIcon getAttachedThumbnail(TranscriptEntry entry, TranscriptEntry.AttachedImage img) {
        String key = entry.getId() + "|" + img.getId();
        if (attachedThumbCache.containsKey(key)) return attachedThumbCache.get(key);
        Image image = loadAttachedImage(img);
        if (image == null) { attachedThumbCache.put(key, null); return null; }
        int w = image.getWidth(null), h = image.getHeight(null);
        if (w <= 0 || h <= 0) { attachedThumbCache.put(key, null); return null; }
        double scale = Math.min((double) ATTACHED_THUMB_MAX_W / w, (double) ATTACHED_THUMB_MAX_H / h);
        if (scale > 1.0) scale = 1.0;
        int dw = Math.max(1, (int) Math.round(w * scale));
        int dh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage scaled = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(image, 0, 0, dw, dh, null);
        g.dispose();
        ImageIcon icon = new ImageIcon(scaled);
        attachedThumbCache.put(key, icon);
        return icon;
    }

    private Image loadAttachedImage(TranscriptEntry.AttachedImage img) {
        try {
            if (img.getPath() != null && !img.getPath().isEmpty()) {
                File f = new File(img.getPath());
                if (f.exists() && f.isFile()) return ImageIO.read(f);
            }
            if (img.getBase64() != null && !img.getBase64().isEmpty()) {
                byte[] bytes = Base64.getDecoder().decode(img.getBase64());
                return ImageIO.read(new ByteArrayInputStream(bytes));
            }
        } catch (Exception e) {
            System.err.println("Ошибка загрузки вложенной картинки " + img.getId() + ": " + e.getMessage());
        }
        return null;
    }

    private ImageIcon getImageThumbnail(TranscriptEntry entry) {
        String id = entry.getId();
        if (imageThumbCache.containsKey(id)) return imageThumbCache.get(id);
        Image img = loadImage(entry);
        if (img == null) { imageThumbCache.put(id, null); return null; }
        int w = img.getWidth(null), h = img.getHeight(null);
        if (w <= 0 || h <= 0) { imageThumbCache.put(id, null); return null; }
        double scale = Math.min((double) THUMB_MAX_W / w, (double) THUMB_MAX_H / h);
        if (scale > 1.0) scale = 1.0;
        int dw = Math.max(1, (int) Math.round(w * scale));
        int dh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage scaled = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(img, 0, 0, dw, dh, null);
        g.dispose();
        ImageIcon icon = new ImageIcon(scaled);
        imageThumbCache.put(id, icon);
        return icon;
    }

    private Image loadImage(TranscriptEntry entry) {
        try {
            if (entry.getImagePath() != null && !entry.getImagePath().isEmpty()) {
                File f = new File(entry.getImagePath());
                if (f.exists() && f.isFile()) return ImageIO.read(f);
            }
            if (entry.getImageBase64() != null && !entry.getImageBase64().isEmpty()) {
                byte[] bytes = Base64.getDecoder().decode(entry.getImageBase64());
                return ImageIO.read(new ByteArrayInputStream(bytes));
            }
        } catch (Exception e) {
            System.err.println("Ошибка загрузки изображения (entry=" + entry.getId() + "): " + e.getMessage());
        }
        return null;
    }

    private static void collectImageFiles(TranscriptEntry e, List<File> out) {
        if (e == null) return;
        if (e.isImage() && e.getImagePath() != null && !e.getImagePath().isEmpty()) {
            File f = new File(e.getImagePath());
            if (f.exists() && f.isFile()) out.add(f);
        }
        if (e.hasAttachedImages()) {
            for (TranscriptEntry.AttachedImage img : e.getAttachedImages()) {
                if (img != null && img.getPath() != null && !img.getPath().isEmpty()) {
                    File f = new File(img.getPath());
                    if (f.exists() && f.isFile()) out.add(f);
                }
            }
        }
    }

    private void copyEntryToClipboard(TranscriptEntry entry) {
        if (entry.isImage()) {
            List<File> files = new ArrayList<>();
            collectImageFiles(entry, files);
            if (!files.isEmpty()) {
                ClipboardUtils.copy(entry.getText(), files);
            } else {
                ClipboardUtils.copyText(entry.getText());
            }
        } else {
            ClipboardUtils.copyText(entry.getText());
        }
        lastCopiedText = entry.getText();
        statusLabel.setText("Активен | ✅ Запись скопирована");
    }

    private void toggleEntrySelection(TranscriptEntry entry) {
        session.toggleEntrySelection(entry);
        refresh();
        copySelectedToClipboard();
    }

    private void copySelectedToClipboard() {
        List<TranscriptEntry> selected = session.getSelectedEntriesInOrder();
        if (selected.isEmpty()) return;

        if (selected.size() == 1 && selected.get(0).isImage()) {
            TranscriptEntry e = selected.get(0);
            List<File> files = new ArrayList<>();
            collectImageFiles(e, files);
            if (!files.isEmpty()) {
                ClipboardUtils.copy(e.getText(), files);
            } else {
                ClipboardUtils.copyText(e.getText());
            }
            lastCopiedText = e.getText();
            statusLabel.setText("Активен | 📋 Файл скопирован");
            return;
        }

        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (TranscriptEntry entry : selected) {
            if (count > 0) sb.append("\n\n");
            sb.append("[").append(clientName).append("]: ").append(entry.getText());
            count++;
        }
        String text = sb.toString();

        if (!text.isEmpty() && !text.equals(lastCopiedText)) {
            ClipboardUtils.copyText(text);
            lastCopiedText = text;
            int selCount = selected.size();
            statusLabel.setText("Активен | Записей: " + session.getEntries().size() +
                    " | Выбрано: " + selCount + " | ✅ Буфер обновлен");
            Timer timer = new Timer(2000, e -> refresh());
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
        if (selected) copySelectedToClipboard();
        else lastCopiedText = "";
    }

    private void copySelectedEntries() {
        String text = session.getSelectedTextWithPrefix(clientName);
        if (text.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных записей для копирования",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        List<TranscriptEntry> selected = session.getSelectedEntriesInOrder();
        if (selected.size() == 1 && selected.get(0).isImage()) {
            List<File> files = new ArrayList<>();
            collectImageFiles(selected.get(0), files);
            if (!files.isEmpty()) {
                ClipboardUtils.copy(selected.get(0).getText(), files);
            } else {
                ClipboardUtils.copyText(selected.get(0).getText());
            }
        } else {
            ClipboardUtils.copyText(text);
        }

        lastCopiedText = text;
        long count = selected.size();
        JOptionPane.showMessageDialog(this,
                "Скопировано " + count + " записей в порядке выбора",
                "Успех", JOptionPane.INFORMATION_MESSAGE);
    }

    private void sendSelectedToVk() {
        String text = session.getSelectedTextWithPrefix(clientName);
        if (text.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных записей для отправки на ВК",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        sendTextToVk(text);
    }

    private void speakSelected() {
        List<TranscriptEntry> selected = session.getSelectedEntriesInOrder();
        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных записей для озвучивания",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < selected.size(); i++) {
            if (i > 0) sb.append("\n\n");
            sb.append(selected.get(i).getText());
        }
        speakText(sb.toString());
    }

    private void deleteSelectedEntries() {
        List<TranscriptEntry> selected = session.getEntries().stream()
                .filter(TranscriptEntry::isSelected)
                .collect(Collectors.toList());

        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных записей для удаления",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        int confirm = JOptionPane.showConfirmDialog(this,
                "Удалить " + selected.size() + " выбранных записей?",
                "Подтверждение", JOptionPane.YES_NO_OPTION);

        if (confirm == JOptionPane.YES_OPTION) {
            for (TranscriptEntry entry : selected) {
                if (session.getCurrentPartialEntry() == entry) {
                    session.setCurrentPartialEntry(null);
                    partialLabel.setText("");
                }
                session.removeEntry(entry);
                imageThumbCache.remove(entry.getId());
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
            session.clearEntries();
            session.setCurrentPartialEntry(null);
            partialLabel.setText("");
            lastCopiedText = "";
            imageThumbCache.clear();
            attachedThumbCache.clear();
            refresh();
            statusLabel.setText("Активен | ✅ История очищена");
            Timer timer = new Timer(2000, e -> refresh());
            timer.setRepeats(false);
            timer.start();
        }
    }

    public void addFinalText(TranscriptEntry finalEntry) {
        SwingUtilities.invokeLater(() -> {
            if (finalEntry.isImage()) {
                session.addEntry(finalEntry);
                refresh();
                return;
            }

            boolean wasPartialSelected = false;
            TranscriptEntry partialEntry = session.getCurrentPartialEntry();

            if (partialEntry != null) {
                int index = session.getEntries().indexOf(partialEntry);
                if (index != -1) {
                    wasPartialSelected = partialEntry.isSelected();
                    if (wasPartialSelected) {
                        finalEntry.setSelected(true);
                        session.getSelectedEntriesInOrder().remove(partialEntry);
                        session.getSelectedEntriesInOrder().add(finalEntry);
                    }
                    session.getEntries().set(index, finalEntry);
                    session.setCurrentPartialEntry(null);
                    partialLabel.setText("");
                } else {
                    session.addEntry(finalEntry);
                    session.setCurrentPartialEntry(null);
                    partialLabel.setText("");
                }
            } else {
                session.addEntry(finalEntry);
            }

            refresh();
            if (wasPartialSelected) copySelectedToClipboard();
        });
    }

    public void updatePartialText(String text) {
        SwingUtilities.invokeLater(() -> {
            boolean wasPartialSelected = false;
            if (session.getCurrentPartialEntry() == null) {
                String timestamp = LocalDateTime.now().format(TIME_FORMATTER);
                TranscriptEntry partialEntry = new TranscriptEntry(text, timestamp, true);
                session.setCurrentPartialEntry(partialEntry);
                session.addEntry(partialEntry);
            } else {
                wasPartialSelected = session.getCurrentPartialEntry().isSelected();
                session.getCurrentPartialEntry().setText(text);
            }

            partialLabel.setText("⏳ Распознается: " +
                    (text.length() > 30 ? text.substring(0, 30) + "..." : text));
            refresh();
            if (wasPartialSelected) copySelectedToClipboard();
        });
    }

    private void copyToClipboard(String text) {
        StringSelection selection = new StringSelection(text);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, null);
    }

    private void sendEntryToVk(TranscriptEntry entry) {
        if (entry == null || entry.getText() == null || entry.getText().isEmpty()) return;
        if (entry.isImage()) return;
        sendTextToVk(entry.getText());
    }

    private void sendTextToVk(String text) {
        if (text == null || text.trim().isEmpty()) return;
        TranscriptServer.VkSendStatus status =
                server.sendTextToVk(text, SwingUtilities.getWindowAncestor(this));
        switch (status) {
            case OK:
                statusLabel.setText("Активен | 📤 Отправлено на ВК");
                break;
            case CONFIG_INVALID: {
                String msg = "COM".equalsIgnoreCase(server.getVkTransportType())
                        ? "COM порт не настроен. Откройте «⚙ Настройки» → «Виртуальная клавиатура»."
                        : "WiFi (IP/порт) не настроен. Откройте «⚙ Настройки» → «Виртуальная клавиатура».";
                JOptionPane.showMessageDialog(this, msg, "Настройки ВК", JOptionPane.WARNING_MESSAGE);
                SettingsDialog dlg = new SettingsDialog(
                        SwingUtilities.getWindowAncestor(this), server, SettingsDialog.TAB_VK);
                dlg.setVisible(true);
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

    private void speakText(String text) {
        if (text == null || text.isBlank()) return;
        server.speakText(text);
        statusLabel.setText("Активен | 🔊 Озвучивается");
    }
}