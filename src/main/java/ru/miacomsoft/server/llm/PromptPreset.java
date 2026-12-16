package ru.miacomsoft.server.llm;

import java.util.UUID;

/**
 * Пресет промпта — соответствует одной программируемой кнопке в панели LLM.
 *
 *   • title — заголовок кнопки (короткий);
 *   • body  — многострочный текст, который вставляется в основной промпт
 *             при нажатии на кнопку.
 */
public final class PromptPreset {

    private final String id;
    private String title;
    private String body;

    public PromptPreset(String title, String body) {
        this.id = UUID.randomUUID().toString();
        this.title = title == null ? "" : title;
        this.body = body == null ? "" : body;
    }

    public PromptPreset(String id, String title, String body) {
        this.id = (id == null || id.isEmpty()) ? UUID.randomUUID().toString() : id;
        this.title = title == null ? "" : title;
        this.body = body == null ? "" : body;
    }

    public String getId()    { return id; }
    public String getTitle() { return title; }
    public String getBody()  { return body; }

    public void setTitle(String title) { this.title = title == null ? "" : title; }
    public void setBody(String body)   { this.body  = body  == null ? "" : body; }

    @Override
    public String toString() {
        return title;
    }
}