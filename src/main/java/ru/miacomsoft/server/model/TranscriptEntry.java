package ru.miacomsoft.server.model;

import java.util.UUID;

public class TranscriptEntry {
    private final String id;
    private final long createdAtMillis;
    private String text;
    private String timestamp;
    private boolean isPartial;
    private boolean isFinalized;
    private boolean selected;
    private boolean sentToLlm;

    // ---- Изображение ----
    private boolean isImage;
    private String imageBase64;
    private String imagePath;
    private int imageWidth;
    private int imageHeight;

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
    }

    public String getId() {
        return id;
    }

    public long getCreatedAtMillis() {
        return createdAtMillis;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public String getTimestamp() {
        return timestamp;
    }

    public boolean isPartial() {
        return isPartial;
    }

    public boolean isFinalized() {
        return isFinalized;
    }

    public void setFinalized(boolean finalized) {
        isFinalized = finalized;
        if (finalized) {
            isPartial = false;
        }
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public boolean isSentToLlm() {
        return sentToLlm;
    }

    public void setSentToLlm(boolean sentToLlm) {
        this.sentToLlm = sentToLlm;
    }

    // ---- Изображение ----

    public boolean isImage() {
        return isImage;
    }

    public String getImageBase64() {
        return imageBase64;
    }

    public String getImagePath() {
        return imagePath;
    }

    public int getImageWidth() {
        return imageWidth;
    }

    public int getImageHeight() {
        return imageHeight;
    }

    @Override
    public String toString() {
        if (isImage) {
            return "[" + timestamp + "] " + text;
        }
        return "[" + timestamp + "] " + text;
    }
}