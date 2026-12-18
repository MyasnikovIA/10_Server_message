package ru.miacomsoft.server;

import ru.miacomsoft.server.llm.GovorilkaSettingsPanel;
import ru.miacomsoft.server.llm.OllamaSettingsPanel;
import ru.miacomsoft.server.vk.VirtualKeyboardSettingsPanel;

import javax.swing.*;
import java.awt.*;

/**
 * Единое модальное окно настроек с вкладками:
 *   • Ollama (чат, перефразирование, keep-alive);
 *   • Озвучка (Govorilka);
 *   • Виртуальная клавиатура (COM/WiFi, режимы печати).
 *
 * Кнопка «OK» вызывает applySettings() у всех панелей. Если какая-то панель
 * вернула false — переключаемся на неё и не закрываем диалог, чтобы
 * пользователь увидел и исправил ошибку.
 */
public final class SettingsDialog extends JDialog {

    public static final String TAB_OLLAMA = "Ollama";
    public static final String TAB_SPEECH = "Озвучка";
    public static final String TAB_VK     = "Виртуальная клавиатура";

    private final JTabbedPane tabbedPane;
    private final OllamaSettingsPanel ollamaPanel;
    private final GovorilkaSettingsPanel govorilkaPanel;
    private final VirtualKeyboardSettingsPanel vkPanel;

    private boolean confirmed = false;

    public SettingsDialog(Window owner, TranscriptServer server, String initialTab) {
        super(owner, "Настройки", ModalityType.APPLICATION_MODAL);
        setSize(840, 620);
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        ollamaPanel    = new OllamaSettingsPanel(server);
        govorilkaPanel = new GovorilkaSettingsPanel(server);
        vkPanel        = new VirtualKeyboardSettingsPanel(server);

        tabbedPane = new JTabbedPane();
        tabbedPane.addTab(TAB_OLLAMA, ollamaPanel);
        tabbedPane.addTab(TAB_SPEECH, govorilkaPanel);
        tabbedPane.addTab(TAB_VK,     vkPanel);

        if (initialTab != null) {
            int idx = tabbedPane.indexOfTab(initialTab);
            if (idx >= 0) tabbedPane.setSelectedIndex(idx);
        }

        add(tabbedPane, BorderLayout.CENTER);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton okBtn     = new JButton("OK");
        JButton cancelBtn = new JButton("Отмена");

        okBtn.addActionListener(e -> onOk());
        cancelBtn.addActionListener(e -> {
            confirmed = false;
            dispose();
        });

        btnPanel.add(cancelBtn);
        btnPanel.add(okBtn);
        add(btnPanel, BorderLayout.SOUTH);

        getRootPane().setDefaultButton(okBtn);
    }

    private void onOk() {
        if (!ollamaPanel.applySettings()) {
            tabbedPane.setSelectedComponent(ollamaPanel);
            return;
        }
        if (!govorilkaPanel.applySettings()) {
            tabbedPane.setSelectedComponent(govorilkaPanel);
            return;
        }
        if (!vkPanel.applySettings()) {
            tabbedPane.setSelectedComponent(vkPanel);
            return;
        }
        confirmed = true;
        dispose();
    }

    public boolean isConfirmed() {
        return confirmed;
    }
}