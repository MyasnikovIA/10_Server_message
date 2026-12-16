package ru.miacomsoft.server;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Панель одного сообщения в чате LLM (USER / ASSISTANT).
 *
 * Аналог MessagePanel из AnthropicGui:
 *   • разный фон/выравнивание для USER и ASSISTANT;
 *   • markdown → HTML в JTextPane;
 *   • кнопки копирования (всё сообщение + блоки кода у ASSISTANT);
 *   • потоковое обновление через appendText / setText.
 */
public final class LlmChatMessagePanel extends JPanel {

    public enum Role { USER, ASSISTANT }

    private final Role role;
    private final JTextPane textPane;
    private final JPanel card;
    private final StringBuilder content = new StringBuilder();

    public LlmChatMessagePanel(Role role, String initialText) {
        this.role = role;
        this.content.append(initialText == null ? "" : initialText);

        setLayout(new BorderLayout());
        setOpaque(false);
        setBorder(new EmptyBorder(4, 12, 4, 12));

        // ---- Карточка ----
        card = new JPanel(new BorderLayout());
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor(), 1, true),
                new EmptyBorder(8, 12, 8, 12)));
        card.setBackground(bgColor());

        // ---- Текстовое поле HTML ----
        textPane = new JTextPane();
        textPane.setEditable(false);
        textPane.setContentType("text/html");
        textPane.setEditorKit(new HTMLEditorKit());
        textPane.setBackground(bgColor());
        textPane.setBorder(null);
        textPane.setOpaque(true);

        updateHtml();
        card.add(textPane, BorderLayout.CENTER);

        // ---- Панель действий ----
        JPanel actions = buildActionsPanel();
        if (actions != null) {
            card.add(actions, BorderLayout.SOUTH);
        }

        // Выравнивание: USER вправо, ASSISTANT влево
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        if (role == Role.USER) {
            wrapper.add(card, BorderLayout.EAST);
        } else {
            wrapper.add(card, BorderLayout.CENTER);
        }

        add(wrapper, BorderLayout.CENTER);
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
        updateHtml();
    }

    public void appendText(String delta) {
        if (delta == null || delta.isEmpty()) return;
        content.append(delta);
        updateHtml();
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

    private void updateHtml() {
        String align = role == Role.USER ? "text-align: right;" : "text-align: left;";
        String html = "<html><head><style>"
                + "body { font-family: sans-serif; margin: 0; padding: 0; " + align + " }"
                + "pre { background-color: #f0f0f0; border: 1px solid #ccc; padding: 6px;"
                + "      font-family: monospace; white-space: pre-wrap; }"
                + "code { background-color: #f0f0f0; padding: 1px 3px; font-family: monospace; }"
                + "h1,h2,h3 { margin: 8px 0 4px 0; }"
                + "</style></head><body>"
                + renderMarkdownToHtml(content.toString())
                + "</body></html>";
        textPane.setText(html);
        textPane.setCaretPosition(0);
        revalidate();
        repaint();
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    // ============================================================
    //  Кнопки действий
    // ============================================================

    private JPanel buildActionsPanel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(6, 0, 0, 0));

        JButton copyBtn = createIconButton("📋", "Копировать текст");
        copyBtn.addActionListener(e -> {
            copyToClipboard(content.toString());
            copyBtn.setText("✔");
            new Timer(1000, ev -> copyBtn.setText("📋")).start();
        });
        panel.add(copyBtn);

        if (role == Role.ASSISTANT) {
            JButton copyCodeBtn = createIconButton("📋 Код", "Копировать блок кода");
            copyCodeBtn.addActionListener(e -> {
                List<String> blocks = extractCodeBlocks(content.toString());
                if (blocks.isEmpty()) {
                    JOptionPane.showMessageDialog(this,
                            "В сообщении нет блоков кода.",
                            "Информация", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                if (blocks.size() == 1) {
                    copyToClipboard(blocks.get(0));
                    return;
                }
                JPopupMenu menu = new JPopupMenu();
                for (int i = 0; i < blocks.size(); i++) {
                    final String code = blocks.get(i);
                    final int num = i + 1;
                    JMenuItem item = new JMenuItem("Блок #" + num);
                    item.addActionListener(ev -> copyToClipboard(code));
                    menu.add(item);
                }
                menu.show(copyCodeBtn, 0, copyCodeBtn.getHeight());
            });
            panel.add(copyCodeBtn);
        }

        return panel;
    }

    private JButton createIconButton(String text, String tooltip) {
        JButton btn = new JButton(text);
        btn.setToolTipText(tooltip);
        btn.setFont(new Font("SansSerif", Font.PLAIN, 11));
        btn.setFocusPainted(false);
        btn.setContentAreaFilled(false);
        btn.setBorder(new EmptyBorder(2, 4, 2, 4));
        btn.setForeground(new Color(80, 80, 80));
        return btn;
    }

    private static void copyToClipboard(String text) {
        if (text == null) return;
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
}