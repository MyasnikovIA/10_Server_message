package ru.miacomsoft.server.vk;

import com.fazecast.jSerialComm.SerialPort;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;

/**
 * Виртуальная клавиатура: отправляет текст на ESP8266 → ATmega32U4
 * (эмуляция нажатий клавиш) через COM-порт или WiFi (TCP).
 *
 * Возможности:
 *   • печать текста с протоколом KeyCodes (раскладка, IDE-режим, «живой набор»);
 *   • пауза / продолжение / стоп;
 *   • дозапись: если печать идёт, новый текст добавляется в конец
 *     недочитанного на новой строке, ETA пересчитывается;
 *   • ETA (осталось мс), прогресс (отправлено/всего символов).
 *
 * Настройки задаются через updateConfig(...), сохраняются в TranscriptServer.
 */
public final class VirtualKeyboardService {

    public interface Listener {
        void onFinished();
        void onError(String message);
    }

    private static final long ATMEGA_CHAR_DELAY_MS = 50;
    private static final long LAYOUT_SWITCH_MS     = 600;
    private static final int  DEFAULT_TCP_TIMEOUT_MS = 5000;

    // ---- Настройки ----
    private volatile String  transportType = "COM";              // "COM" | "WIFI"
    private volatile String  comPort       = "";
    private volatile String  wifiIp        = "192.168.131.196";
    private volatile int     wifiPort      = 8200;
    private volatile int     speed         = 70;
    private volatile boolean homeAfterEnter = false;
    private volatile boolean ideMode        = false;
    private volatile boolean humanTyping    = false;

    private volatile Listener listener;

    // ---- Состояние ----
    private final Object lock = new Object();
    private final StringBuilder pending = new StringBuilder();
    private int currentIndex = 0;
    private long[] humanDelays = null;
    private long[] cumulativeMs = null;
    private int planStartIndex = 0;
    private boolean running = false;
    private boolean paused = false;
    private boolean shutdown = false;

    // ---- Состояние раскладки/IDE ----
    private boolean stateIsEnglish = true;
    private final Deque<Character> stateStack = new ArrayDeque<>();
    private char statePrevChar = 0;

    private final Random random = new Random();
    private final Thread worker;
    private Transport transport;

    public VirtualKeyboardService() {
        worker = new Thread(this::workerLoop, "vk-worker");
        worker.setDaemon(true);
        worker.start();
    }

    // ============================================================
    //  Настройки
    // ============================================================

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void updateConfig(String transportType,
                             String comPort,
                             String wifiIp,
                             int wifiPort,
                             int speed,
                             boolean homeAfterEnter,
                             boolean ideMode,
                             boolean humanTyping) {
        synchronized (lock) {
            if (transportType != null) this.transportType = transportType;
            if (comPort != null)       this.comPort = comPort;
            if (wifiIp != null)        this.wifiIp = wifiIp;
            if (wifiPort > 0)          this.wifiPort = wifiPort;
            this.speed = Math.max(1, Math.min(1000, speed));
            this.homeAfterEnter = homeAfterEnter;
            this.ideMode = ideMode;
            this.humanTyping = humanTyping;
        }
    }

    public String  getTransportType()  { return transportType; }
    public String  getComPort()        { return comPort; }
    public String  getWifiIp()         { return wifiIp; }
    public int     getWifiPort()       { return wifiPort; }
    public int     getSpeed()          { return speed; }
    public boolean isHomeAfterEnter()  { return homeAfterEnter; }
    public boolean isIdeMode()         { return ideMode; }
    public boolean isHumanTyping()     { return humanTyping; }

    // ============================================================
    //  Публичное API печати
    // ============================================================

    /**
     * Отправить текст на печать.
     * Если печать уже идёт — текст добавляется в конец недочитанного на новой строке.
     */
    public void submit(String text) {
        if (text == null) return;
        String prepared = prepareMessage(text);
        if (prepared.isEmpty()) return;

        synchronized (lock) {
            if (!running) {
                pending.setLength(0);
                pending.append(prepared);
                currentIndex = 0;
                planStartIndex = 0;
                stateIsEnglish = true;
                stateStack.clear();
                statePrevChar = 0;

                humanDelays = humanTyping
                        ? generateHumanDelays(prepared.length())
                        : null;

                recalcPlan();
                running = true;
                paused = false;
                lock.notifyAll();
            } else {
                pending.append("\n").append(prepared);
                if (humanTyping) {
                    extendHumanDelays(1 + prepared.length());
                }
                recalcPlan();
                lock.notifyAll();
            }
        }
    }

    public void pause() {
        synchronized (lock) {
            if (running && !paused) {
                paused = true;
                lock.notifyAll();
            }
        }
    }

    public void resume() {
        synchronized (lock) {
            if (paused) {
                paused = false;
                lock.notifyAll();
            }
        }
    }

    public void stop() {
        synchronized (lock) {
            running = false;
            paused = false;
            pending.setLength(0);
            currentIndex = 0;
            planStartIndex = 0;
            cumulativeMs = null;
            humanDelays = null;
            lock.notifyAll();
        }
    }

    public void shutdown() {
        synchronized (lock) {
            shutdown = true;
            running = false;
            paused = false;
            lock.notifyAll();
        }
    }

    public boolean isRunning() {
        synchronized (lock) { return running; }
    }

    public boolean isPaused() {
        synchronized (lock) { return paused; }
    }

    public int getTotalChars() {
        synchronized (lock) { return pending.length(); }
    }

    public int getSentChars() {
        synchronized (lock) { return currentIndex; }
    }

    public long getRemainingMs() {
        synchronized (lock) {
            if (!running || cumulativeMs == null) return 0;
            int last = cumulativeMs.length - 1;
            int idx = currentIndex - planStartIndex;
            if (idx < 0) idx = 0;
            if (idx > last) idx = last;
            return cumulativeMs[last] - cumulativeMs[idx];
        }
    }

    // ============================================================
    //  Worker
    // ============================================================

    private void workerLoop() {
        while (true) {
            synchronized (lock) {
                while (!running && !shutdown) {
                    try { lock.wait(); } catch (InterruptedException e) { return; }
                }
                if (shutdown) return;
            }

            // Открытие транспорта
            try {
                transport = createTransport();
                transport.open();
            } catch (Exception e) {
                synchronized (lock) {
                    running = false;
                    paused = false;
                    pending.setLength(0);
                    currentIndex = 0;
                    planStartIndex = 0;
                    cumulativeMs = null;
                }
                notifyError("Не удалось открыть транспорт: " + e.getMessage());
                continue;
            }

            try {
                printLoop();
            } catch (Exception e) {
                notifyError("Ошибка печати: " + e.getMessage());
            } finally {
                synchronized (lock) {
                    running = false;
                    paused = false;
                    pending.setLength(0);
                    currentIndex = 0;
                    planStartIndex = 0;
                    cumulativeMs = null;
                    humanDelays = null;
                }
                try { transport.close(); } catch (Exception ignored) {}
                transport = null;
                notifyFinished();
            }
        }
    }

    private void printLoop() throws Exception {
        while (true) {
            synchronized (lock) {
                while (running && paused) {
                    try { lock.wait(100); } catch (InterruptedException e) { return; }
                }
                if (!running) return;
                if (currentIndex >= pending.length()) return;

                char c = pending.charAt(currentIndex);
                long byteMs = Math.max(speed, ATMEGA_CHAR_DELAY_MS);

                // ---- Перевод строки ----
                if (c == '\n') {
                    transport.write((byte) KeyCodes.HOME);
                    Thread.sleep(byteMs);
                    if (homeAfterEnter) {
                        transport.write((byte) KeyCodes.HOME_KEY);
                        Thread.sleep(byteMs);
                    }
                    if (humanTyping && humanDelays != null
                            && currentIndex < humanDelays.length) {
                        Thread.sleep(humanDelays[currentIndex]);
                    }
                    statePrevChar = c;
                    currentIndex++;
                    continue;
                }

                boolean cyr = KeyCodes.isCyrillic(c);

                // ---- Переключение раскладки ----
                if (cyr) {
                    if (stateIsEnglish) {
                        Thread.sleep(200);
                        transport.write((byte) KeyCodes.CAPS_LOCK);
                        Thread.sleep(400);
                        stateIsEnglish = false;
                    }
                } else {
                    if (!stateIsEnglish && needsEnglishLayout(c)) {
                        Thread.sleep(200);
                        transport.write((byte) KeyCodes.CAPS_LOCK);
                        Thread.sleep(400);
                        stateIsEnglish = true;
                    }
                }

                // ---- IDE-режим ----
                boolean skippedByIde = false;
                if (ideMode && !cyr) {
                    boolean escaped = (statePrevChar == '\\');
                    if (!escaped) {
                        if (isQuote(c)) {
                            if (!stateStack.isEmpty() && stateStack.peek() == c) {
                                stateStack.pop();
                                skippedByIde = true;
                            } else {
                                stateStack.push(c);
                            }
                        } else if (isOpeningBracket(c)) {
                            stateStack.push(closingFor(c));
                        } else if (isClosingBracket(c)) {
                            if (!stateStack.isEmpty() && stateStack.peek() == c) {
                                stateStack.pop();
                                skippedByIde = true;
                            }
                        }
                    }
                }

                if (skippedByIde) {
                    transport.write((byte) KeyCodes.LEFT_ARROW);
                    Thread.sleep(byteMs);
                } else if (cyr) {
                    Integer code = KeyCodes.KEY_CODES_RUS.get(c);
                    if (code != null) {
                        transport.write((byte) (code & 0xFF));
                        Thread.sleep(byteMs);
                    }
                } else {
                    if (c <= 255) {
                        transport.write((byte) (c & 0xFF));
                        Thread.sleep(byteMs);
                    }
                }

                if (humanTyping && humanDelays != null
                        && currentIndex < humanDelays.length) {
                    Thread.sleep(humanDelays[currentIndex]);
                }

                statePrevChar = c;
                currentIndex++;
            }
        }
    }

    // ============================================================
    //  План (ETA)
    // ============================================================

    private void recalcPlan() {
        planStartIndex = currentIndex;
        int len = pending.length() - currentIndex;
        if (len <= 0) {
            cumulativeMs = new long[1];
            return;
        }
        cumulativeMs = new long[len + 1];

        long byteMs = Math.max(speed, ATMEGA_CHAR_DELAY_MS);

        boolean isEng = stateIsEnglish;
        Deque<Character> stack = new ArrayDeque<>(stateStack);
        char prev = statePrevChar;
        long total = 0;

        for (int i = currentIndex; i < pending.length(); i++) {
            char c = pending.charAt(i);
            long step = 0;

            if (c == '\n') {
                step += byteMs;
                if (homeAfterEnter) step += byteMs;
                if (humanTyping && humanDelays != null && i < humanDelays.length) {
                    step += humanDelays[i];
                }
                prev = c;
                total += step;
                cumulativeMs[i - currentIndex + 1] = total;
                continue;
            }

            boolean cyr = KeyCodes.isCyrillic(c);
            if (cyr) {
                if (isEng) {
                    step += LAYOUT_SWITCH_MS + byteMs;
                    isEng = false;
                }
            } else {
                if (!isEng && needsEnglishLayout(c)) {
                    step += LAYOUT_SWITCH_MS + byteMs;
                    isEng = true;
                }
            }

            boolean skippedByIde = false;
            if (ideMode && !cyr) {
                boolean escaped = (prev == '\\');
                if (!escaped) {
                    if (isQuote(c)) {
                        if (!stack.isEmpty() && stack.peek() == c) {
                            stack.pop();
                            skippedByIde = true;
                        } else {
                            stack.push(c);
                        }
                    } else if (isOpeningBracket(c)) {
                        stack.push(closingFor(c));
                    } else if (isClosingBracket(c)) {
                        if (!stack.isEmpty() && stack.peek() == c) {
                            stack.pop();
                            skippedByIde = true;
                        }
                    }
                }
            }

            if (skippedByIde) {
                step += byteMs;
                prev = c;
                if (humanTyping && humanDelays != null && i < humanDelays.length) {
                    step += humanDelays[i];
                }
                total += step;
                cumulativeMs[i - currentIndex + 1] = total;
                continue;
            }

            if (cyr) {
                if (KeyCodes.KEY_CODES_RUS.get(c) != null) step += byteMs;
                prev = c;
                if (humanTyping && humanDelays != null && i < humanDelays.length) {
                    step += humanDelays[i];
                }
            } else {
                if (c <= 255) {
                    step += byteMs;
                    prev = c;
                    if (humanTyping && humanDelays != null && i < humanDelays.length) {
                        step += humanDelays[i];
                    }
                } else {
                    prev = c;
                }
            }

            total += step;
            cumulativeMs[i - currentIndex + 1] = total;
        }
    }

    // ============================================================
    //  Человеческие задержки
    // ============================================================

    private long[] generateHumanDelays(int count) {
        long[] arr = new long[count];
        for (int i = 0; i < count; i++) {
            long d = 20 + random.nextInt(60);
            if (random.nextInt(100) < 10) {
                d += 150 + random.nextInt(250);
            }
            arr[i] = d;
        }
        return arr;
    }

    private void extendHumanDelays(int added) {
        if (humanDelays == null) return;
        int oldLen = humanDelays.length;
        long[] newArr = new long[oldLen + added];
        System.arraycopy(humanDelays, 0, newArr, 0, oldLen);
        for (int i = oldLen; i < newArr.length; i++) {
            long d = 20 + random.nextInt(60);
            if (random.nextInt(100) < 10) {
                d += 150 + random.nextInt(250);
            }
            newArr[i] = d;
        }
        humanDelays = newArr;
    }

    // ============================================================
    //  Вспомогательное
    // ============================================================

    private static String prepareMessage(String message) {
        if (message == null) return "";
        return message
                .replaceAll("[\\p{C}&&[^\n\t]]", "")
                .replace("\t", "    ");
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'' || c == '`';
    }

    private static boolean isOpeningBracket(char c) {
        return c == '(' || c == '[' || c == '{';
    }

    private static boolean isClosingBracket(char c) {
        return c == ')' || c == ']' || c == '}';
    }

    private static char closingFor(char opening) {
        switch (opening) {
            case '(': return ')';
            case '[': return ']';
            case '{': return '}';
            default:  return opening;
        }
    }

    private static boolean needsEnglishLayout(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
        String punct = "[]\\;',./~@#$^&|_`{}:<>?\"";
        return punct.indexOf(c) >= 0;
    }

    private void notifyFinished() {
        Listener l = listener;
        if (l != null) {
            try { l.onFinished(); } catch (Throwable ignored) {}
        }
    }

    private void notifyError(String message) {
        Listener l = listener;
        if (l != null) {
            try { l.onError(message); } catch (Throwable ignored) {}
        }
    }

    // ============================================================
    //  Транспорт
    // ============================================================

    private Transport createTransport() throws Exception {
        String type = transportType;
        if ("WIFI".equalsIgnoreCase(type)) {
            return new WifiTransport(wifiIp, wifiPort);
        }
        if (comPort == null || comPort.isEmpty()) {
            throw new IllegalStateException("COM порт не выбран");
        }
        return new SerialTransport(comPort);
    }

    private interface Transport {
        void open() throws Exception;
        void close() throws Exception;
        void write(byte b) throws Exception;
    }

    private static final class SerialTransport implements Transport {
        private final String portName;
        private SerialPort port;

        SerialTransport(String portName) {
            this.portName = portName;
        }

        @Override
        public void open() {
            port = SerialPort.getCommPort(portName);
            if (!port.openPort()) {
                throw new IllegalStateException("Не удалось открыть COM порт: " + portName);
            }
            port.setComPortParameters(9600, 8, 1, 0);
        }

        @Override
        public void close() {
            if (port != null && port.isOpen()) port.closePort();
        }

        @Override
        public void write(byte b) {
            if (port == null || !port.isOpen()) {
                throw new IllegalStateException("COM порт закрыт");
            }
            int written = port.writeBytes(new byte[]{b}, 1);
            if (written != 1) {
                throw new IllegalStateException(
                        "Ошибка записи в COM порт (байт=" + (b & 0xFF)
                                + ", записано=" + written + ")");
            }
        }
    }

    private static final class WifiTransport implements Transport {
        private final String host;
        private final int port;
        private Socket socket;
        private OutputStream out;

        WifiTransport(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override
        public void open() throws Exception {
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(host, port), DEFAULT_TCP_TIMEOUT_MS);
            out = socket.getOutputStream();
        }

        @Override
        public void close() throws Exception {
            try { if (out != null)    out.close();    } catch (Exception ignored) {}
            try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        }

        @Override
        public void write(byte b) throws Exception {
            if (out == null) throw new IllegalStateException("Нет соединения");
            out.write(b);
            out.flush();
        }
    }
}