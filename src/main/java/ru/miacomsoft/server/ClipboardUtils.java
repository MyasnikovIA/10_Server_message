package ru.miacomsoft.server;

import java.awt.*;
import java.awt.datatransfer.*;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Копирование в системный буфер обмена текста и/или файлов.
 *
 * Transferable поддерживает одновременно stringFlavor и javaFileListFlavor:
 *   • в проводнике / загрузчике файлов (браузер) вставятся файлы с их именами;
 *   • в текстовом поле вставится текст (markdown-ссылки / имя файла).
 */
public final class ClipboardUtils {

    private ClipboardUtils() {}

    public static void copyText(String text) {
        copy(text, null);
    }

    /**
     * Копирует один файл изображения + Markdown-ссылку на него.
     * Если file == null, но известен fallbackFileName — копирует только текст-ссылку.
     */
    public static void copyFile(File file, String altText, String fallbackFileName) {
        if (file != null && file.exists() && file.isFile()) {
            String name = file.getName();
            String alt = altText == null ? "" : altText.replace("]", " ");
            String md = "![" + alt + "](" + name + ")";
            copy(md, Collections.singletonList(file));
        } else if (fallbackFileName != null && !fallbackFileName.isEmpty()) {
            String alt = altText == null ? "" : altText.replace("]", " ");
            String md = "![" + alt + "](" + fallbackFileName + ")";
            copy(md, null);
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