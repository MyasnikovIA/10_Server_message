package ru.miacomsoft.server;

import ru.miacomsoft.server.llm.OllamaClient;
import ru.miacomsoft.server.llm.PromptPreset;
import ru.miacomsoft.server.llm.PromptPresetDialog;
import ru.miacomsoft.server.llm.PromptPresetStore;
import ru.miacomsoft.server.model.TranscriptEntry;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Вкладка «LLM» в ServerGUI.
 * <p>
 * Левая панель:
 * • основное поле промпта;
 * • программируемые кнопки-пресеты (добавить/редактировать/удалить);
 * • список финальных сообщений всех клиентов (хронологически) с чекбоксами;
 * • кнопки: выбрать все неотправленные, снять выбор, отправить, стоп.
 * <p>
 * Правая панель:
 * • потоковый ответ LLM (markdown → HTML);
 * • копирование всего ответа и копирование блоков кода.
 */
public final class LlmPanel extends JPanel {

    private final TranscriptServer server;

    // ---- Левая панель ----
    private JTextArea promptArea;
    private JPanel presetsPanel;
    private JPanel entriesPanel;
    private JScrollPane entriesScroll;
    private JButton selectAllUnsentBtn;
    private JButton clearSelectionBtn;
    private JButton sendBtn;
    private JButton stopBtn;

    private final List<EntryRow> entryRows = new ArrayList<>();

    // ---- Правая панель ----
    private JTextPane responsePane;
    private JButton copyAllBtn;
    private JButton copyCodeBtn;
    private JLabel responseStatusLabel;

    // ---- Ollama ----
    private OllamaClient ollamaClient;
    private final StringBuilder rawResponse = new StringBuilder();
    private volatile boolean responseDirty = false;
    private Timer responseFlushTimer;

    public LlmPanel(TranscriptServer server) {
        this.server = server;
        initUI();
        refreshPresets();

        // Сначала подписка, потом чтение из session — иначе можно потерять
        // запись, пришедшую в момент инициализации.
        server.addFinalEntryListener((clientName, entry) ->
                SwingUtilities.invokeLater(() -> addEntryRow(clientName, entry)));

        refreshEntriesFromServer();

        PromptPresetStore.getInstance().addChangeListener(() ->
                SwingUtilities.invokeLater(this::refreshPresets));

        responseFlushTimer = new Timer(80, e -> flushResponseIfDirty());
        responseFlushTimer.setRepeats(true);
        responseFlushTimer.start();
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                buildLeftPanel(), buildRightPanel());
        split.setDividerLocation(620);
        split.setResizeWeight(0.55);

        add(split, BorderLayout.CENTER);
    }

    private JPanel buildLeftPanel() {
        JPanel left = new JPanel(new BorderLayout(5, 5));

        // ---- Верх: промпт + пресеты ----
        JPanel top = new JPanel(new BorderLayout(5, 5));

        JPanel promptBox = new JPanel(new BorderLayout(3, 3));
        promptBox.setBorder(new TitledBorder("Основной промпт"));
        promptArea = new JTextArea(4, 40);
        promptArea.setLineWrap(true);
        promptArea.setWrapStyleWord(true);
        promptArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
        promptArea.setToolTipText(
                "Пользовательский контекст. Вставляется вместе с системной инструкцией ASR-коррекции.");
        promptBox.add(new JScrollPane(promptArea), BorderLayout.CENTER);
        top.add(promptBox, BorderLayout.CENTER);

        presetsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 3));
        JScrollPane presetsScroll = new JScrollPane(presetsPanel,
                JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        presetsScroll.setBorder(new TitledBorder("Кнопки-пресеты (левый клик — вставить, правый — меню)"));
        presetsScroll.setPreferredSize(new Dimension(0, 70));
        top.add(presetsScroll, BorderLayout.SOUTH);

        left.add(top, BorderLayout.NORTH);

        // ---- Центр: список записей ----
        entriesPanel = new JPanel();
        entriesPanel.setLayout(new BoxLayout(entriesPanel, BoxLayout.Y_AXIS));
        entriesPanel.setBackground(Color.WHITE);

        entriesScroll = new JScrollPane(entriesPanel);
        entriesScroll.setBorder(new TitledBorder("Распознанные сообщения (хронологически)"));
        entriesScroll.getVerticalScrollBar().setUnitIncrement(16);
        left.add(entriesScroll, BorderLayout.CENTER);

        // ---- Низ: кнопки ----
        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));

        selectAllUnsentBtn = new JButton("☑ Все неотправленные");
        selectAllUnsentBtn.addActionListener(e -> selectAllUnsent());
        btnPanel.add(selectAllUnsentBtn);

        clearSelectionBtn = new JButton("☐ Снять выбор");
        clearSelectionBtn.addActionListener(e -> clearSelection());
        btnPanel.add(clearSelectionBtn);

        sendBtn = new JButton("▶ Отправить в LLM");
        sendBtn.setBackground(new Color(46, 125, 50));
        sendBtn.setForeground(Color.WHITE);
        sendBtn.addActionListener(e -> sendToLlm());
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
            if (created != null) {
                PromptPresetStore.getInstance().add(created);
            }
        });
        presetsPanel.add(addNewBtn);

        for (PromptPreset preset : PromptPresetStore.getInstance().getAll()) {
            JButton btn = new JButton(preset.getTitle());
            btn.setToolTipText("<html>Левый клик — вставить в промпт<br>Правый клик — редактировать/удалить</html>");
            btn.addActionListener(e -> insertPresetIntoPrompt(preset));
            btn.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    maybeShowPopup(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    maybeShowPopup(e);
                }

                private void maybeShowPopup(MouseEvent e) {
                    if (e.isPopupTrigger()) {
                        JPopupMenu menu = new JPopupMenu();
                        JMenuItem edit = new JMenuItem("✏️ Редактировать");
                        edit.addActionListener(ev -> {
                            PromptPresetDialog dlg = new PromptPresetDialog(
                                    SwingUtilities.getWindowAncestor(LlmPanel.this), preset);
                            dlg.setVisible(true);
                            PromptPreset edited = dlg.getResult();
                            if (edited != null) {
                                PromptPresetStore.getInstance().update(edited);
                            }
                        });
                        menu.add(edit);
                        JMenuItem del = new JMenuItem("🗑 Удалить");
                        del.addActionListener(ev -> PromptPresetStore.getInstance().delete(preset));
                        menu.add(del);
                        menu.show(btn, e.getX(), e.getY());
                    }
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
        for (TranscriptServer.ChronologicalEntry ce : server.getAllClientsEntriesChronological()) {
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

    private void addEntryRowInternal(String clientName, TranscriptEntry entry, boolean scrollToBottom) {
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

    private void selectAllUnsent() {
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm()) {
                r.checkBox.setSelected(true);
            }
        }
    }

    private void clearSelection() {
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm()) {
                r.checkBox.setSelected(false);
            }
        }
    }

    // ============================================================
    //  Отправка в LLM
    // ============================================================

    private void sendToLlm() {
        List<EntryRow> selected = new ArrayList<>();
        for (EntryRow r : entryRows) {
            if (!r.entry.isSentToLlm() && r.checkBox.isSelected()) {
                selected.add(r);
            }
        }

        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Не выбрано ни одного неотправленного сообщения.",
                    "Внимание", JOptionPane.WARNING_MESSAGE);
            return;
        }

        // Собираем userPrompt в хронологическом порядке
        selected.sort((a, b) -> Long.compare(a.entry.getCreatedAtMillis(), b.entry.getCreatedAtMillis()));

        StringBuilder userPrompt = new StringBuilder();
        for (EntryRow r : selected) {
            if (userPrompt.length() > 0) userPrompt.append("\n\n");
            userPrompt.append("[").append(r.clientName).append("] ")
                    .append(r.entry.getTimestamp()).append("\n")
                    .append(r.entry.getText());
        }

        // Системный промпт = инструкция ASR (из сервера) + поле «Основной промпт»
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

        // Помечаем выбранные как отправленные (до отправки — чтобы не выбрать повторно)
        for (EntryRow r : selected) {
            r.entry.setSentToLlm(true);
            r.updateSentState();
        }

        // Очищаем область ответа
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
                    @Override
                    public void onToken(String token) {
                        synchronized (rawResponse) {
                            rawResponse.append(token);
                        }
                        responseDirty = true;
                    }

                    @Override
                    public void onDone(String fullText) {
                        SwingUtilities.invokeLater(() -> {
                            setLlmRunning(false);
                            responseStatusLabel.setText("✓ Готово (" + fullText.length() + " симв.)");
                            responseStatusLabel.setForeground(new Color(46, 125, 50));
                            updateCopyButtonsEnabled();
                        });
                    }

                    @Override
                    public void onError(Throwable error) {
                        SwingUtilities.invokeLater(() -> {
                            setLlmRunning(false);
                            responseStatusLabel.setText("✗ Ошибка: " + error.getMessage());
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
        if (ollamaClient != null) {
            ollamaClient.cancel();
        }
    }

    private void setLlmRunning(boolean running) {
        sendBtn.setEnabled(!running);
        stopBtn.setEnabled(running);
        selectAllUnsentBtn.setEnabled(!running);
        clearSelectionBtn.setEnabled(!running);
    }

    // ============================================================
    //  Обновление HTML-ответа (с троттлингом)
    // ============================================================

    private void flushResponseIfDirty() {
        if (!responseDirty) return;
        responseDirty = false;

        String raw;
        synchronized (rawResponse) {
            raw = rawResponse.toString();
        }
        renderResponse(raw);

        JScrollBar bar = ((JScrollPane) responsePane.getParent().getParent()).getVerticalScrollBar();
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
            final int blockNumber = i + 1;   // <-- effectively final копия

            int lines = code.isEmpty() ? 0 : code.split("\n", -1).length;
            JMenuItem item = new JMenuItem("Блок #" + blockNumber
                    + " (" + lines + " строк)");

            item.addActionListener(e -> {
                copyText(code);
                responseStatusLabel.setText("✓ Блок кода #" + blockNumber + " скопирован");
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
    //  Упрощённый Markdown → HTML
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
                    out.append("<pre>").append(escapeHtml(codeBuf.toString())).append("</pre>");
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

        // ```...``` (с опциональным языком после ```)
        Pattern p = Pattern.compile("```[^\\n]*\\n(.*?)```", Pattern.DOTALL);
        Matcher m = p.matcher(md);
        while (m.find()) {
            result.add(m.group(1));
        }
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

        EntryRow(String clientName, TranscriptEntry entry) {
            this.clientName = clientName;
            this.entry = entry;

            setLayout(new BorderLayout(5, 2));
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                    BorderFactory.createEmptyBorder(3, 4, 3, 4)));
            setBackground(Color.WHITE);

            JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
            top.setOpaque(false);

            checkBox = new JCheckBox();
            checkBox.setOpaque(false);
            top.add(checkBox);

            JLabel nameLabel = new JLabel("[" + clientName + "]");
            nameLabel.setFont(new Font("SansSerif", Font.BOLD, 11));
            nameLabel.setForeground(new Color(0, 100, 200));
            top.add(nameLabel);

            JLabel timeLabel = new JLabel(entry.getTimestamp());
            timeLabel.setFont(new Font("Monospaced", Font.PLAIN, 10));
            timeLabel.setForeground(Color.GRAY);
            top.add(timeLabel);

            sentLabel = new JLabel("✓ отправлено");
            sentLabel.setFont(new Font("SansSerif", Font.ITALIC, 10));
            sentLabel.setForeground(new Color(46, 125, 50));
            sentLabel.setVisible(false);
            top.add(sentLabel);

            add(top, BorderLayout.NORTH);

            JTextArea textArea = new JTextArea(entry.getText());
            textArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
            textArea.setLineWrap(true);
            textArea.setWrapStyleWord(true);
            textArea.setEditable(false);
            textArea.setOpaque(false);
            textArea.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 4));
            textArea.setRows(Math.min(4, Math.max(1, entry.getText().length() / 60 + 1)));

            add(textArea, BorderLayout.CENTER);

            updateSentState();
        }

        void updateSentState() {
            if (entry.isSentToLlm()) {
                checkBox.setSelected(false);
                checkBox.setEnabled(false);
                sentLabel.setVisible(true);
                setBackground(new Color(240, 240, 240));
                setOpaque(true);
                // делаем текст бледным
                for (Component c : getComponents()) {
                    if (c instanceof JTextArea) {
                        ((JTextArea) c).setForeground(new Color(150, 150, 150));
                    }
                }
            } else {
                checkBox.setEnabled(true);
                sentLabel.setVisible(false);
                setBackground(Color.WHITE);
                for (Component c : getComponents()) {
                    if (c instanceof JTextArea) {
                        ((JTextArea) c).setForeground(Color.BLACK);
                    }
                }
            }
            revalidate();
            repaint();
        }
    }
}