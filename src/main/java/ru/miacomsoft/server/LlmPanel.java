package ru.miacomsoft.server;

import ru.miacomsoft.server.llm.OllamaClient;
import ru.miacomsoft.server.llm.PromptPreset;
import ru.miacomsoft.server.llm.PromptPresetDialog;
import ru.miacomsoft.server.llm.PromptPresetStore;
import ru.miacomsoft.server.model.TranscriptEntry;
import ru.miacomsoft.server.tts.GovorilkaService;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LlmPanel extends JPanel {

    private static final String REPHRASE_SYSTEM_PROMPT =
            "исправь ошибки распознавания, не меняй смысл, верни только текст";
    private static final int KEEPALIVE_INTERVAL_MS = 3 * 60 * 1000;
    private static final String FRAGMENT_END_MARKER = "\n\n[конец фрагмента]\n\n";
    private static final int BOTTOM_THRESHOLD_PX = 40;

    private static final int ENTRY_THUMB_MAX_W = 300;
    private static final int ENTRY_THUMB_MAX_H = 200;
    private static final int ATTACHED_THUMB_MAX_W = 220;
    private static final int ATTACHED_THUMB_MAX_H = 160;

    private final TranscriptServer server;

    private JButton speakLastBtn;
    private JButton stopSpeechBtn;
    private JCheckBox autoReadCheck;
    private Timer speechMonitorTimer;

    private JSplitPane outerSplit;
    private JSplitPane innerSplit;
    private boolean initialDividerApplied = false;

    private LlmDeviceFilterPanel deviceFilterPanel;

    private JTextArea promptArea;
    private JPanel presetsPanel;
    private JPanel entriesPanel;
    private JScrollPane entriesScroll;
    private JButton selectAllUnsentBtn;
    private JButton clearSelectionBtn;
    private JButton clearRecognizedBtn;
    private JButton deleteSelectedBtn;
    private JButton sendBtn;
    private JButton copyRequestBtn;
    private JButton sendSelectedToVkBtn;
    private JButton speakSelectedBtn;
    private JButton stopBtn;

    private final List<EntryRow> entryRows = new ArrayList<>();
    private final List<EntryRow> selectionOrder = new ArrayList<>();
    private final Map<String, ImageIcon> imageThumbCache = new HashMap<>();
    private final Map<String, ImageIcon> attachedThumbCache = new HashMap<>();

    private JPanel chatMessagesPanel;
    private JScrollPane chatScrollPane;
    private JTextArea chatInputArea;
    private JButton chatSendBtn;
    private JButton chatStopBtn;
    private JButton chatAttachBtn;
    private JPanel chatAttachmentsPanel;
    private JButton clearChatBtn;
    private JButton copyLastBtn;
    private JButton copyLastCodeBtn;
    private JButton sendLastToVkBtn;
    private JButton sendLastCodeToVkBtn;
    private JLabel responseStatusLabel;

    private final List<ChatAttachment> chatPendingAttachments = new ArrayList<>();

    private OllamaClient chatClient;
    private final List<OllamaClient.ChatMessage> chatHistory = new ArrayList<>();
    private volatile long chatRequestId = 0;
    private volatile boolean chatStreaming = false;
    private volatile boolean chatStoppedByUser = false;
    private LlmChatMessagePanel activeAssistantPanel;
    private final StringBuilder activeResponseBuffer = new StringBuilder();
    private volatile boolean chatDirty = false;
    private Timer chatFlushTimer;
    private Timer keepAliveTimer;
    private String lastAssistantResponse = "";

    public LlmPanel(TranscriptServer server) {
        this.server = server;
        initUI();
        refreshPresets();

        for (String clientName : server.getClients().keySet()) {
            deviceFilterPanel.addClient(clientName);
        }

        server.addFinalEntryListener((clientName, entry) ->
                SwingUtilities.invokeLater(() -> {
                    deviceFilterPanel.addClient(clientName);
                    if (deviceFilterPanel.isClientEnabled(clientName)) {
                        addEntryRow(clientName, entry);
                    }
                }));

        refreshEntriesFromServer();

        PromptPresetStore.getInstance().addChangeListener(() ->
                SwingUtilities.invokeLater(this::refreshPresets));

        chatFlushTimer = new Timer(80, e -> flushChatIfDirty());
        chatFlushTimer.setRepeats(true);
        chatFlushTimer.start();

        syncGovorilkaFromServer();

        speechMonitorTimer = new Timer(300, e -> updateSpeechControls());
        speechMonitorTimer.setRepeats(true);
        speechMonitorTimer.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                GovorilkaService gs = server.getGovorilkaService();
                if (gs != null) gs.stop();
            } catch (Exception ignored) {}
        }, "llm-govorilka-shutdown"));

        if (server.isOllamaKeepAlive()) {
            pingModelNow();
            startKeepAliveTimer();
        }
    }

    public void onExternalSettingsChanged() {
        if (server.isOllamaKeepAlive()) {
            pingModelNow();
            startKeepAliveTimer();
        } else {
            stopKeepAliveTimer();
        }
        syncGovorilkaFromServer();
    }

    private void initUI() {
        setLayout(new BorderLayout(8, 8));
        setBorder(new EmptyBorder(8, 8, 8, 8));

        deviceFilterPanel = new LlmDeviceFilterPanel();
        deviceFilterPanel.setListener((clientName, enabled) -> { /* no-op */ });

        innerSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                buildLeftPanel(), buildRightChatPanel());
        innerSplit.setContinuousLayout(true);
        innerSplit.setResizeWeight(0.25);
        innerSplit.setDividerSize(5);

        outerSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                deviceFilterPanel, innerSplit);
        outerSplit.setContinuousLayout(true);
        outerSplit.setResizeWeight(1.0 / 9.0);
        outerSplit.setDividerSize(5);

        add(outerSplit, BorderLayout.CENTER);

        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) { applyInitialDividersIfNeeded(); }
            @Override public void componentShown(ComponentEvent e)   { applyInitialDividersIfNeeded(); }
        });
        SwingUtilities.invokeLater(this::applyInitialDividersIfNeeded);
    }

    private void applyInitialDividersIfNeeded() {
        if (initialDividerApplied) return;
        int w = getWidth();
        if (w <= 100) return;
        initialDividerApplied = true;
        int sourcesWidth = Math.max(60, (int) Math.round(w / 9.0));
        int middleWidth  = Math.max(120, (int) Math.round(w * 2.0 / 9.0));
        outerSplit.setDividerLocation(sourcesWidth);
        innerSplit.setDividerLocation(middleWidth);
        SwingUtilities.invokeLater(() -> {
            outerSplit.revalidate();
            innerSplit.revalidate();
        });
    }

    private JPanel buildLeftPanel() {
        JPanel left = new JPanel(new BorderLayout(5, 5));
        JPanel top = new JPanel(new BorderLayout(5, 5));

        JPanel promptBox = new JPanel(new BorderLayout(3, 3));
        promptBox.setBorder(new TitledBorder("Основной промпт (для чата)"));
        promptArea = new JTextArea(4, 20);
        promptArea.setLineWrap(true);
        promptArea.setWrapStyleWord(true);
        promptArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
        promptBox.add(new JScrollPane(promptArea), BorderLayout.CENTER);
        top.add(promptBox, BorderLayout.CENTER);

        presetsPanel = new ScrollablePanel(new WrapLayout(FlowLayout.LEFT, 5, 3));
        presetsPanel.setOpaque(false);
        JScrollPane presetsScroll = new JScrollPane(presetsPanel,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        presetsScroll.setBorder(new TitledBorder(
                "Кнопки-пресеты (левый клик — вставить, правый — меню)"));
        presetsScroll.setPreferredSize(new Dimension(0, 70));
        top.add(presetsScroll, BorderLayout.SOUTH);
        left.add(top, BorderLayout.NORTH);

        entriesPanel = new ScrollablePanel();
        entriesPanel.setLayout(new BoxLayout(entriesPanel, BoxLayout.Y_AXIS));
        entriesPanel.setBackground(Color.WHITE);

        entriesScroll = new JScrollPane(entriesPanel);
        entriesScroll.setBorder(new TitledBorder(
                "Распознанные сообщения (хронологически) — клик по сообщению = выбрать"));
        entriesScroll.getVerticalScrollBar().setUnitIncrement(16);
        entriesScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        left.add(entriesScroll, BorderLayout.CENTER);

        installMergeContextMenu(entriesPanel);
        installMergeContextMenu(entriesScroll.getViewport());

        JPanel btnPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4));

        selectAllUnsentBtn = new JButton("☑ Все неотправленные");
        selectAllUnsentBtn.addActionListener(e -> selectAllUnsent());
        btnPanel.add(selectAllUnsentBtn);

        clearSelectionBtn = new JButton("☐ Снять выбор");
        clearSelectionBtn.addActionListener(e -> clearSelection());
        btnPanel.add(clearSelectionBtn);

        clearRecognizedBtn = new JButton("🗑 Очистить распознанные");
        clearRecognizedBtn.setBackground(new Color(197, 32, 32));
        clearRecognizedBtn.setForeground(Color.WHITE);
        clearRecognizedBtn.addActionListener(e -> clearRecognizedMessages());
        btnPanel.add(clearRecognizedBtn);

        sendBtn = new JButton("▶ Отправить в LLM");
        sendBtn.setBackground(new Color(46, 125, 50));
        sendBtn.setForeground(Color.WHITE);
        sendBtn.setToolTipText(
                "Отправить выбранные (в порядке выбора) как сообщение чата с историей");
        sendBtn.addActionListener(e -> sendSelectedToLlm());
        btnPanel.add(sendBtn);

        copyRequestBtn = new JButton("📋 Копировать запрос (с промптом)");
        copyRequestBtn.setToolTipText(
                "Собрать основной промпт + выбранные сообщения в буфер обмена (без отправки в LLM)");
        copyRequestBtn.addActionListener(e -> copySelectedWithPromptToClipboard());
        btnPanel.add(copyRequestBtn);

        sendSelectedToVkBtn = new JButton("📤 Выбранные на ВК");
        sendSelectedToVkBtn.setBackground(new Color(0, 120, 200));
        sendSelectedToVkBtn.setForeground(Color.WHITE);
        sendSelectedToVkBtn.addActionListener(e -> sendSelectedToVk());
        btnPanel.add(sendSelectedToVkBtn);

        speakSelectedBtn = new JButton("🔊 Озвучить выбранные");
        speakSelectedBtn.addActionListener(e -> speakSelected());
        btnPanel.add(speakSelectedBtn);

        stopBtn = new JButton("■ Стоп");
        stopBtn.setBackground(new Color(197, 32, 32));
        stopBtn.setForeground(Color.WHITE);
        stopBtn.setEnabled(false);
        stopBtn.addActionListener(e -> stopChatLlm());
        btnPanel.add(stopBtn);

        deleteSelectedBtn = new JButton("🗑 Удалить выбранные");
        deleteSelectedBtn.addActionListener(e -> deleteSelectedEntries());
        btnPanel.add(deleteSelectedBtn);

        left.add(btnPanel, BorderLayout.SOUTH);
        return left;
    }

    private JPanel buildRightChatPanel() {
        JPanel right = new JPanel(new BorderLayout(5, 5));
        right.setBorder(new TitledBorder("Ответ LLM (чат)"));

        JPanel header = new JPanel(new WrapLayout(FlowLayout.RIGHT, 5, 0));

        autoReadCheck = new JCheckBox("Автоозвучка");
        autoReadCheck.setOpaque(false);
        autoReadCheck.addActionListener(e -> server.setGovorilkaAutoRead(autoReadCheck.isSelected()));
        header.add(autoReadCheck);

        speakLastBtn = new JButton("🔊 Озвучить");
        speakLastBtn.addActionListener(e -> speakLastResponse());
        header.add(speakLastBtn);

        stopSpeechBtn = new JButton("⏹ Стоп озвучки");
        stopSpeechBtn.setEnabled(false);
        stopSpeechBtn.addActionListener(e -> stopSpeech());
        header.add(stopSpeechBtn);

        clearChatBtn = new JButton("🗑 Очистить историю чата");
        clearChatBtn.addActionListener(e -> clearChatOnly());
        header.add(clearChatBtn);

        copyLastBtn = new JButton("📋 Копировать ответ");
        copyLastBtn.addActionListener(e -> copyLastResponse());
        header.add(copyLastBtn);

        sendLastToVkBtn = new JButton("📤 Ответ на ВК");
        sendLastToVkBtn.setForeground(new Color(0, 120, 200));
        sendLastToVkBtn.addActionListener(e -> sendLastResponseToVk());
        header.add(sendLastToVkBtn);

        copyLastCodeBtn = new JButton("📋 Копировать код");
        copyLastCodeBtn.addActionListener(e -> showCopyCodePopup());
        header.add(copyLastCodeBtn);

        sendLastCodeToVkBtn = new JButton("📤 Код на ВК");
        sendLastCodeToVkBtn.setForeground(new Color(0, 120, 200));
        sendLastCodeToVkBtn.addActionListener(e -> showSendCodeToVkPopup());
        header.add(sendLastCodeToVkBtn);

        right.add(header, BorderLayout.NORTH);

        chatMessagesPanel = new ScrollablePanel();
        chatMessagesPanel.setLayout(new BoxLayout(chatMessagesPanel, BoxLayout.Y_AXIS));
        chatMessagesPanel.setBackground(new Color(250, 250, 250));

        chatScrollPane = new JScrollPane(chatMessagesPanel);
        chatScrollPane.setBorder(BorderFactory.createEmptyBorder());
        chatScrollPane.getVerticalScrollBar().setUnitIncrement(16);
        chatScrollPane.getVerticalScrollBar().setBlockIncrement(64);
        chatScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        right.add(chatScrollPane, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(5, 5));

        responseStatusLabel = new JLabel("Готово к приёму ответа");
        responseStatusLabel.setForeground(Color.GRAY);
        responseStatusLabel.setBorder(new EmptyBorder(2, 4, 2, 4));
        south.add(responseStatusLabel, BorderLayout.NORTH);

        chatAttachmentsPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 2));
        chatAttachmentsPanel.setOpaque(false);
        chatAttachmentsPanel.setVisible(false);

        chatInputArea = new JTextArea(3, 20);
        chatInputArea.setLineWrap(true);
        chatInputArea.setWrapStyleWord(true);
        chatInputArea.setFont(new Font("SansSerif", Font.PLAIN, 14));
        chatInputArea.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(180, 180, 180), 1, true),
                new EmptyBorder(8, 8, 8, 8)));
        chatInputArea.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ENTER && !e.isShiftDown()) {
                    e.consume();
                    sendManualChat();
                }
            }
        });

        JScrollPane inputScroll = new JScrollPane(chatInputArea);
        inputScroll.setBorder(null);

        chatAttachBtn = new JButton("📎");
        chatAttachBtn.setFont(new Font("SansSerif", Font.PLAIN, 18));
        chatAttachBtn.setFocusPainted(false);
        chatAttachBtn.setContentAreaFilled(false);
        chatAttachBtn.setBorder(new EmptyBorder(2, 4, 2, 4));
        chatAttachBtn.addActionListener(e -> chooseChatFiles());

        chatSendBtn = new JButton("Send");
        chatSendBtn.setFont(new Font("SansSerif", Font.BOLD, 13));
        chatSendBtn.setForeground(Color.WHITE);
        chatSendBtn.setBackground(new Color(57, 100, 254));
        chatSendBtn.setFocusPainted(false);
        chatSendBtn.addActionListener(e -> sendManualChat());

        chatStopBtn = new JButton("■ Стоп");
        chatStopBtn.setFont(new Font("SansSerif", Font.BOLD, 12));
        chatStopBtn.setForeground(Color.WHITE);
        chatStopBtn.setBackground(new Color(197, 32, 32));
        chatStopBtn.setFocusPainted(false);
        chatStopBtn.setEnabled(false);
        chatStopBtn.addActionListener(e -> stopChatLlm());

        JPanel rightBtns = new JPanel(new GridLayout(2, 1, 0, 4));
        rightBtns.add(chatSendBtn);
        rightBtns.add(chatStopBtn);

        JPanel inputPanel = new JPanel(new BorderLayout(5, 0));
        inputPanel.add(chatAttachBtn, BorderLayout.WEST);
        inputPanel.add(inputScroll, BorderLayout.CENTER);
        inputPanel.add(rightBtns, BorderLayout.EAST);

        JPanel inputWrapper = new JPanel(new BorderLayout(0, 4));
        inputWrapper.add(chatAttachmentsPanel, BorderLayout.NORTH);
        inputWrapper.add(inputPanel, BorderLayout.CENTER);
        south.add(inputWrapper, BorderLayout.CENTER);

        right.add(south, BorderLayout.SOUTH);
        return right;
    }

    private void refreshPresets() {
        presetsPanel.removeAll();
        JButton addNewBtn = new JButton("+ Новый пресет");
        addNewBtn.setBackground(new Color(46, 125, 50));
        addNewBtn.setForeground(Color.WHITE);
        addNewBtn.addActionListener(e -> {
            PromptPresetDialog dlg = new PromptPresetDialog(
                    SwingUtilities.getWindowAncestor(this), null);
            dlg.setVisible(true);
            PromptPreset created = dlg.getResult();
            if (created != null) PromptPresetStore.getInstance().add(created);
        });
        presetsPanel.add(addNewBtn);

        for (PromptPreset preset : PromptPresetStore.getInstance().getAll()) {
            JButton btn = new JButton(preset.getTitle());
            btn.addActionListener(e -> insertPresetIntoPrompt(preset));
            btn.addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e)  { maybeShowPopup(e); }
                @Override public void mouseReleased(MouseEvent e) { maybeShowPopup(e); }
                private void maybeShowPopup(MouseEvent e) {
                    if (!e.isPopupTrigger()) return;
                    JPopupMenu menu = new JPopupMenu();
                    JMenuItem edit = new JMenuItem("✏️ Редактировать");
                    edit.addActionListener(ev -> {
                        PromptPresetDialog dlg = new PromptPresetDialog(
                                SwingUtilities.getWindowAncestor(LlmPanel.this), preset);
                        dlg.setVisible(true);
                        PromptPreset edited = dlg.getResult();
                        if (edited != null) PromptPresetStore.getInstance().update(edited);
                    });
                    menu.add(edit);
                    JMenuItem del = new JMenuItem("🗑 Удалить");
                    del.addActionListener(ev -> PromptPresetStore.getInstance().delete(preset));
                    menu.add(del);
                    menu.show(btn, e.getX(), e.getY());
                }
            });
            presetsPanel.add(btn);
        }
        presetsPanel.revalidate();
        presetsPanel.repaint();
    }

    private void insertPresetIntoPrompt(PromptPreset preset) {
        String cur = promptArea.getText();
        String body = preset.getBody();
        if (cur == null) cur = "";
        if (!cur.isEmpty() && !cur.endsWith("\n")) cur += "\n";
        cur += body;
        promptArea.setText(cur);
        promptArea.setCaretPosition(cur.length());
    }

    private void refreshEntriesFromServer() {
        for (TranscriptServer.ChronologicalEntry ce : server.getAllClientsEntriesChronological()) {
            deviceFilterPanel.addClient(ce.clientName);
            if (!deviceFilterPanel.isClientEnabled(ce.clientName)) continue;
            boolean exists = false;
            for (EntryRow r : entryRows) {
                if (r.entry.getId().equals(ce.entry.getId())) { exists = true; break; }
            }
            if (!exists) addEntryRowInternal(ce.clientName, ce.entry, false);
        }
        entriesPanel.revalidate();
        entriesPanel.repaint();
    }

    private void addEntryRow(String clientName, TranscriptEntry entry) {
        for (EntryRow r : entryRows) {
            if (r.entry.getId().equals(entry.getId())) return;
        }
        addEntryRowInternal(clientName, entry, true);
    }

    private void addEntryRowInternal(String clientName, TranscriptEntry entry, boolean scrollToBottom) {
        EntryRow row = new EntryRow(clientName, entry);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        entryRows.add(row);
        entriesPanel.add(row);
        entriesPanel.revalidate();
        entriesPanel.repaint();
        if (scrollToBottom) {
            SwingUtilities.invokeLater(() -> {
                JScrollBar bar = entriesScroll.getVerticalScrollBar();
                bar.setValue(bar.getMaximum());
            });
        }
    }

    private void removeEntryRowFromUi(EntryRow row) {
        selectionOrder.remove(row);
        entryRows.remove(row);
        entriesPanel.remove(row);
        if (row.entry != null) {
            imageThumbCache.remove(row.entry.getId());
            attachedThumbCache.keySet().removeIf(k -> k.startsWith(row.entry.getId() + "|"));
        }
        entriesPanel.revalidate();
        entriesPanel.repaint();
    }

    private void onRowSelectionChanged(EntryRow row, boolean selected) {
        if (selected) {
            if (!selectionOrder.contains(row)) selectionOrder.add(row);
        } else {
            selectionOrder.remove(row);
        }
    }

    private void selectAllUnsent() {
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm() && !r.isRephrasing()) r.setSelected(true);
        }
    }

    private void clearSelection() {
        List<EntryRow> copy = new ArrayList<>(entryRows);
        for (EntryRow r : copy) {
            if (r.isSelected()) r.setSelected(false);
        }
        selectionOrder.clear();
    }

    private void deleteSelectedEntries() {
        List<EntryRow> selected = new ArrayList<>(selectionOrder);
        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных сообщений для удаления.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        for (EntryRow r : selected) {
            if (r == null || r.isRephrasing()) continue;
            server.removeEntry(r.clientName, r.entry);
            removeEntryRowFromUi(r);
        }
        selectionOrder.clear();
    }

    private void clearRecognizedMessages() {
        List<EntryRow> copy = new ArrayList<>(entryRows);
        for (EntryRow r : copy) server.removeEntry(r.clientName, r.entry);
        entryRows.clear();
        selectionOrder.clear();
        imageThumbCache.clear();
        attachedThumbCache.clear();
        entriesPanel.removeAll();
        entriesPanel.revalidate();
        entriesPanel.repaint();
        responseStatusLabel.setText("🗑 Распознанные сообщения очищены");
        responseStatusLabel.setForeground(new Color(180, 0, 0));
    }

    private void clearChatOnly() {
        chatRequestId++;
        chatStoppedByUser = false;
        if (chatClient != null) { chatClient.cancel(); chatClient = null; }
        server.stopSpeaking();
        activeAssistantPanel = null;
        synchronized (activeResponseBuffer) { activeResponseBuffer.setLength(0); }
        chatDirty = false;
        chatHistory.clear();
        lastAssistantResponse = "";
        chatMessagesPanel.removeAll();
        chatMessagesPanel.revalidate();
        chatMessagesPanel.repaint();
        setChatRunning(false);
        responseStatusLabel.setText("🗑 История чата LLM очищена");
        responseStatusLabel.setForeground(new Color(180, 0, 0));
    }

    private void installMergeContextMenu(Component comp) {
        comp.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e)  { maybeShow(e); }
            @Override public void mouseReleased(MouseEvent e) { maybeShow(e); }
            private void maybeShow(MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                JPopupMenu menu = new JPopupMenu();
                JMenuItem mergeItem = new JMenuItem("🔀 Объединить выбранные и перефразировать");
                mergeItem.addActionListener(ev -> rephraseSelectedGroup());
                menu.add(mergeItem);
                menu.show(comp, e.getX(), e.getY());
            }
        });
    }

    // ============================================================
    //  КОПИРОВАНИЕ: ТОЛЬКО ТЕКСТ СО ССЫЛКАМИ (кроме одиночной картинки)
    // ============================================================

    private void copySelectedInOrder(EntryRow fallbackRow) {
        List<EntryRow> list = new ArrayList<>(selectionOrder);
        list.removeIf(r -> r == null || !entryRows.contains(r));

        if (list.isEmpty()) {
            if (fallbackRow != null) {
                TranscriptEntry e = fallbackRow.entry;
                if (e.isImage()) {
                    List<File> files = new ArrayList<>();
                    collectImageFiles(e, files);
                    if (!files.isEmpty()) {
                        ClipboardUtils.copy(e.getText(), files);
                    } else {
                        ClipboardUtils.copyText(e.getText());
                    }
                } else {
                    ClipboardUtils.copyText(e.getText());
                }
                responseStatusLabel.setText("📋 Скопировано: " + e.getText());
                responseStatusLabel.setForeground(new Color(46, 125, 50));
            }
            return;
        }

        if (list.size() == 1 && list.get(0).entry.isImage()) {
            TranscriptEntry e = list.get(0).entry;
            List<File> files = new ArrayList<>();
            collectImageFiles(e, files);
            if (!files.isEmpty()) {
                ClipboardUtils.copy(e.getText(), files);
            } else {
                ClipboardUtils.copyText(e.getText());
            }
            responseStatusLabel.setText("📋 Файл скопирован: " + e.getText());
            responseStatusLabel.setForeground(new Color(46, 125, 50));
            return;
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("\n\n");
            sb.append(list.get(i).entry.getText());
        }
        String text = sb.toString().trim();
        if (text.isEmpty()) return;

        ClipboardUtils.copyText(text);
        responseStatusLabel.setText(
                "📋 Скопирован текст (" + text.length() + " симв., " + list.size() + " сообщ.)");
        responseStatusLabel.setForeground(new Color(46, 125, 50));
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
        if (responseStatusLabel != null) {
            responseStatusLabel.setText("📋 Файл скопирован: " + (name == null ? "?" : name));
            responseStatusLabel.setForeground(new Color(46, 125, 50));
        }
    }

    private void copySelectedWithPromptToClipboard() {
        List<EntryRow> selected = new ArrayList<>();
        for (EntryRow r : selectionOrder) {
            if (r != null && entryRows.contains(r) && !r.isRephrasing()) {
                selected.add(r);
            }
        }

        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Не выбрано ни одного сообщения.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        StringBuilder promptBuf = new StringBuilder();
        String base = server.getOllamaSystemPrompt();
        if (base != null && !base.trim().isEmpty()) {
            promptBuf.append(base.trim());
        }
        String extra = promptArea.getText() == null ? "" : promptArea.getText().trim();
        if (!extra.isEmpty()) {
            if (promptBuf.length() > 0) promptBuf.append("\n\n");
            promptBuf.append(extra);
        }

        StringBuilder entriesBuf = new StringBuilder();
        for (int i = 0; i < selected.size(); i++) {
            if (i > 0) entriesBuf.append("\n\n");
            TranscriptEntry e = selected.get(i).entry;
            entriesBuf.append(e.getText());
        }

        StringBuilder result = new StringBuilder();
        if (promptBuf.length() > 0) {
            result.append(promptBuf).append("\n\n");
        }
        result.append(entriesBuf);

        String finalText = result.toString().trim();
        if (finalText.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Итоговый запрос пуст.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        ClipboardUtils.copyText(finalText);

        responseStatusLabel.setText(
                "📋 Запрос скопирован в буфер (" + finalText.length() + " симв., " +
                        selected.size() + " сообщ.). Картинки копируйте кнопкой 📋 у каждой.");
        responseStatusLabel.setForeground(new Color(46, 125, 50));
    }

    private void sendSelectedToVk() {
        List<EntryRow> list = new ArrayList<>(selectionOrder);
        list.removeIf(r -> r == null || !entryRows.contains(r) || r.entry.isImage());
        if (list.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных текстовых сообщений для отправки на ВК.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("\n\n");
            sb.append(list.get(i).entry.getText());
        }
        sendTextToVk(sb.toString());
    }

    private void speakSelected() {
        List<EntryRow> list = new ArrayList<>(selectionOrder);
        list.removeIf(r -> r == null || !entryRows.contains(r) || r.entry.isImage());
        if (list.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет выбранных текстовых сообщений для озвучивания.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("\n\n");
            sb.append(list.get(i).entry.getText());
        }
        server.speakText(sb.toString());
    }

    private void sendTextToVk(String text) {
        if (text == null || text.trim().isEmpty()) return;
        TranscriptServer.VkSendStatus status =
                server.sendTextToVk(text, SwingUtilities.getWindowAncestor(this));
        switch (status) {
            case OK:
                if (responseStatusLabel != null) {
                    responseStatusLabel.setText("📤 Отправлено на ВК (" + text.length() + " симв.)");
                    responseStatusLabel.setForeground(new Color(0, 120, 200));
                }
                break;
            case CONFIG_INVALID: {
                String msg = "COM".equalsIgnoreCase(server.getVkTransportType())
                        ? "COM порт не настроен. Откройте «⚙ Настройки» → «Виртуальная клавиатура»."
                        : "WiFi (IP/порт) не настроен. Откройте «⚙ Настройки» → «Виртуальная клавиатура».";
                JOptionPane.showMessageDialog(this, msg, "Настройки ВК", JOptionPane.WARNING_MESSAGE);
                SettingsDialog dlg = new SettingsDialog(
                        SwingUtilities.getWindowAncestor(this), server, SettingsDialog.TAB_VK);
                dlg.setVisible(true);
                if (dlg.isConfirmed()) onExternalSettingsChanged();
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

    private void sendLastResponseToVk() {
        if (lastAssistantResponse == null || lastAssistantResponse.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет ответа LLM для отправки на ВК.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        sendTextToVk(lastAssistantResponse);
    }

    private void showSendCodeToVkPopup() {
        if (lastAssistantResponse == null || lastAssistantResponse.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Нет ответа LLM для отправки кода на ВК.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        List<String> blocks = extractCodeBlocks(lastAssistantResponse);
        if (blocks.isEmpty()) {
            JOptionPane.showMessageDialog(this, "В ответе нет блоков кода.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (blocks.size() == 1) { sendTextToVk(blocks.get(0)); return; }

        JPopupMenu menu = new JPopupMenu();
        for (int i = 0; i < blocks.size(); i++) {
            final String code = blocks.get(i);
            final int blockNumber = i + 1;
            int lines = code.isEmpty() ? 0 : code.split("\n", -1).length;
            JMenuItem item = new JMenuItem("Блок #" + blockNumber + " (" + lines + " строк)");
            item.addActionListener(e -> sendTextToVk(code));
            menu.add(item);
        }
        menu.show(sendLastCodeToVkBtn, 0, sendLastCodeToVkBtn.getHeight());
    }

    private void rephraseSingle(EntryRow row) {
        if (row == null || row.isRephrasing() || row.entry.hasAnyImages()) return;
        if (row.entry.isSentToLlm()) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Сообщение уже отправлено в LLM. Перефразировать повторно?",
                    "Подтверждение", JOptionPane.YES_NO_OPTION);
            if (confirm != JOptionPane.YES_OPTION) return;
        }
        List<EntryRow> unmark = new ArrayList<>();
        unmark.add(row);
        row.setRephrasing(true);
        runRephraseRequest(row.entry.getText(), row, null, unmark);
    }

    private void rephraseSelectedGroup() {
        List<EntryRow> selected = new ArrayList<>();
        for (EntryRow r : selectionOrder) {
            if (r != null && entryRows.contains(r)
                    && !r.entry.isSentToLlm() && !r.entry.hasAnyImages()) {
                selected.add(r);
            }
        }
        if (selected.size() < 2) {
            JOptionPane.showMessageDialog(this,
                    "Выберите минимум 2 текстовых сообщения без изображений.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        for (EntryRow r : selected) {
            if (r.isRephrasing()) {
                JOptionPane.showMessageDialog(this,
                        "Некоторые выбранные сообщения уже перефразируются.",
                        "Внимание", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        StringBuilder combined = new StringBuilder();
        for (int i = 0; i < selected.size(); i++) {
            combined.append(selected.get(i).entry.getText());
            if (i < selected.size() - 1) combined.append(FRAGMENT_END_MARKER);
        }
        EntryRow target = selected.get(selected.size() - 1);
        List<EntryRow> toDelete = new ArrayList<>(selected);
        toDelete.remove(target);
        clearSelection();
        List<EntryRow> unmark = new ArrayList<>(selected);
        for (EntryRow r : selected) r.setRephrasing(true);
        runRephraseRequest(combined.toString(), target, toDelete, unmark);
    }

    private void runRephraseRequest(String text, EntryRow target,
                                    List<EntryRow> toDelete,
                                    List<EntryRow> rowsToUnmark) {
        if (text == null || text.trim().isEmpty()) {
            for (EntryRow r : rowsToUnmark) if (r != null) r.setRephrasing(false);
            JOptionPane.showMessageDialog(this, "Пустой текст для перефразирования.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }
        final OllamaClient client = new OllamaClient();
        client.chatStream(
                server.getOllamaRephraseUrl(),
                server.getOllamaRephraseModel(),
                REPHRASE_SYSTEM_PROMPT,
                text,
                new OllamaClient.Callbacks() {
                    @Override public void onToken(String token) {}
                    @Override public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            for (EntryRow r : rowsToUnmark) if (r != null) r.setRephrasing(false);
                            String result = fullText == null ? "" : fullText.trim();
                            if (target != null && !result.isEmpty()) {
                                target.entry.setText(result);
                                target.updateText();
                                server.notifyEntryChanged(target.clientName);
                            }
                            if (toDelete != null) {
                                for (EntryRow r : toDelete) {
                                    server.removeEntry(r.clientName, r.entry);
                                    removeEntryRowFromUi(r);
                                }
                            }
                        });
                    }
                    @Override public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            for (EntryRow r : rowsToUnmark) if (r != null) r.setRephrasing(false);
                            JOptionPane.showMessageDialog(LlmPanel.this,
                                    "Ошибка запроса к Ollama (перефразирование):\n" + error.getMessage(),
                                    "Ошибка", JOptionPane.ERROR_MESSAGE);
                        });
                    }
                });
    }

    private static final class ChatAttachment {
        final File file;
        final boolean isImage;
        String base64;
        String textContent;
        String error;
        ChatAttachment(File file, boolean isImage) {
            this.file = file;
            this.isImage = isImage;
        }
    }

    private void chooseChatFiles() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setDialogTitle("Прикрепить файлы");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "Изображения и текст",
                "jpg", "jpeg", "png", "gif", "webp", "bmp",
                "txt", "md", "json", "csv", "xml", "log",
                "java", "py", "js", "ts", "html", "css", "sql", "yml", "yaml"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        for (File f : chooser.getSelectedFiles()) {
            String name = f.getName().toLowerCase();
            boolean isImage = name.endsWith(".jpg") || name.endsWith(".jpeg")
                    || name.endsWith(".png") || name.endsWith(".gif")
                    || name.endsWith(".webp") || name.endsWith(".bmp");
            ChatAttachment att = new ChatAttachment(f, isImage);
            try {
                if (isImage) {
                    byte[] bytes = Files.readAllBytes(f.toPath());
                    att.base64 = Base64.getEncoder().encodeToString(bytes);
                } else {
                    att.textContent = Files.readString(f.toPath(), StandardCharsets.UTF_8);
                }
            } catch (Exception ex) { att.error = ex.getMessage(); }
            chatPendingAttachments.add(att);
        }
        updateChatAttachmentsUI();
    }

    private void updateChatAttachmentsUI() {
        chatAttachmentsPanel.removeAll();
        if (chatPendingAttachments.isEmpty()) {
            chatAttachmentsPanel.setVisible(false);
            chatAttachmentsPanel.revalidate();
            chatAttachmentsPanel.repaint();
            return;
        }
        chatAttachmentsPanel.setVisible(true);
        for (ChatAttachment att : chatPendingAttachments) {
            JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1));
            chip.setBackground(new Color(60, 60, 60));
            chip.setBorder(new EmptyBorder(2, 6, 2, 6));
            String icon = att.error != null ? "❌ " : (att.isImage ? "🖼️ " : "📎 ");
            JLabel label = new JLabel(icon + att.file.getName());
            label.setForeground(Color.LIGHT_GRAY);
            label.setFont(new Font("SansSerif", Font.PLAIN, 11));
            chip.add(label);
            JButton removeBtn = new JButton("✕");
            removeBtn.setMargin(new Insets(0, 2, 0, 2));
            removeBtn.setFocusPainted(false);
            removeBtn.setContentAreaFilled(false);
            removeBtn.setForeground(Color.GRAY);
            removeBtn.setBorder(new EmptyBorder(0, 2, 0, 2));
            removeBtn.addActionListener(e -> {
                chatPendingAttachments.remove(att);
                updateChatAttachmentsUI();
            });
            chip.add(removeBtn);
            chatAttachmentsPanel.add(chip);
        }
        chatAttachmentsPanel.revalidate();
        chatAttachmentsPanel.repaint();
    }

    private static boolean isTinyAttachedImage(TranscriptEntry.AttachedImage img) {
        if (img == null) return false;
        int w = img.getWidth();
        int h = img.getHeight();
        if (w > 0 && h > 0) {
            return Math.min(w, h) < 32 || Math.max(w, h) < 48;
        }
        return false;
    }

    private void sendSelectedToLlm() {
        if (chatStreaming) {
            JOptionPane.showMessageDialog(this,
                    "Дождитесь завершения текущего ответа LLM или нажмите «Стоп».",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        List<EntryRow> selected = new ArrayList<>();
        for (EntryRow r : selectionOrder) {
            if (r != null && entryRows.contains(r)
                    && !r.entry.isSentToLlm() && !r.isRephrasing()) {
                selected.add(r);
            }
        }
        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Не выбрано ни одного неотправленного сообщения.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        StringBuilder userPrompt = new StringBuilder();
        StringBuilder display = new StringBuilder();
        List<String> images = new ArrayList<>();
        int imagesCount = 0;

        for (EntryRow r : selected) {
            TranscriptEntry e = r.entry;
            if (e.isImage()) {
                if (userPrompt.length() > 0) userPrompt.append("\n\n");
                userPrompt.append(e.getText());
                if (display.length() > 0) display.append("\n\n");
                display.append(e.getText());
                if (e.getImageBase64() != null && !e.getImageBase64().isEmpty()) {
                    images.add(e.getImageBase64());
                    imagesCount++;
                }
            } else if (e.hasAttachedImages()) {
                if (userPrompt.length() > 0) {
                    userPrompt.append("\n\n");
                    display.append("\n\n");
                }
                userPrompt.append(e.getText());
                display.append(e.getText());
                for (TranscriptEntry.AttachedImage img : e.getAttachedImages()) {
                    if (isTinyAttachedImage(img)) continue;
                    String b64 = img.getBase64();
                    if (b64 != null && !b64.isEmpty()) {
                        images.add(b64);
                        imagesCount++;
                    }
                }
            } else {
                if (userPrompt.length() > 0) {
                    userPrompt.append("\n\n");
                    display.append("\n\n");
                }
                userPrompt.append(e.getText());
                display.append(e.getText());
            }
        }

        if (userPrompt.length() == 0 && images.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Выбранные сообщения не содержат ни текста, ни доступных изображений.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        final List<EntryRow> selectedFinal = new ArrayList<>(selected);
        final boolean hasImages = !images.isEmpty();

        checkImageSupportAndSend(
                userPrompt.toString(),
                hasImages ? images : null,
                display.toString(),
                includeImages -> {
                    for (EntryRow r : selectedFinal) {
                        if (r.entry.isImage() && !includeImages) continue;
                        r.entry.setSentToLlm(true);
                        r.updateSentState();
                    }
                    clearSelection();
                });
    }

    private void sendManualChat() {
        if (chatStreaming) return;
        String text = chatInputArea.getText().trim();
        if (text.isEmpty() && chatPendingAttachments.isEmpty()) return;

        StringBuilder prompt = new StringBuilder();
        StringBuilder display = new StringBuilder();
        List<String> images = new ArrayList<>();

        if (!text.isEmpty()) {
            prompt.append(text);
            display.append(text);
        }
        for (ChatAttachment att : chatPendingAttachments) {
            if (att.error != null) continue;
            if (att.isImage) {
                if (att.base64 != null) {
                    images.add(att.base64);
                    if (display.length() > 0) display.append("\n");
                    display.append("🖼️ ").append(att.file.getName());
                }
            } else {
                if (prompt.length() > 0) prompt.append("\n\n");
                prompt.append("[Файл: ").append(att.file.getName()).append("]\n");
                prompt.append(att.textContent == null ? "" : att.textContent);
                if (display.length() > 0) display.append("\n");
                display.append("📎 ").append(att.file.getName());
            }
        }
        if (prompt.length() == 0 && images.isEmpty()) return;

        checkImageSupportAndSend(
                prompt.toString(),
                images.isEmpty() ? null : images,
                display.toString(),
                includeImages -> {
                    chatInputArea.setText("");
                    if (includeImages) chatPendingAttachments.clear();
                    else chatPendingAttachments.removeIf(att -> att.isImage);
                    updateChatAttachmentsUI();
                });
    }

    private void checkImageSupportAndSend(String userText,
                                          List<String> images,
                                          String displayText,
                                          Consumer<Boolean> onConfirmed) {
        if (images == null || images.isEmpty()) {
            onConfirmed.accept(true);
            sendChatRequest(userText, null, displayText);
            return;
        }

        String url = server.getOllamaUrl();
        String model = server.getOllamaModel();

        OllamaClient.ModelInfo cached = OllamaClient.getCachedModelInfo(url, model);
        if (cached != null) {
            if (cached.img) {
                onConfirmed.accept(true);
                sendChatRequest(userText, images, displayText);
            } else {
                askUserForNonVisionModel(userText, images, displayText, cached, onConfirmed);
            }
            return;
        }

        setChatRunning(true);
        responseStatusLabel.setText("⏳ Проверка возможностей модели «" + model + "»…");
        responseStatusLabel.setForeground(new Color(200, 120, 0));

        new SwingWorker<OllamaClient.ModelInfo, Void>() {
            @Override protected OllamaClient.ModelInfo doInBackground() {
                try { return OllamaClient.fetchModelInfo(url, model); }
                catch (Exception e) { return null; }
            }
            @Override protected void done() {
                setChatRunning(false);
                OllamaClient.ModelInfo info = null;
                try { info = get(); } catch (Exception ignored) {}
                if (info != null && info.img) {
                    onConfirmed.accept(true);
                    sendChatRequest(userText, images, displayText);
                } else if (info != null) {
                    askUserForNonVisionModel(userText, images, displayText, info, onConfirmed);
                } else {
                    askUnknownCapabilities(userText, images, displayText, onConfirmed);
                }
            }
        }.execute();
    }

    private void askUserForNonVisionModel(String userText, List<String> images,
                                          String displayText,
                                          OllamaClient.ModelInfo info,
                                          Consumer<Boolean> onConfirmed) {
        String modelName = server.getOllamaModel();
        boolean hasText = userText != null && !userText.trim().isEmpty();
        String msg = "Модель чата «" + modelName + "» не поддерживает обработку изображений.\n"
                + "Возможности модели: [" + info.shortTags() + "].\n"
                + "Изображений в запросе: " + images.size() + ".";

        List<Object> options = new ArrayList<>();
        if (hasText) options.add("Отправить только текст");
        options.add("Открыть настройки Ollama");
        options.add("Отправить всё равно");
        options.add("Отмена");

        Object defaultOption = "Открыть настройки Ollama";
        int choice = JOptionPane.showOptionDialog(
                this, msg, "Модель не для изображений",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                null, options.toArray(), defaultOption);
        if (choice < 0 || choice >= options.size()) return;
        String chosen = options.get(choice).toString();
        if ("Отправить только текст".equals(chosen)) {
            onConfirmed.accept(false);
            sendChatRequest(userText, null, displayText);
        } else if ("Открыть настройки Ollama".equals(chosen)) {
            SettingsDialog dlg = new SettingsDialog(
                    SwingUtilities.getWindowAncestor(this), server, SettingsDialog.TAB_OLLAMA);
            dlg.setVisible(true);
            if (dlg.isConfirmed()) onExternalSettingsChanged();
        } else if ("Отправить всё равно".equals(chosen)) {
            onConfirmed.accept(true);
            sendChatRequest(userText, images, displayText);
        }
    }

    private void askUnknownCapabilities(String userText, List<String> images,
                                        String displayText,
                                        Consumer<Boolean> onConfirmed) {
        String modelName = server.getOllamaModel();
        boolean hasText = userText != null && !userText.trim().isEmpty();
        List<Object> options = new ArrayList<>();
        options.add("Отправить всё равно");
        if (hasText) options.add("Отправить только текст");
        options.add("Отмена");
        String msg = "Не удалось определить возможности модели «" + modelName + "».\n"
                + "Изображений: " + images.size() + ". Отправить всё равно?";
        int choice = JOptionPane.showOptionDialog(
                this, msg, "Проверка модели",
                JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, options.toArray(), options.get(0));
        if (choice < 0 || choice >= options.size()) return;
        String chosen = options.get(choice).toString();
        if ("Отправить всё равно".equals(chosen)) {
            onConfirmed.accept(true);
            sendChatRequest(userText, images, displayText);
        } else if ("Отправить только текст".equals(chosen)) {
            onConfirmed.accept(false);
            sendChatRequest(userText, null, displayText);
        }
    }

    private void sendChatRequest(String userText, List<String> images, String displayText) {
        if (userText == null && (images == null || images.isEmpty())) return;
        if (chatStreaming) return;

        final String finalUserText = userText == null ? "" : userText.trim();
        final List<String> finalImages = images == null ? null : new ArrayList<>(images);
        final String finalDisplay = (displayText == null || displayText.isEmpty())
                ? finalUserText : displayText;
        final long reqId = ++chatRequestId;
        chatStoppedByUser = false;

        final boolean autoRead = autoReadCheck != null && autoReadCheck.isSelected();
        if (autoRead) {
            try {
                GovorilkaService gs = server.getGovorilkaService();
                if (gs != null) gs.startStreaming();
            } catch (Exception ignored) {}
        }

        StringBuilder sys = new StringBuilder();
        String base = server.getOllamaSystemPrompt();
        if (base != null && !base.trim().isEmpty()) sys.append(base.trim());
        String extra = promptArea.getText().trim();
        if (!extra.isEmpty()) {
            if (sys.length() > 0) sys.append("\n\n");
            sys.append(extra);
        }
        final String sysPrompt = sys.toString();

        final List<OllamaClient.ChatMessage> historySnapshot = new ArrayList<>(chatHistory);

        addChatBubble(LlmChatMessagePanel.Role.USER, finalDisplay, finalImages);
        activeAssistantPanel = addChatBubble(LlmChatMessagePanel.Role.ASSISTANT, "");
        synchronized (activeResponseBuffer) { activeResponseBuffer.setLength(0); }
        chatDirty = false;

        setChatRunning(true);
        responseStatusLabel.setText("⏳ Отправка в Ollama…");
        responseStatusLabel.setForeground(new Color(200, 120, 0));

        chatClient = new OllamaClient();
        chatClient.chatStreamWithHistory(
                server.getOllamaUrl(),
                server.getOllamaModel(),
                sysPrompt,
                historySnapshot,
                finalUserText,
                finalImages,
                new OllamaClient.Callbacks() {
                    @Override public void onToken(String token) {
                        if (reqId != chatRequestId) return;
                        synchronized (activeResponseBuffer) {
                            activeResponseBuffer.append(token == null ? "" : token);
                        }
                        chatDirty = true;
                        if (autoRead) {
                            try {
                                GovorilkaService gs = server.getGovorilkaService();
                                if (gs != null) gs.feedStream(token);
                            } catch (Exception ignored) {}
                        }
                    }
                    @Override public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            if (reqId != chatRequestId) return;
                            if (autoRead) {
                                try {
                                    GovorilkaService gs = server.getGovorilkaService();
                                    if (gs != null) gs.finishStream();
                                } catch (Exception ignored) {}
                            }
                            boolean wasAtBottom = isChatAtBottom();
                            String result = fullText == null ? "" : fullText;
                            if (activeAssistantPanel != null) activeAssistantPanel.setText(result);
                            chatHistory.add(new OllamaClient.ChatMessage("user", finalUserText, finalImages));
                            chatHistory.add(new OllamaClient.ChatMessage("assistant", result));
                            lastAssistantResponse = result;
                            activeAssistantPanel = null;
                            setChatRunning(false);

                            if (chatStoppedByUser) {
                                responseStatusLabel.setText("⏹ Остановлено (" + result.length() + " симв.)");
                                responseStatusLabel.setForeground(Color.GRAY);
                                chatStoppedByUser = false;
                            } else {
                                responseStatusLabel.setText("✓ Готово (" + result.length() + " симв.)");
                                responseStatusLabel.setForeground(new Color(46, 125, 50));
                            }
                            if (wasAtBottom) scrollChatToBottom();
                        });
                    }
                    @Override public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            if (reqId != chatRequestId) return;
                            if (autoRead) server.stopSpeaking();
                            String msg = error == null ? "unknown error" : error.getMessage();
                            if (activeAssistantPanel != null) activeAssistantPanel.setText("**Ошибка:** " + msg);
                            activeAssistantPanel = null;
                            chatStoppedByUser = false;
                            setChatRunning(false);
                            responseStatusLabel.setText("✗ Ошибка: " + msg);
                            responseStatusLabel.setForeground(new Color(180, 0, 0));
                        });
                    }
                });
    }

    private void stopChatLlm() {
        chatStoppedByUser = true;
        if (chatClient != null) chatClient.cancel();
        server.stopSpeaking();
    }

    private void setChatRunning(boolean running) {
        chatStreaming = running;
        sendBtn.setEnabled(!running);
        copyRequestBtn.setEnabled(!running);
        sendSelectedToVkBtn.setEnabled(!running);
        speakSelectedBtn.setEnabled(!running);
        chatSendBtn.setEnabled(!running);
        chatStopBtn.setEnabled(running);
        chatInputArea.setEnabled(!running);
        chatAttachBtn.setEnabled(!running);
        stopBtn.setEnabled(running);
        selectAllUnsentBtn.setEnabled(!running);
        clearSelectionBtn.setEnabled(!running);
        clearRecognizedBtn.setEnabled(!running);
        deleteSelectedBtn.setEnabled(!running);
        clearChatBtn.setEnabled(!running);
        copyLastBtn.setEnabled(!running);
        copyLastCodeBtn.setEnabled(!running);
        sendLastToVkBtn.setEnabled(!running);
        sendLastCodeToVkBtn.setEnabled(!running);
        if (speakLastBtn != null) speakLastBtn.setEnabled(!running);
    }

    private LlmChatMessagePanel addChatBubble(LlmChatMessagePanel.Role role, String text) {
        return addChatBubble(role, text, null);
    }

    private LlmChatMessagePanel addChatBubble(LlmChatMessagePanel.Role role, String text,
                                              List<String> imagesBase64) {
        LlmChatMessagePanel panel = new LlmChatMessagePanel(role, text, imagesBase64, this::sendTextToVk);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (chatMessagesPanel.getComponentCount() > 0) {
            Component last = chatMessagesPanel.getComponent(chatMessagesPanel.getComponentCount() - 1);
            if (last instanceof Box.Filler) chatMessagesPanel.remove(last);
        }
        chatMessagesPanel.add(panel);
        chatMessagesPanel.add(Box.createVerticalGlue());
        chatMessagesPanel.revalidate();
        chatMessagesPanel.repaint();
        scrollChatToBottom();
        return panel;
    }

    private boolean isChatAtBottom() {
        if (chatScrollPane == null) return true;
        JScrollBar bar = chatScrollPane.getVerticalScrollBar();
        return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - BOTTOM_THRESHOLD_PX;
    }

    private void scrollChatToBottom() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = chatScrollPane.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private void flushChatIfDirty() {
        if (!chatDirty) return;
        chatDirty = false;
        if (activeAssistantPanel == null) return;
        JScrollBar bar = chatScrollPane.getVerticalScrollBar();
        boolean wasAtBottom = isChatAtBottom();
        int savedValue = bar.getValue();
        String text;
        synchronized (activeResponseBuffer) { text = activeResponseBuffer.toString(); }
        activeAssistantPanel.setText(text);
        if (wasAtBottom) scrollChatToBottom();
        else SwingUtilities.invokeLater(() -> bar.setValue(savedValue));
        if (chatStreaming) {
            responseStatusLabel.setText("⏳ Генерация… (" + text.length() + " симв.)");
            responseStatusLabel.setForeground(new Color(200, 120, 0));
        }
    }

    private void pingModelNow() {
        OllamaClient pingClient = new OllamaClient();
        pingClient.ping(server.getOllamaUrl(), server.getOllamaModel(),
                new OllamaClient.Callbacks() {
                    @Override public void onToken(String token) {}
                    @Override public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            if (chatStreaming) return;
                            responseStatusLabel.setText("✓ Модель загружена и удерживается (keep-alive)");
                            responseStatusLabel.setForeground(new Color(46, 125, 50));
                        });
                    }
                    @Override public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            if (chatStreaming) return;
                            responseStatusLabel.setText("✗ keep-alive ping: " + error.getMessage());
                            responseStatusLabel.setForeground(new Color(180, 0, 0));
                        });
                    }
                });
    }

    private void startKeepAliveTimer() {
        if (keepAliveTimer == null) keepAliveTimer = new Timer(KEEPALIVE_INTERVAL_MS, e -> pingModelNow());
        if (!keepAliveTimer.isRunning()) keepAliveTimer.start();
    }

    private void stopKeepAliveTimer() {
        if (keepAliveTimer != null && keepAliveTimer.isRunning()) keepAliveTimer.stop();
    }

    private void copyLastResponse() {
        if (lastAssistantResponse == null || lastAssistantResponse.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Нет ответа LLM для копирования.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        copyText(lastAssistantResponse);
        responseStatusLabel.setText("✓ Ответ скопирован в буфер обмена");
        responseStatusLabel.setForeground(new Color(46, 125, 50));
    }

    private void showCopyCodePopup() {
        if (lastAssistantResponse == null || lastAssistantResponse.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Нет ответа LLM для копирования кода.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        List<String> blocks = extractCodeBlocks(lastAssistantResponse);
        if (blocks.isEmpty()) {
            JOptionPane.showMessageDialog(this, "В ответе нет блоков кода.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (blocks.size() == 1) {
            copyText(blocks.get(0));
            responseStatusLabel.setText("✓ Блок кода скопирован в буфер обмена");
            responseStatusLabel.setForeground(new Color(46, 125, 50));
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        for (int i = 0; i < blocks.size(); i++) {
            final String code = blocks.get(i);
            final int blockNumber = i + 1;
            int lines = code.isEmpty() ? 0 : code.split("\n", -1).length;
            JMenuItem item = new JMenuItem("Блок #" + blockNumber + " (" + lines + " строк)");
            item.addActionListener(e -> {
                copyText(code);
                responseStatusLabel.setText("✓ Блок кода #" + blockNumber + " скопирован");
                responseStatusLabel.setForeground(new Color(46, 125, 50));
            });
            menu.add(item);
        }
        menu.show(copyLastCodeBtn, 0, copyLastCodeBtn.getHeight());
    }

    private void copyText(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(text), null);
    }

    private static List<String> extractCodeBlocks(String md) {
        List<String> result = new ArrayList<>();
        if (md == null || md.isEmpty()) return result;
        Pattern p = Pattern.compile("```[^\\n]*\\n(.*?)```", Pattern.DOTALL);
        Matcher m = p.matcher(md);
        while (m.find()) result.add(m.group(1));
        return result;
    }

    private void syncGovorilkaFromServer() {
        if (autoReadCheck != null) {
            try { autoReadCheck.setSelected(server.isGovorilkaAutoRead()); } catch (Throwable ignored) {}
        }
    }

    private void updateSpeechControls() {
        if (stopSpeechBtn == null) return;
        boolean speaking = false;
        try { speaking = server.isSpeaking(); } catch (Throwable ignored) {}
        if (stopSpeechBtn.isEnabled() != speaking) stopSpeechBtn.setEnabled(speaking);
    }

    private void speakLastResponse() {
        String text = lastAssistantResponse;
        if (text == null || text.isBlank()) {
            JOptionPane.showMessageDialog(this, "Нет ответа LLM для озвучивания.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try { server.speakText(text); }
        catch (Throwable t) {
            JOptionPane.showMessageDialog(this, "Ошибка озвучки: " + t.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopSpeech() { server.stopSpeaking(); }

    private ImageIcon getEntryThumbnail(TranscriptEntry entry) {
        String id = entry.getId();
        if (imageThumbCache.containsKey(id)) return imageThumbCache.get(id);
        Image img = loadEntryImage(entry);
        if (img == null) { imageThumbCache.put(id, null); return null; }
        int w = img.getWidth(null), h = img.getHeight(null);
        if (w <= 0 || h <= 0) { imageThumbCache.put(id, null); return null; }
        double scale = Math.min((double) ENTRY_THUMB_MAX_W / w, (double) ENTRY_THUMB_MAX_H / h);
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

    private Image loadEntryImage(TranscriptEntry entry) {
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
            System.err.println("LlmPanel: ошибка загрузки изображения: " + e.getMessage());
        }
        return null;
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
            System.err.println("LlmPanel: ошибка загрузки вложенной картинки: " + e.getMessage());
        }
        return null;
    }

    private final class EntryRow extends JPanel {
        final String clientName;
        final TranscriptEntry entry;
        final JCheckBox checkBox;
        final JLabel sentLabel;
        final JLabel rephrasingLabel;
        final JTextArea textArea;
        final JButton copyBtn;
        final JButton sendVkBtn;
        final JButton speakBtn;
        final JButton rephraseSingleBtn;
        final JButton rephraseGroupBtn;
        final JButton deleteBtn;
        JPanel thumbsPanel;
        private boolean rephrasing = false;

        EntryRow(String clientName, TranscriptEntry entry) {
            this.clientName = clientName;
            this.entry = entry;
            setLayout(new BorderLayout(5, 2));
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                    BorderFactory.createEmptyBorder(4, 4, 4, 4)));
            setBackground(Color.WHITE);

            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            JPanel leftTop = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            leftTop.setOpaque(false);

            checkBox = new JCheckBox();
            checkBox.setOpaque(false);
            checkBox.addActionListener(e -> {
                updateSelectionVisual();
                onRowSelectionChanged(EntryRow.this, checkBox.isSelected());
            });
            leftTop.add(checkBox);

            JLabel nameLabel = new JLabel("[" + clientName + "]");
            nameLabel.setFont(new Font("SansSerif", Font.BOLD, 11));
            nameLabel.setForeground(new Color(0, 100, 200));
            leftTop.add(nameLabel);

            JLabel timeLabel = new JLabel(entry.getTimestamp());
            timeLabel.setFont(new Font("Monospaced", Font.PLAIN, 10));
            timeLabel.setForeground(Color.GRAY);
            leftTop.add(timeLabel);

            if (entry.isImage()) {
                JLabel imgBadge = new JLabel("🖼");
                imgBadge.setForeground(new Color(0, 100, 200));
                leftTop.add(imgBadge);
            } else if (entry.hasAttachedImages()) {
                JLabel richBadge = new JLabel("🖼×" + entry.getAttachedImages().size());
                richBadge.setForeground(new Color(0, 100, 200));
                leftTop.add(richBadge);
            }

            sentLabel = new JLabel("✓ отправлено");
            sentLabel.setFont(new Font("SansSerif", Font.ITALIC, 10));
            sentLabel.setForeground(new Color(46, 125, 50));
            sentLabel.setVisible(false);
            leftTop.add(sentLabel);

            rephrasingLabel = new JLabel("⏳ Перефразируется…");
            rephrasingLabel.setFont(new Font("SansSerif", Font.ITALIC, 10));
            rephrasingLabel.setForeground(new Color(120, 120, 120));
            rephrasingLabel.setVisible(false);
            leftTop.add(rephrasingLabel);

            top.add(leftTop, BorderLayout.WEST);

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
            actions.setOpaque(false);

            copyBtn = new JButton("📋");
            copyBtn.setToolTipText("Копировать текст со ссылками (для rich), либо файл (для одиночной картинки)");
            copyBtn.setFocusPainted(false);
            copyBtn.setContentAreaFilled(false);
            copyBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            copyBtn.addActionListener(e -> copySelectedInOrder(EntryRow.this));
            actions.add(copyBtn);

            sendVkBtn = new JButton("📤");
            sendVkBtn.setFocusPainted(false);
            sendVkBtn.setContentAreaFilled(false);
            sendVkBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            if (entry.isImage()) sendVkBtn.setEnabled(false);
            else sendVkBtn.addActionListener(e -> sendTextToVk(entry.getText()));
            actions.add(sendVkBtn);

            speakBtn = new JButton("🔊");
            speakBtn.setFocusPainted(false);
            speakBtn.setContentAreaFilled(false);
            speakBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            if (entry.isImage()) speakBtn.setEnabled(false);
            else speakBtn.addActionListener(e -> server.speakText(entry.getText()));
            actions.add(speakBtn);

            rephraseSingleBtn = new JButton("🔁");
            rephraseSingleBtn.setFocusPainted(false);
            rephraseSingleBtn.setContentAreaFilled(false);
            rephraseSingleBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            rephraseSingleBtn.addActionListener(e -> rephraseSingle(EntryRow.this));
            actions.add(rephraseSingleBtn);

            rephraseGroupBtn = new JButton("🔀");
            rephraseGroupBtn.setFocusPainted(false);
            rephraseGroupBtn.setContentAreaFilled(false);
            rephraseGroupBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            rephraseGroupBtn.addActionListener(e -> rephraseSelectedGroup());
            actions.add(rephraseGroupBtn);

            deleteBtn = new JButton("✕");
            deleteBtn.setFocusPainted(false);
            deleteBtn.setContentAreaFilled(false);
            deleteBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            deleteBtn.addActionListener(e -> {
                server.removeEntry(clientName, entry);
                removeEntryRowFromUi(EntryRow.this);
            });
            actions.add(deleteBtn);

            top.add(actions, BorderLayout.EAST);
            add(top, BorderLayout.NORTH);

            MouseAdapter toggle = new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (e.getButton() != MouseEvent.BUTTON1) return;
                    if (entry.isSentToLlm() || isRephrasing()) return;
                    setSelected(!isSelected());
                }
            };

            if (entry.isImage()) {
                JPanel imgWrap = new JPanel(new BorderLayout(6, 4));
                imgWrap.setOpaque(false);
                ImageIcon thumb = getEntryThumbnail(entry);
                if (thumb != null) {
                    JLabel picLabel = new JLabel(thumb);
                    picLabel.setBorder(BorderFactory.createLineBorder(new Color(200, 200, 200)));
                    picLabel.setToolTipText("Клик — копировать файл в буфер");
                    picLabel.addMouseListener(new MouseAdapter() {
                        @Override public void mouseClicked(MouseEvent e) {
                            if (e.getButton() == MouseEvent.BUTTON1) {
                                List<File> files = new ArrayList<>();
                                collectImageFiles(entry, files);
                                if (!files.isEmpty()) ClipboardUtils.copy(entry.getText(), files);
                                else ClipboardUtils.copyText(entry.getText());
                            }
                        }
                    });
                    imgWrap.add(picLabel, BorderLayout.WEST);
                }
                JLabel descLabel = new JLabel(entry.getText());
                descLabel.setForeground(new Color(80, 80, 80));
                descLabel.addMouseListener(toggle);
                imgWrap.add(descLabel, BorderLayout.CENTER);
                add(imgWrap, BorderLayout.CENTER);
                textArea = null;
            } else if (entry.hasAttachedImages()) {
                JPanel richWrap = new JPanel(new BorderLayout(5, 5));
                richWrap.setOpaque(false);

                JTextArea ta = new JTextArea(entry.getText());
                ta.setFont(new Font("Monospaced", Font.PLAIN, 12));
                ta.setLineWrap(true);
                ta.setWrapStyleWord(true);
                ta.setEditable(false);
                ta.setOpaque(false);
                ta.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 4));
                ta.setRows(Math.min(16, Math.max(3, entry.getText().split("\n").length + 1)));
                ta.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                ta.addMouseListener(toggle);

                JScrollPane textScroll = new JScrollPane(ta);
                textScroll.setBorder(BorderFactory.createLineBorder(new Color(230, 230, 230)));
                textScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
                richWrap.add(textScroll, BorderLayout.CENTER);

                thumbsPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 6));
                thumbsPanel.setOpaque(false);
                for (TranscriptEntry.AttachedImage img : entry.getAttachedImages()) {
                    if (isTinyAttachedImage(img)) continue;
                    ImageIcon thumb = getAttachedThumbnail(entry, img);
                    if (thumb == null) continue;

                    JPanel cell = new JPanel(new BorderLayout(2, 2));
                    cell.setOpaque(false);

                    JLabel picLabel = new JLabel(thumb);
                    picLabel.setBorder(BorderFactory.createLineBorder(new Color(200, 200, 200)));
                    String fileName = (img.getPath() != null && !img.getPath().isEmpty())
                            ? new File(img.getPath()).getName()
                            : img.getId();
                    picLabel.setToolTipText("Клик — копировать файл: " + fileName);
                    picLabel.addMouseListener(new MouseAdapter() {
                        @Override public void mouseClicked(MouseEvent e) {
                            if (e.getButton() == MouseEvent.BUTTON1) {
                                copyAttachedImageFile(img);
                            }
                        }
                    });
                    cell.add(picLabel, BorderLayout.CENTER);

                    JPanel bottom = new JPanel(new BorderLayout(2, 0));
                    bottom.setOpaque(false);

                    String capStr = img.getId()
                            + (img.getWidth() > 0 ? " · " + img.getWidth() + "×" + img.getHeight() : "");
                    JLabel cap = new JLabel(capStr);
                    cap.setFont(new Font("SansSerif", Font.PLAIN, 10));
                    cap.setForeground(Color.GRAY);
                    cap.setToolTipText(fileName);
                    cap.addMouseListener(toggle);
                    bottom.add(cap, BorderLayout.CENTER);

                    JPanel imgButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
                    imgButtons.setOpaque(false);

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
                    deleteImgBtn.addActionListener(ev -> deleteAttachedImage(img, cell));
                    imgButtons.add(deleteImgBtn);

                    bottom.add(imgButtons, BorderLayout.EAST);

                    cell.add(bottom, BorderLayout.SOUTH);
                    thumbsPanel.add(cell);
                }
                if (thumbsPanel.getComponentCount() > 0) {
                    richWrap.add(thumbsPanel, BorderLayout.SOUTH);
                } else {
                    thumbsPanel.setVisible(false);
                }
                add(richWrap, BorderLayout.CENTER);
                textArea = ta;
            } else {
                textArea = new JTextArea(entry.getText());
                textArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
                textArea.setLineWrap(true);
                textArea.setWrapStyleWord(true);
                textArea.setEditable(false);
                textArea.setOpaque(false);
                textArea.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 4));
                textArea.setRows(Math.min(4, Math.max(1, entry.getText().length() / 60 + 1)));
                textArea.addMouseListener(toggle);
                add(textArea, BorderLayout.CENTER);
            }

            addMouseListener(toggle);
            updateSentState();
            refreshRowState();
        }

        private void deleteAttachedImage(TranscriptEntry.AttachedImage img, JPanel cell) {
            if (img == null) return;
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
            }
            revalidate();
            repaint();

            if (responseStatusLabel != null) {
                responseStatusLabel.setText("🗑 Картинка удалена: " + fileName);
                responseStatusLabel.setForeground(new Color(180, 0, 0));
            }
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
        boolean isSelected() { return checkBox.isSelected(); }
        boolean isRephrasing() { return rephrasing; }

        void setSelected(boolean sel) {
            if (entry.isSentToLlm() || isRephrasing()) sel = false;
            if (checkBox.isSelected() != sel) {
                checkBox.setSelected(sel);
                updateSelectionVisual();
                onRowSelectionChanged(this, sel);
            } else updateSelectionVisual();
        }

        void setRephrasing(boolean value) {
            if (this.rephrasing == value) return;
            this.rephrasing = value;
            refreshRowState();
        }

        void refreshRowState() {
            boolean sent = entry.isSentToLlm();
            boolean isPureImg = entry.isImage();
            boolean hasAnyImages = entry.hasAnyImages();
            if (rephrasing && checkBox.isSelected()) {
                checkBox.setSelected(false);
                onRowSelectionChanged(this, false);
            }
            checkBox.setEnabled(!sent && !rephrasing);
            sentLabel.setVisible(sent && !rephrasing);
            rephrasingLabel.setVisible(rephrasing && !isPureImg);
            rephraseSingleBtn.setEnabled(!rephrasing && !hasAnyImages);
            rephraseGroupBtn.setEnabled(!rephrasing && !hasAnyImages);
            deleteBtn.setEnabled(!rephrasing);
            updateSelectionVisual();
        }

        void updateSelectionVisual() {
            boolean sel = checkBox.isSelected();
            if (rephrasing) {
                setBackground(new Color(225, 225, 225));
                if (textArea != null) textArea.setForeground(new Color(120, 120, 120));
            } else if (entry.isSentToLlm()) {
                setBackground(new Color(240, 240, 240));
                if (textArea != null) textArea.setForeground(new Color(150, 150, 150));
            } else if (sel) {
                setBackground(new Color(232, 244, 255));
                if (textArea != null) textArea.setForeground(new Color(0, 0, 140));
            } else {
                setBackground(Color.WHITE);
                if (textArea != null) textArea.setForeground(Color.BLACK);
            }
            revalidate();
            repaint();
        }

        void updateSentState() { refreshRowState(); }

        void updateText() {
            if (textArea == null) return;
            textArea.setText(entry.getText());
            textArea.setRows(Math.min(6, Math.max(1, entry.getText().length() / 60 + 1)));
            refreshRowState();
        }
    }
}