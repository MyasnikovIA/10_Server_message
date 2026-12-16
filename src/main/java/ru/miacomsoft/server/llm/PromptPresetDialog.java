package ru.miacomsoft.server.llm;

import javax.swing.*;
import java.awt.*;

/**
 * Модальный диалог создания/редактирования пресета промпта.
 *
 * Поля:
 *   • «Заголовок кнопки» — короткое имя для программируемой кнопки;
 *   • «Текст промпта» — многострочное тело (вставляется в основной промпт).
 *
 * Возвращает через getResult() созданный/изменённый PromptPreset
 * либо null, если пользователь отменил.
 */
public final class PromptPresetDialog extends JDialog {

    private final JTextField titleField = new JTextField();
    private final JTextArea bodyArea = new JTextArea();

    private PromptPreset result;

    public PromptPresetDialog(Window owner, PromptPreset existing) {
        super(owner, existing == null ? "Новый пресет" : "Редактирование пресета",
                ModalityType.APPLICATION_MODAL);

        setSize(620, 480);
        setLocationRelativeTo(owner);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.WEST;

        // Заголовок
        c.gridx = 0; c.gridy = 0; c.weightx = 0;
        form.add(new JLabel("Заголовок кнопки:"), c);

        c.gridx = 1; c.weightx = 1;
        titleField.setText(existing == null ? "" : existing.getTitle());
        form.add(titleField, c);

        // Текст
        c.gridx = 0; c.gridy = 1; c.weightx = 0;
        c.anchor = GridBagConstraints.NORTHWEST;
        form.add(new JLabel("Текст промпта:"), c);

        c.gridx = 1; c.weightx = 1; c.weighty = 1;
        c.fill = GridBagConstraints.BOTH;
        bodyArea.setLineWrap(true);
        bodyArea.setWrapStyleWord(true);
        bodyArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        bodyArea.setText(existing == null ? "" : existing.getBody());
        form.add(new JScrollPane(bodyArea), c);

        add(form, BorderLayout.CENTER);

        // Кнопки
        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton okBtn = new JButton("OK");
        JButton cancelBtn = new JButton("Отмена");

        okBtn.addActionListener(e -> {
            String title = titleField.getText().trim();
            String body  = bodyArea.getText();
            if (title.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Введите заголовок кнопки", "Внимание",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (body == null || body.trim().isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Введите текст промпта", "Внимание",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (existing == null) {
                result = new PromptPreset(title, body);
            } else {
                existing.setTitle(title);
                existing.setBody(body);
                result = existing;
            }
            dispose();
        });

        cancelBtn.addActionListener(e -> {
            result = null;
            dispose();
        });

        btnPanel.add(cancelBtn);
        btnPanel.add(okBtn);
        add(btnPanel, BorderLayout.SOUTH);

        getRootPane().setDefaultButton(okBtn);
    }

    public PromptPreset getResult() {
        return result;
    }
}