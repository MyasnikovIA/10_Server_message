// content.js - Multi-Block Text Copier (v2.3)
// R/К — выбор элемента: картинка → [IMAGE], блок → [RICH] (чистый текст + картинки)
// S/Ы — выделение области курсором → скриншот → [IMAGE]
(function () {
  'use strict';

  // ========== НАСТРОЙКИ ==========
  const settings = {
    serverUrl: 'http://192.168.15.3:8080',
    authorName: 'ChromeExtension',
    enabled: false
  };

  // ========== РЕЖИМ ВЫБОРА ЭЛЕМЕНТА ==========
  let isElementSelectionMode = false;
  let highlightedElement = null;
  let originalCursor = '';
  let originalOutline = '';

  // ========== РЕЖИМ ВЫДЕЛЕНИЯ ОБЛАСТИ ==========
  let isAreaSelectionMode = false;
  let areaOverlay = null;
  let areaRectEl = null;
  let areaDragging = false;
  let areaStartX = 0;
  let areaStartY = 0;

  // ========== ЗАГРУЗКА НАСТРОЕК ==========
  function loadSettings(callback) {
    chrome.storage.local.get(
      { serverUrl: settings.serverUrl, authorName: settings.authorName, enabled: false },
      (data) => {
        settings.serverUrl = data.serverUrl || settings.serverUrl;
        settings.authorName = data.authorName || settings.authorName;
        settings.enabled = !!data.enabled;
        if (typeof callback === 'function') callback();
      }
    );
  }

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== 'local') return;

    if (changes.enabled) {
      const wasEnabled = settings.enabled;
      settings.enabled = !!changes.enabled.newValue;

      if (!wasEnabled && settings.enabled) {
        console.log('✅ Multi-Block Text Copier: плагин ВКЛЮЧЁН');
        printHotkeys();
      } else if (wasEnabled && !settings.enabled) {
        console.log('⏹ Multi-Block Text Copier: плагин ВЫКЛЮЧЕН');
        if (isElementSelectionMode) stopElementSelection();
        if (isAreaSelectionMode) stopAreaSelection();
      }
    }
    if (changes.serverUrl) {
      settings.serverUrl = changes.serverUrl.newValue || settings.serverUrl;
    }
    if (changes.authorName) {
      settings.authorName = changes.authorName.newValue || settings.authorName;
    }
  });

  function printHotkeys() {
    console.log('📌 Горячие клавиши Multi-Block Text Copier:');
    console.log('   • Q + W  /  Й + Ц — скопировать блоки (описание + код + картинки)');
    console.log('   • T / Е           — скопировать блоки (дубль)');
    console.log('   • R / К           — выбрать элемент (текст или картинку)');
    console.log('   • S / Ы           — выделить область и отправить как картинку');
    console.log('   • Esc             — отменить выбор/выделение');
    console.log('   • Ctrl + Shift + Y — скопировать блоки (глобальная команда)');
    console.log(`   📡 Сервер: ${settings.serverUrl}`);
    console.log(`   🏷 Имя источника: ${settings.authorName}`);
  }

  // ========== КОПИРОВАНИЕ ТЕКСТА + ОТПРАВКА ==========
  function copyAndSend(text, sourceDesc) {
    if (!text || !text.trim()) {
      console.warn('⚠️ Нет текста для копирования');
      return;
    }

    navigator.clipboard.writeText(text)
      .then(() => {
        console.log(`📋 [${sourceDesc}] скопировано в буфер (${text.length} симв.)`);
        sendToServerAndMaybeClear(text, sourceDesc);
      })
      .catch((err) => {
        console.error('❌ Ошибка записи в буфер:', err);
      });
  }

  function sendToServerAndMaybeClear(text, sourceDesc) {
    if (!settings.enabled) {
      console.log('ℹ️ Плагин выключен — на сервер не отправляем, буфер сохранён.');
      return;
    }

    chrome.runtime.sendMessage(
      {
        action: 'sendToServer',
        serverUrl: settings.serverUrl,
        authorName: settings.authorName,
        text: text
      },
      (resp) => {
        if (chrome.runtime.lastError) {
          console.warn('⚠️ Не удалось связаться с background:', chrome.runtime.lastError.message);
          console.log('ℹ️ Буфер НЕ очищен — сообщение осталось в буфере обмена.');
          return;
        }

        if (resp && resp.ok) {
          console.log(`✅ Сервер принял [${sourceDesc}]. Очищаем буфер обмена.`);
          clearClipboard();
        } else {
          console.warn('❌ Сервер не принял сообщение:',
            resp && resp.error ? resp.error : 'нет ответа');
          console.log('ℹ️ Буфер НЕ очищен — сообщение осталось в буфере обмена.');
        }
      }
    );
  }

  function clearClipboard() {
    navigator.clipboard.writeText('')
      .then(() => console.log('🧹 Буфер обмена очищен.'))
      .catch((err) => console.warn('⚠️ Не удалось очистить буфер:', err));
  }

  // ========== RICH (текст со структурой + вложенные картинки) ==========
  function copyRichAndSend(rich, sourceDesc) {
    if (!rich || !rich.text || !rich.text.trim()) {
      console.warn('⚠️ Нет текста для копирования');
      return;
    }

    navigator.clipboard.writeText(rich.text)
      .then(() => {
        console.log(`📋 [${sourceDesc}] скопировано в буфер (${rich.text.length} симв., ` +
          `картинок: ${rich.images ? rich.images.length : 0})`);
        sendRichToServerAndMaybeClear(rich, sourceDesc);
      })
      .catch((err) => {
        console.error('❌ Ошибка записи в буфер:', err);
      });
  }

  function sendRichToServerAndMaybeClear(rich, sourceDesc) {
    if (!settings.enabled) {
      console.log('ℹ️ Плагин выключен — на сервер не отправляем, буфер сохранён.');
      return;
    }

    const images = (rich.images || []).slice();

    if (images.length === 0) {
      sendToServerAndMaybeClear(rich.text, sourceDesc);
      return;
    }

    resolveImagesToBase64(images, (resolvedImages) => {
      chrome.runtime.sendMessage(
        {
          action: 'sendRichToServer',
          serverUrl: settings.serverUrl,
          authorName: settings.authorName,
          text: rich.text,
          images: resolvedImages
        },
        (resp) => {
          if (chrome.runtime.lastError) {
            console.warn('⚠️ sendRichToServer: ' + chrome.runtime.lastError.message);
            console.log('ℹ️ Буфер НЕ очищен.');
            return;
          }
          if (resp && resp.ok) {
            console.log(`✅ Сервер принял [${sourceDesc}] (текст + ` +
              `${resolvedImages.length} картинок). Очищаем буфер.`);
            clearClipboard();
          } else {
            console.warn('❌ Сервер не принял rich-сообщение:',
              resp && resp.error ? resp.error : 'нет ответа');
            console.log('ℹ️ Буфер НЕ очищен.');
          }
        }
      );
    });
  }

  // ========== ФИЛЬТРЫ КАРТИНОК ==========
  function isTinyImage(w, h) {
    const ww = Number(w) || 0;
    const hh = Number(h) || 0;
    if (ww <= 0 || hh <= 0) return false; // неизвестные размеры не отсекаем здесь
    const mn = Math.min(ww, hh);
    const mx = Math.max(ww, hh);
    // Отсекаем иконки 24×24, 16×16, полоски 14×471 и т.п.
    return (mn < 32 || mx < 48);
  }

  function getClassName(el) {
    if (!el) return '';
    if (typeof el.className === 'string') return el.className;
    if (el.className && typeof el.className.baseVal === 'string') return el.className.baseVal;
    return '';
  }

  function isUiControlElement(el) {
    if (!el || el.nodeType !== 1) return false;
    const tag = el.tagName;
    if (tag === 'BUTTON' || tag === 'SELECT' || tag === 'OPTION') return true;
    if (el.getAttribute && el.getAttribute('role') === 'button') return true;

    const cls = getClassName(el).toLowerCase();
    const txt = (el.textContent || '').trim();
    if (cls && /(^|\s)(btn|button|icon|toolbar|tab-bar|scrollbar|slider|menu|copy|close)(\s|$)/.test(cls)) {
      if (txt.length < 30) return true;
    }
    return false;
  }

  function isElementHidden(el) {
    if (!el || el.nodeType !== 1) return false;
    const tag = el.tagName;
    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT') return true;
    if (el.getAttribute('hidden') !== null) return true;
    if (el.getAttribute('aria-hidden') === 'true') return true;
    try {
      const st = window.getComputedStyle(el);
      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) {
        return true;
      }
    } catch (e) {}
    return false;
  }

  function getBackgroundImageUrl(el) {
    if (!el || !window.getComputedStyle) return null;
    try {
      const bg = window.getComputedStyle(el).backgroundImage;
      if (!bg || bg === 'none') return null;
      const m = bg.match(/url\(["']?([^"')]+)["']?\)/i);
      if (m && m[1]) return m[1];
    } catch (e) {}
    return null;
  }

  function isImageLikeElement(el) {
    if (!el || !el.tagName) return false;
    const tag = el.tagName.toUpperCase();
    if (tag === 'IMG' || tag === 'SVG' || tag === 'CANVAS' || tag === 'PICTURE') return true;
    const bg = getBackgroundImageUrl(el);
    if (bg) {
      const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
      if (!isTinyImage(Math.round(rect.width), Math.round(rect.height))) return true;
    }
    return false;
  }

  // ========== РАСТЕРИЗАЦИЯ DOM-КАРТИНКИ ЧЕРЕЗ CANVAS ==========
  function rasterizeImageElement(imgEl, callback) {
    try {
      const w = imgEl.naturalWidth || imgEl.width;
      const h = imgEl.naturalHeight || imgEl.height;
      if (!w || !h) {
        callback(null);
        return;
      }
      const maxSide = 1600;
      let dw = w, dh = h;
      if (Math.max(w, h) > maxSide) {
        const scale = maxSide / Math.max(w, h);
        dw = Math.max(1, Math.round(w * scale));
        dh = Math.max(1, Math.round(h * scale));
      }
      const canvas = document.createElement('canvas');
      canvas.width = dw;
      canvas.height = dh;
      const ctx = canvas.getContext('2d');
      ctx.fillStyle = '#ffffff';
      ctx.fillRect(0, 0, dw, dh);
      ctx.drawImage(imgEl, 0, 0, dw, dh);
      const pngUrl = canvas.toDataURL('image/png');
      const comma = pngUrl.indexOf(',');
      if (comma > 0) {
        callback({ base64: pngUrl.substring(comma + 1), width: dw, height: dh });
      } else {
        callback(null);
      }
    } catch (e) {
      // SecurityError (tainted canvas) или другая ошибка — fallback будет в вызывающем коде
      callback(null);
    }
  }

  function rasterizeSvgElementToDataUrl(svgElement) {
    try {
      const clone = svgElement.cloneNode(true);
      const rect = svgElement.getBoundingClientRect();
      let w = Math.round(rect.width);
      let h = Math.round(rect.height);
      if (!w || !h) {
        const vb = svgElement.getAttribute('viewBox');
        if (vb) {
          const parts = vb.trim().split(/[\s,]+/).map(Number);
          if (parts.length === 4) {
            w = w || Math.round(parts[2]);
            h = h || Math.round(parts[3]);
          }
        }
      }
      w = Math.max(1, w || 300);
      h = Math.max(1, h || 200);
      const maxSide = 1600;
      const scale = Math.min(1, maxSide / Math.max(w, h));
      const dw = Math.max(1, Math.round(w * scale));
      const dh = Math.max(1, Math.round(h * scale));

      clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg');
      clone.setAttribute('width', String(dw));
      clone.setAttribute('height', String(dh));

      const xml = new XMLSerializer().serializeToString(clone);
      const svg64 = btoa(unescape(encodeURIComponent(xml)));
      return {
        dataUrl: 'data:image/svg+xml;base64,' + svg64,
        width: dw,
        height: dh
      };
    } catch (e) {
      console.warn('rasterizeSvgElement error:', e);
      return null;
    }
  }

  function rasterizeSvgDataUrlToPng(dataUrl, fallbackW, fallbackH, callback) {
    try {
      const img = new Image();
      img.onload = function () {
        try {
          let w = img.naturalWidth || img.width || fallbackW || 800;
          let h = img.naturalHeight || img.height || fallbackH || 600;
          const maxSide = 1600;
          let dw = w, dh = h;
          if (Math.max(w, h) > maxSide) {
            const scale = maxSide / Math.max(w, h);
            dw = Math.max(1, Math.round(w * scale));
            dh = Math.max(1, Math.round(h * scale));
          }
          const canvas = document.createElement('canvas');
          canvas.width = dw;
          canvas.height = dh;
          const ctx = canvas.getContext('2d');
          ctx.fillStyle = '#ffffff';
          ctx.fillRect(0, 0, dw, dh);
          ctx.drawImage(img, 0, 0, dw, dh);
          const pngUrl = canvas.toDataURL('image/png');
          const comma = pngUrl.indexOf(',');
          const base64 = comma > 0 ? pngUrl.substring(comma + 1) : '';
          if (base64) callback({ base64: base64, width: dw, height: dh });
          else callback(null);
        } catch (e) {
          callback(null);
        }
      };
      img.onerror = function () { callback(null); };
      img.src = dataUrl;
    } catch (e) {
      callback(null);
    }
  }

  // ========== РАЗРЕШЕНИЕ КАРТИНОК В BASE64 ==========
  function resolveImagesToBase64(images, onDone) {
    const results = new Array(images.length);
    let remaining = images.length;

    function finishOne(index, item) {
      results[index] = item;
      remaining--;
      if (remaining <= 0) {
        const clean = results.filter(r => r && r.base64);
        onDone(clean);
      }
    }

    function handleItem(img, idx) {
      // 1) Если есть DOM-элемент <img> и он загружен — пробуем canvas (blob:, data:, CORS)
      if (img.elem && img.elem.tagName === 'IMG' && img.elem.naturalWidth > 0) {
        rasterizeImageElement(img.elem, (res) => {
          if (res && res.base64) {
            finishOne(idx, {
              id: img.id,
              alt: img.alt || '',
              base64: res.base64,
              width: res.width || img.width || 0,
              height: res.height || img.height || 0
            });
          } else {
            fallbackSrc(img, idx);
          }
        });
        return;
      }
      fallbackSrc(img, idx);
    }

    function fallbackSrc(img, idx) {
      const src = img.src || '';
      if (!src) {
        finishOne(idx, null);
        return;
      }

      if (img.svg || src.startsWith('data:image/svg+xml')) {
        rasterizeSvgDataUrlToPng(src, img.width, img.height, (res) => {
          if (!res) { finishOne(idx, null); return; }
          finishOne(idx, {
            id: img.id, alt: img.alt || '',
            base64: res.base64, width: res.width, height: res.height
          });
        });
        return;
      }

      if (src.startsWith('data:image/')) {
        const comma = src.indexOf(',');
        if (comma > 0) {
          finishOne(idx, {
            id: img.id, alt: img.alt || '',
            base64: src.substring(comma + 1),
            width: img.width || 0, height: img.height || 0
          });
        } else {
          finishOne(idx, null);
        }
        return;
      }

      chrome.runtime.sendMessage({ action: 'fetchImageBase64', url: src }, (resp) => {
        if (chrome.runtime.lastError || !resp || !resp.ok) {
          console.warn('⚠️ Не удалось получить картинку ' + img.id + ': ' +
            (chrome.runtime.lastError ? chrome.runtime.lastError.message :
              (resp && resp.error ? resp.error : 'нет ответа')));
          finishOne(idx, null);
          return;
        }

        const mime = (resp.mime || '').toLowerCase();
        if (mime.includes('svg')) {
          const svgDataUrl = 'data:image/svg+xml;base64,' + resp.base64;
          rasterizeSvgDataUrlToPng(svgDataUrl, img.width, img.height, (res) => {
            if (!res) { finishOne(idx, null); return; }
            finishOne(idx, {
              id: img.id, alt: img.alt || '',
              base64: res.base64, width: res.width, height: res.height
            });
          });
          return;
        }

        finishOne(idx, {
          id: img.id, alt: img.alt || '',
          base64: resp.base64,
          width: resp.width || img.width || 0,
          height: resp.height || img.height || 0
        });
      });
    }

    if (images.length === 0) {
      onDone([]);
      return;
    }

    images.forEach((img, idx) => handleItem(img, idx));
  }

  // ========== КОПИРОВАНИЕ ПРЕДОПРЕДЕЛЁННЫХ БЛОКОВ ==========
  function copyBlocks() {
    if (!settings.enabled) {
      console.log('ℹ️ Плагин выключен. Включите его через иконку расширения.');
      return;
    }

    const blocks = [
      { selector: '[aria-labelledby="tab-description"]', name: 'ОПИСАНИЕ' },
      { selector: '.view-lines', name: 'КОД' }
    ];

    let allText = '';
    let allImages = [];

    blocks.forEach((block) => {
      const element = document.querySelector(block.selector);
      if (element) {
        const rich = convertToRichText(element);
        if (rich.text.trim()) {
          if (allText) allText += '\n\n';
          if (block.name === 'КОД') {
            allText += `// === ${block.name.toUpperCase()} ===\n${transformCode(rich.text)}`;
          } else {
            allText += `// === ${block.name.toUpperCase()} ===\n${rich.text}`;
          }
          if (block.name !== 'КОД' && rich.images && rich.images.length > 0) {
            allImages = allImages.concat(rich.images);
          }
        }
      }
    });

    if (allText) {
      copyRichAndSend({ text: allText, images: allImages }, 'предопределённые блоки');
    } else {
      console.warn('❌ Блоки не найдены на странице');
    }
  }

  // ========== ЧИСТАЯ КОНВЕРТАЦИЯ HTML → MARKDOWN + КАРТИНКИ ==========
  function convertToRichText(rootElement) {
    const images = [];
    let imgCounter = 0;

    const isCodeRoot = rootElement && rootElement.classList &&
      (rootElement.classList.contains('view-lines') ||
        (rootElement.closest && rootElement.closest('.monaco-editor') && rootElement.matches('.view-lines, .view-lines *')));

    function addImage(src, alt, width, height, svg, elem) {
      imgCounter++;
      const id = 'IMG_' + imgCounter;
      const w = Math.round(Number(width) || 0);
      const h = Math.round(Number(height) || 0);
      images.push({
        id, src: src || '', alt: alt || '', width: w, height: h,
        svg: !!svg, elem: elem || null
      });
      return '[' + id + (alt ? ': ' + alt : '') + ']';
    }

    function processTextNode(node, inCode) {
      let text = node.nodeValue || '';
      if (!text) return '';
      if (inCode) return text;
      text = text.replace(/\u00a0/g, ' ');
      // Схлопываем пробелы/переносы в обычном тексте
      text = text.replace(/\s+/g, ' ');
      return text;
    }

    function processElement(el, inCode) {
      if (!el || el.nodeType !== Node.ELEMENT_NODE) return '';
      if (isElementHidden(el)) return '';
      if (!inCode && isUiControlElement(el)) return '';

      const tag = el.tagName.toLowerCase();

      if (tag === 'source' || tag === 'track' || tag === 'wbr') return '';

      if (inCode) {
        if (tag === 'br') return '\n';
        let res = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) res += processTextNode(child, true);
          else if (child.nodeType === Node.ELEMENT_NODE) res += processElement(child, true);
        }
        return res;
      }

      // ---- Картинки ----
      if (tag === 'img') {
        const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
        let w = el.naturalWidth || el.width || Math.round(rect.width) || 0;
        let h = el.naturalHeight || el.height || Math.round(rect.height) || 0;
        if (w === 0 && h === 0) return '';
        if (isTinyImage(w, h)) return '';

        let rawSrc = el.currentSrc || el.getAttribute('src') ||
          el.getAttribute('data-src') ||
          el.getAttribute('data-lazy-src') ||
          el.src || '';
        if (!rawSrc) return '';
        let absSrc = rawSrc;
        try { absSrc = new URL(rawSrc, document.baseURI).href; } catch (e) {}

        const alt = (el.getAttribute('alt') || el.getAttribute('title') || '').trim();
        const isSvg = absSrc.toLowerCase().includes('.svg') || absSrc.startsWith('data:image/svg+xml');
        return '\n' + addImage(absSrc, alt, w, h, isSvg, el) + '\n';
      }

      if (tag === 'canvas') {
        const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
        const w = el.width || Math.round(rect.width) || 0;
        const h = el.height || Math.round(rect.height) || 0;
        if (w === 0 && h === 0) return '';
        if (isTinyImage(w, h)) return '';
        try {
          const dataUrl = el.toDataURL('image/png');
          if (!dataUrl || dataUrl === 'data:,') return '';
          return '\n' + addImage(dataUrl, el.getAttribute('aria-label') || 'canvas', w, h, false, el) + '\n';
        } catch (e) { return ''; }
      }

      if (tag === 'svg') {
        const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
        let w = Math.round(rect.width);
        let h = Math.round(rect.height);
        if ((w === 0 || h === 0)) {
          const vb = el.getAttribute('viewBox');
          if (vb) {
            const parts = vb.trim().split(/[\s,]+/).map(Number);
            if (parts.length === 4) {
              w = w || Math.round(parts[2]);
              h = h || Math.round(parts[3]);
            }
          }
        }
        if (w === 0 && h === 0) return '';
        if (isTinyImage(w, h)) return '';

        const svgInfo = rasterizeSvgElementToDataUrl(el);
        if (!svgInfo) return '';
        const alt = (el.getAttribute('aria-label') || el.getAttribute('role') || 'svg').trim();
        return '\n' + addImage(svgInfo.dataUrl, alt, svgInfo.width, svgInfo.height, true, el) + '\n';
      }

      if (tag === 'picture') {
        let res = '';
        for (const child of el.childNodes) res += processElement(child, false);
        return res;
      }

      // ---- background-image на крупном блоке ----
      if (['div', 'section', 'figure', 'span', 'a'].includes(tag)) {
        const bgUrl = getBackgroundImageUrl(el);
        if (bgUrl) {
          const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
          const w = Math.round(rect.width || 0);
          const h = Math.round(rect.height || 0);
          const txtLen = (el.textContent || '').trim().length;
          if (!isTinyImage(w, h) && (el.children.length === 0 || txtLen < 40)) {
            let absSrc = bgUrl;
            try { absSrc = new URL(bgUrl, document.baseURI).href; } catch (e) {}
            const isSvg = absSrc.toLowerCase().includes('.svg') || absSrc.startsWith('data:image/svg+xml');
            return '\n' + addImage(absSrc, 'background', w, h, isSvg, null) + '\n';
          }
        }
      }

      // ---- Таблицы ----
      if (tag === 'table') {
        const rows = [];
        const trs = el.querySelectorAll('tr');
        trs.forEach((row) => {
          const cells = Array.from(row.querySelectorAll('td, th')).map((cell) =>
            (cell.textContent || '').trim().replace(/\s+/g, ' ')
          );
          if (cells.length > 0) rows.push('| ' + cells.join(' | ') + ' |');
        });
        if (rows.length > 0) {
          const sep = '| ' + rows[0].split('|').slice(1, -1).map(() => '---').join(' | ') + ' |';
          return '\n\n' + rows[0] + '\n' + sep + '\n' + rows.slice(1).join('\n') + '\n\n';
        }
        return '';
      }

      // ---- Заголовки ----
      if (/^h[1-6]$/.test(tag)) {
        const level = parseInt(tag.charAt(1), 10);
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        inner = inner.replace(/\s+/g, ' ').trim();
        if (!inner) return '';
        return '\n\n' + '#'.repeat(level) + ' ' + inner + '\n\n';
      }

      // ---- Параграф / блоки ----
      if (tag === 'p') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        inner = inner.trim();
        if (!inner) return '';
        return '\n\n' + inner + '\n\n';
      }

      if (tag === 'br') return '\n';
      if (tag === 'hr') return '\n---\n';

      if (tag === 'li') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        inner = inner.trim().replace(/\n+/g, ' ');
        if (!inner) return '';
        return '\n• ' + inner;
      }

      if (tag === 'ul' || tag === 'ol') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        return inner ? '\n' + inner + '\n' : '';
      }

      if (tag === 'blockquote') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        const lines = inner.trim().split('\n').map(l => l.trim()).filter(Boolean);
        if (!lines.length) return '';
        return '\n\n' + lines.map(l => '> ' + l).join('\n') + '\n\n';
      }

      if (tag === 'pre') {
        let raw = (el.textContent || '').replace(/\u00a0/g, ' ');
        raw = raw.replace(/^\n+|\n+$/g, '');
        if (!raw) return '';
        return '\n\n```\n' + raw + '\n```\n\n';
      }

      if (tag === 'code' && el.parentElement && el.parentElement.tagName !== 'PRE') {
        let inner = (el.textContent || '').replace(/\u00a0/g, ' ');
        if (!inner) return '';
        return '`' + inner + '`';
      }

      if (tag === 'a') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        inner = inner.trim();
        const href = el.getAttribute('href') || '';
        if (!inner) return '';
        return href ? inner + ' (' + href + ')' : inner;
      }

      if (tag === 'strong' || tag === 'b') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        inner = inner.trim();
        return inner ? '**' + inner + '**' : '';
      }

      if (tag === 'em' || tag === 'i') {
        let inner = '';
        for (const child of el.childNodes) {
          if (child.nodeType === Node.TEXT_NODE) inner += processTextNode(child, false);
          else if (child.nodeType === Node.ELEMENT_NODE) inner += processElement(child, false);
        }
        inner = inner.trim();
        return inner ? '*' + inner + '*' : '';
      }

      // ---- Контейнеры: просто обрабатываем детей, без [DIV] ----
      let result = '';
      for (const child of el.childNodes) {
        if (child.nodeType === Node.TEXT_NODE) result += processTextNode(child, false);
        else if (child.nodeType === Node.ELEMENT_NODE) result += processElement(child, false);
      }

      if (tag === 'div' || tag === 'section' || tag === 'article' ||
          tag === 'header' || tag === 'footer' || tag === 'nav' ||
          tag === 'aside' || tag === 'main' || tag === 'figure' ||
          tag === 'figcaption') {
        // Разделяем блочные контейнеры переводами строк, но без [DIV]
        if (result.trim()) {
          return '\n' + result.trim() + '\n';
        }
        return '';
      }

      return result;
    }

    // ---- Специальная обработка Monaco code blocks ----
    if (isCodeRoot) {
      const viewLines = rootElement.querySelectorAll('.view-line');
      if (viewLines && viewLines.length > 0) {
        const lines = Array.from(viewLines).map(line =>
          (line.textContent || '').replace(/\u00a0/g, ' ').replace(/\s+$/g, '')
        );
        return { text: lines.join('\n'), images: [] };
      }
      // fallback: просто текст
      const rawLines = (rootElement.textContent || '').replace(/\u00a0/g, ' ').split('\n');
      return { text: rawLines.map(l => l.replace(/\s+$/g, '')).join('\n'), images: [] };
    }

    let text = processElement(rootElement, false);

    // Чистим:
    // - убираем лишние пробелы в конце строк
    // - схлопываем 3+ переводов строк в 2
    // - убираем возможные пустые строки с одними пробелами
    text = text
      .split('\n')
      .map(line => line.replace(/[ \t]+$/g, ''))
      .join('\n')
      .replace(/\n{3,}/g, '\n\n')
      .replace(/^\n+|\n+$/g, '')
      .trim();

    return { text: text, images: images };
  }

  function convertToText(element) {
    return convertToRichText(element).text;
  }

  // ========== ТРАНСФОРМАЦИЯ КОДА ==========
  function transformCode(inputText) {
    const lines = inputText.split('\n');
    const result = [];
    let inImportSection = false;
    let importLines = [];

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;

      if (line.startsWith('[DIV]')) {
        const rest = line.substring(5).trim();
        if (rest.startsWith('import')) {
          inImportSection = true;
          let importStmt = rest;
          for (let j = i + 1; j < lines.length; j++) {
            const next = lines[j].trim();
            if (next && !next.startsWith('[DIV]')) {
              importStmt += ' ' + next;
              i = j;
            } else break;
          }
          importLines.push(importStmt);
        } else if (rest) {
          if (inImportSection && importLines.length > 0) {
            result.push(...importLines.map((l) => '        ' + l + ';'));
            result.push('');
            importLines = [];
            inImportSection = false;
          }
          let codeLine = rest;
          for (let j = i + 1; j < lines.length; j++) {
            const next = lines[j].trim();
            if (next && !next.startsWith('[DIV]')) {
              codeLine += ' ' + next;
              i = j;
            } else break;
          }
          result.push('        ' + codeLine);
        }
      } else if (inImportSection && line.startsWith('import')) {
        let importStmt = line;
        for (let j = i + 1; j < lines.length; j++) {
          const next = lines[j].trim();
          if (next && !next.startsWith('[DIV]')) {
            importStmt += ' ' + next;
            i = j;
          } else break;
        }
        importLines.push(importStmt);
      } else {
        if (inImportSection && importLines.length > 0) {
          result.push(...importLines.map((l) => '        ' + l + ';'));
          result.push('');
          importLines = [];
          inImportSection = false;
        }
        let codeLine = line;
        for (let j = i + 1; j < lines.length; j++) {
          const next = lines[j].trim();
          if (next && !next.startsWith('[DIV]')) {
            codeLine += ' ' + next;
            i = j;
          } else break;
        }
        result.push('        ' + codeLine);
      }
    }

    if (importLines.length > 0) {
      result.push(...importLines.map((l) => '        ' + l + ';'));
    }

    return result.join('\n');
  }

  // ========== РЕЖИМ ВЫБОРА ЭЛЕМЕНТА (R / К) ==========
  function resolveSelectableTarget(target) {
    if (!target) return null;
    if (target.nodeType === Node.TEXT_NODE) target = target.parentElement;
    if (!target || target.nodeType !== Node.ELEMENT_NODE) return null;

    if (isImageLikeElement(target)) return target;

    const inlineTags = ['SPAN', 'STRONG', 'EM', 'B', 'I', 'A', 'CODE', 'SMALL', 'MARK', 'SUB', 'SUP', 'BR'];
    if (inlineTags.includes(target.tagName)) {
      const block = target.closest('p, li, h1, h2, h3, h4, h5, h6, pre, blockquote, figure, td, th');
      if (block) return block;
    }

    if (target === document.body || target === document.documentElement) {
      const main = document.querySelector('[aria-labelledby="tab-description"], article, main, [role="main"]');
      if (main) return main;
    }

    return target;
  }

  function startElementSelection() {
    if (!settings.enabled) {
      console.log('ℹ️ Плагин выключен — выбор элемента недоступен.');
      return;
    }
    if (isAreaSelectionMode) stopAreaSelection();
    if (isElementSelectionMode) {
      stopElementSelection();
      return;
    }

    isElementSelectionMode = true;
    originalCursor = document.body.style.cursor;
    document.body.style.cursor = 'crosshair';

    document.addEventListener('mouseover', handleMouseOver, true);
    document.addEventListener('mouseout', handleMouseOut, true);
    document.addEventListener('click', handleElementClick, true);
    document.addEventListener('keydown', handleEscapeKey, true);

    console.log('🎯 Режим выбора элемента АКТИВИРОВАН (курсор-прицел)');
  }

  function stopElementSelection() {
    if (!isElementSelectionMode) return;

    isElementSelectionMode = false;

    if (highlightedElement) {
      highlightedElement.style.outline = originalOutline || '';
      highlightedElement.style.outlineOffset = '';
      highlightedElement = null;
    }

    if (document.body) {
      document.body.style.cursor = originalCursor;
    }

    document.removeEventListener('mouseover', handleMouseOver, true);
    document.removeEventListener('mouseout', handleMouseOut, true);
    document.removeEventListener('click', handleElementClick, true);
    document.removeEventListener('keydown', handleEscapeKey, true);

    console.log('🎯 Режим выбора элемента ОТКЛЮЧЕН');
  }

  function handleMouseOver(e) {
    if (!isElementSelectionMode) return;

    const target = resolveSelectableTarget(e.target);
    if (!target) return;

    if (highlightedElement && highlightedElement !== target) {
      highlightedElement.style.outline = originalOutline || '';
      highlightedElement.style.outlineOffset = '';
    }

    highlightedElement = target;
    originalOutline = target.style.outline || '';
    if (isImageLikeElement(target)) {
      target.style.outline = '3px solid #00aa44';
    } else {
      target.style.outline = '3px solid #ff4444';
    }
    target.style.outlineOffset = '2px';
  }

  function handleMouseOut(e) {
    if (!isElementSelectionMode || !highlightedElement) return;

    const target = resolveSelectableTarget(e.target);
    if (highlightedElement === target || highlightedElement === e.target) {
      highlightedElement.style.outline = originalOutline || '';
      highlightedElement.style.outlineOffset = '';
      highlightedElement = null;
    }
  }

  function handleEscapeKey(event) {
    if (event.key === 'Escape' && isElementSelectionMode) {
      event.preventDefault();
      event.stopPropagation();
      stopElementSelection();
    }
  }

  function copyImageBase64ToClipboard(base64) {
    try {
      if (typeof ClipboardItem === 'undefined' ||
          !navigator.clipboard || !navigator.clipboard.write) return;
      const bin = atob(base64);
      const arr = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
      const blob = new Blob([arr], { type: 'image/png' });
      navigator.clipboard.write([new ClipboardItem({ 'image/png': blob })])
        .then(() => console.log('📋 Картинка скопирована в буфер обмена'))
        .catch((err) => console.warn('⚠️ Не удалось скопировать картинку в буфер:', err));
    } catch (e) {
      console.warn('⚠️ ClipboardItem error:', e);
    }
  }

  function sendSingleImageToServer(base64, width, height, sourceDesc) {
    if (!settings.enabled) {
      console.log('ℹ️ Плагин выключен — картинка на сервер не отправлена.');
      return;
    }
    chrome.runtime.sendMessage(
      {
        action: 'sendImageToServer',
        serverUrl: settings.serverUrl,
        authorName: settings.authorName,
        base64: base64,
        width: width || 0,
        height: height || 0
      },
      (r) => {
        if (chrome.runtime.lastError) {
          console.warn('⚠️ sendImageToServer: ' + chrome.runtime.lastError.message);
          return;
        }
        if (r && r.ok) {
          console.log(`✅ Сервер принял [${sourceDesc}] (${width || '?'}×${height || '?'})`);
        } else {
          console.warn('❌ Сервер не принял изображение:', r && r.error);
        }
      }
    );
  }

  function captureSingleImageElement(el, callback) {
    if (!el) { callback(null); return; }
    const tag = el.tagName ? el.tagName.toUpperCase() : '';

    if (tag === 'SVG') {
      const svgInfo = rasterizeSvgElementToDataUrl(el);
      if (!svgInfo) { callback(null); return; }
      rasterizeSvgDataUrlToPng(svgInfo.dataUrl, svgInfo.width, svgInfo.height, callback);
      return;
    }

    if (tag === 'CANVAS') {
      try {
        const dataUrl = el.toDataURL('image/png');
        const comma = dataUrl.indexOf(',');
        const base64 = comma > 0 ? dataUrl.substring(comma + 1) : '';
        if (base64) callback({ base64: base64, width: el.width || 0, height: el.height || 0 });
        else callback(null);
      } catch (e) { callback(null); }
      return;
    }

    if (tag === 'PICTURE') {
      const innerImg = el.querySelector('img');
      if (innerImg) captureSingleImageElement(innerImg, callback);
      else callback(null);
      return;
    }

    if (tag === 'IMG') {
      // 1) Сначала пробуем canvas (blob:, data:, CORS)
      if (el.naturalWidth > 0) {
        rasterizeImageElement(el, (res) => {
          if (res && res.base64) {
            callback(res);
            return;
          }
          captureImgBySrc(el, callback);
        });
        return;
      }
      captureImgBySrc(el, callback);
      return;
    }

    // background-image
    const bgUrl = getBackgroundImageUrl(el);
    if (bgUrl) {
      const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
      let absSrc = bgUrl;
      try { absSrc = new URL(bgUrl, document.baseURI).href; } catch (e) {}
      if (absSrc.startsWith('data:image/svg+xml')) {
        rasterizeSvgDataUrlToPng(absSrc, rect.width, rect.height, callback);
        return;
      }
      if (absSrc.startsWith('data:image/')) {
        const comma = absSrc.indexOf(',');
        if (comma > 0) {
          callback({ base64: absSrc.substring(comma + 1),
            width: Math.round(rect.width || 0), height: Math.round(rect.height || 0) });
        } else callback(null);
        return;
      }
      chrome.runtime.sendMessage({ action: 'fetchImageBase64', url: absSrc }, (resp) => {
        if (chrome.runtime.lastError || !resp || !resp.ok) { callback(null); return; }
        const mime = (resp.mime || '').toLowerCase();
        if (mime.includes('svg')) {
          const svgDataUrl = 'data:image/svg+xml;base64,' + resp.base64;
          rasterizeSvgDataUrlToPng(svgDataUrl, rect.width, rect.height, callback);
        } else {
          callback({ base64: resp.base64,
            width: resp.width || Math.round(rect.width || 0),
            height: resp.height || Math.round(rect.height || 0) });
        }
      });
      return;
    }

    callback(null);
  }

  function captureImgBySrc(el, callback) {
    let rawSrc = el.currentSrc || el.getAttribute('src') ||
      el.getAttribute('data-src') ||
      el.getAttribute('data-lazy-src') ||
      el.src || '';
    if (!rawSrc) { callback(null); return; }
    let absSrc = rawSrc;
    try { absSrc = new URL(rawSrc, document.baseURI).href; } catch (e) {}

    if (absSrc.startsWith('data:image/svg+xml')) {
      rasterizeSvgDataUrlToPng(absSrc, el.naturalWidth || el.width || 800,
        el.naturalHeight || el.height || 600, callback);
      return;
    }
    if (absSrc.startsWith('data:image/')) {
      const comma = absSrc.indexOf(',');
      if (comma > 0) {
        callback({ base64: absSrc.substring(comma + 1),
          width: el.naturalWidth || el.width || 0,
          height: el.naturalHeight || el.height || 0 });
      } else callback(null);
      return;
    }
    chrome.runtime.sendMessage({ action: 'fetchImageBase64', url: absSrc }, (resp) => {
      if (chrome.runtime.lastError || !resp || !resp.ok) { callback(null); return; }
      const mime = (resp.mime || '').toLowerCase();
      if (mime.includes('svg')) {
        const svgDataUrl = 'data:image/svg+xml;base64,' + resp.base64;
        rasterizeSvgDataUrlToPng(svgDataUrl, el.naturalWidth || el.width || 800,
          el.naturalHeight || el.height || 600, callback);
      } else {
        callback({ base64: resp.base64,
          width: resp.width || el.naturalWidth || 0,
          height: resp.height || el.naturalHeight || 0 });
      }
    });
  }

  function handleElementClick(e) {
    if (!isElementSelectionMode) return;

    e.preventDefault();
    e.stopPropagation();

    const selectedElement = resolveSelectableTarget(e.target);
    if (!selectedElement) {
      stopElementSelection();
      return;
    }

    if (isImageLikeElement(selectedElement)) {
      const tag = selectedElement.tagName || 'UNKNOWN';
      stopElementSelection();

      captureSingleImageElement(selectedElement, (imgData) => {
        if (!imgData || !imgData.base64) {
          console.warn('❌ Не удалось получить base64 выбранной картинки');
          return;
        }
        copyImageBase64ToClipboard(imgData.base64);
        sendSingleImageToServer(imgData.base64, imgData.width, imgData.height,
          `картинка <${tag}>`);
      });
      return;
    }

    const rich = convertToRichText(selectedElement);

    const tag = selectedElement.tagName || 'UNKNOWN';
    const cls = getClassName(selectedElement) || 'нет';
    const id = selectedElement.id || 'нет';

    const elementInfo =
      `// === ВЫБРАННЫЙ ЭЛЕМЕНТ: ${tag} ===\n` +
      `// === КЛАССЫ: ${cls} ===\n` +
      `// === ID: ${id} ===\n\n` +
      rich.text;

    copyRichAndSend({ text: elementInfo, images: rich.images }, `элемент <${tag}>`);
    stopElementSelection();
  }

  // ========== РЕЖИМ ВЫДЕЛЕНИЯ ОБЛАСТИ (S / Ы) ==========
  function startAreaSelection() {
    if (!settings.enabled) {
      console.log('ℹ️ Плагин выключен — выделение области недоступно.');
      return;
    }
    if (isElementSelectionMode) stopElementSelection();
    if (isAreaSelectionMode) {
      stopAreaSelection();
      return;
    }

    isAreaSelectionMode = true;
    originalCursor = document.body.style.cursor;
    document.body.style.cursor = 'crosshair';

    areaOverlay = document.createElement('div');
    areaOverlay.style.cssText =
      'position:fixed;left:0;top:0;width:100vw;height:100vh;' +
      'z-index:2147483647;cursor:crosshair;background:rgba(0,0,0,0.03);' +
      'user-select:none;';
    document.documentElement.appendChild(areaOverlay);

    areaRectEl = document.createElement('div');
    areaRectEl.style.cssText =
      'position:fixed;display:none;pointer-events:none;z-index:2147483648;' +
      'border:2px dashed #ff4444;background:rgba(255,68,68,0.15);box-sizing:border-box;';
    document.documentElement.appendChild(areaRectEl);

    areaOverlay.addEventListener('mousedown', onAreaMouseDown);
    document.addEventListener('mousemove', onAreaMouseMove, true);
    document.addEventListener('mouseup', onAreaMouseUp, true);
    document.addEventListener('keydown', onAreaKeyDown, true);

    console.log('📷 Режим выделения области АКТИВИРОВАН (зажмите ЛКМ и растяните прямоугольник)');
  }

  function onAreaMouseDown(e) {
    if (e.button !== 0) return;
    e.preventDefault();
    areaDragging = true;
    areaStartX = e.clientX;
    areaStartY = e.clientY;
    areaRectEl.style.left = areaStartX + 'px';
    areaRectEl.style.top = areaStartY + 'px';
    areaRectEl.style.width = '0px';
    areaRectEl.style.height = '0px';
    areaRectEl.style.display = 'block';
  }

  function onAreaMouseMove(e) {
    if (!areaDragging) return;
    const x = Math.min(areaStartX, e.clientX);
    const y = Math.min(areaStartY, e.clientY);
    const w = Math.abs(e.clientX - areaStartX);
    const h = Math.abs(e.clientY - areaStartY);
    areaRectEl.style.left = x + 'px';
    areaRectEl.style.top = y + 'px';
    areaRectEl.style.width = w + 'px';
    areaRectEl.style.height = h + 'px';
  }

  function onAreaMouseUp(e) {
    if (!areaDragging) return;
    areaDragging = false;

    const x1 = Math.min(areaStartX, e.clientX);
    const y1 = Math.min(areaStartY, e.clientY);
    const x2 = Math.max(areaStartX, e.clientX);
    const y2 = Math.max(areaStartY, e.clientY);

    const rect = {
      x: Math.max(0, x1),
      y: Math.max(0, y1),
      w: Math.max(0, x2 - x1),
      h: Math.max(0, y2 - y1)
    };

    cleanupAreaSelection();

    if (rect.w < 5 || rect.h < 5) {
      console.log('📷 Область слишком маленькая — отмена.');
      return;
    }

    setTimeout(() => captureAreaAndSend(rect), 100);
  }

  function onAreaKeyDown(e) {
    if (e.key === 'Escape' && isAreaSelectionMode) {
      e.preventDefault();
      e.stopPropagation();
      stopAreaSelection();
    }
  }

  function cleanupAreaSelection() {
    isAreaSelectionMode = false;
    areaDragging = false;

    if (areaOverlay) {
      areaOverlay.removeEventListener('mousedown', onAreaMouseDown);
      areaOverlay.remove();
      areaOverlay = null;
    }
    if (areaRectEl) {
      areaRectEl.remove();
      areaRectEl = null;
    }

    document.removeEventListener('mousemove', onAreaMouseMove, true);
    document.removeEventListener('mouseup', onAreaMouseUp, true);
    document.removeEventListener('keydown', onAreaKeyDown, true);

    if (document.body) document.body.style.cursor = originalCursor;
  }

  function stopAreaSelection() {
    if (!isAreaSelectionMode) return;
    cleanupAreaSelection();
    console.log('📷 Режим выделения области ОТКЛЮЧЕН');
  }

  function captureAreaAndSend(rect) {
    const dpr = window.devicePixelRatio || 1;

    chrome.runtime.sendMessage(
      {
        action: 'captureArea',
        rect: { x: rect.x, y: rect.y, w: rect.w, h: rect.h },
        dpr: dpr
      },
      (resp) => {
        if (chrome.runtime.lastError) {
          console.warn('⚠️ captureArea: ' + chrome.runtime.lastError.message);
          return;
        }
        if (!resp || !resp.ok) {
          console.warn('❌ Не удалось захватить область:', resp && resp.error);
          return;
        }

        const base64 = resp.base64;
        const w = resp.width;
        const h = resp.height;

        console.log(`📷 Область захвачена: ${w}×${h} (${base64.length} симв. base64)`);
        copyImageBase64ToClipboard(base64);
        sendSingleImageToServer(base64, w, h, 'выделенная область');
      }
    );
  }

  // ========== ГОРЯЧИЕ КЛАВИШИ ==========
  class HotkeyManager {
    constructor() {
      this.keySequence = [];
      this.maxSequenceTime = 1000;

      this.copyCombinations = new Set([
        'qw', 'qц', 'йw', 'йц', 'QW', 'QЦ', 'ЙW', 'ЙЦ',
        'qW', 'qЦ', 'йW', 'йЦ', 'Qw', 'Qц', 'Йw', 'Йц'
      ]);

      this.elementSelectionKeys = new Set(['r', 'R', 'к', 'К']);
      this.copyBlockKeys = new Set(['t', 'T', 'е', 'Е']);
      this.areaSelectionKeys = new Set(['s', 'S', 'ы', 'Ы']);

      this.onKeyDown = this.handleKeyDown.bind(this);
      document.addEventListener('keydown', this.onKeyDown, true);
    }

    handleKeyDown(event) {
      if (!settings.enabled) return;
      if (event.ctrlKey || event.metaKey || event.altKey) return;
      if (this.isInputField(event.target)) return;

      const key = event.key;

      if (this.areaSelectionKeys.has(key)) {
        event.preventDefault();
        event.stopPropagation();
        startAreaSelection();
        return;
      }

      if (this.elementSelectionKeys.has(key)) {
        event.preventDefault();
        event.stopPropagation();
        startElementSelection();
        return;
      }

      if (this.copyBlockKeys.has(key)) {
        event.preventDefault();
        event.stopPropagation();
        copyBlocks();
        return;
      }

      this.keySequence.push({ key: key, time: Date.now() });
      this.cleanOldKeys();

      if (this.keySequence.length >= 2) {
        const lastTwo = this.keySequence.slice(-2);
        const combination = lastTwo.map((k) => k.key).join('');

        if (this.copyCombinations.has(combination)) {
          event.preventDefault();
          event.stopPropagation();
          copyBlocks();
          this.keySequence = [];
        }
      }
    }

    cleanOldKeys() {
      const now = Date.now();
      this.keySequence = this.keySequence.filter((k) => now - k.time < this.maxSequenceTime);
    }

    isInputField(element) {
      if (!element || !element.tagName) return false;
      const tag = element.tagName;
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
      if (element.isContentEditable) return true;
      if (element.getAttribute && element.getAttribute('role') === 'textbox') return true;
      if (element.closest && element.closest('.monaco-editor, .view-lines')) return true;
      return false;
    }
  }

  // ========== ИНИЦИАЛИЗАЦИЯ ==========
  function initializeExtension() {
    loadSettings(() => {
      window.multiBlockHotkeyManager = new HotkeyManager();
      if (settings.enabled) {
        console.log('🚀 Multi-Block Text Copier готов к работе');
        printHotkeys();
      } else {
        console.log('ℹ️ Multi-Block Text Copier выключен. Включите через иконку расширения.');
      }
    });
  }

  chrome.runtime.onMessage.addListener((request, sender, sendResponse) => {
    if (request && request.action === 'copyBlocks') {
      if (!settings.enabled) {
        sendResponse({ status: 'disabled' });
        return;
      }
      copyBlocks();
      sendResponse({ status: 'copying' });
    }
  });

  initializeExtension();

  window.multiBlockCopyBlocks = copyBlocks;
  window.multiBlockStartSelection = startElementSelection;
  window.multiBlockStopSelection = stopElementSelection;
  window.multiBlockStartAreaSelection = startAreaSelection;
  window.multiBlockStopAreaSelection = stopAreaSelection;
})();