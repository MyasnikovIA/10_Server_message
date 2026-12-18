package ru.miacomsoft.server.vk;

import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.DocumentFilter;
import javax.swing.text.Highlighter;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * Немодальное окно-«пульт» виртуальной клавиатуры.
 *
 * • Использует JTextArea (надёжные переносы строк и lineWrap).
 * • Уже отработанная часть текста выделяется СЕРЫМ ФОНОМ (Highlighter).
 * • На паузе можно редактировать только НЕОТПРАВЛЕННЫЙ хвост —
 *   отправленный префикс защищён DocumentFilter'ом.
 * • При «Продолжить» и при добавлении нового фрагмента правки
 *   синхронизируются в VirtualKeyboardService.replaceUnsent(...).
 * • Если транспорт не удалось открыть (COM занят другим экземпляром,
 *   нет WiFi и т.п.) — ошибка показывается прямо в строке статуса окна.
 */
public final class VirtualKeyboardWindow extends JDialog {

    private final TranscriptServer server;
    private final VirtualKeyboardService vk;

    // ---- Поле ввода / вывода ----
    private final JTextArea messageTextArea = new JTextArea();

    // ---- Подсветка отправленной части ----
    private final Highlighter.HighlightPainter sentPainter =
            new DefaultHighlighter.DefaultHighlightPainter(new Color(215, 215, 215));

    // ---- Кнопки управления ----
    private final JButton startButton = new JButton("Старт");
    private final JButton pauseButton = new JButton("Пауза");
    private final JButton stopButton  = new JButton("Стоп");
    private final JButton clearButton = new JButton("Очистить");

    // ---- Параметры печати ----
    private final JSpinner  speedSpinner        = new JSpinner(new SpinnerNumberModel(70, 1, 1000, 1));
    private final JCheckBox homeAfterEnterCheck = new JCheckBox("Home после Enter", false);
    private final JCheckBox ideModeCheck        = new JCheckBox("IDE-режим (пропуск автозакрытия)", false);
    private final JCheckBox humanTypingCheck    = new JCheckBox("Живой набор (задержки человека)", false);

    // ---- Строка статуса ----
    private final JLabel       charCountLabel = new JLabel("Символов: 0");
    private final JLabel       etaLabel       = new JLabel("Осталось: —");
    private final JProgressBar progressBar    = new JProgressBar(0, 1000);

    private final Timer uiTimer;

    private boolean updatingFromCode = false;
    private boolean applyingStyle    = false;
    private int     lastHighlightedSent = -1;

    public VirtualKeyboardWindow(Window owner, TranscriptServer server) {
        super(owner, "Виртуальная клавиатура", ModalityType.MODELESS);
        this.server = server;
        this.vk = server.getVkService();

        setSize(820, 640);
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);

        initUI();
        installDocumentFilter();
        installDocumentListener();
        syncFromServer();
        updateButtonStates();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                setVisible(false);
            }
        });

        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                syncFromServer();
                lastHighlightedSent = -1;
                updateProgressUi();
            }
        });

        uiTimer = new Timer(200, e -> updateProgressUi());
        uiTimer.start();
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(new EmptyBorder(10, 10, 10, 10));

        // ---- Верх: параметры печати ----
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        JPanel speedRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        speedRow.add(new JLabel("Скорость (мс задержки между байтами):"));
        speedRow.add(speedSpinner);
        top.add(speedRow);

        JPanel optionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 4));
        optionsRow.add(homeAfterEnterCheck);
        optionsRow.add(ideModeCheck);
        optionsRow.add(humanTypingCheck);
        top.add(optionsRow);

        root.add(top, BorderLayout.NORTH);

        // ---- Центр: поле ввода ----
        messageTextArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        messageTextArea.setLineWrap(true);
        messageTextArea.setWrapStyleWord(true);
        messageTextArea.setBorder(new EmptyBorder(6, 8, 6, 8));

        JScrollPane scroll = new JScrollPane(messageTextArea);
        scroll.setBorder(new TitledBorder(
                "Текст для отправки (серым — уже отправлено; на паузе можно править только неотправленное)"));
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        root.add(scroll, BorderLayout.CENTER);

        // ---- Низ: кнопки + статус ----
        JPanel bottom = new JPanel(new BorderLayout(5, 5));

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 5));
        btnRow.add(startButton);
        btnRow.add(pauseButton);
        btnRow.add(stopButton);
        btnRow.add(clearButton);
        bottom.add(btnRow, BorderLayout.NORTH);

        JPanel statusPanel = new JPanel(new BorderLayout(5, 4));

        JPanel labelsRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 15, 0));
        labelsRow.add(charCountLabel);
        labelsRow.add(etaLabel);
        statusPanel.add(labelsRow, BorderLayout.NORTH);

        progressBar.setStringPainted(true);
        progressBar.setString("0%");
        progressBar.setPreferredSize(new Dimension(500, 18));
        statusPanel.add(progressBar, BorderLayout.SOUTH);

        bottom.add(statusPanel, BorderLayout.SOUTH);

        root.add(bottom, BorderLayout.SOUTH);

        setContentPane(root);

        // ---- Слушатели ----
        startButton.addActionListener(e -> onStart());
        pauseButton.addActionListener(e -> onPauseResume());
        stopButton.addActionListener(e -> onStop());
        clearButton.addActionListener(e -> onClear());

        speedSpinner.addChangeListener(e -> onParamsChanged());
        homeAfterEnterCheck.addActionListener(e -> onParamsChanged());
        ideModeCheck.addActionListener(e -> onParamsChanged());
        humanTypingCheck.addActionListener(e -> onParamsChanged());
    }

    // ============================================================
    //  DocumentFilter: защита отправленного префикса
    // ============================================================

    private void installDocumentFilter() {
        AbstractDocument doc = (AbstractDocument) messageTextArea.getDocument();
        doc.setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset,
                                     String string, AttributeSet attr)
                    throws BadLocationException {
                if (offset < getLockedPosition()) return;
                super.insertString(fb, offset,
                        VirtualKeyboardService.prepareText(string), attr);
            }

            @Override
            public void remove(FilterBypass fb, int offset, int length)
                    throws BadLocationException {
                if (offset < getLockedPosition()) return;
                super.remove(fb, offset, length);
            }

            @Override
            public void replace(FilterBypass fb, int offset, int length,
                                String text, AttributeSet attrs)
                    throws BadLocationException {
                if (offset < getLockedPosition()) return;
                super.replace(fb, offset, length,
                        VirtualKeyboardService.prepareText(text), attrs);
            }
        });
    }

    private int getLockedPosition() {
        if (vk.isRunning() && vk.isPaused()) {
            int pos = vk.getSentChars();
            int docLen = messageTextArea.getDocument().getLength();
            return Math.max(0, Math.min(pos, docLen));
        }
        return 0;
    }

    // ============================================================
    //  DocumentListener: перерисовка подсветки
    // ============================================================

    private void installDocumentListener() {
        messageTextArea.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e)  { onDocChanged(); }
            @Override public void removeUpdate(DocumentEvent e)  { onDocChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { /* ignore */ }
        });
    }

    private void onDocChanged() {
        if (applyingStyle) return;
        int sent = vk.isRunning() ? vk.getSentChars() : 0;
        applySentHighlight(sent);
        lastHighlightedSent = sent;
        updateButtonStates();
    }

    // ============================================================
    //  Подсветка: [0, sentChars) — серый фон
    // ============================================================

    private void applySentHighlight(int sentChars) {
        Highlighter h = messageTextArea.getHighlighter();
        int docLen = messageTextArea.getDocument().getLength();
        int s = Math.max(0, Math.min(sentChars, docLen));

        applyingStyle = true;
        try {
            h.removeAllHighlights();
            if (s > 0) {
                h.addHighlight(0, s, sentPainter);
            }
        } catch (BadLocationException ignored) {
        } finally {
            applyingStyle = false;
        }
    }

    // ============================================================
    //  Синхронизация
    // ============================================================

    private void syncFromServer() {
        updatingFromCode = true;
        try {
            speedSpinner.setValue(server.getVkSpeed());
            homeAfterEnterCheck.setSelected(server.isVkHomeAfterEnter());
            ideModeCheck.setSelected(server.isVkIdeMode());
            humanTypingCheck.setSelected(server.isVkHumanTyping());
        } finally {
            updatingFromCode = false;
        }
    }

    private void syncEditsToService() {
        if (!vk.isRunning() || !vk.isPaused()) return;

        String currentText = messageTextArea.getText();
        int sent = vk.getSentChars();
        if (sent < 0) sent = 0;
        if (sent > currentText.length()) sent = currentText.length();

        String newUnsent = currentText.substring(sent);
        vk.replaceUnsent(newUnsent);
    }

    // ============================================================
    //  Публичное API
    // ============================================================

    public void appendText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> appendText(text));
            return;
        }

        String prepared = VirtualKeyboardService.prepareText(text);
        if (prepared.isEmpty()) return;

        boolean wasRunning = vk.isRunning();
        boolean wasPaused  = wasRunning && vk.isPaused();

        if (wasPaused) {
            syncEditsToService();
        }

        if (!wasRunning) {
            messageTextArea.setText(prepared);
        } else {
            String cur = messageTextArea.getText();
            String toAdd = (cur.isEmpty() || cur.endsWith("\n"))
                    ? prepared : ("\n" + prepared);
            messageTextArea.append(toAdd);
        }

        messageTextArea.setCaretPosition(messageTextArea.getDocument().getLength());

        vk.submit(prepared);

        int sent = vk.isRunning() ? vk.getSentChars() : 0;
        applySentHighlight(sent);
        lastHighlightedSent = sent;
        updateButtonStates();
    }

    // ============================================================
    //  Обработчики
    // ============================================================

    private void onStart() {
        if (vk.isRunning()) return;

        String text = messageTextArea.getText();
        if (text == null || text.trim().isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Введите текст для отправки.",
                    "Виртуальная клавиатура", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        vk.submit(text);

        int sent = vk.getSentChars();
        applySentHighlight(sent);
        lastHighlightedSent = sent;
        updateButtonStates();
    }

    private void onPauseResume() {
        if (vk.isPaused()) {
            syncEditsToService();
            vk.resume();
        } else if (vk.isRunning()) {
            vk.pause();
        }
        updateButtonStates();
    }

    private void onStop() {
        vk.stop();
        applySentHighlight(0);
        lastHighlightedSent = 0;
        updateButtonStates();
    }

    private void onClear() {
        if (vk.isRunning()) return;
        messageTextArea.setText("");
        applySentHighlight(0);
        lastHighlightedSent = 0;
        updateButtonStates();
    }

    private void onParamsChanged() {
        if (updatingFromCode) return;
        if (vk.isRunning() && !vk.isPaused()) return;

        int speed = (Integer) speedSpinner.getValue();
        boolean home  = homeAfterEnterCheck.isSelected();
        boolean ide   = ideModeCheck.isSelected();
        boolean human = humanTypingCheck.isSelected();

        server.setVkConfig(
                server.getVkTransportType(),
                server.getVkComPort(),
                server.getVkWifiIp(),
                server.getVkWifiPort(),
                speed, home, ide, human);
    }

    // ============================================================
    //  Состояние
    // ============================================================

    private void updateButtonStates() {
        boolean running = vk.isRunning();
        boolean paused  = vk.isPaused();
        boolean hasText = !messageTextArea.getText().trim().isEmpty();

        startButton.setEnabled(!running && hasText);
        pauseButton.setEnabled(running);
        stopButton.setEnabled(running);
        clearButton.setEnabled(!running && hasText);

        pauseButton.setText(paused ? "▶ Продолжить" : "⏸ Пауза");

        messageTextArea.setEditable(!running || paused);

        boolean paramsEditable = !running || paused;
        speedSpinner.setEnabled(paramsEditable);
        homeAfterEnterCheck.setEnabled(paramsEditable);
        ideModeCheck.setEnabled(paramsEditable);
        humanTypingCheck.setEnabled(paramsEditable);
    }

    // ============================================================
    //  Таймер
    // ============================================================

    private void updateProgressUi() {
        if (!isVisible()) return;

        boolean running = vk.isRunning();
        boolean paused  = vk.isPaused();
        int sent = running ? vk.getSentChars() : 0;

        if (sent != lastHighlightedSent) {
            applySentHighlight(sent);
            lastHighlightedSent = sent;
        }

        String lastError = vk.getLastError();

        if (running) {
            int total = vk.getTotalChars();
            int sentChars = vk.getSentChars();
            int permille = total > 0
                    ? (int) Math.min(1000, Math.max(0, (sentChars * 1000L) / total))
                    : 0;

            progressBar.setValue(permille);
            progressBar.setString((permille / 10) + "%  (" + sentChars + "/" + total + " симв.)");

            long remainingMs = vk.getRemainingMs();
            String prefix = paused ? "⏸ Пауза | осталось: " : "Осталось: ";
            etaLabel.setText(prefix + formatDuration(remainingMs)
                    + " | Символов: " + total);
            etaLabel.setForeground(new Color(0, 0, 0));

            charCountLabel.setText("Символов: " + total);
        } else {
            progressBar.setValue(0);
            progressBar.setString("");

            int len = messageTextArea.getText().length();
            charCountLabel.setText("Символов: " + len);

            if (lastError != null && !lastError.isEmpty()) {
                etaLabel.setText("✗ " + lastError);
                etaLabel.setForeground(new Color(180, 0, 0));
            } else {
                etaLabel.setText("Осталось: —");
                etaLabel.setForeground(Color.GRAY);
            }
        }

        updateButtonStates();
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