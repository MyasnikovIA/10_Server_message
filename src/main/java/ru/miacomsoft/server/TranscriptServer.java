package ru.miacomsoft.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.server.model.ClientSession;
import ru.miacomsoft.server.model.TranscriptEntry;
import ru.miacomsoft.server.tts.GovorilkaService;
import ru.miacomsoft.server.vk.VirtualKeyboardService;
import ru.miacomsoft.server.vk.VirtualKeyboardWindow;

import java.awt.Window;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.CodeSource;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

public class TranscriptServer {
    private static final int PORT = 8080;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Path LLM_CONFIG_PATH = Paths.get("llm_config.json");
    private static final Path IMAGES_DIR = Paths.get("images");

    private static final String OLD_DEFAULT_SYSTEM_PROMPT =
            "Ты — корректор текста, полученного после распознавания речи (ASR). "
                    + "Исправь ошибки распознавания, пунктуацию и регистр. "
                    + "Не меняй смысл, не добавляй ничего от себя. Верни только итоговый текст.";

    private static final String NEW_DEFAULT_SYSTEM_PROMPT =
            "Ты — полезный ассистент. Отвечай на вопросы пользователя по существу, "
                    + "кратко и по делу. Если пользователь просит написать код — напиши код.";

    private HttpServer server;
    private Map<String, ClientSession> clients;
    private ServerGUI gui;

    // ---- Ollama: чат ----
    private volatile String ollamaUrl = "http://localhost:11434";
    private volatile String ollamaModel = "qwen2.5:3b";

    // ---- Ollama: перефразирование ----
    private volatile String ollamaRephraseUrl = "";
    private volatile String ollamaRephraseModel = "";
    private volatile boolean ollamaRephraseSameUrl = true;
    private volatile boolean ollamaRephraseSameModel = true;

    // ---- Системный промпт и keep-alive ----
    private volatile String ollamaSystemPrompt = NEW_DEFAULT_SYSTEM_PROMPT;
    private volatile boolean ollamaKeepAlive = false;

    // ---- Govorilka (локальный TTS) ----
    private volatile String govorilkaExePath = "";
    private volatile String govorilkaVoice = "irina";
    private volatile int govorilkaSpeed = 90;
    private volatile int govorilkaPitch = 50;
    private volatile int govorilkaVolume = 100;
    private volatile boolean govorilkaAutoRead = false;
    private GovorilkaService govorilkaService;

    // ---- Виртуальная клавиатура ----
    private volatile String  vkTransportType = "COM";
    private volatile String  vkComPort       = "";
    private volatile String  vkWifiIp        = "192.168.131.196";
    private volatile int     vkWifiPort      = 8200;
    private volatile int     vkSpeed         = 70;
    private volatile boolean vkHomeAfterEnter = false;
    private volatile boolean vkIdeMode        = false;
    private volatile boolean vkHumanTyping    = false;
    private VirtualKeyboardService vkService;
    private VirtualKeyboardWindow vkWindow;

    // ---- Слушатели ----
    public interface FinalEntryListener {
        void onFinalEntry(String clientName, TranscriptEntry entry);
    }

    private final List<FinalEntryListener> finalEntryListeners = new CopyOnWriteArrayList<>();

    public TranscriptServer() {
        cleanImagesDirectoryOnStartup();

        this.clients = new ConcurrentHashMap<>();
        loadLlmConfig();

        govorilkaService = new GovorilkaService();
        govorilkaService.updateConfig(
                getEffectiveGovorilkaExePath(),
                govorilkaVoice,
                govorilkaSpeed,
                govorilkaPitch,
                govorilkaVolume);

        vkService = new VirtualKeyboardService();
        vkService.setListener(new VirtualKeyboardService.Listener() {
            @Override
            public void onFinished() {
                if (gui != null) gui.onVkStateChanged();
            }
            @Override
            public void onError(String message) {
                if (gui != null) gui.onVkError(message);
            }
        });
        vkService.updateConfig(
                vkTransportType, vkComPort, vkWifiIp, vkWifiPort,
                vkSpeed, vkHomeAfterEnter, vkIdeMode, vkHumanTyping);
    }

    private void cleanImagesDirectoryOnStartup() {
        if (!Files.exists(IMAGES_DIR) || !Files.isDirectory(IMAGES_DIR)) {
            return;
        }
        int deleted = 0;
        try (Stream<Path> stream = Files.list(IMAGES_DIR)) {
            List<Path> files = new ArrayList<>();
            stream.filter(Files::isRegularFile).forEach(files::add);
            for (Path p : files) {
                try {
                    if (Files.deleteIfExists(p)) {
                        deleted++;
                    }
                } catch (Exception e) {
                    System.err.println("Не удалось удалить старый файл изображения "
                            + p + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.err.println("Ошибка очистки папки images при старте: " + e.getMessage());
        }
        if (deleted > 0) {
            System.out.println("Очищено старых файлов изображений при старте: " + deleted);
        }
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

    public String getRawOllamaRephraseUrl() { return ollamaRephraseUrl; }
    public String getRawOllamaRephraseModel() { return ollamaRephraseModel; }

    public boolean isOllamaRephraseSameUrl() { return ollamaRephraseSameUrl; }
    public boolean isOllamaRephraseSameModel() { return ollamaRephraseSameModel; }

    public String getOllamaRephraseUrl() {
        if (ollamaRephraseSameUrl) return ollamaUrl;
        String u = ollamaRephraseUrl;
        if (u == null || u.trim().isEmpty()) return ollamaUrl;
        return u.trim();
    }

    public String getOllamaRephraseModel() {
        if (ollamaRephraseSameModel) return ollamaModel;
        String m = ollamaRephraseModel;
        if (m == null || m.trim().isEmpty()) return ollamaModel;
        return m.trim();
    }

    public String getOllamaSystemPrompt() { return ollamaSystemPrompt; }
    public boolean isOllamaKeepAlive() { return ollamaKeepAlive; }

    public void setOllamaConfig(String url, String model, String systemPrompt) {
        setOllamaConfig(url, model,
                this.ollamaRephraseUrl, this.ollamaRephraseSameUrl,
                this.ollamaRephraseModel, this.ollamaRephraseSameModel,
                systemPrompt, this.ollamaKeepAlive);
    }

    public void setOllamaConfig(String url, String model, String systemPrompt, boolean keepAlive) {
        setOllamaConfig(url, model,
                this.ollamaRephraseUrl, this.ollamaRephraseSameUrl,
                this.ollamaRephraseModel, this.ollamaRephraseSameModel,
                systemPrompt, keepAlive);
    }

    public void setOllamaConfig(String url, String model,
                                String rephraseUrl, boolean rephraseSameUrl,
                                String rephraseModel, boolean rephraseSameModel,
                                String systemPrompt, boolean keepAlive) {
        if (url != null && !url.trim().isEmpty()) this.ollamaUrl = url.trim();
        if (model != null && !model.trim().isEmpty()) this.ollamaModel = model.trim();
        if (rephraseUrl != null) this.ollamaRephraseUrl = rephraseUrl.trim();
        this.ollamaRephraseSameUrl = rephraseSameUrl;
        if (rephraseModel != null) this.ollamaRephraseModel = rephraseModel.trim();
        this.ollamaRephraseSameModel = rephraseSameModel;
        if (systemPrompt != null) this.ollamaSystemPrompt = systemPrompt;
        this.ollamaKeepAlive = keepAlive;
        saveLlmConfig();
    }

    // ============================================================
    //  Govorilka config
    // ============================================================

    public String getGovorilkaExePath() { return govorilkaExePath; }
    public String getGovorilkaVoice() { return govorilkaVoice; }
    public int getGovorilkaSpeed() { return govorilkaSpeed; }
    public int getGovorilkaPitch() { return govorilkaPitch; }
    public int getGovorilkaVolume() { return govorilkaVolume; }
    public boolean isGovorilkaAutoRead() { return govorilkaAutoRead; }

    public GovorilkaService getGovorilkaService() { return govorilkaService; }

    public void setGovorilkaAutoRead(boolean autoRead) {
        this.govorilkaAutoRead = autoRead;
        saveLlmConfig();
    }

    public void setGovorilkaConfig(String exePath, String voice,
                                   int speed, int pitch, int volume) {
        if (exePath != null) this.govorilkaExePath = exePath.trim();
        if (voice != null) this.govorilkaVoice = voice.trim();
        this.govorilkaSpeed = clamp(speed, 0, 100);
        this.govorilkaPitch = clamp(pitch, 0, 100);
        this.govorilkaVolume = clamp(volume, 0, 100);
        if (govorilkaService != null) {
            govorilkaService.updateConfig(
                    getEffectiveGovorilkaExePath(),
                    govorilkaVoice,
                    govorilkaSpeed,
                    govorilkaPitch,
                    govorilkaVolume);
        }
        saveLlmConfig();
    }

    public void setGovorilkaVoice(String voice) {
        if (voice != null) {
            this.govorilkaVoice = voice.trim();
            if (govorilkaService != null) {
                govorilkaService.updateConfig(
                        getEffectiveGovorilkaExePath(),
                        govorilkaVoice,
                        govorilkaSpeed,
                        govorilkaPitch,
                        govorilkaVolume);
            }
            saveLlmConfig();
        }
    }

    public String getEffectiveGovorilkaExePath() {
        if (govorilkaExePath != null && !govorilkaExePath.isBlank()) {
            return govorilkaExePath.trim();
        }

        Path appDir = getAppDirectory();
        Path c1 = appDir.resolve("Govorilka_cp").resolve("Govorilka_cp.exe");
        if (Files.exists(c1)) return c1.toAbsolutePath().toString();

        Path c2 = appDir.resolve("Govorilka_cp.exe");
        if (Files.exists(c2)) return c2.toAbsolutePath().toString();

        Path userDir = Paths.get(System.getProperty("user.dir", "."));
        Path c3 = userDir.resolve("Govorilka_cp").resolve("Govorilka_cp.exe");
        if (Files.exists(c3)) return c3.toAbsolutePath().toString();

        Path c4 = userDir.resolve("Govorilka_cp.exe");
        if (Files.exists(c4)) return c4.toAbsolutePath().toString();

        return c3.toAbsolutePath().toString();
    }

    private static Path getAppDirectory() {
        try {
            CodeSource cs = TranscriptServer.class.getProtectionDomain().getCodeSource();
            if (cs != null) {
                URL loc = cs.getLocation();
                if (loc != null && "file".equalsIgnoreCase(loc.getProtocol())) {
                    Path p = Paths.get(loc.toURI());
                    return p.getParent() != null ? p.getParent() : p;
                }
            }
        } catch (URISyntaxException | RuntimeException ignored) { }
        return Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ============================================================
    //  Озвучка (обёртки)
    // ============================================================

    public void speakText(String text) {
        if (text == null || text.isBlank()) return;
        if (govorilkaService != null) govorilkaService.speak(text);
    }

    public void speakText(String text, Runnable onDone) {
        if (text == null || text.isBlank()) {
            if (onDone != null) onDone.run();
            return;
        }
        if (govorilkaService != null) govorilkaService.speak(text, onDone);
    }

    public void stopSpeaking() {
        if (govorilkaService != null) govorilkaService.stop();
    }

    public boolean isSpeaking() {
        return govorilkaService != null && govorilkaService.isSpeaking();
    }

    // ============================================================
    //  Виртуальная клавиатура
    // ============================================================

    public String getVkTransportType()  { return vkTransportType; }
    public String getVkComPort()        { return vkComPort; }
    public String getVkWifiIp()         { return vkWifiIp; }
    public int    getVkWifiPort()       { return vkWifiPort; }
    public int    getVkSpeed()          { return vkSpeed; }
    public boolean isVkHomeAfterEnter() { return vkHomeAfterEnter; }
    public boolean isVkIdeMode()        { return vkIdeMode; }
    public boolean isVkHumanTyping()    { return vkHumanTyping; }

    public VirtualKeyboardService getVkService() { return vkService; }

    public void setVkConfig(String transportType,
                            String comPort,
                            String wifiIp,
                            int wifiPort,
                            int speed,
                            boolean homeAfterEnter,
                            boolean ideMode,
                            boolean humanTyping) {
        if (transportType != null) this.vkTransportType = transportType;
        if (comPort != null)       this.vkComPort = comPort;
        if (wifiIp != null)        this.vkWifiIp = wifiIp;
        this.vkWifiPort = wifiPort;
        this.vkSpeed = clamp(speed, 1, 1000);
        this.vkHomeAfterEnter = homeAfterEnter;
        this.vkIdeMode = ideMode;
        this.vkHumanTyping = humanTyping;

        if (vkService != null) {
            vkService.updateConfig(
                    this.vkTransportType, this.vkComPort, this.vkWifiIp,
                    this.vkWifiPort, this.vkSpeed, this.vkHomeAfterEnter,
                    this.vkIdeMode, this.vkHumanTyping);
        }
        saveLlmConfig();
    }

    public VirtualKeyboardWindow getVkWindow() { return vkWindow; }

    public VirtualKeyboardWindow getOrCreateVkWindow(Window owner) {
        if (vkWindow == null) {
            Window w = owner != null ? owner : gui;
            vkWindow = new VirtualKeyboardWindow(w, this);
        }
        return vkWindow;
    }

    public void showVkWindow(Window owner) {
        VirtualKeyboardWindow w = getOrCreateVkWindow(owner);
        if (!w.isVisible()) w.setVisible(true);
        w.toFront();
        w.requestFocus();
    }

    public enum VkSendStatus {
        OK,
        EMPTY_TEXT,
        NO_SERVICE,
        CONFIG_INVALID
    }

    public VkSendStatus sendTextToVk(String text, Window owner) {
        if (text == null || text.trim().isEmpty()) {
            return VkSendStatus.EMPTY_TEXT;
        }
        if (vkService == null) {
            return VkSendStatus.NO_SERVICE;
        }

        String transport = vkTransportType;
        if ("COM".equalsIgnoreCase(transport)) {
            if (vkComPort == null || vkComPort.isEmpty()) {
                return VkSendStatus.CONFIG_INVALID;
            }
        } else {
            if (vkWifiIp == null || vkWifiIp.trim().isEmpty()) {
                return VkSendStatus.CONFIG_INVALID;
            }
            if (vkWifiPort < 1 || vkWifiPort > 65535) {
                return VkSendStatus.CONFIG_INVALID;
            }
        }

        showVkWindow(owner);
        vkWindow.appendText(text);
        return VkSendStatus.OK;
    }

    // ============================================================
    //  Загрузка / сохранение llm_config.json
    // ============================================================

    private void loadLlmConfig() {
        if (!Files.exists(LLM_CONFIG_PATH)) return;
        try {
            String raw = Files.readString(LLM_CONFIG_PATH, StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);

            ollamaUrl = obj.optString("ollamaUrl", ollamaUrl);
            ollamaModel = obj.optString("ollamaModel", ollamaModel);
            ollamaRephraseUrl = obj.optString("ollamaRephraseUrl", ollamaRephraseUrl);
            ollamaRephraseSameUrl = obj.optBoolean("ollamaRephraseSameUrl", ollamaRephraseSameUrl);
            ollamaRephraseModel = obj.optString("ollamaRephraseModel", ollamaRephraseModel);
            ollamaRephraseSameModel = obj.optBoolean("ollamaRephraseSameModel", ollamaRephraseSameModel);

            String loadedPrompt = obj.optString("ollamaSystemPrompt", ollamaSystemPrompt);
            boolean migrated = false;
            if (OLD_DEFAULT_SYSTEM_PROMPT.equals(loadedPrompt)) {
                loadedPrompt = NEW_DEFAULT_SYSTEM_PROMPT;
                migrated = true;
            }
            ollamaSystemPrompt = loadedPrompt;

            ollamaKeepAlive = obj.optBoolean("ollamaKeepAlive", ollamaKeepAlive);

            govorilkaExePath = obj.optString("govorilkaExePath", govorilkaExePath);
            govorilkaVoice = obj.optString("govorilkaVoice", govorilkaVoice);
            govorilkaSpeed = clamp(obj.optInt("govorilkaSpeed", govorilkaSpeed), 0, 100);
            govorilkaPitch = clamp(obj.optInt("govorilkaPitch", govorilkaPitch), 0, 100);
            govorilkaVolume = clamp(obj.optInt("govorilkaVolume", govorilkaVolume), 0, 100);
            govorilkaAutoRead = obj.optBoolean("govorilkaAutoRead", govorilkaAutoRead);

            vkTransportType = obj.optString("vkTransportType", vkTransportType);
            vkComPort = obj.optString("vkComPort", vkComPort);
            vkWifiIp = obj.optString("vkWifiIp", vkWifiIp);
            vkWifiPort = obj.optInt("vkWifiPort", vkWifiPort);
            vkSpeed = clamp(obj.optInt("vkSpeed", vkSpeed), 1, 1000);
            vkHomeAfterEnter = obj.optBoolean("vkHomeAfterEnter", vkHomeAfterEnter);
            vkIdeMode = obj.optBoolean("vkIdeMode", vkIdeMode);
            vkHumanTyping = obj.optBoolean("vkHumanTyping", vkHumanTyping);

            if (migrated) {
                saveLlmConfig();
                System.out.println("llm_config.json: системный промпт мигрирован на ассистентский");
            }
        } catch (Exception e) {
            System.err.println("Ошибка загрузки llm_config.json: " + e.getMessage());
        }
    }

    private void saveLlmConfig() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("ollamaUrl", ollamaUrl);
            obj.put("ollamaModel", ollamaModel);
            obj.put("ollamaRephraseUrl", ollamaRephraseUrl);
            obj.put("ollamaRephraseSameUrl", ollamaRephraseSameUrl);
            obj.put("ollamaRephraseModel", ollamaRephraseModel);
            obj.put("ollamaRephraseSameModel", ollamaRephraseSameModel);
            obj.put("ollamaSystemPrompt", ollamaSystemPrompt);
            obj.put("ollamaKeepAlive", ollamaKeepAlive);

            obj.put("govorilkaExePath", govorilkaExePath);
            obj.put("govorilkaVoice", govorilkaVoice);
            obj.put("govorilkaSpeed", govorilkaSpeed);
            obj.put("govorilkaPitch", govorilkaPitch);
            obj.put("govorilkaVolume", govorilkaVolume);
            obj.put("govorilkaAutoRead", govorilkaAutoRead);

            obj.put("vkTransportType", vkTransportType);
            obj.put("vkComPort", vkComPort);
            obj.put("vkWifiIp", vkWifiIp);
            obj.put("vkWifiPort", vkWifiPort);
            obj.put("vkSpeed", vkSpeed);
            obj.put("vkHomeAfterEnter", vkHomeAfterEnter);
            obj.put("vkIdeMode", vkIdeMode);
            obj.put("vkHumanTyping", vkHumanTyping);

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
        if (govorilkaService != null) {
            try { govorilkaService.stop(); } catch (Exception ignored) {}
        }
        if (vkService != null) {
            try { vkService.shutdown(); } catch (Exception ignored) {}
        }
        if (vkWindow != null) {
            try { vkWindow.dispose(); } catch (Exception ignored) {}
            vkWindow = null;
        }
        if (gui != null) gui.dispose();
    }

    public Map<String, ClientSession> getClients() { return clients; }
    public ClientSession getClient(String clientName) { return clients.get(clientName); }

    public void clearClient(String clientName) {
        ClientSession session = clients.get(clientName);
        if (session != null) {
            session.clearEntries();
            if (gui != null) gui.updateClientPanel(clientName);
        }
    }

    public void clearAllClients() {
        for (ClientSession session : clients.values()) {
            session.clearEntries();
        }
        if (gui != null) gui.refreshAllPanels();
    }

    public void notifyEntryChanged(String clientName) {
        if (clientName == null) return;
        if (gui != null) gui.updateClientPanel(clientName);
    }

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
     * Удаляет одно прикреплённое изображение из записи:
     *  • убирает ссылку из текста записи (TranscriptEntry.removeAttachedImage);
     *  • удаляет файл с диска;
     *  • обновляет GUI.
     */
    public void removeAttachedImage(String clientName,
                                    TranscriptEntry entry,
                                    TranscriptEntry.AttachedImage img) {
        if (entry == null || img == null) return;

        boolean removed = entry.removeAttachedImage(img);
        if (!removed) return;

        notifyEntryChanged(clientName);
        if (gui != null && clientName != null) {
            gui.updateClientPanel(clientName);
        }
        // Уведомляем слушателей (LlmPanel), что запись изменилась
        notifyFinalEntry(clientName, entry);
    }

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

            boolean isPartial    = message.startsWith("[PARTIAL]");
            boolean isRecognized = message.startsWith("[RECOGNIZED]");
            boolean isImage      = message.startsWith("[IMAGE]");
            boolean isRich       = message.startsWith("[RICH]");

            if (!isPartial && !isRecognized && !isImage && !isRich) {
                return "ERROR: Unknown message type";
            }

            String clientName = extractClientName(message);
            String text = extractText(message);
            if (clientName == null || text == null) {
                return "ERROR: Invalid message format";
            }

            ClientSession session = clients.computeIfAbsent(clientName, ClientSession::new);
            session.updateActivity();

            if (isRich) {
                return handleRich(clientName, text, timestamp);
            }

            if (isImage) {
                return handleImage(clientName, text, timestamp);
            }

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

    // ============================================================
    //  Обработка одиночного изображения
    // ============================================================

    private String handleImage(String clientName, String base64, String timestamp) {
        try {
            String clean = stripDataUrlPrefix(base64);

            byte[] bytes = Base64.getDecoder().decode(clean);
            if (bytes.length == 0) {
                return "ERROR: Empty image";
            }

            Files.createDirectories(IMAGES_DIR);

            String safeClient = clientName.replaceAll("[^A-Za-z0-9._-]", "_");
            String safeTs = timestamp.replace(':', '-');
            String fileName = safeTs + "_" + safeClient + "_" + UUID.randomUUID() + ".png";
            Path file = IMAGES_DIR.resolve(fileName);
            Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);

            int[] dims = readPngDimensions(bytes);
            int w = dims != null ? dims[0] : 0;
            int h = dims != null ? dims[1] : 0;

            String text = "[Изображение: " + fileName + "]";
            TranscriptEntry entry = new TranscriptEntry(
                    text, timestamp, clean, file.toAbsolutePath().toString(), w, h);

            ClientSession session = clients.computeIfAbsent(clientName, ClientSession::new);
            session.updateActivity();

            if (gui != null) {
                gui.addFinalTextWithEntry(clientName, entry);
            }
            notifyFinalEntry(clientName, entry);

            return "OK: Image (" + w + "x" + h + ")";
        } catch (Exception e) {
            System.err.println("Ошибка обработки изображения: " + e.getMessage());
            return "ERROR: " + e.getMessage();
        }
    }

    // ============================================================
    //  Обработка rich-сообщения
    // ============================================================

    private String handleRich(String clientName, String jsonText, String timestamp) {
        try {
            JSONObject obj = new JSONObject(jsonText);
            String text = obj.optString("text", "");
            JSONArray imagesArr = obj.optJSONArray("images");

            List<TranscriptEntry.AttachedImage> attached = new ArrayList<>();
            int savedCount = 0;

            if (imagesArr != null && imagesArr.length() > 0) {
                Files.createDirectories(IMAGES_DIR);

                String safeClient = clientName.replaceAll("[^A-Za-z0-9._-]", "_");
                String safeTs = timestamp.replace(':', '-');

                for (int i = 0; i < imagesArr.length(); i++) {
                    JSONObject imgObj = imagesArr.optJSONObject(i);
                    if (imgObj == null) continue;

                    String imgId = imgObj.optString("id", "IMG_" + (i + 1));
                    String alt = imgObj.optString("alt", "");
                    String base64 = stripDataUrlPrefix(imgObj.optString("base64", ""));
                    int declaredW = imgObj.optInt("width", 0);
                    int declaredH = imgObj.optInt("height", 0);

                    if (base64.isEmpty()) continue;

                    byte[] bytes;
                    try {
                        bytes = Base64.getDecoder().decode(base64);
                    } catch (Exception decEx) {
                        System.err.println("handleRich: ошибка base64 для " + imgId + ": "
                                + decEx.getMessage());
                        continue;
                    }
                    if (bytes.length == 0) continue;

                    String safeImgId = imgId.replaceAll("[^A-Za-z0-9._-]", "_");
                    String fileName = "rich_" + safeTs + "_" + safeClient + "_"
                            + safeImgId + "_" + UUID.randomUUID() + ".png";
                    Path file = IMAGES_DIR.resolve(fileName);
                    Files.write(file, bytes,
                            StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);

                    int w = declaredW;
                    int h = declaredH;
                    if (w <= 0 || h <= 0) {
                        int[] dims = readPngDimensions(bytes);
                        if (dims != null) {
                            w = dims[0];
                            h = dims[1];
                        }
                    }

                    if (imgId != null && !imgId.isEmpty()) {
                        text = text.replace("](" + imgId + ")", "](" + fileName + ")");
                        text = text.replace("[" + imgId + "]", "[" + fileName + "]");
                        text = text.replace("[" + imgId + ":", "[" + fileName + ":");
                    }

                    attached.add(new TranscriptEntry.AttachedImage(
                            imgId, alt, base64,
                            file.toAbsolutePath().toString(), w, h));
                    savedCount++;
                }
            }

            TranscriptEntry entry = new TranscriptEntry(text, timestamp, attached);

            ClientSession session = clients.computeIfAbsent(clientName, ClientSession::new);
            session.updateActivity();

            if (gui != null) {
                gui.addFinalTextWithEntry(clientName, entry);
            }
            notifyFinalEntry(clientName, entry);

            return "OK: Rich (" + (text != null ? text.length() : 0)
                    + " chars, " + savedCount + " images)";
        } catch (Exception e) {
            System.err.println("Ошибка обработки RICH: " + e.getMessage());
            e.printStackTrace();
            return "ERROR: " + e.getMessage();
        }
    }

    private static String stripDataUrlPrefix(String base64) {
        if (base64 == null) return "";
        String clean = base64.trim();
        int comma = clean.indexOf(',');
        if (clean.startsWith("data:") && comma > 0) {
            clean = clean.substring(comma + 1);
        }
        return clean;
    }

    private static int[] readPngDimensions(byte[] bytes) {
        if (bytes == null || bytes.length < 24) return null;
        if ((bytes[0] & 0xFF) != 0x89 || bytes[1] != 'P' || bytes[2] != 'N' || bytes[3] != 'G') {
            return null;
        }
        int width = ((bytes[16] & 0xFF) << 24)
                | ((bytes[17] & 0xFF) << 16)
                | ((bytes[18] & 0xFF) << 8)
                | (bytes[19] & 0xFF);
        int height = ((bytes[20] & 0xFF) << 24)
                | ((bytes[21] & 0xFF) << 16)
                | ((bytes[22] & 0xFF) << 8)
                | (bytes[23] & 0xFF);
        return new int[] { width, height };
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