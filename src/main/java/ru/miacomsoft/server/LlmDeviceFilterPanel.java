package ru.miacomsoft.server;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Левая панель со списком источников (клиентов) для вкладки LLM.
 *
 * Каждый клиент — чекбокс (по умолчанию включён).
 *   • снятая галочка → новые сообщения от этого клиента не попадают в LLM-список;
 *   • включение галочки → уведомляет слушателя, чтобы LlmPanel подгрузил
 *     пропущенные сообщения этого клиента.
 *
 * Панель сама ничего не знает о сообщениях — только хранит состояние
 * «включён/выключен» и вызывает Listener.
 */
public final class LlmDeviceFilterPanel extends JPanel {

    public interface Listener {
        void onClientEnabledChanged(String clientName, boolean enabled);
    }

    private final JPanel listPanel = new JPanel();
    private final Map<String, JCheckBox> checkBoxes = new LinkedHashMap<>();
    private Listener listener;

    public LlmDeviceFilterPanel() {
        setLayout(new BorderLayout());
        setBorder(new TitledBorder("Источники (клиенты)"));
        setPreferredSize(new Dimension(210, 0));

        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setBackground(Color.WHITE);

        JScrollPane scroll = new JScrollPane(listPanel);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Добавить клиента (если ещё нет). По умолчанию включён. */
    public void addClient(String clientName) {
        if (clientName == null || clientName.isEmpty()) return;
        if (checkBoxes.containsKey(clientName)) return;

        SwingUtilities.invokeLater(() -> {
            if (checkBoxes.containsKey(clientName)) return;

            JCheckBox cb = new JCheckBox(clientName, true);
            cb.setOpaque(false);
            cb.setFont(new Font("SansSerif", Font.PLAIN, 12));
            cb.setToolTipText(
                    "Включить/выключить приём новых сообщений от этого источника");
            cb.addActionListener(e -> {
                boolean enabled = cb.isSelected();
                if (listener != null) {
                    listener.onClientEnabledChanged(clientName, enabled);
                }
            });

            checkBoxes.put(clientName, cb);
            listPanel.add(cb);
            listPanel.revalidate();
            listPanel.repaint();
        });
    }

    /** Включён ли клиент (по умолчанию true, если чекбокса ещё нет). */
    public boolean isClientEnabled(String clientName) {
        if (clientName == null) return true;
        JCheckBox cb = checkBoxes.get(clientName);
        if (cb == null) return true;
        return cb.isSelected();
    }

    /** Программно установить состояние клиента. */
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