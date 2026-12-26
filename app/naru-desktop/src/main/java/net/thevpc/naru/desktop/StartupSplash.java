package net.thevpc.naru.desktop;

import net.thevpc.naru.desktop.ui.UiTheme;

import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;

/**
 * Lightweight startup splash shown while the main window's first frame and pane tree are built.
 * Uses only the bundled UI/Java fonts so it works before the main theme's component tree exists;
 * a headless/test launch gets null rather than an exception.
 */
public final class StartupSplash implements AutoCloseable {

    private final JWindow window;

    private StartupSplash(JWindow window) {
        this.window = window;
    }

    public static StartupSplash show() {
        if (GraphicsEnvironment.isHeadless()) {
            return null;
        }
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("StartupSplash.show() must run on the EDT");
        }
        JWindow window = new JWindow();
        window.setAlwaysOnTop(true);
        window.setContentPane(new Panel());
        window.setSize(new Dimension(440, 220));
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        return new StartupSplash(window);
    }

    @Override
    public void close() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::close);
            return;
        }
        window.dispose();
    }

    private static final class Panel extends JPanel {
        Panel() {
            setOpaque(true);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            // dark slate-to-brand wash matching the desktop's brand hue, independent of LAF
            g.setPaint(new GradientPaint(0, 0, UiTheme.splashTop(), w, h, UiTheme.splashBottom()));
            g.fillRect(0, 0, w, h);
            g.setColor(UiTheme.brand());
            g.setStroke(new BasicStroke(2.2f));
            g.draw(new Ellipse2D.Float(32, 42, 52, 52));
            g.draw(new Line2D.Float(58, 54, 58, 70));
            g.draw(new Line2D.Float(58, 70, 72, 78));
            g.setColor(UiTheme.graphite().text());
            g.setFont(g.getFont().deriveFont(Font.BOLD, 34f));
            g.drawString("NARU", 104, 75);
            g.setColor(UiTheme.splashMuted());
            g.setFont(g.getFont().deriveFont(Font.PLAIN, 15f));
            g.drawString("AI Reasoning Unit · Desktop", 106, 99);
            g.setColor(UiTheme.splashFaint());
            g.setFont(g.getFont().deriveFont(Font.PLAIN, 12f));
            String status = "Starting desktop…";
            FontMetrics fm = g.getFontMetrics();
            g.drawString(status, 34, h - 24);
            int barWidth = w - 68;
            g.setColor(UiTheme.splashBorder());
            g.fillRoundRect(34, h - 16, barWidth, 4, 4, 4);
            g.setColor(UiTheme.brand());
            g.fillRoundRect(34, h - 16, Math.max(40, barWidth / 3), 4, 4, 4);
            g.dispose();
        }
    }
}
