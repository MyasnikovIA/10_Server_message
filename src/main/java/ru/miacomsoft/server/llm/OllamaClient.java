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

/**
 * Потоковый клиент Ollama /api/chat (stream=true).
 *
 * Протокол: Ollama отвечает NDJSON — одна JSON-строка на чанк.
 *   {"message":{"role":"assistant","content":"..."},"done":false}
 *   ...
 *   {"message":{"role":"assistant","content":""},"done":true,...}
 *
 * Использование:
 *   OllamaClient c = new OllamaClient();
 *   c.chatStream(baseUrl, model, systemPrompt, userPrompt, new Callbacks() {
 *       public void onToken(String token) { ... }
 *       public void onDone(String fullText) { ... }
 *       public void onError(Throwable t) { ... }
 *   });
 *   ...
 *   c.cancel(); // прервать
 *
 * Один экземпляр клиента рассчитан на один активный запрос.
 * Для следующего запроса создайте новый экземпляр (или вызовите chatStream ещё раз
 * после завершения предыдущего).
 */
public final class OllamaClient {

    public interface Callbacks {
        void onToken(String token);
        void onDone(String fullText);
        void onError(Throwable error);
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

    /** Прервать текущий запрос (потокобезопасно). */
    public void cancel() {
        cancelled = true;

        InputStream is = currentStream;
        if (is != null) {
            try { is.close(); } catch (Exception ignored) {}
        }

        Thread t = worker;
        if (t != null) {
            t.interrupt();
        }
    }

    /**
     * Отправить чат-запрос в Ollama в потоковом режиме.
     *
     * @param baseUrl      базовый URL, например "http://localhost:11434"
     * @param model        имя модели, например "qwen2.5:3b"
     * @param systemPrompt системный промпт (может быть null/пустым)
     * @param userPrompt   пользовательский промпт (текст для обработки)
     * @param cb           колбэки onToken/onDone/onError
     */
    public void chatStream(String baseUrl, String model, String systemPrompt,
                           String userPrompt, Callbacks cb) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Ollama URL не задан"));
            return;
        }
        if (model == null || model.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Ollama модель не задана"));
            return;
        }
        if (userPrompt == null || userPrompt.trim().isEmpty()) {
            cb.onError(new IllegalArgumentException("Пустой пользовательский промпт"));
            return;
        }

        cancelled = false;

        worker = new Thread(() -> runChat(baseUrl, model, systemPrompt, userPrompt, cb),
                "ollama-chat-worker");
        worker.setDaemon(true);
        worker.start();
    }

    // ============================================================
    //  Рабочий поток
    // ============================================================

    private void runChat(String baseUrl, String model, String systemPrompt,
                         String userPrompt, Callbacks cb) {
        StringBuilder full = new StringBuilder();
        InputStream is = null;
        BufferedReader reader = null;
        boolean cancelledLocally = false;

        try {
            String url = baseUrl.trim();
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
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
            messages.put(new JSONObject()
                    .put("role", "user")
                    .put("content", userPrompt));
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
                    // Некорректная строка — пропускаем, но не ломаемся.
                    continue;
                }

                if (obj.has("error")) {
                    String err = obj.optString("error", "unknown error");
                    cb.onError(new IOException("Ollama error: " + err));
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

                boolean done = obj.optBoolean("done", false);
                if (done) {
                    break;
                }
            }

            if (cancelledLocally || cancelled) {
                // Пользователь отменил — отдаём то, что успели накопить.
                cb.onDone(full.toString());
            } else {
                cb.onDone(full.toString());
            }

        } catch (InterruptedException ie) {
            if (cancelled) {
                // Нормальная отмена
                cb.onDone(full.toString());
            } else {
                cb.onError(ie);
            }
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            if (cancelled) {
                cb.onDone(full.toString());
            } else {
                cb.onError(t);
            }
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