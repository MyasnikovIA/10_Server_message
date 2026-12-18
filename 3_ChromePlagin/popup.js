// popup.js — окно настроек плагина

const DEFAULTS = {
    serverUrl: 'http://192.168.131.111:8080',
    authorName: 'ChromeExtension',
    enabled: false
};

const serverUrlEl = document.getElementById('serverUrl');
const authorNameEl = document.getElementById('authorName');
const enabledEl = document.getElementById('enabled');
const saveEl = document.getElementById('save');
const statusEl = document.getElementById('status');

function setStatus(text, kind) {
    statusEl.textContent = text;
    statusEl.className = 'status' + (kind ? ' ' + kind : '');
}

function loadSettings() {
    chrome.storage.local.get(DEFAULTS, (data) => {
        serverUrlEl.value = data.serverUrl || '';
        authorNameEl.value = data.authorName || '';
        enabledEl.checked = !!data.enabled;
    });
}

function saveSettings() {
    const serverUrl = serverUrlEl.value.trim().replace(/\/+$/, '');
    const authorName = authorNameEl.value.trim();
    const enabled = enabledEl.checked;

    if (!serverUrl) {
        setStatus('Укажите URL сервера', 'err');
        return;
    }
    if (!/^https?:\/\//i.test(serverUrl)) {
        setStatus('URL должен начинаться с http:// или https://', 'err');
        return;
    }
    if (!authorName) {
        setStatus('Укажите имя источника', 'err');
        return;
    }

    saveEl.disabled = true;
    setStatus('Сохранение…', 'info');

    chrome.storage.local.set({ serverUrl, authorName, enabled }, () => {
        saveEl.disabled = false;
        if (chrome.runtime.lastError) {
            setStatus('Ошибка сохранения: ' + chrome.runtime.lastError.message, 'err');
            return;
        }
        setStatus(
            enabled
                ? '✓ Сохранено. Плагин включён — горячие клавиши в консоли.'
                : '✓ Сохранено. Плагин выключен.',
            'ok'
        );
        setTimeout(() => setStatus('', ''), 2500);
    });
}

saveEl.addEventListener('click', saveSettings);
document.addEventListener('DOMContentLoaded', loadSettings);