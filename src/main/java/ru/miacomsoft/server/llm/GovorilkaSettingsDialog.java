package ru.miacomsoft.server.llm;

import ru.miacomsoft.server.TranscriptServer;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Модальное окно настроек Govorilka (локальный TTS).
 *
 * Результат читается через геттеры после закрытия:
 *   if (dlg.isConfirmed()) {
 *       String exe = dlg.getResultExePath();
 *       String voice = dlg.getResultVoice();
 *       int speed = dlg.getResultSpeed();
 *       int pitch = dlg.getResultPitch();
 *       int volume = dlg.getResultVolume();
 *   }
 */
public final class GovorilkaSettingsDialog extends JDialog {

    private final JTextField exePathField = new JTextField(40);
    private final JButton browseExeBtn = new JButton("Обзор...");
    private final JButton autoDetectBtn = new JButton("Автоопределить");

    private final JTextField voiceField = new JTextField(20);
    private final JButton testBtn = new JButton("▶ Проверить");

    private final JSlider speedSlider = new JSlider(0, 100, 90);
    private final JSlider pitchSlider = new JSlider(0, 100, 50);
    private final JSlider volumeSlider = new JSlider(0, 100, 100);

    private final JLabel speedValueLabel = new JLabel("90");
    private final JLabel pitchValueLabel = new JLabel("50");
    private final JLabel volumeValueLabel = new JLabel("100");
    private final JLabel statusLabel = new JLabel(" ");

    private boolean confirmed = false;
    private String resultExePath;
    private String resultVoice;
    private int resultSpeed;
    private int resultPitch;
    private int resultVolume;

    public GovorilkaSettingsDialog(Window owner, TranscriptServer server) {
        super(owner, "Настройки озвучки (Govorilka)", ModalityType.APPLICATION_MODAL);
        setSize(760, 430);
        setLocationRelativeTo(owner);
        initUI(server);
    }

    private void initUI(TranscriptServer server) {
        String exePath = server.getGovorilkaExePath();
        if (exePath == null || exePath.isBlank()) {
            exePath = server.getEffectiveGovorilkaExePath();
        }
        exePathField.setText(exePath);
        voiceField.setText(server.getGovorilkaVoice());
        speedSlider.setValue(server.getGovorilkaSpeed());
        pitchSlider.setValue(server.getGovorilkaPitch());
        volumeSlider.setValue(server.getGovorilkaVolume());
        updateSliderLabels();

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.WEST;

        int row = 0;

        // ---- exe path ----
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Путь к Govorilka_cp.exe:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(exePathField, c);

        JPanel exeBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        exeBtns.add(browseExeBtn);
        exeBtns.add(autoDetectBtn);
        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(exeBtns, c);
        row++;

        // ---- voice ----
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Голос (имя, -E):"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(voiceField, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(testBtn, c);
        row++;

        // ---- speed ----
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Скорость (-s 0..100):"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(speedSlider, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(speedValueLabel, c);
        row++;

        // ---- pitch ----
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Тон (-P 0..100):"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(pitchSlider, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(pitchValueLabel, c);
        row++;

        // ---- volume ----
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(new JLabel("Громкость (-V 0..100):"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        form.add(volumeSlider, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        form.add(volumeValueLabel, c);
        row++;

        // ---- status ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 3; c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setForeground(Color.GRAY);
        form.add(statusLabel, c);
        row++;

        // ---- hint ----
        c.gridx = 0; c.gridy = row; c.gridwidth = 3; c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel(
                "<html><i>Если путь пуст — программа ищется в каталоге Govorilka_cp " +
                        "рядом с приложением. Список голосов: Govorilka_cp.exe -H.</i></html>");
        hint.setForeground(new Color(120, 120, 120));
        form.add(hint, c);

        add(form, BorderLayout.CENTER);

        // ---- buttons ----
        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton okBtn = new JButton("OK");
        JButton cancelBtn = new JButton("Отмена");
        okBtn.addActionListener(e -> onOk());
        cancelBtn.addActionListener(e -> { confirmed = false; dispose(); });
        btnPanel.add(cancelBtn);
        btnPanel.add(okBtn);
        add(btnPanel, BorderLayout.SOUTH);

        getRootPane().setDefaultButton(okBtn);

        // ---- listeners ----
        speedSlider.addChangeListener(e -> updateSliderLabels());
        pitchSlider.addChangeListener(e -> updateSliderLabels());
        volumeSlider.addChangeListener(e -> updateSliderLabels());

        browseExeBtn.addActionListener(e -> browseExe());
        autoDetectBtn.addActionListener(e -> autoDetectExe());
        testBtn.addActionListener(e -> testSpeak());
    }

    private void updateSliderLabels() {
        speedValueLabel.setText(String.valueOf(speedSlider.getValue()));
        pitchValueLabel.setText(String.valueOf(pitchSlider.getValue()));
        volumeValueLabel.setText(String.valueOf(volumeSlider.getValue()));
    }

    private void browseExe() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Выберите Govorilka_cp.exe");
        String cur = exePathField.getText().trim();
        if (!cur.isEmpty()) {
            try {
                Path p = Paths.get(cur);
                if (Files.exists(p)) {
                    if (Files.isDirectory(p)) {
                        fc.setCurrentDirectory(p.toFile());
                    } else {
                        fc.setCurrentDirectory(p.getParent().toFile());
                    }
                }
            } catch (Exception ignored) {}
        }
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File f = fc.getSelectedFile();
            exePathField.setText(f.getAbsolutePath());
        }
    }

    private void autoDetectExe() {
        String[] candidates = {
                "Govorilka_cp/Govorilka_cp.exe",
                "Govorilka_cp.exe",
                "../Govorilka_cp/Govorilka_cp.exe"
        };
        for (String rel : candidates) {
            Path p = Paths.get(rel);
            if (Files.exists(p)) {
                exePathField.setText(p.toAbsolutePath().toString());
                statusLabel.setText("Найдено: " + p.toAbsolutePath());
                return;
            }
        }
        statusLabel.setText("Govorilka_cp.exe не найден в стандартных местах");
    }

    private void testSpeak() {
        String exe = exePathField.getText().trim();
        if (exe.isEmpty()) {
            statusLabel.setText("Укажите путь к Govorilka_cp.exe");
            return;
        }
        if (!Files.exists(Paths.get(exe))) {
            statusLabel.setText("Файл не найден: " + exe);
            return;
        }
        String voice = voiceField.getText().trim();
        int speed = speedSlider.getValue();
        int pitch = pitchSlider.getValue();
        int volume = volumeSlider.getValue();
        String text = "Проверка озвучки. Скорость " + speed + ", тон " + pitch + ".";

        testBtn.setEnabled(false);
        statusLabel.setText("⏳ Озвучка...");
        new Thread(() -> {
            try {
                runTestProcess(exe, voice, speed, pitch, volume, text);
                SwingUtilities.invokeLater(() -> {
                    testBtn.setEnabled(true);
                    statusLabel.setText("✓ Готово");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    testBtn.setEnabled(true);
                    statusLabel.setText("✗ Ошибка: " + ex.getMessage());
                });
            }
        }, "govorilka-test").start();
    }

    private static void runTestProcess(String exePath, String voice,
                                       int speed, int pitch, int volume,
                                       String text) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(exePath);
        cmd.add("-I");
        if (voice != null && !voice.isBlank()) {
            cmd.add("-E");
            cmd.add(voice);
        }
        cmd.add("-s" + speed);
        cmd.add("-P" + pitch);
        cmd.add("-V" + volume);
        cmd.add(text);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Process p = pb.start();
        p.waitFor(30, TimeUnit.SECONDS);
    }

    private void onOk() {
        String exe = exePathField.getText().trim();
        String voice = voiceField.getText().trim();
        int speed = speedSlider.getValue();
        int pitch = pitchSlider.getValue();
        int volume = volumeSlider.getValue();

        resultExePath = exe;
        resultVoice = voice;
        resultSpeed = speed;
        resultPitch = pitch;
        resultVolume = volume;
        confirmed = true;
        dispose();
    }

    public boolean isConfirmed() { return confirmed; }
    public String getResultExePath() { return resultExePath; }
    public String getResultVoice() { return resultVoice; }
    public int getResultSpeed() { return resultSpeed; }
    public int getResultPitch() { return resultPitch; }
    public int getResultVolume() { return resultVolume; }
}