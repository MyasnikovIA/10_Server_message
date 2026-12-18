package ru.miacomsoft.server;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;

/**
 * Панель одного сообщения в чате LLM (USER / ASSISTANT).
 *
 * Сообщение разбивается на сегменты:
 *   • текстовые (JTextPane с HTML);
 *   • блоки кода (шапка с кнопками «📋 Код» и «📤» + JTextPane с <pre>).
 *
 * Для сообщений USER дополнительно можно передать список изображений
 * (base64 PNG/JPEG) — они показываются миниатюрами над текстом.
 */
public final class LlmChatMessagePanel extends JPanel {

    public enum Role { USER, ASSISTANT }

    private static final int THUMB_MAX_W = 320;
    private static final int THUMB_MAX_H = 240;

    private final Role role;
    private final Consumer<String> vkSender;
    private final JPanel card;
    private final JPanel contentPanel;
    private final JPanel imagesPanel;
    private final JButton copyAllBtn;
    private final JButton sendAllToVkBtn;

    private final StringBuilder content = new StringBuilder();
    private final List<Segment> lastSegments = new ArrayList<>();
    private final List<JComponent> lastComponents = new ArrayList<>();

    public LlmChatMessagePanel(Role role, String initialText, Consumer<String> vkSender) {
        this(role, initialText, null, vkSender);
    }

    public LlmChatMessagePanel(Role role, String initialText, List<String> imagesBase64) {
        this(role, initialText, imagesBase64, null);
    }

    public LlmChatMessagePanel(Role role, String initialText) {
        this(role, initialText, null, null);
    }

    public LlmChatMessagePanel(Role role, String initialText,
                               List<String> imagesBase64,
                               Consumer<String> vkSender) {
        this.role = role;
        this.vkSender = vkSender;
        this.content.append(initialText == null ? "" : initialText);

        setLayout(new BorderLayout());
        setOpaque(false);
        setBorder(new EmptyBorder(4, 12, 4, 12));

        card = new JPanel(new BorderLayout());
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor(), 1, true),
                new EmptyBorder(8, 12, 8, 12)));
        card.setBackground(bgColor());

        JPanel centerWrapper = new JPanel(new BorderLayout(0, 6));
        centerWrapper.setOpaque(false);

        imagesPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 6));
        imagesPanel.setOpaque(false);
        imagesPanel.setVisible(false);

        if (imagesBase64 != null && !imagesBase64.isEmpty()) {
            for (String b64 : imagesBase64) {
                JComponent imgComp = buildImageComponent(b64);
                if (imgComp != null) {
                    imagesPanel.add(imgComp);
                    imagesPanel.setVisible(true);
                }
            }
        }

        contentPanel = new JPanel();
        contentPanel.setLayout(new BoxLayout(contentPanel, BoxLayout.Y_AXIS));
        contentPanel.setOpaque(false);

        centerWrapper.add(imagesPanel, BorderLayout.NORTH);
        centerWrapper.add(contentPanel, BorderLayout.CENTER);

        card.add(centerWrapper, BorderLayout.CENTER);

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

        sendAllToVkBtn = createIconButton("📤 На ВК", "Отправить текст сообщения на виртуальную клавиатуру");
        sendAllToVkBtn.setForeground(new Color(0, 120, 200));
        sendAllToVkBtn.addActionListener(e -> {
            if (vkSender == null) return;
            String text = stripCodeBlocksForVk(content.toString());
            if (text == null || text.isBlank()) {
                JOptionPane.showMessageDialog(this,
                        "В сообщении нет обычного текста для отправки (только блоки кода).",
                        "На ВК", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            vkSender.accept(text);
            sendAllToVkBtn.setText("✔");
            new Timer(1000, ev -> sendAllToVkBtn.setText("📤 На ВК")).start();
        });
        actions.add(sendAllToVkBtn);
        sendAllToVkBtn.setVisible(vkSender != null);

        card.add(actions, BorderLayout.SOUTH);
        add(card, BorderLayout.CENTER);

        updateView();
    }

    public Role getRole() { return role; }
    public String getText() { return content.toString(); }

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
    //  Миниатюры изображений
    // ============================================================

    private JComponent buildImageComponent(String base64) {
        try {
            String clean = base64 == null ? "" : base64.trim();
            int comma = clean.indexOf(',');
            if (clean.startsWith("data:") && comma > 0) clean = clean.substring(comma + 1);
            byte[] bytes = Base64.getDecoder().decode(clean);
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) return null;

            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0) return null;

            double scale = Math.min((double) THUMB_MAX_W / w, (double) THUMB_MAX_H / h);
            if (scale > 1.0) scale = 1.0;
            int dw = Math.max(1, (int) Math.round(w * scale));
            int dh = Math.max(1, (int) Math.round(h * scale));

            BufferedImage scaled = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = scaled.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(img, 0, 0, dw, dh, null);
            g.dispose();

            ImageIcon thumbIcon = new ImageIcon(scaled);
            ImageIcon fullIcon = new ImageIcon(img);

            JLabel lbl = new JLabel(thumbIcon);
            lbl.setBorder(BorderFactory.createLineBorder(new Color(180, 180, 180)));
            lbl.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            lbl.setToolTipText("Нажмите, чтобы открыть изображение (" + w + "×" + h + ")");
            lbl.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    showImageDialog(fullIcon, w, h);
                }
            });
            return lbl;
        } catch (Exception ex) {
            System.err.println("LlmChatMessagePanel: ошибка декодирования изображения: " + ex.getMessage());
            return null;
        }
    }

    private void showImageDialog(ImageIcon fullIcon, int w, int h) {
        JLabel label = new JLabel(fullIcon);
        JScrollPane scroll = new JScrollPane(label);
        scroll.setPreferredSize(new Dimension(Math.min(w + 40, 1000), Math.min(h + 40, 700)));

        JDialog dlg = new JDialog(SwingUtilities.getWindowAncestor(this),
                "Изображение " + w + "×" + h, Dialog.ModalityType.MODELESS);
        dlg.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dlg.setContentPane(scroll);
        dlg.pack();
        dlg.setLocationRelativeTo(this);
        dlg.setVisible(true);
    }

    // ============================================================
    //  Визуал
    // ============================================================

    private Color bgColor() {
        if (role == Role.USER) return new Color(225, 238, 255);
        return new Color(246, 246, 246);
    }

    private Color borderColor() {
        if (role == Role.USER) return new Color(170, 200, 240);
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
            for (int i = 0; i < segments.size(); i++) {
                Segment seg = segments.get(i);
                JComponent comp = lastComponents.get(i);
                if (seg.isCode) updateCodeComponent(comp, seg);
                else updateTextComponent(comp, seg);
            }
        } else {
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
        String html = "<html><head><style>"
                + "body { font-family: sans-serif; margin: 0; padding: 0; text-align: left; }"
                + "p { margin: 2px 0; }"
                + "ul, ol { margin: 2px 0 2px 18px; padding: 0; }"
                + "li { margin: 1px 0; }"
                + "h1,h2,h3 { margin: 6px 0 2px 0; }"
                + "code { background-color: #f0f0f0; padding: 1px 3px; font-family: monospace; }"
                + "</style></head><body>"
                + renderMarkdownText(seg.text)
                + "</body></html>";
        tp.setText(html);
        tp.setCaretPosition(0);
    }

    private JComponent createCodeBlockComponent(Segment seg) {
        JPanel panel = new JPanel(new BorderLayout(0, 2));
        panel.setOpaque(false);
        panel.setBorder(BorderFactory.createLineBorder(new Color(200, 200, 200), 1, true));

        JPanel header = new JPanel(new BorderLayout(4, 0));
        header.setBackground(new Color(235, 235, 235));
        header.setBorder(new EmptyBorder(2, 6, 2, 6));

        JLabel label = new JLabel();
        label.setFont(new Font("SansSerif", Font.PLAIN, 11));
        label.setForeground(new Color(80, 80, 80));
        header.add(label, BorderLayout.WEST);

        JPanel headerButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        headerButtons.setOpaque(false);

        JButton copyCodeBtn = createIconButton("📋 Код", "Копировать этот блок кода");
        copyCodeBtn.addActionListener(e -> {
            Segment current = getCurrentSegmentFor(panel);
            if (current != null) {
                copyToClipboard(current.text);
                copyCodeBtn.setText("✔");
                new Timer(1000, ev -> copyCodeBtn.setText("📋 Код")).start();
            }
        });
        headerButtons.add(copyCodeBtn);

        JButton sendCodeToVkBtn = createIconButton("📤", "Отправить блок кода на виртуальную клавиатуру");
        sendCodeToVkBtn.setForeground(new Color(0, 120, 200));
        sendCodeToVkBtn.addActionListener(e -> {
            if (vkSender == null) return;
            Segment current = getCurrentSegmentFor(panel);
            if (current != null && current.text != null && !current.text.isEmpty()) {
                vkSender.accept(current.text);
                sendCodeToVkBtn.setText("✔");
                new Timer(1000, ev -> sendCodeToVkBtn.setText("📤")).start();
            }
        });
        sendCodeToVkBtn.setVisible(vkSender != null);
        headerButtons.add(sendCodeToVkBtn);

        header.add(headerButtons, BorderLayout.EAST);
        panel.add(header, BorderLayout.NORTH);

        JTextPane codePane = createTextPane();
        codePane.setBackground(new Color(245, 245, 245));
        panel.add(codePane, BorderLayout.CENTER);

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

        Segment copy() { return new Segment(isCode, text, lang); }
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
                    if (textBuf.length() > 0) {
                        String t = textBuf.toString();
                        if (!t.trim().isEmpty()) result.add(new Segment(false, t, ""));
                        textBuf.setLength(0);
                    }
                    inCode = true;
                    codeLang = trimmed.length() > 3 ? trimmed.substring(3).trim() : "";
                    codeBuf = new StringBuilder();
                } else {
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
            result.add(new Segment(true,
                    codeBuf == null ? "" : codeBuf.toString(), codeLang));
        } else if (textBuf.length() > 0) {
            String t = textBuf.toString();
            if (!t.trim().isEmpty()) result.add(new Segment(false, t, ""));
        }
        return result;
    }

    // ============================================================
    //  Markdown для текстовых сегментов (Java-совместимый)
    // ============================================================

    private static String renderMarkdownText(String md) {
        if (md == null || md.isEmpty()) return "";

        StringBuilder out = new StringBuilder();
        String[] lines = md.split("\n", -1);

        boolean inUl = false;
        boolean inOl = false;

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();

            if (trimmed.isEmpty()) {
                if (inUl) { out.append("</ul>"); inUl = false; }
                if (inOl) { out.append("</ol>"); inOl = false; }
                continue;
            }

            if (trimmed.startsWith("### ")) {
                if (inUl) { out.append("</ul>"); inUl = false; }
                if (inOl) { out.append("</ol>"); inOl = false; }
                out.append("<h3>").append(formatInline(trimmed.substring(4))).append("</h3>");
            } else if (trimmed.startsWith("## ")) {
                if (inUl) { out.append("</ul>"); inUl = false; }
                if (inOl) { out.append("</ol>"); inOl = false; }
                out.append("<h2>").append(formatInline(trimmed.substring(3))).append("</h2>");
            } else if (trimmed.startsWith("# ")) {
                if (inUl) { out.append("</ul>"); inUl = false; }
                if (inOl) { out.append("</ol>"); inOl = false; }
                out.append("<h1>").append(formatInline(trimmed.substring(2))).append("</h1>");
            } else if (trimmed.startsWith("• ") || trimmed.startsWith("- ")) {
                if (inOl) { out.append("</ol>"); inOl = false; }
                if (!inUl) { out.append("<ul>"); inUl = true; }
                String itemText = trimmed.substring(2);
                out.append("<li>").append(formatInline(itemText)).append("</li>");
            } else if (trimmed.matches("^\\d+\\.\\s.*")) {
                if (inUl) { out.append("</ul>"); inUl = false; }
                if (!inOl) { out.append("<ol>"); inOl = true; }
                String itemText = trimmed.replaceFirst("^\\d+\\.\\s*", "");
                out.append("<li>").append(formatInline(itemText)).append("</li>");
            } else {
                if (inUl) { out.append("</ul>"); inUl = false; }
                if (inOl) { out.append("</ol>"); inOl = false; }
                out.append("<p>").append(formatInline(trimmed)).append("</p>");
            }
        }

        if (inUl) out.append("</ul>");
        if (inOl) out.append("</ol>");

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

    private static String stripCodeBlocksForVk(String md) {
        if (md == null || md.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        String[] lines = md.split("\n", -1);
        boolean inCode = false;
        for (String line : lines) {
            if (line.trim().startsWith("```")) { inCode = !inCode; continue; }
            if (!inCode) out.append(line).append("\n");
        }
        return out.toString().trim();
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