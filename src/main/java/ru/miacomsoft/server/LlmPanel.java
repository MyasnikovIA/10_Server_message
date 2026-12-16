package ru.miacomsoft.server;

import ru.miacomsoft.server.llm.OllamaClient;
import ru.miacomsoft.server.llm.OllamaSettingsDialog;
import ru.miacomsoft.server.llm.PromptPreset;
import ru.miacomsoft.server.llm.PromptPresetDialog;
import ru.miacomsoft.server.llm.PromptPresetStore;
import ru.miacomsoft.server.model.TranscriptEntry;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Вкладка «🤖 LLM» в ServerGUI.
 *
 *  Левая панель:
 *    • основное поле промпта;
 *    • кнопки-пресеты (создать / редактировать / удалить);
 *    • список финальных сообщений всех клиентов (хронологически);
 *    • клик по тексту / чекбоксу — toggle выбора (выбор хранится ТОЛЬКО
 *      в чекбоксе этой строки, НЕ в entry.isSelected() — та переменная
 *      принадлежит ClientPanel);
 *    • на каждой строке: ✕ (удалить) и 🔁 (перефразировать);
 *    • контекстное меню: «Объединить выбранные и перефразировать»;
 *    • кнопки: «Все неотправленные», «Снять выбор», «Удалить все» (без confirm),
 *      «▶ Отправить в LLM», «■ Стоп».
 *
 *  Правая панель:
 *    • ⚙ Настройки Ollama (модальное окно, keep-alive);
 *    • 📋 Копировать весь ответ / 📋 Копировать код;
 *    • потоковый ответ LLM (markdown → HTML).
 */
public final class LlmPanel extends JPanel {

    private static final String REPHRASE_SYSTEM_PROMPT =
            "исправь ошибки распознавания, не меняй смысл, верни только текст";
    private static final int KEEPALIVE_INTERVAL_MS = 3 * 60 * 1000;

    private final TranscriptServer server;

    // ---- Левая панель ----
    private JTextArea promptArea;
    private JPanel presetsPanel;
    private JPanel entriesPanel;
    private JScrollPane entriesScroll;
    private JButton selectAllUnsentBtn;
    private JButton clearSelectionBtn;
    private JButton deleteAllBtn;
    private JButton sendBtn;
    private JButton stopBtn;

    private final List<EntryRow> entryRows = new ArrayList<>();

    // ---- Правая панель ----
    private JTextPane responsePane;
    private JButton ollamaSettingsBtn;
    private JButton copyAllBtn;
    private JButton copyCodeBtn;
    private JLabel responseStatusLabel;

    // ---- Ollama ----
    private OllamaClient ollamaClient;
    private final StringBuilder rawResponse = new StringBuilder();
    private volatile boolean responseDirty = false;
    private Timer responseFlushTimer;
    private Timer keepAliveTimer;

    // ---- Состояние «отложенного» действия после ответа LLM ----
    private enum ActionMode { NORMAL, REPHRASE, MERGE }
    private volatile ActionMode pendingMode = ActionMode.NORMAL;
    private volatile EntryRow pendingReplaceTarget = null;
    private volatile List<EntryRow> pendingDeleteTargets = null;

    public LlmPanel(TranscriptServer server) {
        this.server = server;
        initUI();
        refreshPresets();

        server.addFinalEntryListener((clientName, entry) ->
                SwingUtilities.invokeLater(() -> addEntryRow(clientName, entry)));

        refreshEntriesFromServer();

        PromptPresetStore.getInstance().addChangeListener(() ->
                SwingUtilities.invokeLater(this::refreshPresets));

        responseFlushTimer = new Timer(80, e -> flushResponseIfDirty());
        responseFlushTimer.setRepeats(true);
        responseFlushTimer.start();

        if (server.isOllamaKeepAlive()) {
            pingModelNow();
            startKeepAliveTimer();
        }
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                buildLeftPanel(), buildRightPanel());
        split.setDividerLocation(660);
        split.setResizeWeight(0.55);

        add(split, BorderLayout.CENTER);
    }

    private JPanel buildLeftPanel() {
        JPanel left = new JPanel(new BorderLayout(5, 5));

        JPanel top = new JPanel(new BorderLayout(5, 5));

        JPanel promptBox = new JPanel(new BorderLayout(3, 3));
        promptBox.setBorder(new TitledBorder("Основной промпт"));
        promptArea = new JTextArea(4, 40);
        promptArea.setLineWrap(true);
        promptArea.setWrapStyleWord(true);
        promptArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
        promptBox.add(new JScrollPane(promptArea), BorderLayout.CENTER);
        top.add(promptBox, BorderLayout.CENTER);

        presetsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 3));
        JScrollPane presetsScroll = new JScrollPane(presetsPanel,
                JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        presetsScroll.setBorder(new TitledBorder(
                "Кнопки-пресеты (левый клик — вставить, правый — меню)"));
        presetsScroll.setPreferredSize(new Dimension(0, 70));
        top.add(presetsScroll, BorderLayout.SOUTH);

        left.add(top, BorderLayout.NORTH);

        entriesPanel = new JPanel();
        entriesPanel.setLayout(new BoxLayout(entriesPanel, BoxLayout.Y_AXIS));
        entriesPanel.setBackground(Color.WHITE);

        entriesScroll = new JScrollPane(entriesPanel);
        entriesScroll.setBorder(new TitledBorder(
                "Распознанные сообщения (хронологически) — клик по сообщению = выбрать"));
        entriesScroll.getVerticalScrollBar().setUnitIncrement(16);
        left.add(entriesScroll, BorderLayout.CENTER);

        installMergeContextMenu(entriesPanel);
        installMergeContextMenu(entriesScroll.getViewport());

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));

        selectAllUnsentBtn = new JButton("☑ Все неотправленные");
        selectAllUnsentBtn.addActionListener(e -> selectAllUnsent());
        btnPanel.add(selectAllUnsentBtn);

        clearSelectionBtn = new JButton("☐ Снять выбор");
        clearSelectionBtn.addActionListener(e -> clearSelection());
        btnPanel.add(clearSelectionBtn);

        deleteAllBtn = new JButton("🗑 Удалить все");
        deleteAllBtn.setBackground(new Color(197, 32, 32));
        deleteAllBtn.setForeground(Color.WHITE);
        deleteAllBtn.addActionListener(e -> deleteAllEntriesNoConfirm());
        btnPanel.add(deleteAllBtn);

        sendBtn = new JButton("▶ Отправить в LLM");
        sendBtn.setBackground(new Color(46, 125, 50));
        sendBtn.setForeground(Color.WHITE);
        sendBtn.addActionListener(e -> sendSelectedToLlm());
        btnPanel.add(sendBtn);

        stopBtn = new JButton("■ Стоп");
        stopBtn.setBackground(new Color(197, 32, 32));
        stopBtn.setForeground(Color.WHITE);
        stopBtn.setEnabled(false);
        stopBtn.addActionListener(e -> stopLlm());
        btnPanel.add(stopBtn);

        left.add(btnPanel, BorderLayout.SOUTH);

        return left;
    }

    private JPanel buildRightPanel() {
        JPanel right = new JPanel(new BorderLayout(5, 5));
        right.setBorder(new TitledBorder("Ответ LLM"));

        JPanel header = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));

        ollamaSettingsBtn = new JButton("⚙ Настройки Ollama");
        ollamaSettingsBtn.addActionListener(e -> openOllamaSettings());
        header.add(ollamaSettingsBtn);

        copyAllBtn = new JButton("📋 Копировать весь ответ");
        copyAllBtn.addActionListener(e -> copyWholeResponse());
        copyAllBtn.setEnabled(false);
        header.add(copyAllBtn);

        copyCodeBtn = new JButton("📋 Копировать код");
        copyCodeBtn.addActionListener(e -> showCopyCodePopup());
        copyCodeBtn.setEnabled(false);
        header.add(copyCodeBtn);

        right.add(header, BorderLayout.NORTH);

        responsePane = new JTextPane();
        responsePane.setEditable(false);
        responsePane.setContentType("text/html");
        responsePane.setEditorKit(new HTMLEditorKit());
        responsePane.setBackground(Color.WHITE);

        JScrollPane scroll = new JScrollPane(responsePane);
        scroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        right.add(scroll, BorderLayout.CENTER);

        responseStatusLabel = new JLabel("Готово к приёму ответа");
        responseStatusLabel.setForeground(Color.GRAY);
        responseStatusLabel.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        right.add(responseStatusLabel, BorderLayout.SOUTH);

        return right;
    }

    // ============================================================
    //  Пресеты
    // ============================================================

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
            btn.setToolTipText(
                    "<html>Левый клик — вставить в промпт<br>Правый клик — редактировать/удалить</html>");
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

    // ============================================================
    //  Список сообщений
    // ============================================================

    private void refreshEntriesFromServer() {
        for (TranscriptServer.ChronologicalEntry ce
                : server.getAllClientsEntriesChronological()) {
            boolean exists = false;
            for (EntryRow r : entryRows) {
                if (r.entry.getId().equals(ce.entry.getId())) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                addEntryRowInternal(ce.clientName, ce.entry, false);
            }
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

    private void addEntryRowInternal(String clientName, TranscriptEntry entry,
                                     boolean scrollToBottom) {
        EntryRow row = new EntryRow(clientName, entry);
        entryRows.add(row);
        entriesPanel.add(row);
        entriesPanel.add(Box.createVerticalStrut(4));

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
        entryRows.remove(row);
        entriesPanel.remove(row);
        entriesPanel.revalidate();
        entriesPanel.repaint();
    }

    private void selectAllUnsent() {
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm()) {
                r.setSelected(true);
            }
        }
    }

    private void clearSelection() {
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm()) {
                r.setSelected(false);
            }
        }
    }

    private void deleteAllEntriesNoConfirm() {
        List<EntryRow> copy = new ArrayList<>(entryRows);
        for (EntryRow r : copy) {
            server.removeEntry(r.clientName, r.entry);
        }
        entryRows.clear();
        entriesPanel.removeAll();
        entriesPanel.revalidate();
        entriesPanel.repaint();
        responseStatusLabel.setText("🗑 Все сообщения удалены");
        responseStatusLabel.setForeground(new Color(180, 0, 0));
    }

    // ============================================================
    //  Контекстное меню: объединить выбранные и перефразировать
    // ============================================================

    private void installMergeContextMenu(Component comp) {
        comp.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e)  { maybeShow(e); }
            @Override public void mouseReleased(MouseEvent e) { maybeShow(e); }
            private void maybeShow(MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                JPopupMenu menu = new JPopupMenu();
                JMenuItem mergeItem = new JMenuItem(
                        "🔁 Объединить выбранные и перефразировать");
                mergeItem.addActionListener(ev -> mergeSelectedAndRephrase());
                menu.add(mergeItem);
                menu.show(comp, e.getX(), e.getY());
            }
        });
    }

    private void mergeSelectedAndRephrase() {
        List<EntryRow> selected = new ArrayList<>();
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm() && r.isSelected()) {
                selected.add(r);
            }
        }
        if (selected.size() < 2) {
            JOptionPane.showMessageDialog(this,
                    "Выберите минимум 2 сообщения (чекбоксом или кликом по тексту), "
                            + "чтобы объединить их и перефразировать.",
                    "Информация", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        selected.sort(Comparator.comparingLong(r -> r.entry.getCreatedAtMillis()));

        StringBuilder merged = new StringBuilder();
        for (int i = 0; i < selected.size(); i++) {
            if (i > 0) merged.append("\n\n");
            merged.append(selected.get(i).entry.getText());
        }

        EntryRow target = selected.get(selected.size() - 1);
        List<EntryRow> toDelete = new ArrayList<>(selected);
        toDelete.remove(target);

        for (EntryRow r : selected) r.setSelected(false);

        pendingMode = ActionMode.MERGE;
        pendingReplaceTarget = target;
        pendingDeleteTargets = toDelete;

        runRephraseRequest(merged.toString());
    }

    // ============================================================
    //  Перефразирование
    // ============================================================

    private void rephraseSingle(EntryRow row) {
        if (row == null) return;
        if (row.entry.isSentToLlm()) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Сообщение уже отправлено в LLM. Перефразировать повторно?",
                    "Подтверждение", JOptionPane.YES_NO_OPTION);
            if (confirm != JOptionPane.YES_OPTION) return;
        }

        pendingMode = ActionMode.REPHRASE;
        pendingReplaceTarget = row;
        pendingDeleteTargets = null;

        runRephraseRequest(row.entry.getText());
    }

    private void runRephraseRequest(String text) {
        if (text == null || text.trim().isEmpty()) {
            JOptionPane.showMessageDialog(this, "Пустой текст для перефразирования.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            resetPendingAction();
            return;
        }

        rawResponse.setLength(0);
        responsePane.setText("");
        copyAllBtn.setEnabled(false);
        copyCodeBtn.setEnabled(false);

        responseStatusLabel.setText("⏳ Перефразирование…");
        responseStatusLabel.setForeground(new Color(200, 120, 0));
        setLlmRunning(true);

        ollamaClient = new OllamaClient();
        ollamaClient.chatStream(
                server.getOllamaUrl(),
                server.getOllamaModel(),
                REPHRASE_SYSTEM_PROMPT,
                text,
                new OllamaClient.Callbacks() {
                    @Override public void onToken(String token) {
                        synchronized (rawResponse) { rawResponse.append(token); }
                        responseDirty = true;
                    }
                    @Override public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            setLlmRunning(false);
                            applyPendingReplacement(fullText);
                            responseStatusLabel.setText(
                                    "✓ Перефразировано (" + fullText.length() + " симв.)");
                            responseStatusLabel.setForeground(new Color(46, 125, 50));
                            updateCopyButtonsEnabled();
                        });
                    }
                    @Override public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            setLlmRunning(false);
                            resetPendingAction();
                            responseStatusLabel.setText(
                                    "✗ Ошибка: " + error.getMessage());
                            responseStatusLabel.setForeground(new Color(180, 0, 0));
                            JOptionPane.showMessageDialog(LlmPanel.this,
                                    "Ошибка запроса к Ollama:\n" + error.getMessage(),
                                    "Ошибка", JOptionPane.ERROR_MESSAGE);
                            updateCopyButtonsEnabled();
                        });
                    }
                });
    }

    private void applyPendingReplacement(String fullText) {
        if (fullText == null) fullText = "";
        String result = fullText.trim();

        if (pendingReplaceTarget != null && !result.isEmpty()) {
            pendingReplaceTarget.entry.setText(result);
            pendingReplaceTarget.updateText();
            server.notifyEntryChanged(pendingReplaceTarget.clientName);
        }

        if (pendingDeleteTargets != null) {
            for (EntryRow r : pendingDeleteTargets) {
                server.removeEntry(r.clientName, r.entry);
                removeEntryRowFromUi(r);
            }
        }

        resetPendingAction();
    }

    private void resetPendingAction() {
        pendingMode = ActionMode.NORMAL;
        pendingReplaceTarget = null;
        pendingDeleteTargets = null;
    }

    // ============================================================
    //  Отправка выбранных в LLM (обычный режим)
    // ============================================================

    private void sendSelectedToLlm() {
        List<EntryRow> selected = new ArrayList<>();
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm() && r.isSelected()) {
                selected.add(r);
            }
        }

        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Не выбрано ни одного неотправленного сообщения.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        selected.sort(Comparator.comparingLong(r -> r.entry.getCreatedAtMillis()));

        StringBuilder userPrompt = new StringBuilder();
        for (EntryRow r : selected) {
            if (userPrompt.length() > 0) userPrompt.append("\n\n");
            userPrompt.append("[").append(r.clientName).append("] ")
                    .append(r.entry.getTimestamp()).append("\n")
                    .append(r.entry.getText());
        }

        StringBuilder sys = new StringBuilder();
        String base = server.getOllamaSystemPrompt();
        if (base != null && !base.trim().isEmpty()) {
            sys.append(base.trim());
        }
        String extra = promptArea.getText().trim();
        if (!extra.isEmpty()) {
            if (sys.length() > 0) sys.append("\n\n");
            sys.append(extra);
        }

        for (EntryRow r : selected) {
            r.entry.setSentToLlm(true);
            r.updateSentState();
        }

        pendingMode = ActionMode.NORMAL;
        pendingReplaceTarget = null;
        pendingDeleteTargets = null;

        rawResponse.setLength(0);
        responsePane.setText("");
        copyAllBtn.setEnabled(false);
        copyCodeBtn.setEnabled(false);

        responseStatusLabel.setText("⏳ Отправка в Ollama…");
        responseStatusLabel.setForeground(new Color(200, 120, 0));
        setLlmRunning(true);

        ollamaClient = new OllamaClient();
        ollamaClient.chatStream(
                server.getOllamaUrl(),
                server.getOllamaModel(),
                sys.toString(),
                userPrompt.toString(),
                new OllamaClient.Callbacks() {
                    @Override public void onToken(String token) {
                        synchronized (rawResponse) { rawResponse.append(token); }
                        responseDirty = true;
                    }
                    @Override public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            setLlmRunning(false);
                            responseStatusLabel.setText(
                                    "✓ Готово (" + fullText.length() + " симв.)");
                            responseStatusLabel.setForeground(new Color(46, 125, 50));
                            updateCopyButtonsEnabled();
                        });
                    }
                    @Override public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            setLlmRunning(false);
                            responseStatusLabel.setText(
                                    "✗ Ошибка: " + error.getMessage());
                            responseStatusLabel.setForeground(new Color(180, 0, 0));
                            JOptionPane.showMessageDialog(LlmPanel.this,
                                    "Ошибка запроса к Ollama:\n" + error.getMessage(),
                                    "Ошибка", JOptionPane.ERROR_MESSAGE);
                            updateCopyButtonsEnabled();
                        });
                    }
                });
    }

    private void stopLlm() {
        if (ollamaClient != null) ollamaClient.cancel();
    }

    private void setLlmRunning(boolean running) {
        sendBtn.setEnabled(!running);
        stopBtn.setEnabled(running);
        selectAllUnsentBtn.setEnabled(!running);
        clearSelectionBtn.setEnabled(!running);
        deleteAllBtn.setEnabled(!running);
    }

    // ============================================================
    //  Настройки Ollama + keep-alive
    // ============================================================

    private void openOllamaSettings() {
        OllamaSettingsDialog dlg = new OllamaSettingsDialog(
                SwingUtilities.getWindowAncestor(this), server);
        dlg.setVisible(true);
        if (!dlg.isConfirmed()) return;

        String url = dlg.getResultUrl();
        String model = dlg.getResultModel();
        boolean keepAlive = dlg.getResultKeepAlive();

        boolean wasKeepAlive = server.isOllamaKeepAlive();
        String oldModel = server.getOllamaModel();
        String oldUrl = server.getOllamaUrl();

        server.setOllamaConfig(url, model, server.getOllamaSystemPrompt(), keepAlive);

        boolean modelChanged = !oldModel.equals(model) || !oldUrl.equals(url);

        if (keepAlive) {
            if (!wasKeepAlive || modelChanged) pingModelNow();
            startKeepAliveTimer();
        } else {
            stopKeepAliveTimer();
        }
    }

    private void pingModelNow() {
        OllamaClient pingClient = new OllamaClient();
        pingClient.ping(server.getOllamaUrl(), server.getOllamaModel(),
                new OllamaClient.Callbacks() {
                    @Override public void onToken(String token) {}
                    @Override public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            responseStatusLabel.setText(
                                    "✓ Модель загружена и удерживается (keep-alive)");
                            responseStatusLabel.setForeground(new Color(46, 125, 50));
                        });
                    }
                    @Override public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            responseStatusLabel.setText(
                                    "✗ keep-alive ping: " + error.getMessage());
                            responseStatusLabel.setForeground(new Color(180, 0, 0));
                        });
                    }
                });
    }

    private void startKeepAliveTimer() {
        if (keepAliveTimer == null) {
            keepAliveTimer = new Timer(KEEPALIVE_INTERVAL_MS, e -> pingModelNow());
        }
        if (!keepAliveTimer.isRunning()) {
            keepAliveTimer.start();
        }
    }

    private void stopKeepAliveTimer() {
        if (keepAliveTimer != null && keepAliveTimer.isRunning()) {
            keepAliveTimer.stop();
        }
    }

    // ============================================================
    //  HTML-ответ (троттлинг)
    // ============================================================

    private void flushResponseIfDirty() {
        if (!responseDirty) return;
        responseDirty = false;

        String raw;
        synchronized (rawResponse) { raw = rawResponse.toString(); }
        renderResponse(raw);

        JScrollBar bar = ((JScrollPane) responsePane.getParent().getParent())
                .getVerticalScrollBar();
        bar.setValue(bar.getMaximum());
    }

    private void renderResponse(String markdown) {
        String html = "<html><head><style>"
                + "body { font-family: sans-serif; margin: 4px; padding: 0; color: #111; }"
                + "pre { background-color: #f4f4f4; border: 1px solid #ccc; padding: 6px;"
                + "      font-family: monospace; white-space: pre-wrap; }"
                + "code { background-color: #f4f4f4; padding: 1px 3px; font-family: monospace; }"
                + "h1,h2,h3 { margin: 8px 0 4px 0; }"
                + "</style></head><body>"
                + renderMarkdownToHtml(markdown)
                + "</body></html>";
        responsePane.setText(html);
        responsePane.setCaretPosition(0);
    }

    private void updateCopyButtonsEnabled() {
        boolean has = rawResponse.length() > 0;
        copyAllBtn.setEnabled(has);
        copyCodeBtn.setEnabled(has && !extractCodeBlocks(rawResponse.toString()).isEmpty());
    }

    // ============================================================
    //  Копирование
    // ============================================================

    private void copyWholeResponse() {
        String raw = rawResponse.toString();
        if (raw.isEmpty()) return;
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(raw), null);
        responseStatusLabel.setText("✓ Ответ скопирован в буфер обмена");
        responseStatusLabel.setForeground(new Color(46, 125, 50));
    }

    private void showCopyCodePopup() {
        String raw = rawResponse.toString();
        List<String> blocks = extractCodeBlocks(raw);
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
            JMenuItem item = new JMenuItem("Блок #" + blockNumber
                    + " (" + lines + " строк)");
            item.addActionListener(e -> {
                copyText(code);
                responseStatusLabel.setText(
                        "✓ Блок кода #" + blockNumber + " скопирован");
                responseStatusLabel.setForeground(new Color(46, 125, 50));
            });
            menu.add(item);
        }
        menu.show(copyCodeBtn, 0, copyCodeBtn.getHeight());
    }

    private void copyText(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(text), null);
    }

    // ============================================================
    //  Markdown → HTML
    // ============================================================

    private static String renderMarkdownToHtml(String md) {
        if (md == null || md.isEmpty()) return "";

        StringBuilder out = new StringBuilder();
        String[] lines = md.split("\n", -1);
        boolean inCode = false;
        StringBuilder codeBuf = new StringBuilder();

        for (String line : lines) {
            if (line.trim().startsWith("```")) {
                if (inCode) {
                    out.append("<pre>").append(escapeHtml(codeBuf.toString()))
                            .append("</pre>");
                    codeBuf.setLength(0);
                    inCode = false;
                } else {
                    inCode = true;
                }
                continue;
            }
            if (inCode) {
                codeBuf.append(line).append("\n");
                continue;
            }

            if (line.startsWith("### ")) {
                out.append("<h3>").append(formatInline(line.substring(4))).append("</h3>");
            } else if (line.startsWith("## ")) {
                out.append("<h2>").append(formatInline(line.substring(3))).append("</h2>");
            } else if (line.startsWith("# ")) {
                out.append("<h1>").append(formatInline(line.substring(2))).append("</h1>");
            } else if (line.trim().isEmpty()) {
                out.append("<br>");
            } else {
                out.append("<p style='margin:4px 0;'>")
                        .append(formatInline(line))
                        .append("</p>");
            }
        }

        if (inCode) {
            out.append("<pre>").append(escapeHtml(codeBuf.toString())).append("</pre>");
        }

        return out.toString();
    }

    private static String formatInline(String line) {
        if (line == null) return "";
        String s = escapeHtml(line);
        s = s.replaceAll("`([^`]+)`", "<code>$1</code>");
        s = s.replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
        s = s.replaceAll("\\*(.+?)\\*", "<i>$1</i>");
        return s;
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static List<String> extractCodeBlocks(String md) {
        List<String> result = new ArrayList<>();
        if (md == null || md.isEmpty()) return result;
        Pattern p = Pattern.compile("```[^\\n]*\\n(.*?)```", Pattern.DOTALL);
        Matcher m = p.matcher(md);
        while (m.find()) result.add(m.group(1));
        return result;
    }

    // ============================================================
    //  Строка списка сообщений
    // ============================================================

    private final class EntryRow extends JPanel {
        final String clientName;
        final TranscriptEntry entry;
        final JCheckBox checkBox;
        final JLabel sentLabel;
        final JTextArea textArea;

        EntryRow(String clientName, TranscriptEntry entry) {
            this.clientName = clientName;
            this.entry = entry;

            setLayout(new BorderLayout(5, 2));
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                    BorderFactory.createEmptyBorder(3, 4, 3, 4)));
            setBackground(Color.WHITE);

            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);

            JPanel leftTop = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            leftTop.setOpaque(false);

            checkBox = new JCheckBox();
            checkBox.setOpaque(false);
            checkBox.addActionListener(e -> updateSelectionVisual());
            leftTop.add(checkBox);

            JLabel nameLabel = new JLabel("[" + clientName + "]");
            nameLabel.setFont(new Font("SansSerif", Font.BOLD, 11));
            nameLabel.setForeground(new Color(0, 100, 200));
            leftTop.add(nameLabel);

            JLabel timeLabel = new JLabel(entry.getTimestamp());
            timeLabel.setFont(new Font("Monospaced", Font.PLAIN, 10));
            timeLabel.setForeground(Color.GRAY);
            leftTop.add(timeLabel);

            sentLabel = new JLabel("✓ отправлено");
            sentLabel.setFont(new Font("SansSerif", Font.ITALIC, 10));
            sentLabel.setForeground(new Color(46, 125, 50));
            sentLabel.setVisible(false);
            leftTop.add(sentLabel);

            top.add(leftTop, BorderLayout.WEST);

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
            actions.setOpaque(false);

            JButton rephraseBtn = new JButton("🔁");
            rephraseBtn.setToolTipText(
                    "Перефразировать: «исправь ошибки распознавания, не меняй смысл, "
                            + "верни только текст»");
            rephraseBtn.setFocusPainted(false);
            rephraseBtn.setContentAreaFilled(false);
            rephraseBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            rephraseBtn.setForeground(new Color(0, 100, 200));
            rephraseBtn.addActionListener(e -> rephraseSingle(EntryRow.this));
            actions.add(rephraseBtn);

            JButton deleteBtn = new JButton("✕");
            deleteBtn.setToolTipText("Удалить сообщение");
            deleteBtn.setFocusPainted(false);
            deleteBtn.setContentAreaFilled(false);
            deleteBtn.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
            deleteBtn.setForeground(new Color(180, 0, 0));
            deleteBtn.addActionListener(e -> {
                server.removeEntry(clientName, entry);
                removeEntryRowFromUi(EntryRow.this);
            });
            actions.add(deleteBtn);

            top.add(actions, BorderLayout.EAST);
            add(top, BorderLayout.NORTH);

            textArea = new JTextArea(entry.getText());
            textArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
            textArea.setLineWrap(true);
            textArea.setWrapStyleWord(true);
            textArea.setEditable(false);
            textArea.setOpaque(false);
            textArea.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 4));
            textArea.setRows(Math.min(4, Math.max(1, entry.getText().length() / 60 + 1)));
            textArea.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            textArea.setToolTipText("Клик — выбрать/снять выбор");

            MouseAdapter toggle = new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getButton() != MouseEvent.BUTTON1) return;
                    if (entry.isSentToLlm()) return;
                    setSelected(!isSelected());
                }
            };
            textArea.addMouseListener(toggle);
            addMouseListener(toggle);

            add(textArea, BorderLayout.CENTER);

            updateSentState();
            updateSelectionVisual();
        }

        boolean isSelected() {
            return checkBox.isSelected();
        }

        void setSelected(boolean sel) {
            if (entry.isSentToLlm()) return;
            checkBox.setSelected(sel);
            updateSelectionVisual();
        }

        void updateSelectionVisual() {
            boolean sel = checkBox.isSelected();
            if (entry.isSentToLlm()) {
                setBackground(new Color(240, 240, 240));
                textArea.setForeground(new Color(150, 150, 150));
            } else if (sel) {
                setBackground(new Color(232, 244, 255));
                textArea.setForeground(new Color(0, 0, 140));
            } else {
                setBackground(Color.WHITE);
                textArea.setForeground(Color.BLACK);
            }
            revalidate();
            repaint();
        }

        void updateSentState() {
            if (entry.isSentToLlm()) {
                checkBox.setSelected(false);
                checkBox.setEnabled(false);
                sentLabel.setVisible(true);
            } else {
                checkBox.setEnabled(true);
                sentLabel.setVisible(false);
            }
            updateSelectionVisual();
        }

        void updateText() {
            textArea.setText(entry.getText());
            textArea.setRows(Math.min(6, Math.max(1, entry.getText().length() / 60 + 1)));
            updateSelectionVisual();
        }
    }
}