// content.js - Multi-Block Text Copier (v2.2)
// R/К — выбор элемента: картинка отправляется как [IMAGE], блок — как [RICH]
// S/Ы — выделение области курсором: скриншот области → [IMAGE]
(function () {
  'use strict';

  // ========== НАСТРОЙКИ ==========
  const settings = {
    serverUrl: 'http://192.168.131.111:8080',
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

  // ========== ПЕЧАТЬ ГОРЯЧИХ КЛАВИШ ==========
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
          console.warn(
            '❌ Сервер не принял сообщение:',
            resp && resp.error ? resp.error : 'нет ответа'
          );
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

  // ========== РАСТЕРИЗАЦИЯ SVG → PNG BASE64 ==========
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
          console.warn('rasterizeSvg canvas error:', e);
          callback(null);
        }
      };
      img.onerror = function (e) {
        console.warn('rasterizeSvg load error:', e);
        callback(null);
      };
      img.src = dataUrl;
    } catch (e) {
      console.warn('rasterizeSvg exception:', e);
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

    function handleDataOrFetch(img, idx) {
      const src = img.src || '';
      if (!src) {
        finishOne(idx, null);
        return;
      }

      // SVG data URL или элемент с флагом svg=true — растеризуем в PNG
      if (img.svg || src.startsWith('data:image/svg+xml')) {
        rasterizeSvgDataUrlToPng(src, img.width, img.height, (res) => {
          if (!res) {
            finishOne(idx, null);
            return;
          }
          finishOne(idx, {
            id: img.id,
            alt: img.alt || '',
            base64: res.base64,
            width: res.width,
            height: res.height
          });
        });
        return;
      }

      // Обычный data:image/... (png/jpeg/gif/webp)
      if (src.startsWith('data:image/')) {
        const comma = src.indexOf(',');
        if (comma > 0) {
          finishOne(idx, {
            id: img.id,
            alt: img.alt || '',
            base64: src.substring(comma + 1),
            width: img.width || 0,
            height: img.height || 0
          });
        } else {
          finishOne(idx, null);
        }
        return;
      }

      // http(s) / blob — через background fetchImageBase64
      chrome.runtime.sendMessage(
        { action: 'fetchImageBase64', url: src },
        (resp) => {
          if (chrome.runtime.lastError || !resp || !resp.ok) {
            console.warn('⚠️ Не удалось получить картинку ' + img.id + ': ' +
              (chrome.runtime.lastError ? chrome.runtime.lastError.message :
                (resp && resp.error ? resp.error : 'нет ответа')));
            finishOne(idx, null);
            return;
          }

          const mime = resp.mime || '';
          if (mime.toLowerCase().includes('svg')) {
            // background вернул SVG как есть — растеризуем в PNG здесь
            const svgDataUrl = 'data:image/svg+xml;base64,' + resp.base64;
            rasterizeSvgDataUrlToPng(svgDataUrl, img.width, img.height, (res) => {
              if (!res) {
                finishOne(idx, null);
                return;
              }
              finishOne(idx, {
                id: img.id,
                alt: img.alt || '',
                base64: res.base64,
                width: res.width,
                height: res.height
              });
            });
            return;
          }

          finishOne(idx, {
            id: img.id,
            alt: img.alt || '',
            base64: resp.base64,
            width: resp.width || img.width || 0,
            height: resp.height || img.height || 0
          });
        }
      );
    }

    if (images.length === 0) {
      onDone([]);
      return;
    }

    images.forEach((img, idx) => handleDataOrFetch(img, idx));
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

  // ========== ОПРЕДЕЛЕНИЕ КАРТИНОЧНОГО ЭЛЕМЕНТА ==========
  function resolveSelectableTarget(target) {
    if (!target) return null;

    // Если клик пришёлся внутрь SVG — берём весь SVG
    if (target.closest) {
      const svg = target.closest('svg');
      if (svg) return svg;

      const img = target.closest('img');
      if (img) return img;

      const canvas = target.closest('canvas');
      if (canvas) return canvas;

      const picture = target.closest('picture');
      if (picture) {
        const innerImg = picture.querySelector('img');
        if (innerImg) return innerImg;
        return picture;
      }

      // Если это контейнер с background-image и почти без текста
      const bgEl = findBackgroundImageElement(target);
      if (bgEl) return bgEl;
    }

    return target;
  }

  function getBackgroundImageUrl(el) {
    if (!el || !window.getComputedStyle) return null;
    try {
      const bg = window.getComputedStyle(el).backgroundImage;
      if (!bg || bg === 'none') return null;
      const m = bg.match(/url\(["']?([^"')]+)["']?\)/i);
      if (m && m[1]) return m[1];
    } catch (e) { /* ignore */ }
    return null;
  }

  function findBackgroundImageElement(target) {
    let el = target;
    let depth = 0;
    while (el && el !== document.body && depth < 3) {
      const url = getBackgroundImageUrl(el);
      if (url) {
        const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
        const text = (el.textContent || '').trim();
        if (rect && rect.width >= 30 && rect.height >= 30 && text.length < 80) {
          return el;
        }
      }
      el = el.parentElement;
      depth++;
    }
    return null;
  }

  function isImageLikeElement(el) {
    if (!el || !el.tagName) return false;
    const tag = el.tagName.toUpperCase();
    if (tag === 'IMG' || tag === 'SVG' || tag === 'CANVAS' || tag === 'PICTURE') return true;
    if (getBackgroundImageUrl(el)) return true;
    return false;
  }

  // ========== ЗАХВАТ ОДНОЙ КАРТИНКИ (R на картинку) ==========
  function captureSingleImageElement(el, callback) {
    if (!el) {
      callback(null);
      return;
    }
    const tag = el.tagName ? el.tagName.toUpperCase() : '';

    if (tag === 'SVG') {
      const svgInfo = rasterizeSvgElementToDataUrl(el);
      if (!svgInfo) {
        callback(null);
        return;
      }
      rasterizeSvgDataUrlToPng(svgInfo.dataUrl, svgInfo.width, svgInfo.height, callback);
      return;
    }

    if (tag === 'CANVAS') {
      try {
        const dataUrl = el.toDataURL('image/png');
        const comma = dataUrl.indexOf(',');
        const base64 = comma > 0 ? dataUrl.substring(comma + 1) : '';
        if (base64) {
          callback({ base64: base64, width: el.width || 0, height: el.height || 0 });
        } else {
          callback(null);
        }
      } catch (e) {
        console.warn('canvas capture error:', e);
        callback(null);
      }
      return;
    }

    if (tag === 'PICTURE') {
      const innerImg = el.querySelector('img');
      if (innerImg) captureSingleImageElement(innerImg, callback);
      else callback(null);
      return;
    }

    if (tag === 'IMG') {
      const rawSrc = el.getAttribute('src') ||
        el.getAttribute('data-src') ||
        el.getAttribute('data-lazy-src') ||
        el.src || '';
      if (!rawSrc) {
        callback(null);
        return;
      }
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
          callback({
            base64: absSrc.substring(comma + 1),
            width: el.naturalWidth || el.width || 0,
            height: el.naturalHeight || el.height || 0
          });
        } else callback(null);
        return;
      }

      chrome.runtime.sendMessage({ action: 'fetchImageBase64', url: absSrc }, (resp) => {
        if (chrome.runtime.lastError || !resp || !resp.ok) {
          callback(null);
          return;
        }
        const mime = (resp.mime || '').toLowerCase();
        if (mime.includes('svg')) {
          const svgDataUrl = 'data:image/svg+xml;base64,' + resp.base64;
          rasterizeSvgDataUrlToPng(svgDataUrl, el.naturalWidth || el.width || 800,
            el.naturalHeight || el.height || 600, callback);
        } else {
          callback({
            base64: resp.base64,
            width: resp.width || el.naturalWidth || 0,
            height: resp.height || el.naturalHeight || 0
          });
        }
      });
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
          callback({
            base64: absSrc.substring(comma + 1),
            width: Math.round(rect.width || 0),
            height: Math.round(rect.height || 0)
          });
        } else callback(null);
        return;
      }
      chrome.runtime.sendMessage({ action: 'fetchImageBase64', url: absSrc }, (resp) => {
        if (chrome.runtime.lastError || !resp || !resp.ok) {
          callback(null);
          return;
        }
        const mime = (resp.mime || '').toLowerCase();
        if (mime.includes('svg')) {
          const svgDataUrl = 'data:image/svg+xml;base64,' + resp.base64;
          rasterizeSvgDataUrlToPng(svgDataUrl, rect.width, rect.height, callback);
        } else {
          callback({
            base64: resp.base64,
            width: resp.width || Math.round(rect.width || 0),
            height: resp.height || Math.round(rect.height || 0)
          });
        }
      });
      return;
    }

    callback(null);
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

  // ========== РЕЖИМ ВЫБОРА ЭЛЕМЕНТА (R / К) ==========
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
    target.style.outline = '3px solid #ff4444';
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

  function handleElementClick(e) {
    if (!isElementSelectionMode) return;

    e.preventDefault();
    e.stopPropagation();

    const selectedElement = resolveSelectableTarget(e.target);
    if (!selectedElement) {
      stopElementSelection();
      return;
    }

    // ---- Если выбран картинко-подобный элемент — отправляем как [IMAGE] ----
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

    // ---- Обычный элемент / контейнер: текст + вложенные картинки ----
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

  function getClassName(el) {
    if (!el) return '';
    if (typeof el.className === 'string') return el.className;
    if (el.className && typeof el.className.baseVal === 'string') return el.className.baseVal;
    return '';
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

    // Даём браузеру перерисовать страницу без оверлея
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

  // ========== КОНВЕРТАЦИЯ HTML → RICH TEXT ==========
  function convertToRichText(element) {
    const clone = element.cloneNode(true);

    const hiddenElements = clone.querySelectorAll(
      '[style*="display:none"], [style*="display: none"], [hidden]'
    );
    hiddenElements.forEach((el) => el.remove());

    const isCodeBlock = element.classList &&
      (element.classList.contains('view-lines') ||
       (element.matches && element.matches('.view-lines *')));

    const images = [];
    let imgCounter = 0;

    function processElement(el, depth) {
      depth = depth || 0;
      let result = '';
      const indent = ' '.repeat(depth * 2);

      if (el.nodeType === Node.TEXT_NODE) {
        const text = el.textContent.trim();
        if (!text) return '';
        if (isCodeBlock) {
          const words = text.split(/\s+/);
          let formatted = '';
          for (let i = 0; i < words.length; i++) {
            const word = words[i];
            const prev = words[i - 1];
            if (i > 0) {
              const isSpec = /^[.,;:{}()<>[\]+\-*/=]+$/.test(word);
              const prevSpec = /^[.,;:{}()<>[\]+\-*/=]+$/.test(prev);
              if (!isSpec && !prevSpec) formatted += ' ';
            }
            formatted += word;
          }
          return indent + formatted + '\n';
        }
        return indent + text + '\n';
      }

      if (el.tagName === 'SCRIPT' || el.tagName === 'STYLE' || el.tagName === 'NOSCRIPT') return '';

      const tagName = el.tagName.toLowerCase();

      if (tagName === 'img') {
        if (isCodeBlock) return '';
        const rawSrc = el.getAttribute('src') ||
          el.getAttribute('data-src') ||
          el.getAttribute('data-lazy-src') ||
          el.src || '';
        const alt = (el.getAttribute('alt') || el.getAttribute('title') || '').trim();
        if (!rawSrc) return '';

        let absSrc = rawSrc;
        try { absSrc = new URL(rawSrc, document.baseURI).href; } catch (e) {}

        imgCounter++;
        const id = 'IMG_' + imgCounter;
        const w = el.naturalWidth || el.width || 0;
        const h = el.naturalHeight || el.height || 0;
        const isSvg = absSrc.toLowerCase().includes('.svg') ||
          absSrc.startsWith('data:image/svg+xml');

        images.push({
          id: id,
          src: absSrc,
          alt: alt,
          width: w,
          height: h,
          svg: isSvg
        });

        const altPart = alt ? ': ' + alt : '';
        return indent + '[' + id + altPart + ']\n';
      }

      if (tagName === 'canvas') {
        if (isCodeBlock) return '';
        try {
          const dataUrl = el.toDataURL('image/png');
          if (!dataUrl || dataUrl === 'data:,') return '';
          imgCounter++;
          const id = 'IMG_' + imgCounter;
          images.push({
            id: id,
            src: dataUrl,
            alt: el.getAttribute('aria-label') || 'canvas',
            width: el.width || 0,
            height: el.height || 0,
            svg: false
          });
          return indent + '[' + id + ': canvas]\n';
        } catch (e) { return ''; }
      }

      if (tagName === 'svg') {
        if (isCodeBlock) return '';
        const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
        const small = rect && rect.width > 0 && rect.height > 0 &&
          rect.width < 24 && rect.height < 24 && !el.getAttribute('viewBox');
        if (small) return '';

        const svgInfo = rasterizeSvgElementToDataUrl(el);
        if (!svgInfo) return '';

        imgCounter++;
        const id = 'IMG_' + imgCounter;
        const alt = (el.getAttribute('aria-label') ||
          el.getAttribute('role') || 'svg').trim();
        images.push({
          id: id,
          src: svgInfo.dataUrl,
          alt: alt,
          width: svgInfo.width,
          height: svgInfo.height,
          svg: true
        });
        return indent + '[' + id + ': svg]\n';
      }

      // background-image у div/section/figure/span без текста
      if (!isCodeBlock && tagName !== 'div' && tagName !== 'section' &&
          tagName !== 'figure' && tagName !== 'span') {
        // fallthrough
      }
      if (!isCodeBlock && (tagName === 'div' || tagName === 'section' ||
          tagName === 'figure' || tagName === 'span')) {
        const bgUrl = getBackgroundImageUrl(el);
        const textContent = (el.textContent || '').trim();
        if (bgUrl && textContent.length < 80 && el.children.length === 0) {
          let absSrc = bgUrl;
          try { absSrc = new URL(bgUrl, document.baseURI).href; } catch (e) {}
          const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
          imgCounter++;
          const id = 'IMG_' + imgCounter;
          images.push({
            id: id,
            src: absSrc,
            alt: 'background',
            width: Math.round(rect.width || 0),
            height: Math.round(rect.height || 0),
            svg: absSrc.toLowerCase().includes('.svg') || absSrc.startsWith('data:image/svg+xml')
          });
          return indent + '[' + id + ': background]\n';
        }
      }

      switch (tagName) {
        case 'div': case 'section': case 'article': case 'header':
        case 'footer': case 'nav': case 'aside': case 'main': case 'p':
          result += indent + '[' + tagName.toUpperCase() + ']\n';
          break;
        case 'h1': case 'h2': case 'h3': case 'h4': case 'h5': case 'h6':
          result += indent + '#'.repeat(parseInt(tagName.charAt(1), 10)) + ' ';
          break;
        case 'table': result += indent + '[TABLE]\n'; break;
        case 'tr': result += indent + '|'; break;
        case 'br': result += '\n'; break;
        case 'hr': result += indent + '---\n'; break;
        case 'ul': case 'ol': result += indent + '[LIST]\n'; break;
        case 'li': result += indent + '• '; break;
        case 'a': result += indent + '[LINK: '; break;
        case 'figure': result += indent + '[FIGURE]\n'; break;
        case 'figcaption': result += indent + '[CAPTION]\n'; break;
        default:
          if (!['span', 'strong', 'em', 'b', 'i', 'small', 'mark',
                'del', 'ins', 'sub', 'sup', 'picture', 'source'].includes(tagName)) {
            result += indent + '<' + tagName + '>\n';
          }
      }

      for (const child of el.childNodes) {
        result += processElement(child, depth + (tagName === 'td' || tagName === 'th' ? 0 : 1));
      }

      if (tagName === 'a' && el.href) {
        result = result.replace(
          /\[LINK: $/,
          `[LINK: ${el.textContent.trim()}](${el.getAttribute('href') || el.href})\n`
        );
      }
      if (tagName === 'tr') result += '|\n';
      if (tagName === 'td' || tagName === 'th') {
        result = el.textContent.trim() + ' | ';
      }

      if (tagName === 'table') {
        const rows = [];
        const tableRows = el.querySelectorAll('tr');
        tableRows.forEach((row) => {
          const cells = Array.from(row.querySelectorAll('td, th')).map((cell) =>
            cell.textContent.trim().replace(/\n/g, ' ')
          );
          if (cells.length > 0) rows.push('| ' + cells.join(' | ') + ' |');
        });
        if (rows.length > 0) {
          const sep = '| ' + rows[0].split('|').slice(1, -1).map(() => '---').join(' | ') + ' |';
          result = indent + '[TABLE]\n' + rows.join('\n' + indent) + '\n' + indent + sep + '\n';
        }
      }

      return result;
    }

    const text = processElement(clone, 0)
      .split('\n')
      .map((line) => line.trimEnd())
      .filter((line) => line.length > 0 || line.includes('|'))
      .join('\n')
      .replace(/\n{3,}/g, '\n\n')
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
      // capture=true: ловим раньше редакторов/страниц
      document.addEventListener('keydown', this.onKeyDown, true);
    }

    handleKeyDown(event) {
      if (!settings.enabled) return;
      // Не мешаем вводу, если пользователь печатает с Ctrl/Alt/Meta
      if (event.ctrlKey || event.metaKey || event.altKey) return;

      const targetIsInput = this.isInputField(event.target);

      const key = event.key;

      // В полях ввода пропускаем одиночные буквы, чтобы не ломать набор кода
      if (targetIsInput) return;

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
      // Monaco editor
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

  // ========== СООБЩЕНИЯ ОТ BACKGROUND ==========
  chrome.runtime.onMessage.addListener((request, sender, sendResponse) => {
    if (request && request.action === 'copyBlocks') {
      if (!settings.enabled) {
        console.log('ℹ️ Команда copyBlocks проигнорирована — плагин выключен.');
        sendResponse({ status: 'disabled' });
        return;
      }
      copyBlocks();
      sendResponse({ status: 'copying' });
    }
  });

  // ========== ЗАПУСК ==========
  initializeExtension();

  // Экспорт для отладки из консоли
  window.multiBlockCopyBlocks = copyBlocks;
  window.multiBlockStartSelection = startElementSelection;
  window.multiBlockStopSelection = stopElementSelection;
  window.multiBlockStartAreaSelection = startAreaSelection;
  window.multiBlockStopAreaSelection = stopAreaSelection;
})();