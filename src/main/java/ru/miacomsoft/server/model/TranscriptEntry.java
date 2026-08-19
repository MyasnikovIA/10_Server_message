package ru.miacomsoft.server.model;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class TranscriptEntry {
    private String text;
    private String timestamp;
    private boolean isPartial;
    private boolean isFinalized;
    private boolean selected;

    public TranscriptEntry(String text, String timestamp, boolean isPartial) {
        this.text = text;
        this.timestamp = timestamp;
        this.isPartial = isPartial;
        this.isFinalized = !isPartial;
        this.selected = false;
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
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    @Override
    public String toString() {
        return "[" + timestamp + "] " + text;
    }
}