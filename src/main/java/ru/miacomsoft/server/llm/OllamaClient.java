package ru.miacomsoft.server.llm;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Потоковый клиент Ollama /api/chat (stream=true) + утилиты
 * /api/tags (список моделей) и /api/generate (ping / load).
 *
 * Поддерживает:
 *   • chatStream(...)                    — одиночный запрос без истории;
 *   • chatStreamWithHistory(...)         — чат с историей сообщений;
 *   • ChatMessage с полем images         — base64-изображения (для vision-моделей).
 */
public final class OllamaClient {

    public interface Callbacks {
        void onToken(String token);
        void onDone(String fullText);
        void onError(Throwable error);
    }

    /** Сообщение чата для передачи истории в /api/chat. */
    public static final class ChatMessage {
        public final String role;          // "user" | "assistant" | "system"
        public final String content;
        public final List<String> images;  // base64-изображения (может быть null)

        public ChatMessage(String role, String content) {
            this(role, content, null);
        }

        public ChatMessage(String role, String content, List<String> images) {
            this.role = role == null ? "user" : role;
            this.content = content == null ? "" : content;
            this.images = (images == null || images.isEmpty())
                    ? null : new ArrayList<>(images);
        }
    }

    private volatile boolean cancelled = false;
    private volatile Thread worker;
    private volatile InputStream currentStream;

    private final HttpClient http;

    public OllamaClient() {
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public boolean isRunning() {
        Thread t = worker;
        return t != null && t.isAlive() && !cancelled;
    }

    /** Прервать текущий запрос. */
    public void cancel() {
        cancelled = true;
        InputStream is = currentStream;
        if (is != null) {
            try { is.close(); } catch (Exception ignored) {}
        }
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    // ============================================================
    //  Список моделей (синхронно, вызывать из SwingWorker)
    // ============================================================

    public static List<String> listModels(String baseUrl) throws IOException, InterruptedException {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IOException("Ollama URL не задан");
        }
        String url = baseUrl.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        url = url + "/api/tags";

        HttpClient c = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();

        HttpResponse<String> response = c.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + ": " + response.body());
        }

        JSONObject json = new JSONObject(response.body());
        JSONArray arr = json.optJSONArray("models");
        List<String> result = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                String name = m.optString("name", "");
                if (!name.isEmpty()) result.add(name);
            }
        }
        return result;
    }

    // ============================================================
    //  Ping: загрузка модели в память + удержание (keep_alive=-1)
    // ============================================================

    public void ping(String baseUrl, String model, Callbacks cb) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Ollama URL не задан"));
            return;
        }
        if (model == null || model.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Ollama модель не задана"));
            return;
        }
        cancelled = false;

        worker = new Thread(() -> {
            try {
                String url = baseUrl.trim();
                while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                url = url + "/api/generate";

                JSONObject body = new JSONObject();
                body.put("model", model.trim());
                body.put("keep_alive", -1);

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(60))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                body.toString(), StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response =
                        http.send(request, HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() != 200) {
                    cb.onError(new IOException("Ollama HTTP " + response.statusCode()
                            + ": " + response.body()));
                    return;
                }
                cb.onDone("");
            } catch (Throwable t) {
                cb.onError(t);
            }
        }, "ollama-ping-worker");
        worker.setDaemon(true);
        worker.start();
    }

    // ============================================================
    //  Чат-стрим (без истории — для перефразирования)
    // ============================================================

    public void chatStream(String baseUrl, String model, String systemPrompt,
                           String userPrompt, Callbacks cb) {
        chatStreamWithHistory(baseUrl, model, systemPrompt, null, userPrompt, null, cb);
    }

    // ============================================================
    //  Чат-стрим с историей (для диалога)
    // ============================================================

    public void chatStreamWithHistory(String baseUrl, String model, String systemPrompt,
                                      List<ChatMessage> history,
                                      String userPrompt, Callbacks cb) {
        chatStreamWithHistory(baseUrl, model, systemPrompt, history, userPrompt, null, cb);
    }

    public void chatStreamWithHistory(String baseUrl, String model, String systemPrompt,
                                      List<ChatMessage> history,
                                      String userPrompt,
                                      List<String> userImages,
                                      Callbacks cb) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Ollama URL не задан"));
            return;
        }
        if (model == null || model.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Ollama модель не задана"));
            return;
        }
        if ((userPrompt == null || userPrompt.trim().isEmpty())
                && (userImages == null || userImages.isEmpty())) {
            cb.onError(new IllegalArgumentException("Пустой пользовательский промпт"));
            return;
        }

        cancelled = false;

        final List<ChatMessage> histCopy = history == null
                ? null : new ArrayList<>(history);
        final List<String> imagesCopy = userImages == null
                ? null : new ArrayList<>(userImages);

        worker = new Thread(() -> runChat(baseUrl, model, systemPrompt,
                histCopy, userPrompt, imagesCopy, cb), "ollama-chat-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void runChat(String baseUrl, String model, String systemPrompt,
                         List<ChatMessage> history, String userPrompt,
                         List<String> userImages, Callbacks cb) {
        StringBuilder full = new StringBuilder();
        InputStream is = null;
        BufferedReader reader = null;
        boolean cancelledLocally = false;

        try {
            String url = baseUrl.trim();
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            url = url + "/api/chat";

            JSONObject body = new JSONObject();
            body.put("model", model.trim());
            body.put("stream", true);

            JSONArray messages = new JSONArray();
            if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
                messages.put(new JSONObject()
                        .put("role", "system")
                        .put("content", systemPrompt));
            }
            if (history != null) {
                for (ChatMessage m : history) {
                    if (m == null) continue;
                    JSONObject mo = new JSONObject();
                    mo.put("role", m.role);
                    mo.put("content", m.content);
                    if (m.images != null && !m.images.isEmpty()) {
                        mo.put("images", new JSONArray(m.images));
                    }
                    messages.put(mo);
                }
            }

            JSONObject userMsg = new JSONObject();
            userMsg.put("role", "user");
            userMsg.put("content", userPrompt == null ? "" : userPrompt);
            if (userImages != null && !userImages.isEmpty()) {
                userMsg.put("images", new JSONArray(userImages));
            }
            messages.put(userMsg);

            body.put("messages", messages);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(300))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/x-ndjson")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            body.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<InputStream> response =
                    http.send(request, HttpResponse.BodyHandlers.ofInputStream());

            int status = response.statusCode();
            if (status != 200) {
                String errBody = readAll(response.body());
                cb.onError(new IOException("Ollama HTTP " + status + ": " + errBody));
                return;
            }

            is = response.body();
            currentStream = is;
            reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));

            String line;
            while ((line = reader.readLine()) != null) {
                if (cancelled) {
                    cancelledLocally = true;
                    break;
                }
                line = line.trim();
                if (line.isEmpty()) continue;

                JSONObject obj;
                try {
                    obj = new JSONObject(line);
                } catch (Exception e) {
                    continue;
                }

                if (obj.has("error")) {
                    cb.onError(new IOException("Ollama error: " + obj.optString("error")));
                    return;
                }

                JSONObject msg = obj.optJSONObject("message");
                if (msg != null) {
                    String token = msg.optString("content", "");
                    if (!token.isEmpty()) {
                        full.append(token);
                        cb.onToken(token);
                    }
                }

                if (obj.optBoolean("done", false)) {
                    break;
                }
            }

            cb.onDone(full.toString());

        } catch (InterruptedException ie) {
            if (cancelled) cb.onDone(full.toString());
            else cb.onError(ie);
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            if (cancelled) cb.onDone(full.toString());
            else cb.onError(t);
        } finally {
            try { if (reader != null) reader.close(); } catch (Exception ignored) {}
            try { if (is != null) is.close(); } catch (Exception ignored) {}
            currentStream = null;
        }
    }

    private static String readAll(InputStream is) {
        if (is == null) return "";
        try {
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        } finally {
            try { is.close(); } catch (Exception ignored) {}
        }
    }
}