package net.thevpc.naru.desktop;

import java.awt.Rectangle;

/**
 * The persisted desktop window geometry: normal bounds plus whether the window was maximized.
 *
 * <p>Kept as a small value type with pure encode/decode/fit helpers so restoring on another
 * monitor, a smaller screen, or a corrupt preference can be tested without opening a frame.
 * Bounds are always fitted into the current screen's available work area; a saved window on a
 * monitor that is no longer attached comes back fully visible on the primary screen.
 */
public record WindowState(int x, int y, int width, int height, boolean maximized) {

    public static final int DEFAULT_WIDTH = 1280;
    public static final int DEFAULT_HEIGHT = 800;
    public static final int MIN_WIDTH = 720;
    public static final int MIN_HEIGHT = 480;

    public Rectangle bounds() {
        return new Rectangle(x, y, width, height);
    }

    public String encode() {
        return x + "," + y + "," + width + "," + height + "," + (maximized ? "1" : "0");
    }

    /** Decodes {@link #encode()}, returning null for null, blank, malformed or non-positive state. */
    public static WindowState decode(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String[] parts = text.split(",", -1);
        if (parts.length != 5) {
            return null;
        }
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            int w = Integer.parseInt(parts[2].trim());
            int h = Integer.parseInt(parts[3].trim());
            String flag = parts[4].trim();
            boolean max;
            if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
                max = true;
            } else if ("0".equals(flag) || "false".equalsIgnoreCase(flag)) {
                max = false;
            } else {
                return null;
            }
            if (w <= 0 || h <= 0) {
                return null;
            }
            return new WindowState(x, y, w, h, max);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** A centered default window fitted into {@code screenArea}. */
    public static WindowState defaultFor(Rectangle screenArea) {
        Rectangle area = usable(screenArea);
        int w = Math.max(Math.min(MIN_WIDTH, area.width), Math.min(DEFAULT_WIDTH, area.width));
        int h = Math.max(Math.min(MIN_HEIGHT, area.height), Math.min(DEFAULT_HEIGHT, area.height));
        int x = area.x + Math.max(0, (area.width - w) / 2);
        int y = area.y + Math.max(0, (area.height - h) / 2);
        return new WindowState(x, y, w, h, false);
    }

    /**
     * Keeps this state's normal bounds and maximized flag, fitting the normal bounds inside
     * {@code screenArea} and enforcing the minimum usable size where the screen allows it.
     */
    public WindowState fit(Rectangle screenArea) {
        Rectangle area = usable(screenArea);
        int minW = Math.min(MIN_WIDTH, area.width);
        int minH = Math.min(MIN_HEIGHT, area.height);
        int w = Math.max(minW, Math.min(width, area.width));
        int h = Math.max(minH, Math.min(height, area.height));
        int maxX = area.x + area.width - w;
        int maxY = area.y + area.height - h;
        int fittedX = Math.max(area.x, Math.min(x, maxX));
        int fittedY = Math.max(area.y, Math.min(y, maxY));
        return new WindowState(fittedX, fittedY, w, h, maximized);
    }

    private static Rectangle usable(Rectangle screenArea) {
        if (screenArea == null || screenArea.width <= 0 || screenArea.height <= 0) {
            return new Rectangle(0, 0, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        }
        return new Rectangle(screenArea);
    }
}
