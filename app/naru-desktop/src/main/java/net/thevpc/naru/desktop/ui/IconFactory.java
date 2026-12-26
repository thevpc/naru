package net.thevpc.naru.desktop.ui;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/**
 * The desktop's own 16×16 line icons, drawn at paint time in the control's current foreground.
 *
 * <p>Emoji are colourful pictures supplied by whichever font the host happens to have, so they
 * change shape between platforms, ignore the theme, and read as a chat toy next to a tool window.
 * These shapes are one weight, take the foreground the look-and-feel gives the control, and scale
 * with the type ladder like the words beside them.
 */
public final class IconFactory {

    /** The icons the desktop uses in chrome, the composer and dialogs. */
    public enum Kind {
        SETTINGS, MINIMIZE, MAXIMIZE, RESTORE, CLOSE,
        PLUS, GROUPS, SEARCH, CHEVRON_DOWN, CHEVRON_RIGHT,
        SEND, RUN, STOP, QUEUE, ATTACH, MODEL,
        USER, ASSISTANT, TOOL, NOTICE,
        COPY, CHECK, TRASH, EDIT, REFRESH, POWER,
        WARNING, ERROR, INFO, FOLDER, HISTORY
    }

    private static final int DESIGN = 16;
    private static final float STROKE = 1.5f;

    private IconFactory() {
    }

    public static Icon of(Kind kind) {
        return new Glyph(kind);
    }

    /** The edge every icon uses at the current theme's font size. */
    public static int edge() {
        return Math.max(12, Math.round(UiFonts.base().getSize2D() * 1.08f));
    }

    static int edgeFor(float points) {
        return Math.max(12, Math.round(points * 1.08f));
    }

    /** Paint {@code kind} into a {@code size}×{@code size} square at {@code x,y}. */
    public static void paint(Graphics g, Kind kind, int x, int y, int size, Color color) {
        if (kind == null || g == null) {
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            float scale = size / (float) DESIGN;
            g2.translate(x, y);
            g2.scale(scale, scale);
            g2.setColor(color == null ? UiTheme.textMuted() : color);
            g2.setStroke(new BasicStroke(STROKE / Math.max(0.5f, scale),
                    BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            draw(g2, kind);
        } finally {
            g2.dispose();
        }
    }

    private static void draw(Graphics2D g, Kind kind) {
        switch (kind) {
            case SETTINGS -> {
                g.draw(new Ellipse2D.Float(3f, 3f, 10f, 10f));
                g.draw(new Ellipse2D.Float(6f, 6f, 4f, 4f));
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    g.draw(new Line2D.Float(8 + (float) (5.2 * Math.cos(a)), 8 + (float) (5.2 * Math.sin(a)),
                            8 + (float) (7.0 * Math.cos(a)), 8 + (float) (7.0 * Math.sin(a))));
                }
            }
            case MINIMIZE -> g.draw(new Line2D.Float(3, 8, 13, 8));
            case MAXIMIZE -> g.draw(new RoundRectangle2D.Float(3, 3, 10, 10, 1, 1));
            case RESTORE -> {
                g.draw(new RoundRectangle2D.Float(5, 5, 8, 8, 1, 1));
                g.draw(new Line2D.Float(5, 5, 5, 3));
                g.draw(new Line2D.Float(5, 3, 13, 3));
                g.draw(new Line2D.Float(13, 3, 13, 11));
                g.draw(new Line2D.Float(13, 11, 11, 11));
            }
            case CLOSE -> {
                g.draw(new Line2D.Float(4, 4, 12, 12));
                g.draw(new Line2D.Float(12, 4, 4, 12));
            }
            case PLUS -> {
                g.draw(new Line2D.Float(8, 3, 8, 13));
                g.draw(new Line2D.Float(3, 8, 13, 8));
            }
            case GROUPS -> {
                g.draw(new Line2D.Float(3, 4, 13, 4));
                g.draw(new Line2D.Float(3, 8, 13, 8));
                g.draw(new Line2D.Float(3, 12, 13, 12));
                g.draw(new Ellipse2D.Float(1.5f, 2.5f, 3f, 3f));
                g.draw(new Ellipse2D.Float(1.5f, 6.5f, 3f, 3f));
            }
            case SEARCH -> {
                g.draw(new Ellipse2D.Float(2.5f, 2.5f, 8f, 8f));
                g.draw(new Line2D.Float(9.5f, 9.5f, 13.5f, 13.5f));
            }
            case CHEVRON_DOWN -> {
                Path2D p = new Path2D.Float();
                p.moveTo(4, 6);
                p.lineTo(8, 10);
                p.lineTo(12, 6);
                g.draw(p);
            }
            case CHEVRON_RIGHT -> {
                Path2D p = new Path2D.Float();
                p.moveTo(6, 4);
                p.lineTo(10, 8);
                p.lineTo(6, 12);
                g.draw(p);
            }
            case SEND -> {
                Path2D p = new Path2D.Float();
                p.moveTo(2.5f, 8);
                p.lineTo(13.5f, 2.8f);
                p.lineTo(10.2f, 13.2f);
                p.lineTo(8, 8.8f);
                p.closePath();
                g.draw(p);
                g.draw(new Line2D.Float(8, 8.8f, 13.5f, 2.8f));
            }
            case RUN -> {
                Path2D p = new Path2D.Float();
                p.moveTo(4.5f, 3);
                p.lineTo(12, 8);
                p.lineTo(4.5f, 13);
                p.closePath();
                g.draw(p);
            }
            case STOP -> g.draw(new RoundRectangle2D.Float(4, 4, 8, 8, 1.2f, 1.2f));
            case QUEUE -> {
                g.draw(new Ellipse2D.Float(2.5f, 2.5f, 11f, 11f));
                g.draw(new Line2D.Float(8, 4.5f, 8, 8));
                g.draw(new Line2D.Float(8, 8, 11, 9.5f));
            }
            case ATTACH -> {
                Path2D p = new Path2D.Float();
                p.moveTo(10.5f, 4.2f);
                p.lineTo(5.2f, 9.5f);
                p.curveTo(4.3f, 10.4f, 4.3f, 11.8f, 5.2f, 12.7f);
                p.curveTo(6.1f, 13.6f, 7.5f, 13.6f, 8.4f, 12.7f);
                p.lineTo(12.8f, 8.3f);
                p.curveTo(14.1f, 7.0f, 14.1f, 4.9f, 12.8f, 3.6f);
                p.curveTo(11.5f, 2.3f, 9.4f, 2.3f, 8.1f, 3.6f);
                p.lineTo(3.8f, 7.9f);
                g.draw(p);
            }
            case MODEL -> {
                g.draw(new RoundRectangle2D.Float(4, 4, 8, 8, 1.5f, 1.5f));
                for (int i = 0; i < 3; i++) {
                    float at = 5.5f + i * 2.5f;
                    g.draw(new Line2D.Float(at, 1.8f, at, 4));
                    g.draw(new Line2D.Float(at, 12, at, 14.2f));
                    g.draw(new Line2D.Float(1.8f, at, 4, at));
                    g.draw(new Line2D.Float(12, at, 14.2f, at));
                }
            }
            case USER -> {
                g.draw(new Ellipse2D.Float(5.5f, 2.5f, 5f, 5f));
                Path2D p = new Path2D.Float();
                p.moveTo(2.8f, 13.5f);
                p.curveTo(3.2f, 10.2f, 5.4f, 9f, 8f, 9f);
                p.curveTo(10.6f, 9f, 12.8f, 10.2f, 13.2f, 13.5f);
                g.draw(p);
            }
            case ASSISTANT -> {
                Path2D p = new Path2D.Float();
                p.moveTo(8, 1.8f);
                p.lineTo(9.4f, 6.2f);
                p.lineTo(14, 8f);
                p.lineTo(9.4f, 9.8f);
                p.lineTo(8, 14.2f);
                p.lineTo(6.6f, 9.8f);
                p.lineTo(2, 8f);
                p.lineTo(6.6f, 6.2f);
                p.closePath();
                g.draw(p);
            }
            case TOOL -> {
                Path2D p = new Path2D.Float();
                p.moveTo(10.2f, 3.2f);
                p.curveTo(11.8f, 2.5f, 13.4f, 3.2f, 13.5f, 4.6f);
                p.lineTo(11.5f, 6.1f);
                p.lineTo(12.4f, 7.4f);
                p.lineTo(10.9f, 8.6f);
                p.lineTo(13.1f, 10.8f);
                p.lineTo(10.8f, 13.1f);
                p.lineTo(8.4f, 10.7f);
                p.lineTo(4.8f, 13.6f);
                p.curveTo(3.8f, 14.4f, 2.7f, 13.2f, 3.4f, 12.2f);
                p.lineTo(6.2f, 8.4f);
                g.draw(p);
            }
            case NOTICE, INFO -> {
                g.draw(new Ellipse2D.Float(2.5f, 2.5f, 11f, 11f));
                g.draw(new Line2D.Float(8, 7, 8, 11));
                g.draw(new Line2D.Float(8, 5, 8, 5.2f));
            }
            case COPY -> {
                g.draw(new RoundRectangle2D.Float(5, 5, 8, 8, 1.2f, 1.2f));
                g.draw(new Line2D.Float(3, 8, 3, 3));
                g.draw(new Line2D.Float(3, 3, 8, 3));
            }
            case CHECK -> {
                Path2D p = new Path2D.Float();
                p.moveTo(3, 8.5f);
                p.lineTo(6.5f, 12);
                p.lineTo(13, 4.5f);
                g.draw(p);
            }
            case TRASH -> {
                g.draw(new Line2D.Float(3, 4.5f, 13, 4.5f));
                g.draw(new Line2D.Float(6, 4.5f, 6, 2.8f));
                g.draw(new Line2D.Float(6, 2.8f, 10, 2.8f));
                g.draw(new Line2D.Float(10, 2.8f, 10, 4.5f));
                Path2D p = new Path2D.Float();
                p.moveTo(4.5f, 4.5f);
                p.lineTo(5.2f, 13.2f);
                p.lineTo(10.8f, 13.2f);
                p.lineTo(11.5f, 4.5f);
                g.draw(p);
                g.draw(new Line2D.Float(7, 6.5f, 7, 11));
                g.draw(new Line2D.Float(9, 6.5f, 9, 11));
            }
            case EDIT -> {
                Path2D p = new Path2D.Float();
                p.moveTo(3, 13);
                p.lineTo(3.6f, 10.2f);
                p.lineTo(10.8f, 3);
                p.lineTo(13, 5.2f);
                p.lineTo(5.8f, 12.4f);
                p.closePath();
                g.draw(p);
                g.draw(new Line2D.Float(9.5f, 4.3f, 11.7f, 6.5f));
            }
            case REFRESH -> {
                g.draw(new Arc2D.Float(3, 3, 10, 10, 40, 280, Arc2D.OPEN));
                Path2D p = new Path2D.Float();
                p.moveTo(10.8f, 3);
                p.lineTo(12.8f, 5.8f);
                p.lineTo(9.4f, 6.2f);
                g.draw(p);
            }
            case POWER -> {
                g.draw(new Arc2D.Float(3, 4, 10, 10, 120, 300, Arc2D.OPEN));
                g.draw(new Line2D.Float(8, 1.8f, 8, 8));
            }
            case WARNING -> {
                Path2D p = new Path2D.Float();
                p.moveTo(8, 2.2f);
                p.lineTo(14, 13.2f);
                p.lineTo(2, 13.2f);
                p.closePath();
                g.draw(p);
                g.draw(new Line2D.Float(8, 6, 8, 9.8f));
                g.draw(new Line2D.Float(8, 11.3f, 8, 11.5f));
            }
            case ERROR -> {
                g.draw(new Ellipse2D.Float(2.5f, 2.5f, 11f, 11f));
                g.draw(new Line2D.Float(5.5f, 5.5f, 10.5f, 10.5f));
                g.draw(new Line2D.Float(10.5f, 5.5f, 5.5f, 10.5f));
            }
            case FOLDER -> {
                Path2D p = new Path2D.Float();
                p.moveTo(2, 4);
                p.lineTo(6.2f, 4);
                p.lineTo(7.8f, 5.8f);
                p.lineTo(14, 5.8f);
                p.lineTo(14, 12.8f);
                p.lineTo(2, 12.8f);
                p.closePath();
                g.draw(p);
            }
            case HISTORY -> {
                g.draw(new Ellipse2D.Float(2.5f, 2.5f, 11f, 11f));
                g.draw(new Line2D.Float(8, 4.5f, 8, 8));
                g.draw(new Line2D.Float(8, 8, 11, 9.5f));
            }
        }
    }

    private static final class Glyph implements Icon {
        private final Kind kind;

        Glyph(Kind kind) {
            this.kind = kind;
        }

        @Override
        public int getIconWidth() {
            return edge();
        }

        @Override
        public int getIconHeight() {
            return edge();
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Color color = c == null ? null : c.getForeground();
            paint(g, kind, x, y, edge(), color);
        }
    }
}
