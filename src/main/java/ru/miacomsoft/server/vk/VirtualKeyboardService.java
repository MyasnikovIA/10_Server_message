package ru.miacomsoft.server.vk;

import com.fazecast.jSerialComm.SerialPort;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;

/**
 * Виртуальная клавиатура: неблокирующая отправка текста на ESP8266 → ATmega32U4
 * через COM-порт или WiFi (TCP).
 *
 * I/O и Thread.sleep() выполняются ВНЕ synchronized-блока, поэтому EDT
 * не замирает во время печати.
 *
 * Раскладка:
 *   • перед началом передачи сервис считает раскладку латинской
 *     (гарантируется тем, что в конце предыдущей передачи мы вернули
 *     латиницу, см. finally в workerLoop);
 *   • при появлении кириллицы сервис отправляет CAPS_LOCK (Alt+Shift
 *     на стороне ATmega) и переходит в русскую раскладку;
 *   • при появлении латинских символов / пунктуации, требующей
 *     латиницы, — возвращает латиницу;
 *   • после окончания или остановки передачи, если раскладка осталась
 *     русской, сервис отправляет CAPS_LOCK и возвращает латиницу.
 */
public final class VirtualKeyboardService {

    public interface Listener {
        void onFinished();
        void onError(String message);
    }

    private static final long ATMEGA_CHAR_DELAY_MS = 50;
    private static final int  DEFAULT_TCP_TIMEOUT_MS = 5000;

    // ---- Настройки ----
    private volatile String  transportType = "COM";
    private volatile String  comPort       = "";
    private volatile String  wifiIp        = "192.168.131.196";
    private volatile int     wifiPort      = 8200;
    private volatile int     speed         = 70;
    private volatile boolean homeAfterEnter = false;
    private volatile boolean ideMode        = false;
    private volatile boolean humanTyping    = false;

    private volatile Listener listener;

    // ---- Последняя ошибка (для отображения в окне ВК) ----
    private volatile String lastError = null;

    // ---- Состояние (все обращения — под lock) ----
    private final Object lock = new Object();
    private final StringBuilder pending = new StringBuilder();
    private int currentIndex = 0;
    private long[] humanDelays = null;
    private long[] cumulativeMs = null;
    private int planStartIndex = 0;
    private boolean running = false;
    private boolean paused = false;
    private boolean shutdown = false;
    private boolean needsPlanRecalc = false;

    // ---- Состояние раскладки/IDE (только worker меняет, под lock) ----
    private boolean stateIsEnglish = true;
    private final Deque<Character> stateStack = new ArrayDeque<>();
    private char statePrevChar = 0;

    private final Random random = new Random();
    private final Thread worker;
    private Transport transport;

    private interface VkAction {
        void run() throws Exception;
    }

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

            int     newSpeed  = Math.max(1, Math.min(1000, speed));
            boolean newHome   = homeAfterEnter;
            boolean newIde    = ideMode;
            boolean newHuman  = humanTyping;

            boolean paramsChanged =
                    (this.speed != newSpeed)
                            || (this.homeAfterEnter != newHome)
                            || (this.ideMode != newIde)
                            || (this.humanTyping != newHuman);

            this.speed = newSpeed;
            this.homeAfterEnter = newHome;
            this.ideMode = newIde;
            this.humanTyping = newHuman;

            if (!paramsChanged) return;
            if (!running || !paused) return;

            if (this.humanTyping) {
                if (humanDelays == null || humanDelays.length < pending.length()) {
                    humanDelays = generateHumanDelays(pending.length());
                }
            } else {
                humanDelays = null;
            }

            needsPlanRecalc = true;
            recalcPlan();
            needsPlanRecalc = false;

            lock.notifyAll();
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

    public String getLastError() { return lastError; }

    // ============================================================
    //  Публичное API печати
    // ============================================================

    public static String prepareText(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\t') {
                sb.append("    ");
            } else if (c == '\n') {
                sb.append('\n');
            } else if (c >= 32 && c != 127) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public void submit(String text) {
        if (text == null) return;
        String prepared = prepareText(text);
        if (prepared.isEmpty()) return;

        synchronized (lock) {
            lastError = null;

            if (!running) {
                pending.setLength(0);
                pending.append(prepared);
                currentIndex = 0;
                planStartIndex = 0;
                // Считаем, что перед началом передачи раскладка латинская
                // (гарантируется finally-блоком предыдущей передачи).
                stateIsEnglish = true;
                stateStack.clear();
                statePrevChar = 0;
                humanDelays = humanTyping ? generateHumanDelays(prepared.length()) : null;
                cumulativeMs = null;
                needsPlanRecalc = true;
                running = true;
                paused = false;
            } else {
                pending.append("\n").append(prepared);
                if (humanTyping) extendHumanDelays(1 + prepared.length());
                needsPlanRecalc = true;
            }
            lock.notifyAll();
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
            needsPlanRecalc = false;
            lastError = null;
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

    public boolean isRunning() { synchronized (lock) { return running; } }
    public boolean isPaused()  { synchronized (lock) { return paused; } }
    public int getTotalChars() { synchronized (lock) { return pending.length(); } }
    public int getSentChars()  { synchronized (lock) { return currentIndex; } }

    public String getSentPrefix() {
        synchronized (lock) {
            int len = Math.min(currentIndex, pending.length());
            return pending.substring(0, len);
        }
    }

    public String getUnsentSuffix() {
        synchronized (lock) {
            int len = Math.min(currentIndex, pending.length());
            return pending.substring(len);
        }
    }

    public void replaceUnsent(String newUnsent) {
        if (newUnsent == null) return;
        String prepared = prepareText(newUnsent);
        synchronized (lock) {
            if (!running) return;
            int prefixLen = Math.min(currentIndex, pending.length());
            String prefix = pending.substring(0, prefixLen);
            pending.setLength(0);
            pending.append(prefix).append(prepared);
            if (humanTyping) {
                humanDelays = generateHumanDelays(pending.length());
            }
            recalcPlan();
            needsPlanRecalc = false;
            lock.notifyAll();
        }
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
                    needsPlanRecalc = false;
                    lastError = "Не удалось открыть транспорт: " + e.getMessage();
                }
                notifyError("Не удалось открыть транспорт: " + e.getMessage());
                continue;
            }

            try {
                printLoop();
            } catch (Exception e) {
                synchronized (lock) {
                    lastError = "Ошибка печати: " + e.getMessage();
                }
                notifyError("Ошибка печати: " + e.getMessage());
            } finally {
                // ============================================================
                //  Возврат раскладки на латиницу.
                //  Если печать закончилась (нормально, по stop() или из-за
                //  ошибки), а раскладка осталась русской — переключаем
                //  обратно на латиницу ДО закрытия транспорта.
                //  Это гарантирует, что следующая передача начнётся с
                //  латинской раскладки (submit() сбрасывает stateIsEnglish=true,
                //  что теперь согласовано с физическим состоянием).
                // ============================================================
                Transport t = transport;
                boolean needSwitch = false;
                synchronized (lock) {
                    if (!stateIsEnglish) {
                        needSwitch = true;
                        stateIsEnglish = true;
                    }
                }
                if (needSwitch && t != null) {
                    try {
                        t.write((byte) KeyCodes.CAPS_LOCK);
                    } catch (Exception ignored) {}
                }

                synchronized (lock) {
                    running = false;
                    paused = false;
                    pending.setLength(0);
                    currentIndex = 0;
                    planStartIndex = 0;
                    cumulativeMs = null;
                    humanDelays = null;
                    needsPlanRecalc = false;
                }
                try { if (t != null) t.close(); } catch (Exception ignored) {}
                transport = null;
                notifyFinished();
            }
        }
    }

    private void printLoop() throws Exception {
        final Transport t = transport;

        while (true) {
            List<VkAction> actions;

            synchronized (lock) {
                while (running && paused) {
                    try { lock.wait(100); } catch (InterruptedException e) { return; }
                }
                if (!running) return;

                if (needsPlanRecalc) {
                    recalcPlan();
                    needsPlanRecalc = false;
                }

                if (currentIndex >= pending.length()) return;

                final int idx = currentIndex;
                final char c = pending.charAt(idx);
                final long byteMs = Math.max(speed, ATMEGA_CHAR_DELAY_MS);
                final boolean doHomeAfterEnter = homeAfterEnter;
                final boolean doIdeMode = ideMode;
                final boolean doHumanTyping = humanTyping;
                final long humanDelay = (doHumanTyping && humanDelays != null && idx < humanDelays.length)
                        ? humanDelays[idx] : 0;

                actions = new ArrayList<>();

                if (c == '\n') {
                    actions.add(() -> t.write((byte) KeyCodes.HOME));
                    actions.add(() -> Thread.sleep(byteMs));
                    if (doHomeAfterEnter) {
                        actions.add(() -> t.write((byte) KeyCodes.HOME_KEY));
                        actions.add(() -> Thread.sleep(byteMs));
                    }
                    if (doHumanTyping) actions.add(() -> Thread.sleep(humanDelay));
                    statePrevChar = c;
                } else {
                    boolean cyr = KeyCodes.isCyrillic(c);

                    if (cyr) {
                        if (stateIsEnglish) {
                            actions.add(() -> Thread.sleep(200));
                            actions.add(() -> t.write((byte) KeyCodes.CAPS_LOCK));
                            actions.add(() -> Thread.sleep(400));
                            stateIsEnglish = false;
                        }
                    } else {
                        if (!stateIsEnglish && needsEnglishLayout(c)) {
                            actions.add(() -> Thread.sleep(200));
                            actions.add(() -> t.write((byte) KeyCodes.CAPS_LOCK));
                            actions.add(() -> Thread.sleep(400));
                            stateIsEnglish = true;
                        }
                    }

                    boolean skippedByIde = false;
                    if (doIdeMode && !cyr) {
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
                        actions.add(() -> t.write((byte) KeyCodes.LEFT_ARROW));
                        actions.add(() -> Thread.sleep(byteMs));
                    } else if (cyr) {
                        Integer code = KeyCodes.KEY_CODES_RUS.get(c);
                        if (code != null) {
                            final byte b = (byte)(code & 0xFF);
                            actions.add(() -> t.write(b));
                            actions.add(() -> Thread.sleep(byteMs));
                        }
                    } else {
                        if (c <= 255) {
                            final byte b = (byte) c;
                            actions.add(() -> t.write(b));
                            actions.add(() -> Thread.sleep(byteMs));
                        }
                    }

                    if (doHumanTyping) actions.add(() -> Thread.sleep(humanDelay));
                    statePrevChar = c;
                }

                currentIndex = idx + 1;
            }

            for (VkAction a : actions) {
                a.run();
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
        long[] cum = new long[len + 1];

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
                cum[i - currentIndex + 1] = total;
                continue;
            }

            boolean cyr = KeyCodes.isCyrillic(c);
            if (cyr) {
                if (isEng) { step += 600 + byteMs; isEng = false; }
            } else {
                if (!isEng && needsEnglishLayout(c)) { step += 600 + byteMs; isEng = true; }
            }

            boolean skippedByIde = false;
            if (ideMode && !cyr) {
                boolean escaped = (prev == '\\');
                if (!escaped) {
                    if (isQuote(c)) {
                        if (!stack.isEmpty() && stack.peek() == c) { stack.pop(); skippedByIde = true; }
                        else stack.push(c);
                    } else if (isOpeningBracket(c)) stack.push(closingFor(c));
                    else if (isClosingBracket(c)) {
                        if (!stack.isEmpty() && stack.peek() == c) { stack.pop(); skippedByIde = true; }
                    }
                }
            }

            if (skippedByIde) {
                step += byteMs;
                prev = c;
                if (humanTyping && humanDelays != null && i < humanDelays.length) step += humanDelays[i];
                total += step;
                cum[i - currentIndex + 1] = total;
                continue;
            }

            if (cyr) {
                if (KeyCodes.KEY_CODES_RUS.get(c) != null) step += byteMs;
                prev = c;
                if (humanTyping && humanDelays != null && i < humanDelays.length) step += humanDelays[i];
            } else {
                if (c <= 255) {
                    step += byteMs;
                    prev = c;
                    if (humanTyping && humanDelays != null && i < humanDelays.length) step += humanDelays[i];
                } else {
                    prev = c;
                }
            }

            total += step;
            cum[i - currentIndex + 1] = total;
        }
        cumulativeMs = cum;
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

    private static boolean isQuote(char c) { return c == '"' || c == '\'' || c == '`'; }
    private static boolean isOpeningBracket(char c) { return c == '(' || c == '[' || c == '{'; }
    private static boolean isClosingBracket(char c) { return c == ')' || c == ']' || c == '}'; }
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
        if (l != null) { try { l.onFinished(); } catch (Throwable ignored) {} }
    }
    private void notifyError(String message) {
        Listener l = listener;
        if (l != null) { try { l.onError(message); } catch (Throwable ignored) {} }
    }

    // ============================================================
    //  Транспорт
    // ============================================================

    private Transport createTransport() throws Exception {
        if ("WIFI".equalsIgnoreCase(transportType)) {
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
        SerialTransport(String portName) { this.portName = portName; }
        @Override public void open() {
            port = SerialPort.getCommPort(portName);
            if (!port.openPort()) throw new IllegalStateException("Не удалось открыть COM порт: " + portName);
            port.setComPortParameters(9600, 8, 1, 0);
        }
        @Override public void close() { if (port != null && port.isOpen()) port.closePort(); }
        @Override public void write(byte b) {
            if (port == null || !port.isOpen()) throw new IllegalStateException("COM порт закрыт");
            int written = port.writeBytes(new byte[]{b}, 1);
            if (written != 1) throw new IllegalStateException("Ошибка записи в COM порт");
        }
    }

    private static final class WifiTransport implements Transport {
        private final String host; private final int port;
        private Socket socket; private OutputStream out;
        WifiTransport(String host, int port) { this.host = host; this.port = port; }
        @Override public void open() throws Exception {
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(host, port), DEFAULT_TCP_TIMEOUT_MS);
            out = socket.getOutputStream();
        }
        @Override public void close() throws Exception {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        }
        @Override public void write(byte b) throws Exception {
            if (out == null) throw new IllegalStateException("Нет соединения");
            out.write(b);
            out.flush();
        }
    }
}