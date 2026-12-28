package net.thevpc.naru.desktop.ui;

import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import javax.swing.JLabel;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every drawn icon is a square, stays inside its box and takes the control's own ink. */
class IconFactoryTest {

    /**
     * A single-line glyph such as MINIMIZE covers fewer pixels than a multi-stroke icon at a
     * 14-pixel edge; the floor only has to separate a painted glyph from a blank box.
     */
    private static final int INK = 40;
    private static final int MIN_PAINTED_PIXELS = 12;

    @Test
    void everyIconIsSquareAndPaintsInsideItsBoxWithTheControlForeground() {
        Color worn = new Color(200, 30, 60);
        JLabel host = new JLabel();
        host.setForeground(worn);
        int edge = IconFactory.edge();
        assertTrue(edge >= 12, "icons scale with the type ladder: " + edge);
        assertEquals(edge, IconFactory.edgeFor(UiFonts.base().getSize2D()));
        for (IconFactory.Kind kind : IconFactory.Kind.values()) {
            Icon icon = IconFactory.of(kind);
            assertEquals(icon.getIconWidth(), icon.getIconHeight(),
                    kind + " must stay square in a tab/row");
            BufferedImage image = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            icon.paintIcon(host, g, 0, 0);
            g.dispose();
            int ink = 0;
            int wornPixels = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int argb = image.getRGB(x, y);
                    if ((argb >>> 24) > INK) {
                        ink++;
                        Color pixel = new Color(argb, true);
                        if (pixel.getRed() > pixel.getGreen() + 40
                                && pixel.getRed() > pixel.getBlue() + 40) {
                            wornPixels++;
                        }
                    }
                }
            }
            assertTrue(ink >= MIN_PAINTED_PIXELS, kind + " painted almost nothing: " + ink);
            assertTrue(wornPixels > 10, kind + " did not take the control foreground: " + wornPixels);
        }
    }

    @Test
    void theSetCoversTheChromeAndComposerRoles() {
        assertTrue(IconFactory.Kind.values().length >= 20);
        for (IconFactory.Kind kind : new IconFactory.Kind[]{
                IconFactory.Kind.SETTINGS, IconFactory.Kind.MINIMIZE,
                IconFactory.Kind.MAXIMIZE, IconFactory.Kind.CLOSE,
                IconFactory.Kind.PLUS, IconFactory.Kind.SEND,
                IconFactory.Kind.STOP, IconFactory.Kind.ATTACH,
                IconFactory.Kind.MODEL, IconFactory.Kind.USER,
                IconFactory.Kind.ASSISTANT, IconFactory.Kind.TOOL,
                IconFactory.Kind.COPY, IconFactory.Kind.TRASH,
                IconFactory.Kind.SEARCH, IconFactory.Kind.WARNING}) {
            assertTrue(kind != null);
        }
    }
}
