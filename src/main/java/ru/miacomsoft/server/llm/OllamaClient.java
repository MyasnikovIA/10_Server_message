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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Потоковый клиент Ollama /api/chat (stream=true) + утилиты:
 *   • /api/tags — список моделей (включая размер в байтах);
 *   • /api/show — capabilities модели (txt / img / emb / tools);
 *   • /api/generate — ping / keep-alive.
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

    /**
     * Информация о возможностях и размере модели Ollama.
     *
     *   txt   — генерирует/понимает текст (completion / chat);
     *   img   — обрабатывает изображения (vision);
     *   emb   — модель эмбеддингов (embedding, обычно без chat);
     *   tools — поддерживает tool calling;
     *   sizeBytes — размер модели на диске (из /api/tags).
     */
    public static final class ModelInfo {
        public final String name;
        public final boolean txt;
        public final boolean img;
        public final boolean emb;
        public final boolean tools;
        private volatile long sizeBytes;

        public ModelInfo(String name, boolean txt, boolean img, boolean emb, boolean tools) {
            this(name, txt, img, emb, tools, 0L);
        }

        public ModelInfo(String name, boolean txt, boolean img, boolean emb,
                         boolean tools, long sizeBytes) {
            this.name = name == null ? "" : name.trim();
            this.txt = txt;
            this.img = img;
            this.emb = emb;
            this.tools = tools;
            this.sizeBytes = Math.max(0L, sizeBytes);
        }

        public long getSizeBytes() {
            return sizeBytes;
        }

        public void setSizeBytes(long sizeBytes) {
            this.sizeBytes = Math.max(0L, sizeBytes);
        }

        /** Короткие теги для показа в статусной строке: "txt, img, tools". */
        public String shortTags() {
            List<String> parts = new ArrayList<>();
            if (txt) parts.add("txt");
            if (img) parts.add("img");
            if (emb) parts.add("emb");
            if (tools) parts.add("tools");
            if (parts.isEmpty()) parts.add("txt");
            return String.join(", ", parts);
        }

        /** Человекочитаемый размер: "18.5 GB", "512.0 MB", "0 B". */
        public String sizeHuman() {
            if (sizeBytes <= 0) return "";
            double v = sizeBytes;
            String[] units = {"B", "KB", "MB", "GB", "TB"};
            int i = 0;
            while (v >= 1024 && i < units.length - 1) {
                v /= 1024;
                i++;
            }
            if (i == 0) {
                return String.format(Locale.US, "%d %s", (long) v, units[i]);
            }
            return String.format(Locale.US, "%.1f %s", v, units[i]);
        }

        /** Строка для выпадающего списка:
         *  "qwen3-coder:30b   [txt, tools]   18.5 GB". */
        public String displayName() {
            StringBuilder sb = new StringBuilder();
            sb.append(name).append("   [").append(shortTags()).append("]");
            if (sizeBytes > 0) {
                sb.append("   ").append(sizeHuman());
            }
            return sb.toString();
        }

        @Override
        public String toString() {
            return displayName();
        }
    }

    /** Сообщение чата для передачи истории в /api/chat. */
    public static final class ChatMessage {
        public final String role;
        public final String content;
        public final List<String> images;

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

    // Кеш: ключ = normalizedUrl + "|" + modelName
    private static final Map<String, ModelInfo> MODEL_CACHE = new ConcurrentHashMap<>();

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
    //  Список моделей + capabilities + размер
    // ============================================================

    private static String normalizeUrl(String baseUrl) {
        if (baseUrl == null) return "";
        String url = baseUrl.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    private static String cacheKey(String baseUrl, String modelName) {
        return normalizeUrl(baseUrl) + "|" + (modelName == null ? "" : modelName.trim());
    }

    public static ModelInfo getCachedModelInfo(String baseUrl, String modelName) {
        if (baseUrl == null || modelName == null) return null;
        return MODEL_CACHE.get(cacheKey(baseUrl, modelName));
    }

    /**
     * Возвращает список имён моделей (совместимость со старым кодом).
     */
    public static List<String> listModels(String baseUrl) throws IOException, InterruptedException {
        List<ModelInfo> infos = listModelInfos(baseUrl);
        List<String> names = new ArrayList<>(infos.size());
        for (ModelInfo m : infos) names.add(m.name);
        return names;
    }

    /**
     * Возвращает список моделей с их возможностями (txt / img / emb / tools)
     * и размером.
     */
    public static List<ModelInfo> listModelInfos(String baseUrl)
            throws IOException, InterruptedException {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IOException("Ollama URL не задан");
        }
        String base = normalizeUrl(baseUrl);
        String tagsUrl = base + "/api/tags";

        HttpClient c = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(tagsUrl))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();

        HttpResponse<String> response = c.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + ": " + response.body());
        }

        JSONObject json = new JSONObject(response.body());
        JSONArray arr = json.optJSONArray("models");

        List<String> names = new ArrayList<>();
        Map<String, JSONObject> detailsByModel = new LinkedHashMap<>();
        Map<String, Long> sizeByModel = new LinkedHashMap<>();

        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                String name = m.optString("name", "");
                if (name.isEmpty()) name = m.optString("model", "");
                if (name.isEmpty()) continue;
                names.add(name);
                detailsByModel.put(name, m);
                sizeByModel.put(name, m.optLong("size", 0L));
            }
        }

        List<ModelInfo> result = new ArrayList<>(names.size());
        for (String name : names) {
            long size = sizeByModel.getOrDefault(name, 0L);
            ModelInfo info;
            try {
                info = fetchModelInfo(baseUrl, name);
                if (info.getSizeBytes() <= 0 && size > 0) {
                    info.setSizeBytes(size);
                    MODEL_CACHE.put(cacheKey(baseUrl, name), info);
                }
            } catch (Exception ex) {
                // Если /api/show почему-то недоступен — fallback по /api/tags
                JSONObject tagObj = detailsByModel.get(name);
                info = buildHeuristicInfo(name, tagObj, size);
                MODEL_CACHE.put(cacheKey(baseUrl, name), info);
            }
            result.add(info);
        }
        return result;
    }

    /**
     * Запрашивает /api/show для одной модели и возвращает ModelInfo.
     * Результат кешируется (размер из /api/tags может быть проставлен позже).
     */
    public static ModelInfo fetchModelInfo(String baseUrl, String modelName)
            throws IOException, InterruptedException {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            throw new IOException("Ollama URL не задан");
        }
        if (modelName == null || modelName.trim().isEmpty()) {
            throw new IOException("Имя модели не задано");
        }

        String key = cacheKey(baseUrl, modelName);
        ModelInfo cached = MODEL_CACHE.get(key);
        if (cached != null) return cached;

        String base = normalizeUrl(baseUrl);
        String showUrl = base + "/api/show";

        JSONObject body = new JSONObject();
        body.put("name", modelName.trim());
        body.put("model", modelName.trim());

        HttpClient c = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(showUrl))
                .timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        body.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = c.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            ModelInfo fallback = buildHeuristicInfo(modelName.trim(), null, 0L);
            MODEL_CACHE.put(key, fallback);
            return fallback;
        }

        JSONObject obj;
        try {
            obj = new JSONObject(response.body());
        } catch (Exception e) {
            ModelInfo fallback = buildHeuristicInfo(modelName.trim(), null, 0L);
            MODEL_CACHE.put(key, fallback);
            return fallback;
        }

        ModelInfo info = parseCapabilitiesFromShow(modelName.trim(), obj, 0L);
        MODEL_CACHE.put(key, info);
        return info;
    }

    /**
     * Разбор ответа /api/show.
     *
     * Современный Ollama отдаёт массив "capabilities": ["completion","vision","tools",...].
     * Если массива нет — используем эвристику по details.families / имени.
     */
    private static ModelInfo parseCapabilitiesFromShow(String modelName,
                                                       JSONObject obj,
                                                       long sizeBytes) {
        boolean txt = false;
        boolean img = false;
        boolean emb = false;
        boolean tools = false;

        JSONArray caps = obj.optJSONArray("capabilities");
        if (caps != null && caps.length() > 0) {
            for (int i = 0; i < caps.length(); i++) {
                String cap = caps.optString(i, "").trim().toLowerCase();
                if (cap.isEmpty()) continue;
                switch (cap) {
                    case "completion":
                    case "chat":
                    case "generate":
                        txt = true;
                        break;
                    case "vision":
                    case "image":
                    case "images":
                        img = true;
                        break;
                    case "embedding":
                    case "embed":
                    case "embeddings":
                        emb = true;
                        break;
                    case "tools":
                    case "tool":
                        tools = true;
                        break;
                    default:
                        break;
                }
            }

            if (img && !txt && !emb) {
                txt = true;
            }
            if (!txt && !img && !emb) {
                txt = true;
            }
            return new ModelInfo(modelName, txt, img, emb, tools, sizeBytes);
        }

        return buildHeuristicInfo(modelName, obj, sizeBytes);
    }

    private static ModelInfo buildHeuristicInfo(String modelName,
                                                JSONObject showOrTagObj,
                                                long sizeBytes) {
        String lowerName = modelName == null ? "" : modelName.toLowerCase();

        String lowerFamilies = "";
        if (showOrTagObj != null) {
            JSONObject details = showOrTagObj.optJSONObject("details");
            if (details != null) {
                String family = details.optString("family", "");
                JSONArray families = details.optJSONArray("families");
                StringBuilder sb = new StringBuilder();
                if (family != null) sb.append(family.toLowerCase()).append(' ');
                if (families != null) {
                    for (int i = 0; i < families.length(); i++) {
                        sb.append(families.optString(i, "").toLowerCase()).append(' ');
                    }
                }
                lowerFamilies = sb.toString();
            }
        }

        boolean emb = isEmbedding(lowerName, lowerFamilies);
        boolean img = !emb && isVision(lowerName, lowerFamilies);
        boolean txt = !emb;
        boolean tools = false;

        if (!txt && !img && !emb) {
            txt = true;
        }
        return new ModelInfo(modelName, txt, img, emb, tools, sizeBytes);
    }

    private static boolean isEmbedding(String lowerName, String lowerFamilies) {
        String[] keys = {
                "embed", "nomic-bert", "bert", "mxbai", "all-minilm", "minilm",
                "bge", "snowflake-arctic-embed", "granite-embedding",
                "e5-", "gte-", "jina-embeddings"
        };
        for (String k : keys) {
            if (lowerName.contains(k) || lowerFamilies.contains(k)) return true;
        }
        return false;
    }

    private static boolean isVision(String lowerName, String lowerFamilies) {
        String[] keys = {
                "llava", "bakllava", "moondream", "minicpm-v",
                "qwen2vl", "qwen2.5vl", "qwen2-vl", "qwen2.5-vl", "qwen3-vl",
                "gemma3", "gemma-3", "llama3.2-vision", "llama3.2:vision", "mllama",
                "clip", "cogvlm", "pixtral", "granite3.2-vision", "granite3.1-vision",
                "mistral-small3.1", "mistral-small3.2",
                "internvl", "phi-3.5-vision", "phi-4-multimodal", "vision"
        };
        for (String k : keys) {
            if (lowerName.contains(k) || lowerFamilies.contains(k)) return true;
        }
        return false;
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
                String url = normalizeUrl(baseUrl) + "/api/generate";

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
            String url = normalizeUrl(baseUrl) + "/api/chat";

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