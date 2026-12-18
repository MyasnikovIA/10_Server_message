package ru.miacomsoft.server.model;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public class TranscriptEntry {

    /**
     * Прикреплённое изображение к текстовой записи (rich-сообщение из плагина).
     */
    public static final class AttachedImage {
        private final String id;
        private final String alt;
        private final String base64;
        private final String path;
        private final int width;
        private final int height;

        public AttachedImage(String id, String alt, String base64,
                             String path, int width, int height) {
            this.id = id == null ? "" : id;
            this.alt = alt == null ? "" : alt;
            this.base64 = base64 == null ? "" : base64;
            this.path = path == null ? "" : path;
            this.width = width;
            this.height = height;
        }

        public String getId()     { return id; }
        public String getAlt()    { return alt; }
        public String getBase64() { return base64; }
        public String getPath()   { return path; }
        public int getWidth()     { return width; }
        public int getHeight()    { return height; }

        @Override
        public String toString() {
            return id + (alt.isEmpty() ? "" : " (" + alt + ")");
        }
    }

    private final String id;
    private final long createdAtMillis;
    private String text;
    private String timestamp;
    private boolean isPartial;
    private boolean isFinalized;
    private boolean selected;
    private boolean sentToLlm;

    // ---- Одиночное изображение (скриншот выделенной области) ----
    private boolean isImage;
    private String imageBase64;
    private String imagePath;
    private int imageWidth;
    private int imageHeight;

    // ---- Прикреплённые изображения (rich-сообщение) ----
    private List<AttachedImage> attachedImages;

    public TranscriptEntry(String text, String timestamp, boolean isPartial) {
        this.id = UUID.randomUUID().toString();
        this.createdAtMillis = System.currentTimeMillis();
        this.text = text;
        this.timestamp = timestamp;
        this.isPartial = isPartial;
        this.isFinalized = !isPartial;
        this.selected = false;
        this.sentToLlm = false;
        this.isImage = false;
        this.attachedImages = null;
    }

    public TranscriptEntry(String text, String timestamp,
                           String imageBase64, String imagePath,
                           int imageWidth, int imageHeight) {
        this.id = UUID.randomUUID().toString();
        this.createdAtMillis = System.currentTimeMillis();
        this.text = text;
        this.timestamp = timestamp;
        this.isPartial = false;
        this.isFinalized = true;
        this.selected = false;
        this.sentToLlm = false;
        this.isImage = true;
        this.imageBase64 = imageBase64;
        this.imagePath = imagePath;
        this.imageWidth = imageWidth;
        this.imageHeight = imageHeight;
        this.attachedImages = null;
    }

    public TranscriptEntry(String text, String timestamp,
                           List<AttachedImage> attachedImages) {
        this.id = UUID.randomUUID().toString();
        this.createdAtMillis = System.currentTimeMillis();
        this.text = text;
        this.timestamp = timestamp;
        this.isPartial = false;
        this.isFinalized = true;
        this.selected = false;
        this.sentToLlm = false;
        this.isImage = false;
        this.attachedImages = (attachedImages == null || attachedImages.isEmpty())
                ? null : new ArrayList<>(attachedImages);
    }

    public String getId() { return id; }

    public long getCreatedAtMillis() { return createdAtMillis; }

    public String getText() { return text; }

    public void setText(String text) { this.text = text; }

    public String getTimestamp() { return timestamp; }

    public boolean isPartial() { return isPartial; }

    public boolean isFinalized() { return isFinalized; }

    public void setFinalized(boolean finalized) {
        isFinalized = finalized;
        if (finalized) isPartial = false;
    }

    public boolean isSelected() { return selected; }

    public void setSelected(boolean selected) { this.selected = selected; }

    public boolean isSentToLlm() { return sentToLlm; }

    public void setSentToLlm(boolean sentToLlm) { this.sentToLlm = sentToLlm; }

    // ---- Одиночное изображение ----

    public boolean isImage() { return isImage; }

    public String getImageBase64() { return imageBase64; }

    public String getImagePath() { return imagePath; }

    public int getImageWidth() { return imageWidth; }

    public int getImageHeight() { return imageHeight; }

    // ---- Прикреплённые изображения (rich) ----

    public boolean hasAttachedImages() {
        return attachedImages != null && !attachedImages.isEmpty();
    }

    public List<AttachedImage> getAttachedImages() {
        return attachedImages == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(attachedImages);
    }

    public boolean hasAnyImages() {
        return isImage || hasAttachedImages();
    }

    public List<String> getAllImageBase64() {
        List<String> result = new ArrayList<>();
        if (isImage && imageBase64 != null && !imageBase64.isEmpty()) {
            result.add(imageBase64);
        }
        if (attachedImages != null) {
            for (AttachedImage img : attachedImages) {
                if (img != null && img.getBase64() != null && !img.getBase64().isEmpty()) {
                    result.add(img.getBase64());
                }
            }
        }
        return result;
    }

    /**
     * Удаляет с диска все файлы изображений, связанные с этой записью.
     * Безопасно вызывать повторно (deleteIfExists).
     */
    public void deleteImageFiles() {
        if (imagePath != null && !imagePath.isEmpty()) {
            deleteFileQuietly(imagePath);
        }
        if (attachedImages != null) {
            for (AttachedImage img : attachedImages) {
                if (img != null && img.getPath() != null && !img.getPath().isEmpty()) {
                    deleteFileQuietly(img.getPath());
                }
            }
        }
    }

    private static void deleteFileQuietly(String path) {
        try {
            boolean deleted = Files.deleteIfExists(Paths.get(path));
            if (deleted) {
                System.out.println("Удалён файл изображения: " + path);
            }
        } catch (Exception e) {
            System.err.println("Не удалось удалить файл изображения " + path + ": " + e.getMessage());
        }
    }

    @Override
    public String toString() {
        return "[" + timestamp + "] " + text;
    }
}