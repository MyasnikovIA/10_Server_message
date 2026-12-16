package ru.miacomsoft.server;

import javax.swing.*;
import java.awt.*;

/**
 * JPanel, который отслеживает ширину viewport'а JScrollPane.
 *
 * Нужен, чтобы содержимое с BoxLayout / WrapLayout растягивалось
 * на всю ширину видимой области и корректно переносилось при
 * изменении ширины панели (JSplitPane).
 */
public final class ScrollablePanel extends JPanel implements Scrollable {

    public ScrollablePanel() {
        super();
    }

    public ScrollablePanel(LayoutManager layout) {
        super(layout);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        return 16;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        return 64;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }
}