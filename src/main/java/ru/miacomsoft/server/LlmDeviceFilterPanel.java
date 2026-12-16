package ru.miacomsoft.server;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Левая панель со списком источников (клиентов) для вкладки LLM.
 *
 * listPanel — ScrollablePanel, отслеживает ширину viewport'а,
 * поэтому строки растягиваются на всю ширину панели и текст
 * переносится при изменении ширины (JSplitPane).
 */
public final class LlmDeviceFilterPanel extends JPanel {

    public interface Listener {
        void onClientEnabledChanged(String clientName, boolean enabled);
    }

    private final ScrollablePanel listPanel = new ScrollablePanel();
    private final Map<String, JCheckBox> checkBoxes = new LinkedHashMap<>();
    private Listener listener;

    public LlmDeviceFilterPanel() {
        setLayout(new BorderLayout());
        setBorder(new TitledBorder("Источники (клиенты)"));
        setMinimumSize(new Dimension(80, 0));

        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setBackground(Color.WHITE);

        JScrollPane scroll = new JScrollPane(listPanel);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void addClient(String clientName) {
        if (clientName == null || clientName.isEmpty()) return;
        if (checkBoxes.containsKey(clientName)) return;

        SwingUtilities.invokeLater(() -> {
            if (checkBoxes.containsKey(clientName)) return;

            JCheckBox cb = new JCheckBox();
            cb.setOpaque(false);
            cb.setSelected(true);
            cb.setToolTipText("Включить/выключить приём сообщений от этого источника");

            JTextArea label = new JTextArea(clientName);
            label.setLineWrap(true);
            label.setWrapStyleWord(true);
            label.setEditable(false);
            label.setOpaque(false);
            label.setFont(new Font("SansSerif", Font.PLAIN, 12));
            label.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
            label.setToolTipText(clientName);
            label.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            label.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                    cb.doClick();
                }
            });

            cb.addActionListener(e -> {
                boolean enabled = cb.isSelected();
                if (listener != null) {
                    listener.onClientEnabledChanged(clientName, enabled);
                }
                label.setForeground(enabled ? Color.BLACK : Color.GRAY);
            });

            JPanel row = new JPanel(new BorderLayout(4, 0));
            row.setOpaque(false);
            row.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
            row.add(cb, BorderLayout.WEST);
            row.add(label, BorderLayout.CENTER);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

            checkBoxes.put(clientName, cb);
            listPanel.add(row);
            listPanel.add(Box.createVerticalStrut(2));
            listPanel.revalidate();
            listPanel.repaint();
        });
    }

    public boolean isClientEnabled(String clientName) {
        if (clientName == null) return true;
        JCheckBox cb = checkBoxes.get(clientName);
        if (cb == null) return true;
        return cb.isSelected();
    }

    public void setClientEnabled(String clientName, boolean enabled) {
        JCheckBox cb = checkBoxes.get(clientName);
        if (cb != null && cb.isSelected() != enabled) {
            cb.setSelected(enabled);
            if (listener != null) {
                listener.onClientEnabledChanged(clientName, enabled);
            }
        }
    }
}