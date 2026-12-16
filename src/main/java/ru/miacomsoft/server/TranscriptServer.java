package ru.miacomsoft.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONObject;
import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class TranscriptServer {
    private static final int PORT = 8080;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Path LLM_CONFIG_PATH = Paths.get("llm_config.json");

    private HttpServer server;
    private Map<String, ClientSession> clients;
    private ServerGUI gui;

    // ---- Настройки Ollama ----
    private volatile String ollamaUrl = "http://localhost:11434";
    private volatile String ollamaModel = "qwen2.5:3b";
    private volatile String ollamaSystemPrompt =
            "Ты — корректор текста, полученного после распознавания речи (ASR). "
                    + "Исправь ошибки распознавания, пунктуацию и регистр. "
                    + "Не меняй смысл, не добавляй ничего от себя. Верни только итоговый текст.";
    private volatile boolean ollamaKeepAlive = false;

    // ---- Слушатели новых финальных записей ----
    public interface FinalEntryListener {
        void onFinalEntry(String clientName, TranscriptEntry entry);
    }

    private final List<FinalEntryListener> finalEntryListeners = new CopyOnWriteArrayList<>();

    public TranscriptServer() {
        this.clients = new ConcurrentHashMap<>();
        loadLlmConfig();
    }

    public void addFinalEntryListener(FinalEntryListener listener) {
        if (listener != null) finalEntryListeners.add(listener);
    }

    public void removeFinalEntryListener(FinalEntryListener listener) {
        finalEntryListeners.remove(listener);
    }

    private void notifyFinalEntry(String clientName, TranscriptEntry entry) {
        for (FinalEntryListener l : finalEntryListeners) {
            try { l.onFinalEntry(clientName, entry); } catch (Throwable ignored) {}
        }
    }

    // ============================================================
    //  Ollama config
    // ============================================================

    public String getOllamaUrl() { return ollamaUrl; }
    public String getOllamaModel() { return ollamaModel; }
    public String getOllamaSystemPrompt() { return ollamaSystemPrompt; }
    public boolean isOllamaKeepAlive() { return ollamaKeepAlive; }

    public void setOllamaConfig(String url, String model, String systemPrompt) {
        setOllamaConfig(url, model, systemPrompt, this.ollamaKeepAlive);
    }

    public void setOllamaConfig(String url, String model, String systemPrompt, boolean keepAlive) {
        if (url != null && !url.trim().isEmpty()) this.ollamaUrl = url.trim();
        if (model != null && !model.trim().isEmpty()) this.ollamaModel = model.trim();
        if (systemPrompt != null) this.ollamaSystemPrompt = systemPrompt;
        this.ollamaKeepAlive = keepAlive;
        saveLlmConfig();
    }

    private void loadLlmConfig() {
        if (!Files.exists(LLM_CONFIG_PATH)) return;
        try {
            String raw = Files.readString(LLM_CONFIG_PATH, StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            ollamaUrl = obj.optString("ollamaUrl", ollamaUrl);
            ollamaModel = obj.optString("ollamaModel", ollamaModel);
            ollamaSystemPrompt = obj.optString("ollamaSystemPrompt", ollamaSystemPrompt);
            ollamaKeepAlive = obj.optBoolean("ollamaKeepAlive", ollamaKeepAlive);
        } catch (Exception e) {
            System.err.println("Ошибка загрузки llm_config.json: " + e.getMessage());
        }
    }

    private void saveLlmConfig() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("ollamaUrl", ollamaUrl);
            obj.put("ollamaModel", ollamaModel);
            obj.put("ollamaSystemPrompt", ollamaSystemPrompt);
            obj.put("ollamaKeepAlive", ollamaKeepAlive);
            Files.writeString(LLM_CONFIG_PATH, obj.toString(2), StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("Ошибка сохранения llm_config.json: " + e.getMessage());
        }
    }

    // ============================================================
    //  Жизненный цикл
    // ============================================================

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/", new TranscriptHandler());
        server.setExecutor(null);
        server.start();

        System.out.println("Сервер запущен на порту " + PORT);
        System.out.println("Ожидание подключений...");

        gui = new ServerGUI(this);
        gui.setVisible(true);
    }

    public void stop() {
        if (server != null) server.stop(0);
        if (gui != null) gui.dispose();
    }

    public Map<String, ClientSession> getClients() { return clients; }
    public ClientSession getClient(String clientName) { return clients.get(clientName); }

    public void clearClient(String clientName) {
        ClientSession session = clients.get(clientName);
        if (session != null) {
            session.clearEntries();
            gui.updateClientPanel(clientName);
        }
    }

    public void clearAllClients() {
        for (ClientSession session : clients.values()) {
            session.clearEntries();
        }
        gui.refreshAllPanels();
    }

    /**
     * Уведомить GUI, что текст записи изменился (перефразирование/объединение).
     * ClientPanel перечитает session и перерисует текст.
     */
    public void notifyEntryChanged(String clientName) {
        if (clientName == null) return;
        if (gui != null) gui.updateClientPanel(clientName);
    }

    /**
     * Удалить одну запись из сессии клиента (кнопка ✕ в LlmPanel и «Удалить все»).
     */
    public void removeEntry(String clientName, TranscriptEntry entry) {
        if (clientName == null || entry == null) return;
        ClientSession session = clients.get(clientName);
        if (session == null) return;

        session.removeEntry(entry);
        if (gui != null) {
            gui.updateClientPanel(clientName);
        }
    }

    /**
     * Все финальные записи всех клиентов в хронологическом порядке.
     */
    public List<ChronologicalEntry> getAllClientsEntriesChronological() {
        List<ChronologicalEntry> result = new ArrayList<>();
        for (Map.Entry<String, ClientSession> e : clients.entrySet()) {
            String clientName = e.getKey();
            for (TranscriptEntry entry : e.getValue().getEntries()) {
                if (!entry.isPartial()) {
                    result.add(new ChronologicalEntry(clientName, entry));
                }
            }
        }
        result.sort(Comparator.comparingLong(ce -> ce.entry.getCreatedAtMillis()));
        return result;
    }

    public static final class ChronologicalEntry {
        public final String clientName;
        public final TranscriptEntry entry;

        public ChronologicalEntry(String clientName, TranscriptEntry entry) {
            this.clientName = clientName;
            this.entry = entry;
        }
    }

    // ============================================================
    //  HTTP Handler
    // ============================================================

    private class TranscriptHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();
            if (!"POST".equalsIgnoreCase(method)) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            StringBuilder requestBody = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    requestBody.append(line);
                }
            }

            String message = requestBody.toString();
            String decodedMessage = java.net.URLDecoder.decode(message, StandardCharsets.UTF_8.name());
            String response = processMessage(decodedMessage);

            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            exchange.sendResponseHeaders(200, response.getBytes(StandardCharsets.UTF_8).length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response.getBytes(StandardCharsets.UTF_8));
            }
        }

        private String processMessage(String message) {
            String timestamp = LocalDateTime.now().format(TIME_FORMATTER);

            boolean isPartial = message.startsWith("[PARTIAL]");
            boolean isRecognized = message.startsWith("[RECOGNIZED]");

            if (!isPartial && !isRecognized) {
                return "ERROR: Unknown message type";
            }

            String clientName = extractClientName(message);
            String text = extractText(message);
            if (clientName == null || text == null) {
                return "ERROR: Invalid message format";
            }

            ClientSession session = clients.computeIfAbsent(clientName, ClientSession::new);
            session.updateActivity();

            if (isRecognized) {
                TranscriptEntry finalEntry = new TranscriptEntry(text, timestamp, false);

                if (gui != null) {
                    gui.addFinalTextWithEntry(clientName, finalEntry);
                }
                notifyFinalEntry(clientName, finalEntry);
                return "OK: Recognized";

            } else if (isPartial) {
                if (gui != null) {
                    gui.updatePartialText(clientName, text);
                }
                return "OK: Partial";
            }

            return "ERROR: Unknown";
        }

        private String extractClientName(String message) {
            int firstBracket = message.indexOf(']');
            if (firstBracket == -1) return null;
            int secondBracket = message.indexOf(']', firstBracket + 1);
            if (secondBracket == -1) return null;
            return message.substring(firstBracket + 1, secondBracket);
        }

        private String extractText(String message) {
            int secondBracket = message.indexOf(']', message.indexOf(']') + 1);
            if (secondBracket == -1) return null;
            String text = message.substring(secondBracket + 1);
            return text != null ? text.trim() : null;
        }
    }

    public static void main(String[] args) {
        try {
            TranscriptServer server = new TranscriptServer();
            server.start();
            while (true) Thread.sleep(1000);
        } catch (Exception e) {
            System.err.println("Ошибка запуска сервера: " + e.getMessage());
            e.printStackTrace();
        }
    }
}