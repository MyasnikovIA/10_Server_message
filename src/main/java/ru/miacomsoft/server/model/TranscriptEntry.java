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

    public TranscriptEntry(String text, String timestamp, boolean isPartial) {
        this.id = UUID.randomUUID().toString();
        this.createdAtMillis = System.currentTimeMillis();
        this.text = text;
        this.timestamp = timestamp;
        this.isPartial = isPartial;
        this.isFinalized = !isPartial;
        this.selected = false;
        this.sentToLlm = false;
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

    @Override
    public String toString() {
        return "[" + timestamp + "] " + text;
    }
}