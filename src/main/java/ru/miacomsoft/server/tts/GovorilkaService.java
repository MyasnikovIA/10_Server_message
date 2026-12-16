package ru.miacomsoft.server.tts;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Озвучка текста через Govorilka_cp.exe.
 *
 * Особенности:
 *   • удаляет markdown-блоки кода ```...``` из речи;
 *   • поддерживает потоковый режим: по мере поступления текста от LLM
 *     вырезает готовые предложения и ставит их в очередь;
 *   • при начале блока кода — принудительно отправляет в очередь всё,
 *     что накопилось до этого (как завершённое предложение);
 *   • stop() немедленно прерывает текущее произношение и очищает очередь;
 *   • следующий вызов speak()/startStreaming() снова работает
 *     (для автоозвучки следующего сообщения).
 */
public final class GovorilkaService {

    private static final Charset CONSOLE_CHARSET = Charset.forName("Cp866");

    // ---- Настройки (обновляются из GUI/конфига) ----
    private volatile String exePath = "";
    private volatile String voice = "irina";
    private volatile int speed = 90;
    private volatile int pitch = 50;
    private volatile int volume = 100;
    private volatile int timeoutSeconds = 120;

    // ---- Очередь задач ----
    private final BlockingQueue<SpeechTask> queue = new LinkedBlockingQueue<>();
    private final Thread worker;

    private volatile Process currentProcess;
    private final AtomicLong generation = new AtomicLong(0);
    private volatile boolean stopped = false;
    private volatile boolean speaking = false;

    // ---- Состояние потокового разбора ----
    private final Object streamLock = new Object();
    private boolean streaming = false;
    private boolean inCodeBlock = false;
    private final StringBuilder lineBuf = new StringBuilder();
    private final StringBuilder sentenceBuf = new StringBuilder();

    private static final class SpeechTask {
        final String text;
        final Runnable onDone;
        SpeechTask(String text, Runnable onDone) {
            this.text = text;
            this.onDone = onDone;
        }
    }

    public GovorilkaService() {
        this.worker = new Thread(this::workerLoop, "govorilka-worker");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    // ============================================================
    //  Настройки
    // ============================================================

    public void updateConfig(String exePath, String voice,
                             int speed, int pitch, int volume) {
        if (exePath != null) this.exePath = exePath.trim();
        if (voice != null) this.voice = voice.trim();
        this.speed = clamp(speed, 0, 100);
        this.pitch = clamp(pitch, 0, 100);
        this.volume = clamp(volume, 0, 100);
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = Math.max(5, timeoutSeconds);
    }

    public boolean isSpeaking() {
        return speaking || !queue.isEmpty() || (currentProcess != null && currentProcess.isAlive());
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ============================================================
    //  Публичное API: разовое произношение
    // ============================================================

    /**
     * Произнести текст (вырезав блоки кода и разбив на предложения).
     * Если сейчас уже что-то говорится — ставится в очередь.
     */
    public void speak(String rawText) {
        speak(rawText, null);
    }

    public void speak(String rawText, Runnable onAllDone) {
        if (rawText == null || rawText.isBlank()) {
            if (onAllDone != null) onAllDone.run();
            return;
        }
        String clean = stripCodeBlocks(rawText);
        List<String> sentences = splitIntoSentences(clean);
        if (sentences.isEmpty()) {
            if (onAllDone != null) onAllDone.run();
            return;
        }
        for (int i = 0; i < sentences.size(); i++) {
            Runnable done = (i == sentences.size() - 1) ? onAllDone : null;
            enqueue(new SpeechTask(sentences.get(i), done));
        }
    }

    /** Синхронно произнести один текст (для кнопки «Проверить» в настройках). */
    public void speakNow(String rawText) {
        String clean = stripCodeBlocks(rawText == null ? "" : rawText);
        if (clean.isBlank()) return;
        runProcess(clean.trim());
    }

    // ============================================================
    //  Публичное API: потоковый режим (LLM → TTS)
    // ============================================================

    /** Начать новый потоковый ответ LLM. Сбрасывает буферы, останавливает старую речь. */
    public void startStreaming() {
        stop();
        synchronized (streamLock) {
            streaming = true;
            inCodeBlock = false;
            lineBuf.setLength(0);
            sentenceBuf.setLength(0);
            stopped = false;
        }
    }

    /** Скормить очередную порцию текста от LLM. */
    public void feedStream(String delta) {
        if (delta == null || delta.isEmpty()) return;

        synchronized (streamLock) {
            if (!streaming) return;
            if (stopped) return;

            for (int i = 0; i < delta.length(); i++) {
                char c = delta.charAt(i);
                if (c == '\n') {
                    handleNewLine();
                } else {
                    lineBuf.append(c);
                    tryExtractSentenceFromLineBuf();
                }
            }
        }
    }

    /** Завершить поток (LLM закончил ответ): дожать остатки в очередь. */
    public void finishStream() {
        synchronized (streamLock) {
            if (!streaming) return;
            streaming = false;

            if (!inCodeBlock) {
                if (lineBuf.length() > 0) {
                    sentenceBuf.append(lineBuf);
                    lineBuf.setLength(0);
                }
                flushAllRemainingSentences();
            }
            inCodeBlock = false;
            lineBuf.setLength(0);
            sentenceBuf.setLength(0);
        }
    }

    // ============================================================
    //  Остановка
    // ============================================================

    /**
     * Немедленно остановить текущее произношение и очистить очередь.
     * Следующий вызов speak()/startStreaming() снова работает.
     */
    public void stop() {
        stopped = true;
        generation.incrementAndGet();

        queue.clear();

        Process p = currentProcess;
        if (p != null && p.isAlive()) {
            try {
                p.destroyForcibly();
            } catch (Exception ignored) {}
        }
        currentProcess = null;
        speaking = false;

        synchronized (streamLock) {
            streaming = false;
            inCodeBlock = false;
            lineBuf.setLength(0);
            sentenceBuf.setLength(0);
        }
    }

    // ============================================================
    //  Внутреннее: очередь и worker
    // ============================================================

    private void enqueue(SpeechTask task) {
        if (stopped) return;
        queue.offer(task);
    }

    private void workerLoop() {
        while (true) {
            SpeechTask task;
            try {
                task = queue.poll(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (task == null) {
                speaking = false;
                continue;
            }
            if (stopped) {
                // Очередь могла быть очищена при stop(), но на всякий случай
                if (task.onDone != null) task.onDone.run();
                continue;
            }
            speaking = true;
            try {
                String text = task.text;
                if (text != null && !text.isBlank()) {
                    runProcess(text);
                }
            } catch (Throwable t) {
                System.err.println("[Govorilka] error: " + t.getMessage());
            } finally {
                speaking = false;
                if (task.onDone != null) {
                    try { task.onDone.run(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private void runProcess(String text) {
        String exe = exePath;
        if (exe == null || exe.isBlank()) {
            System.err.println("[Govorilka] exePath не задан");
            return;
        }
        Path exeFile = Paths.get(exe);
        if (!Files.exists(exeFile)) {
            System.err.println("[Govorilka] exe не найден: " + exe);
            return;
        }
        if (stopped) return;

        List<String> cmd = new ArrayList<>();
        cmd.add(exe);
        cmd.add("-I"); // invisible mode
        if (voice != null && !voice.isBlank()) {
            cmd.add("-E");
            cmd.add(voice);
        }
        cmd.add("-s" + clamp(speed, 0, 100));
        cmd.add("-P" + clamp(pitch, 0, 100));
        cmd.add("-V" + clamp(volume, 0, 100));
        cmd.add(text);

        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);

            Process proc = pb.start();
            currentProcess = proc;

            try { proc.getOutputStream().close(); } catch (Exception ignored) {}

            Thread tOut = new Thread(() -> readAll(proc.getInputStream()), "govorilka-stdout");
            Thread tErr = new Thread(() -> readAll(proc.getErrorStream()), "govorilka-stderr");
            tOut.setDaemon(true);
            tErr.setDaemon(true);
            tOut.start();
            tErr.start();

            boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
            }
            try { tOut.join(1000); } catch (InterruptedException ignored) {}
            try { tErr.join(1000); } catch (InterruptedException ignored) {}

            currentProcess = null;

        } catch (Exception e) {
            if (!stopped) {
                System.err.println("[Govorilka] runProcess error: " + e.getMessage());
            }
            currentProcess = null;
        }
    }

    private void readAll(InputStream is) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, CONSOLE_CHARSET))) {
            while (r.readLine() != null) {
                // Поглощаем вывод, чтобы процесс не блокировался
            }
        } catch (Exception ignored) {}
    }

    // ============================================================
    //  Потоковый разбор markdown / предложений
    // ============================================================

    private void handleNewLine() {
        String line = lineBuf.toString();
        lineBuf.setLength(0);
        String trimmed = line.trim();

        if (trimmed.startsWith("```")) {
            if (!inCodeBlock) {
                // Начало блока кода — принудительно озвучиваем накопленное
                flushSentenceBuffer();
                inCodeBlock = true;
            } else {
                inCodeBlock = false;
            }
            return;
        }

        if (inCodeBlock) {
            return; // внутри кода — не озвучиваем
        }

        if (!line.isEmpty()) {
            sentenceBuf.append(line).append('\n');
            extractCompleteSentencesFromSentenceBuf();
        } else if (sentenceBuf.length() > 0) {
            // Пустая строка — разделитель абзацев; если в буфере что-то есть,
            // попробуем извлечь предложения
            extractCompleteSentencesFromSentenceBuf();
        }
    }

    private void tryExtractSentenceFromLineBuf() {
        if (inCodeBlock) return;
        if (lineBuf.length() == 0) return;

        String cur = lineBuf.toString();
        String trimmed = cur.trim();

        // Проверка на начало возможного fence ``` в начале строки
        if (trimmed.startsWith("```") || "```".startsWith(trimmed)) {
            if (cur.length() < 3 && trimmed.startsWith("`")) {
                // ждём ещё символы для определения ```
                return;
            }
        }
        // Если строка начинается с ` и ещё не дошло до ```, тоже ждём newline
        if (cur.startsWith("`") && cur.length() < 3 && "```".startsWith(cur.trim())) {
            return;
        }

        int idx = findSentenceEnd(cur);
        if (idx >= 0) {
            String sentence = cur.substring(0, idx + 1).trim();
            lineBuf.delete(0, idx + 1);
            while (lineBuf.length() > 0 && Character.isWhitespace(lineBuf.charAt(0))) {
                lineBuf.deleteCharAt(0);
            }
            if (!sentence.isEmpty()) {
                enqueue(new SpeechTask(sentence, null));
            }
            // Рекурсивно пробуем выделить ещё одно предложение из остатка
            tryExtractSentenceFromLineBuf();
        }
    }

    private void extractCompleteSentencesFromSentenceBuf() {
        if (sentenceBuf.length() == 0) return;
        while (true) {
            String s = sentenceBuf.toString();
            int idx = findSentenceEnd(s);
            if (idx < 0) break;
            String sentence = s.substring(0, idx + 1).trim();
            sentenceBuf.delete(0, idx + 1);
            while (sentenceBuf.length() > 0 && Character.isWhitespace(sentenceBuf.charAt(0))) {
                sentenceBuf.deleteCharAt(0);
            }
            if (!sentence.isEmpty()) {
                enqueue(new SpeechTask(sentence, null));
            }
        }
    }

    private void flushSentenceBuffer() {
        if (sentenceBuf.length() > 0) {
            String rest = sentenceBuf.toString().trim();
            sentenceBuf.setLength(0);
            if (!rest.isEmpty()) {
                List<String> sentences = splitIntoSentences(rest);
                for (String s : sentences) {
                    enqueue(new SpeechTask(s, null));
                }
            }
        }
        if (lineBuf.length() > 0) {
            String rest = lineBuf.toString().trim();
            lineBuf.setLength(0);
            if (!rest.isEmpty()) {
                List<String> sentences = splitIntoSentences(rest);
                for (String s : sentences) {
                    enqueue(new SpeechTask(s, null));
                }
            }
        }
    }

    private void flushAllRemainingSentences() {
        if (sentenceBuf.length() > 0) {
            String rest = sentenceBuf.toString().trim();
            sentenceBuf.setLength(0);
            if (!rest.isEmpty()) {
                List<String> sentences = splitIntoSentences(rest);
                for (String s : sentences) {
                    enqueue(new SpeechTask(s, null));
                }
            }
        }
    }

    /** Индекс первого завершающего знака предложения (`.`, `!`, `?`, `…`), или -1. */
    private static int findSentenceEnd(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                // Не считаем концом сокращения/числа с точкой внутри слова?
                // Для простоты: если за точкой не буква/цифра или это конец строки/пробел.
                if (i + 1 < s.length()) {
                    char next = s.charAt(i + 1);
                    if (Character.isLetterOrDigit(next)) {
                        continue; // например 3.14 или сокращение
                    }
                }
                return i;
            }
        }
        return -1;
    }

    // ============================================================
    //  Утилиты: вырезание блоков кода и разбиение на предложения
    // ============================================================

    /** Удалить из текста markdown-блоки кода ```...``` (включая содержимое). */
    public static String stripCodeBlocks(String text) {
        if (text == null || text.isEmpty()) return "";

        StringBuilder out = new StringBuilder();
        String[] lines = text.split("\n", -1);
        boolean inCode = false;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                inCode = !inCode;
                continue;
            }
            if (!inCode) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    /** Разбить текст на предложения (по `.`, `!`, `?`, `…` и переводам строк). */
    public static List<String> splitIntoSentences(String text) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isBlank()) return result;

        String[] lines = text.split("\n", -1);
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) continue;

            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                cur.append(c);
                boolean end = (c == '.' || c == '!' || c == '?' || c == '…');
                if (end) {
                    // Не разрываем числа с точкой (3.14)
                    if (i + 1 < t.length() && Character.isDigit(t.charAt(i + 1))
                            && i > 0 && Character.isDigit(t.charAt(i - 1))) {
                        continue;
                    }
                    String s = cur.toString().trim();
                    if (!s.isEmpty()) result.add(s);
                    cur.setLength(0);
                }
            }
            String rest = cur.toString().trim();
            if (!rest.isEmpty()) {
                // Если в строке нет знаков препинания — это может быть заголовок/короткая фраза
                result.add(rest);
            }
        }
        return result;
    }
}