package net.thevpc.naru.desktop;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowStateTest {

    @Test
    void encodeAndDecodeRoundTrip() {
        WindowState state = new WindowState(120, 80, 1400, 900, true);
        WindowState decoded = WindowState.decode(state.encode());
        assertEquals(state, decoded);
        assertTrue(decoded.maximized());
        assertEquals(new Rectangle(120, 80, 1400, 900), decoded.bounds());
    }

    @Test
    void malformedOrNonPositiveStateDecodesToNull() {
        assertNull(WindowState.decode(null));
        assertNull(WindowState.decode(""));
        assertNull(WindowState.decode("1,2,3"));
        assertNull(WindowState.decode("x,2,3,4,0"));
        assertNull(WindowState.decode("1,2,0,4,0"));
        assertNull(WindowState.decode("1,2,3,-4,0"));
        assertNull(WindowState.decode("1,2,3,4,maybe"));
    }

    @Test
    void defaultIsCenteredAndFittedToTheWorkArea() {
        WindowState state = WindowState.defaultFor(new Rectangle(100, 50, 1600, 1000));
        assertEquals(1280, state.width());
        assertEquals(800, state.height());
        assertEquals(100 + (1600 - 1280) / 2, state.x());
        assertEquals(50 + (1000 - 800) / 2, state.y());
        assertFalse(state.maximized());

        WindowState small = WindowState.defaultFor(new Rectangle(0, 0, 640, 400));
        assertEquals(640, small.width(), "default never grows past a small screen");
        assertEquals(400, small.height());
        assertEquals(0, small.x());
        assertEquals(0, small.y());
    }

    @Test
    void fitBringsAnOffscreenWindowBackAndKeepsItUsable() {
        Rectangle area = new Rectangle(0, 0, 1400, 900);
        WindowState offscreen = new WindowState(5000, -3000, 1800, 1000, true).fit(area);
        assertTrue(offscreen.maximized(), "fitting preserves the maximized flag");
        assertEquals(1400, offscreen.width(), "oversized normal bounds are capped to the work area");
        assertEquals(900, offscreen.height());
        assertEquals(0, offscreen.x());
        assertEquals(0, offscreen.y());

        WindowState tooSmall = new WindowState(40, 30, 100, 100, false).fit(area);
        assertEquals(WindowState.MIN_WIDTH, tooSmall.width());
        assertEquals(WindowState.MIN_HEIGHT, tooSmall.height());
        assertEquals(40, tooSmall.x());
        assertEquals(30, tooSmall.y());
    }
}
