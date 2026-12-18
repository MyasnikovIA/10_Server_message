// background.js
// 1) Обрабатывает команду Ctrl+Shift+Y — шлёт content.js {action: "copyBlocks"}.
// 2) Принимает от content.js {action: "sendToServer"} и делает POST / на
//    сервер стенографа (проект 2). Формат тела:
//        [RECOGNIZED][<authorName>]<text>
//    в URL-кодировке. Ответ сервера: строка, начинающаяся с "OK:" — успех.
// 3) Принимает {action: "captureArea", rect, dpr} — делает скриншот видимой
//    области вкладки и вырезает нужный прямоугольник (OffscreenCanvas).
//    Возвращает {ok: true, base64, width, height}.
// 4) Принимает {action: "sendImageToServer", serverUrl, authorName, base64} —
//    POST / с телом [IMAGE][<authorName>]<base64> (URL-кодировано).

chrome.commands.onCommand.addListener((command) => {
    if (command !== "copy_blocks_hotkey") return;

    chrome.tabs.query({ active: true, currentWindow: true }, (tabs) => {
        const tab = tabs && tabs[0];
        if (!tab || tab.id === undefined) return;

        chrome.tabs.sendMessage(
            tab.id,
            { action: "copyBlocks" },
            () => {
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
        return true;
    }

    if (msg && msg.action === "captureArea") {
        captureAndCrop(msg.rect, msg.dpr)
            .then(sendResponse)
            .catch(err => sendResponse({ ok: false, error: String(err) }));
        return true;
    }

    if (msg && msg.action === "sendImageToServer") {
        sendImageToServer(msg.serverUrl, msg.authorName, msg.base64)
            .then(sendResponse)
            .catch(err => sendResponse({ ok: false, error: String(err) }));
        return true;
    }
});

// ============================================================
//  Отправка текста
// ============================================================

async function sendToServer(serverUrl, authorName, text) {
    if (!serverUrl || !String(serverUrl).trim()) {
        return { ok: false, error: "serverUrl не задан" };
    }
    if (!text || !String(text).trim()) {
        return { ok: false, error: "пустой текст" };
    }

    const base = String(serverUrl).trim().replace(/\/+$/, "");
    const author = String(authorName || "ChromeExtension").trim();

    if (author.includes("]")) {
        return { ok: false, error: "authorName содержит недопустимый символ ']'" };
    }

    const message = `[RECOGNIZED][${author}]${text}`;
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

// ============================================================
//  Захват области видимой вкладки (скриншот → кроп → base64)
// ============================================================

function captureVisibleTabPng() {
    return new Promise((resolve, reject) => {
        try {
            chrome.tabs.captureVisibleTab(null, { format: "png" }, (dataUrl) => {
                if (chrome.runtime.lastError) {
                    reject(new Error(chrome.runtime.lastError.message));
                } else if (!dataUrl) {
                    reject(new Error("captureVisibleTab вернул пустой результат"));
                } else {
                    resolve(dataUrl);
                }
            });
        } catch (e) {
            reject(e);
        }
    });
}

async function captureAndCrop(rect, dpr) {
    if (!rect || rect.w < 1 || rect.h < 1) {
        return { ok: false, error: "Некорректный прямоугольник" };
    }
    const scale = (dpr && dpr > 0) ? dpr : 1;

    const dataUrl = await captureVisibleTabPng();
    const blob = await (await fetch(dataUrl)).blob();
    const bitmap = await createImageBitmap(blob);

    const sx = Math.max(0, Math.round(rect.x * scale));
    const sy = Math.max(0, Math.round(rect.y * scale));

    let sw = Math.round(rect.w * scale);
    let sh = Math.round(rect.h * scale);

    // Ограничиваем размерами изображения
    if (sx >= bitmap.width || sy >= bitmap.height) {
        return { ok: false, error: "Область за пределами изображения" };
    }
    sw = Math.max(1, Math.min(sw, bitmap.width - sx));
    sh = Math.max(1, Math.min(sh, bitmap.height - sy));

    const canvas = new OffscreenCanvas(sw, sh);
    const ctx = canvas.getContext("2d");
    ctx.drawImage(bitmap, sx, sy, sw, sh, 0, 0, sw, sh);

    const outBlob = await canvas.convertToBlob({ type: "image/png" });
    const buffer = await outBlob.arrayBuffer();
    const base64 = arrayBufferToBase64(buffer);

    return { ok: true, base64: base64, width: sw, height: sh };
}

function arrayBufferToBase64(buffer) {
    const bytes = new Uint8Array(buffer);
    const chunkSize = 0x8000;
    let binary = "";
    for (let i = 0; i < bytes.length; i += chunkSize) {
        const sub = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
        binary += String.fromCharCode.apply(null, sub);
    }
    return btoa(binary);
}

// ============================================================
//  Отправка изображения
// ============================================================

async function sendImageToServer(serverUrl, authorName, base64) {
    if (!serverUrl || !String(serverUrl).trim()) {
        return { ok: false, error: "serverUrl не задан" };
    }
    if (!base64 || !String(base64).trim()) {
        return { ok: false, error: "пустые данные изображения" };
    }

    const base = String(serverUrl).trim().replace(/\/+$/, "");
    const author = String(authorName || "ChromeExtension").trim();

    if (author.includes("]")) {
        return { ok: false, error: "authorName содержит недопустимый символ ']'" };
    }

    const message = `[IMAGE][${author}]${base64}`;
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