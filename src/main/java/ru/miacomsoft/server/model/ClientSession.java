package ru.miacomsoft.server.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class ClientSession {
    private String clientName;
    private List<TranscriptEntry> entries;
    private TranscriptEntry currentPartialEntry;
    private long lastActivity;
    private boolean active;
    private Set<TranscriptEntry> selectedEntriesInOrder;

    public ClientSession(String clientName) {
        this.clientName = clientName;
        this.entries = new ArrayList<>();
        this.currentPartialEntry = null;
        this.lastActivity = System.currentTimeMillis();
        this.active = true;
        this.selectedEntriesInOrder = new LinkedHashSet<>();
    }

    public String getClientName() { return clientName; }
    public List<TranscriptEntry> getEntries() { return entries; }
    public TranscriptEntry getCurrentPartialEntry() { return currentPartialEntry; }
    public void setCurrentPartialEntry(TranscriptEntry entry) { this.currentPartialEntry = entry; }
    public long getLastActivity() { return lastActivity; }
    public void updateActivity() { this.lastActivity = System.currentTimeMillis(); }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }

    public void addEntry(TranscriptEntry entry) {
        entries.add(entry);
        updateActivity();
    }

    /**
     * Полностью удалить запись из сессии (используется кнопкой ✕ в LlmPanel
     * и «Удалить все»). Убирает из entries, из selectedEntriesInOrder
     * и сбрасывает currentPartialEntry, если совпало.
     */
    public void removeEntry(TranscriptEntry entry) {
        if (entry == null) return;
        entries.remove(entry);
        if (entry == currentPartialEntry) {
            currentPartialEntry = null;
        }
        selectedEntriesInOrder.remove(entry);
        updateActivity();
    }

    public void clearEntries() {
        entries.clear();
        currentPartialEntry = null;
        selectedEntriesInOrder.clear();
    }

    public String getFullText() {
        StringBuilder sb = new StringBuilder();
        for (TranscriptEntry entry : entries) {
            if (!entry.isPartial()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(entry.getText());
            }
        }
        return sb.toString();
    }

    public String getSelectedTextWithPrefix(String clientName) {
        if (selectedEntriesInOrder.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (TranscriptEntry entry : selectedEntriesInOrder) {
            if (count > 0) sb.append("\n\n");
            sb.append("[").append(clientName).append("]: ").append(entry.getText());
            count++;
        }
        return sb.toString();
    }

    public void selectAllEntries(boolean selected) {
        if (selected) {
            for (TranscriptEntry entry : entries) {
                entry.setSelected(true);
                selectedEntriesInOrder.add(entry);
            }
        } else {
            for (TranscriptEntry entry : entries) {
                entry.setSelected(false);
            }
            selectedEntriesInOrder.clear();
        }
    }

    public void toggleEntrySelection(TranscriptEntry entry) {
        if (entry == null) return;
        boolean newState = !entry.isSelected();
        entry.setSelected(newState);
        if (newState) {
            selectedEntriesInOrder.add(entry);
        } else {
            selectedEntriesInOrder.remove(entry);
        }
    }

    public List<TranscriptEntry> getSelectedEntriesInOrder() {
        return new ArrayList<>(selectedEntriesInOrder);
    }

    public void clearSelectedEntries() {
        for (TranscriptEntry entry : selectedEntriesInOrder) {
            entry.setSelected(false);
        }
        selectedEntriesInOrder.clear();
    }

    public void replacePartialWithFinal(TranscriptEntry partialEntry, TranscriptEntry finalEntry) {
        int index = entries.indexOf(partialEntry);
        if (index != -1) {
            entries.set(index, finalEntry);
            if (selectedEntriesInOrder.contains(partialEntry)) {
                selectedEntriesInOrder.remove(partialEntry);
                selectedEntriesInOrder.add(finalEntry);
                finalEntry.setSelected(true);
            }
        }
    }
}