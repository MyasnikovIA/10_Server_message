// background.js
// 1) Обрабатывает команду Ctrl+Shift+Y — шлёт content.js {action: "copyBlocks"}.
// 2) Принимает от content.js {action: "sendToServer"} и делает POST / на
//    сервер стенографа (проект 2). Формат тела:
//        [RECOGNIZED][<authorName>]<text>
//    в URL-кодировке. Ответ сервера: строка, начинающаяся с "OK:" — успех.

chrome.commands.onCommand.addListener((command) => {
    if (command !== "copy_blocks_hotkey") return;

    chrome.tabs.query({ active: true, currentWindow: true }, (tabs) => {
        const tab = tabs && tabs[0];
        if (!tab || tab.id === undefined) return;

        chrome.tabs.sendMessage(
            tab.id,
            { action: "copyBlocks" },
            () => {
                // Читаем lastError, иначе Chrome ругается "Unchecked runtime.lastError"
                if (chrome.runtime.lastError) {
                    console.warn(
                        "Multi-Block: не удалось отправить команду на вкладку:",
                        chrome.runtime.lastError.message
                    );
                }
            }
        );
    });
});

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (msg && msg.action === "sendToServer") {
        sendToServer(msg.serverUrl, msg.authorName, msg.text)
            .then(sendResponse)
            .catch(err => sendResponse({ ok: false, error: String(err) }));
        // Возвращаем true, чтобы sendResponse остался валиден после async
        return true;
    }
});

async function sendToServer(serverUrl, authorName, text) {
    if (!serverUrl || !String(serverUrl).trim()) {
        return { ok: false, error: "serverUrl не задан" };
    }
    if (!text || !String(text).trim()) {
        return { ok: false, error: "пустой текст" };
    }

    const base = String(serverUrl).trim().replace(/\/+$/, "");
    const author = String(authorName || "ChromeExtension").trim();

    // ']' внутри authorName сломает разбор на сервере (extractClientName)
    if (author.includes("]")) {
        return { ok: false, error: "authorName содержит недопустимый символ ']'" };
    }

    const message = `[RECOGNIZED][${author}]${text}`;

    // URL-кодируем тело: сервер применит URLDecoder.decode()
    // и получит исходный текст без искажений ('+', '%' и т.п.).
    const encodedBody = encodeURIComponent(message);

    try {
        const resp = await fetch(base + "/", {
            method: "POST",
            headers: {
                "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8"
            },
            body: encodedBody
        });

        if (!resp.ok) {
            return { ok: false, status: resp.status, error: "HTTP " + resp.status };
        }

        const body = await resp.text();
        if (body.startsWith("OK:")) {
            return { ok: true, status: resp.status, body: body };
        }
        return { ok: false, status: resp.status, error: "Ответ сервера: " + body };
    } catch (e) {
        return { ok: false, error: e && e.message ? e.message : String(e) };
    }
}