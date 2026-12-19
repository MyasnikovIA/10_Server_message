package ru.miacomsoft.server.vk;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Работа с COM-портами Windows БЕЗ jSerialComm (чистый Java + reg/mode).
 *
 *  • getPorts() — перечисляет COM-порты через реестр Windows
 *    (HKLM\HARDWARE\DEVICEMAP\SERIALCOMM), fallback — PowerShell.
 *  • open(portName) — настраивает 9600 8N1 через `mode` и открывает порт
 *    через FileOutputStream("\\\\.\\COMx") / FileOutputStream("COMx")
 *    (fallback RandomAccessFile).
 *
 * Не требует нативных DLL, работает на любых JDK (включая AxiomJDK-26).
 */
public final class SerialPorts {

    public static final class Result {
        public final List<String> names;
        public final String error; // null = ок

        Result(List<String> names, String error) {
            this.names = names;
            this.error = error;
        }

        public boolean isOk() { return error == null; }
    }

    public static final class SerialConnection {
        private final String portName;
        private final OutputStream out;
        private final RandomAccessFile raf;

        SerialConnection(String portName, OutputStream out, RandomAccessFile raf) {
            this.portName = portName;
            this.out = out;
            this.raf = raf;
        }

        public String getPortName() { return portName; }

        public void write(byte b) throws IOException {
            if (out != null) {
                out.write(b & 0xFF);
                out.flush();
            } else if (raf != null) {
                raf.write(b & 0xFF);
            } else {
                throw new IOException("COM порт не открыт: " + portName);
            }
        }

        public void close() {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            try { if (raf != null) raf.close(); } catch (Exception ignored) {}
        }
    }

    private SerialPorts() {}

    /** Оставлено для совместимости — ничего не делает. */
    public static void configure() {
        // no-op: jSerialComm больше не используется
    }

    public static boolean isInitialized() { return true; }
    public static boolean isFailed()      { return false; }
    public static void reset() {}

    public static String describeError(Throwable t) {
        if (t == null) return "неизвестная ошибка";
        String m = t.getMessage();
        return (m == null || m.isEmpty()) ? t.toString() : m;
    }

    /**
     * Возвращает список COM-портов.
     */
    public static Result getPorts() {
        List<String> names = new ArrayList<>();

        // 1) Реестр Windows
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "reg", "query", "HKLM\\HARDWARE\\DEVICEMAP\\SERIALCOMM");
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                Pattern pat = Pattern.compile("COM\\d+", Pattern.CASE_INSENSITIVE);
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = pat.matcher(line);
                    if (m.find()) {
                        String name = m.group().toUpperCase();
                        if (!names.contains(name)) names.add(name);
                    }
                }
            }
            proc.waitFor(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {}

        // 2) Fallback: PowerShell .NET SerialPort
        if (names.isEmpty()) {
            try {
                ProcessBuilder pb = new ProcessBuilder(
                        "powershell", "-NoProfile", "-Command",
                        "[System.IO.Ports.SerialPort]::GetPortNames()");
                pb.redirectErrorStream(true);
                Process proc = pb.start();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        line = line.trim();
                        if (line.matches("(?i)COM\\d+")) {
                            String name = line.toUpperCase();
                            if (!names.contains(name)) names.add(name);
                        }
                    }
                }
                proc.waitFor(3, TimeUnit.SECONDS);
            } catch (Exception ignored) {}
        }

        // Сортировка COM1, COM2, ..., COM10
        names.sort((a, b) -> {
            int na = extractNumber(a);
            int nb = extractNumber(b);
            if (na != nb) return Integer.compare(na, nb);
            return a.compareTo(b);
        });

        return new Result(names, null);
    }

    private static int extractNumber(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D+", ""));
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * Настраивает baud/parity/data/stop через `mode` и открывает COM-порт
     * для записи байтов.
     */
    public static SerialConnection open(String portName) throws Exception {
        if (portName == null || portName.trim().isEmpty()) {
            throw new IllegalArgumentException("COM порт не выбран");
        }
        String p = portName.trim().toUpperCase();
        if (!p.startsWith("COM")) {
            throw new IllegalArgumentException("Некорректное имя COM порта: " + portName);
        }

        // Настраиваем 9600 8N1 (ESP8266 по умолчанию 9600). Ошибки игнорируем.
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "cmd", "/c", "mode", p, "BAUD=9600", "PARITY=N", "DATA=8", "STOP=1");
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            proc.waitFor(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {}

        String[] paths = new String[] {
                "\\\\.\\" + p,
                p
        };
        Exception lastEx = null;

        for (String path : paths) {
            try {
                FileOutputStream fos = new FileOutputStream(path);
                return new SerialConnection(p, fos, null);
            } catch (Exception e) {
                lastEx = e;
            }
            try {
                RandomAccessFile raf = new RandomAccessFile(path, "rw");
                return new SerialConnection(p, null, raf);
            } catch (Exception e) {
                lastEx = e;
            }
        }

        String msg = (lastEx != null && lastEx.getMessage() != null)
                ? lastEx.getMessage()
                : "неизвестная ошибка";
        throw new IOException(
                "Не удалось открыть " + p + ": " + msg +
                        ". Проверьте, что порт не занят (закройте Serial Monitor в Arduino IDE) " +
                        "и устройство подключено.", lastEx);
    }
}