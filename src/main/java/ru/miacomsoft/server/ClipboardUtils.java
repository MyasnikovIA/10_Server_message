package ru.miacomsoft.server;

import java.awt.*;
import java.awt.datatransfer.*;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Копирование в системный буфер обмена.
 *
 * Важно:
 *  • Для картинок используется ТОЛЬКО файловый flavor (CF_HDROP / javaFileListFlavor)
 *    с именем файла в stringFlavor (без Markdown-разметки ![alt](...)),
 *    чтобы при вставке в LLM/браузер передавался именно файл с оригинальным именем,
 *    а не растровая картинка (CF_DIB/imageFlavor).
 *  • Для составных сообщений (текст + файлы) передаются оба flavor:
 *    текст (со ссылками) + список файлов.
 */
public final class ClipboardUtils {

    private ClipboardUtils() {}

    public static void copyText(String text) {
        copy(text, null);
    }

    /**
     * Копирует один файл-картинку + имя файла как текстовый fallback.
     * НЕ кладёт imageFlavor / CF_DIB и НЕ кладёт Markdown-ссылку ![alt](name),
     * чтобы браузер/LLM вставляли именно файл с именем rich_...png.
     */
    public static void copyFile(File file, String altText, String fallbackFileName) {
        if (file != null && file.exists() && file.isFile()) {
            String name = file.getName();
            // stringFlavor = только имя файла (не Markdown), javaFileListFlavor = сам файл
            copy(name, Collections.singletonList(file));
        } else if (fallbackFileName != null && !fallbackFileName.isEmpty()) {
            copy(fallbackFileName, null);
        }
    }

    public static void copy(String text, List<File> files) {
        final String safeText = text == null ? "" : text;
        final List<File> existingFiles = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f != null && f.exists() && f.isFile()) {
                    existingFiles.add(f);
                }
            }
        }

        Transferable tr = new Transferable() {
            @Override
            public DataFlavor[] getTransferDataFlavors() {
                if (existingFiles.isEmpty()) {
                    return new DataFlavor[]{ DataFlavor.stringFlavor };
                }
                // Файловый flavor идёт первым, imageFlavor НЕ добавляется
                return new DataFlavor[]{
                        DataFlavor.javaFileListFlavor,
                        DataFlavor.stringFlavor
                };
            }

            @Override
            public boolean isDataFlavorSupported(DataFlavor flavor) {
                if (DataFlavor.stringFlavor.equals(flavor)) return true;
                if (DataFlavor.javaFileListFlavor.equals(flavor)) return !existingFiles.isEmpty();
                return false;
            }

            @Override
            public Object getTransferData(DataFlavor flavor)
                    throws UnsupportedFlavorException {
                if (DataFlavor.stringFlavor.equals(flavor)) {
                    return safeText;
                }
                if (DataFlavor.javaFileListFlavor.equals(flavor)) {
                    return existingFiles;
                }
                throw new UnsupportedFlavorException(flavor);
            }
        };

        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(tr, null);
    }
}