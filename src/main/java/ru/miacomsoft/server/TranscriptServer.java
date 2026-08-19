package ru.miacomsoft.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class TranscriptServer {
    private static final int PORT = 8080;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    private HttpServer server;
    private Map<String, ClientSession> clients;
    private ServerGUI gui;

    public TranscriptServer() {
        this.clients = new ConcurrentHashMap<>();
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/", new TranscriptHandler());
        server.setExecutor(null);
        server.start();

        System.out.println("Сервер запущен на порту " + PORT);
        System.out.println("Ожидание подключений...");

        // Запускаем GUI
        gui = new ServerGUI(this);
        gui.setVisible(true);
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
        if (gui != null) {
            gui.dispose();
        }
    }

    public Map<String, ClientSession> getClients() {
        return clients;
    }

    public ClientSession getClient(String clientName) {
        return clients.get(clientName);
    }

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

    private class TranscriptHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();

            if (!"POST".equalsIgnoreCase(method)) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            // Читаем тело запроса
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

            // Обрабатываем сообщение
            String response = processMessage(decodedMessage);

            // Отправляем ответ
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            exchange.sendResponseHeaders(200, response.getBytes(StandardCharsets.UTF_8).length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response.getBytes(StandardCharsets.UTF_8));
            }
        }

        private String processMessage(String message) {
            String timestamp = LocalDateTime.now().format(TIME_FORMATTER);

            // Определяем тип сообщения
            boolean isPartial = message.startsWith("[PARTIAL]");
            boolean isRecognized = message.startsWith("[RECOGNIZED]");

            if (!isPartial && !isRecognized) {
                return "ERROR: Unknown message type";
            }

            // Извлекаем имя клиента и текст
            String clientName = extractClientName(message);
            String text = extractText(message);

            if (clientName == null || text == null) {
                return "ERROR: Invalid message format";
            }

            // Получаем или создаем сессию клиента
            ClientSession session = clients.computeIfAbsent(clientName, ClientSession::new);
            session.updateActivity();

            if (isRecognized) {
                // Финальный результат - заменяем частичную запись на финальную
                if (gui != null) {
                    gui.addFinalText(clientName, text, timestamp);
                }
                return "OK: Recognized";

            } else if (isPartial) {
                // Частичный результат - обновляем текущую запись
                if (gui != null) {
                    gui.updatePartialText(clientName, text);
                }
                return "OK: Partial";
            }

            return "ERROR: Unknown";
        }

        private String extractClientName(String message) {
            // Формат: [PREFIX][clientName]text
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

            // Ждем завершения
            while (true) {
                Thread.sleep(1000);
            }
        } catch (Exception e) {
            System.err.println("Ошибка запуска сервера: " + e.getMessage());
            e.printStackTrace();
        }
    }
}