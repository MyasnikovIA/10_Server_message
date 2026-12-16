package ru.miacomsoft.server;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.List;

/**
 * Панель одного сообщения в чате LLM (USER / ASSISTANT).
 *
 * Сообщение разбивается на сегменты:
 *   • текстовые (JTextPane с HTML);
 *   • блоки кода (шапка с кнопкой «📋 Код» + JTextPane с <pre>).
 *
 * Кнопка «📋 Код» расположена рядом с каждым блоком кода.
 * При потоковом обновлении, если структура сегментов не изменилась,
 * обновляется только содержимое (без пересоздания компонентов).
 */
public final class LlmChatMessagePanel extends JPanel {

    public enum Role { USER, ASSISTANT }

    private final Role role;
    private final JPanel card;
    private final JPanel contentPanel;
    private final JButton copyAllBtn;

    private final StringBuilder content = new StringBuilder();
    private final List<Segment> lastSegments = new ArrayList<>();
    private final List<JComponent> lastComponents = new ArrayList<>();

    public LlmChatMessagePanel(Role role, String initialText) {
        this.role = role;
        this.content.append(initialText == null ? "" : initialText);

        setLayout(new BorderLayout());
        setOpaque(false);
        setBorder(new EmptyBorder(4, 12, 4, 12));

        card = new JPanel(new BorderLayout());
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor(), 1, true),
                new EmptyBorder(8, 12, 8, 12)));
        card.setBackground(bgColor());

        contentPanel = new JPanel();
        contentPanel.setLayout(new BoxLayout(contentPanel, BoxLayout.Y_AXIS));
        contentPanel.setOpaque(false);

        card.add(contentPanel, BorderLayout.CENTER);

        // ---- Нижняя панель действий (только «Копировать весь текст») ----
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        actions.setOpaque(false);
        actions.setBorder(new EmptyBorder(6, 0, 0, 0));

        copyAllBtn = createIconButton("📋 Копировать текст", "Копировать весь текст сообщения");
        copyAllBtn.addActionListener(e -> {
            copyToClipboard(content.toString());
            copyAllBtn.setText("✔");
            new Timer(1000, ev -> copyAllBtn.setText("📋 Копировать текст")).start();
        });
        actions.add(copyAllBtn);

        card.add(actions, BorderLayout.SOUTH);

        add(card, BorderLayout.CENTER);

        updateView();
    }

    public Role getRole() {
        return role;
    }

    public String getText() {
        return content.toString();
    }

    public void setText(String text) {
        content.setLength(0);
        if (text != null) content.append(text);
        updateView();
    }

    public void appendText(String delta) {
        if (delta == null || delta.isEmpty()) return;
        content.append(delta);
        updateView();
    }

    // ============================================================
    //  Визуал
    // ============================================================

    private Color bgColor() {
        if (role == Role.USER) {
            return new Color(225, 238, 255);
        }
        return new Color(246, 246, 246);
    }

    private Color borderColor() {
        if (role == Role.USER) {
            return new Color(170, 200, 240);
        }
        return new Color(210, 210, 210);
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    // ============================================================
    //  Разбор на сегменты и отрисовка
    // ============================================================

    private void updateView() {
        String md = content.toString();
        List<Segment> segments = parseSegments(md);

        if (sameStructure(segments, lastSegments)) {
            // Обновляем содержимое существующих компонентов
            for (int i = 0; i < segments.size(); i++) {
                Segment seg = segments.get(i);
                JComponent comp = lastComponents.get(i);
                if (seg.isCode) {
                    updateCodeComponent(comp, seg);
                } else {
                    updateTextComponent(comp, seg);
                }
            }
        } else {
            // Полная пересборка
            contentPanel.removeAll();
            lastComponents.clear();

            for (Segment seg : segments) {
                if (seg.isCode) {
                    JComponent comp = createCodeBlockComponent(seg);
                    comp.setAlignmentX(Component.LEFT_ALIGNMENT);
                    lastComponents.add(comp);
                    contentPanel.add(comp);
                    contentPanel.add(Box.createVerticalStrut(4));
                } else {
                    JTextPane tp = createTextPane();
                    tp.setAlignmentX(Component.LEFT_ALIGNMENT);
                    updateTextComponent(tp, seg);
                    lastComponents.add(tp);
                    contentPanel.add(tp);
                    contentPanel.add(Box.createVerticalStrut(4));
                }
            }
            lastSegments.clear();
            for (Segment s : segments) lastSegments.add(s.copy());
        }

        contentPanel.revalidate();
        contentPanel.repaint();
        revalidate();
        repaint();
    }

    private boolean sameStructure(List<Segment> a, List<Segment> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).isCode != b.get(i).isCode) return false;
        }
        return true;
    }

    private JTextPane createTextPane() {
        JTextPane tp = new JTextPane();
        tp.setEditable(false);
        tp.setContentType("text/html");
        tp.setEditorKit(new HTMLEditorKit());
        tp.setBackground(bgColor());
        tp.setBorder(null);
        tp.setOpaque(true);
        return tp;
    }

    private void updateTextComponent(JComponent comp, Segment seg) {
        if (!(comp instanceof JTextPane)) return;
        JTextPane tp = (JTextPane) comp;
        String align = role == Role.USER ? "text-align: right;" : "text-align: left;";
        String html = "<html><head><style>"
                + "body { font-family: sans-serif; margin: 0; padding: 0; " + align + " }"
                + "p { margin: 4px 0; }"
                + "h1,h2,h3 { margin: 8px 0 4px 0; }"
                + "code { background-color: #f0f0f0; padding: 1px 3px; font-family: monospace; }"
                + "</style></head><body>"
                + renderMarkdownText(seg.text)
                + "</body></html>";
        tp.setText(html);
        tp.setCaretPosition(0);
    }

    // ---- Блок кода ----

    private JComponent createCodeBlockComponent(Segment seg) {
        JPanel panel = new JPanel(new BorderLayout(0, 2));
        panel.setOpaque(false);
        panel.setBorder(BorderFactory.createLineBorder(new Color(200, 200, 200), 1, true));

        // ---- Шапка: язык/строки + кнопка «📋 Код» ----
        JPanel header = new JPanel(new BorderLayout(4, 0));
        header.setBackground(new Color(235, 235, 235));
        header.setBorder(new EmptyBorder(2, 6, 2, 6));

        JLabel label = new JLabel();
        label.setFont(new Font("SansSerif", Font.PLAIN, 11));
        label.setForeground(new Color(80, 80, 80));
        header.add(label, BorderLayout.WEST);

        JButton copyCodeBtn = createIconButton("📋 Код", "Копировать этот блок кода");
        copyCodeBtn.addActionListener(e -> {
            Segment current = getCurrentSegmentFor(panel);
            if (current != null) {
                copyToClipboard(current.text);
                copyCodeBtn.setText("✔");
                new Timer(1000, ev -> copyCodeBtn.setText("📋 Код")).start();
            }
        });
        header.add(copyCodeBtn, BorderLayout.EAST);

        panel.add(header, BorderLayout.NORTH);

        // ---- Тело блока кода ----
        JTextPane codePane = createTextPane();
        codePane.setBackground(new Color(245, 245, 245));
        panel.add(codePane, BorderLayout.CENTER);

        // Сохраняем ссылки через client properties, чтобы потом обновлять
        panel.putClientProperty("label", label);
        panel.putClientProperty("codePane", codePane);

        updateCodeComponent(panel, seg);
        return panel;
    }

    private void updateCodeComponent(JComponent comp, Segment seg) {
        JPanel panel = (JPanel) comp;
        JLabel label = (JLabel) panel.getClientProperty("label");
        JTextPane codePane = (JTextPane) panel.getClientProperty("codePane");
        if (label == null || codePane == null) return;

        // Обновляем сам сегмент (нужно для кнопки копирования)
        panel.putClientProperty("segment", seg);

        int lines = seg.text.isEmpty() ? 0 : seg.text.split("\n", -1).length;
        String langInfo = (seg.lang == null || seg.lang.isEmpty()) ? "" : seg.lang + " · ";
        label.setText("Код · " + langInfo + lines + " строк");

        String html = "<html><head><style>"
                + "body { margin: 0; padding: 0; }"
                + "pre { margin: 0; padding: 6px 8px; font-family: monospace;"
                + "      white-space: pre-wrap; font-size: 12px; }"
                + "</style></head><body>"
                + "<pre>" + escapeHtml(seg.text) + "</pre>"
                + "</body></html>";
        codePane.setText(html);
        codePane.setCaretPosition(0);
    }

    private Segment getCurrentSegmentFor(JPanel codePanel) {
        Object o = codePanel.getClientProperty("segment");
        if (o instanceof Segment) return (Segment) o;
        return null;
    }

    // ============================================================
    //  Парсер markdown → сегменты
    // ============================================================

    private static final class Segment {
        final boolean isCode;
        final String text;
        final String lang;

        Segment(boolean isCode, String text, String lang) {
            this.isCode = isCode;
            this.text = text == null ? "" : text;
            this.lang = lang == null ? "" : lang;
        }

        Segment copy() {
            return new Segment(isCode, text, lang);
        }
    }

    private List<Segment> parseSegments(String md) {
        List<Segment> result = new ArrayList<>();
        if (md == null || md.isEmpty()) return result;

        String[] lines = md.split("\n", -1);
        StringBuilder textBuf = new StringBuilder();
        StringBuilder codeBuf = null;
        String codeLang = "";
        boolean inCode = false;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                if (!inCode) {
                    // Начало блока кода: сбрасываем накопленный текст
                    if (textBuf.length() > 0) {
                        String t = textBuf.toString();
                        if (!t.trim().isEmpty()) {
                            result.add(new Segment(false, t, ""));
                        }
                        textBuf.setLength(0);
                    }
                    inCode = true;
                    codeLang = trimmed.length() > 3 ? trimmed.substring(3).trim() : "";
                    codeBuf = new StringBuilder();
                } else {
                    // Конец блока кода
                    result.add(new Segment(true,
                            codeBuf == null ? "" : codeBuf.toString(), codeLang));
                    codeBuf = null;
                    codeLang = "";
                    inCode = false;
                }
                continue;
            }
            if (inCode) {
                if (codeBuf == null) codeBuf = new StringBuilder();
                codeBuf.append(line).append("\n");
            } else {
                textBuf.append(line).append("\n");
            }
        }

        if (inCode) {
            // Незакрытый блок кода — до конца текста
            result.add(new Segment(true,
                    codeBuf == null ? "" : codeBuf.toString(), codeLang));
        } else if (textBuf.length() > 0) {
            String t = textBuf.toString();
            if (!t.trim().isEmpty()) {
                result.add(new Segment(false, t, ""));
            }
        }
        return result;
    }

    // ============================================================
    //  Markdown для текстовых сегментов
    // ============================================================

    private static String renderMarkdownText(String md) {
        if (md == null || md.isEmpty()) return "";

        StringBuilder out = new StringBuilder();
        String[] lines = md.split("\n", -1);

        for (String line : lines) {
            if (line.startsWith("### ")) {
                out.append("<h3>").append(formatInline(line.substring(4))).append("</h3>");
            } else if (line.startsWith("## ")) {
                out.append("<h2>").append(formatInline(line.substring(3))).append("</h2>");
            } else if (line.startsWith("# ")) {
                out.append("<h1>").append(formatInline(line.substring(2))).append("</h1>");
            } else if (line.trim().isEmpty()) {
                out.append("<br>");
            } else {
                out.append("<p>").append(formatInline(line)).append("</p>");
            }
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

    // ============================================================
    //  Утилиты
    // ============================================================

    private JButton createIconButton(String text, String tooltip) {
        JButton btn = new JButton(text);
        btn.setToolTipText(tooltip);
        btn.setFont(new Font("SansSerif", Font.PLAIN, 11));
        btn.setFocusPainted(false);
        btn.setContentAreaFilled(false);
        btn.setBorder(new EmptyBorder(2, 4, 2, 4));
        btn.setForeground(new Color(80, 80, 80));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return btn;
    }

    private static void copyToClipboard(String text) {
        if (text == null) return;
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(text), null);
    }
}