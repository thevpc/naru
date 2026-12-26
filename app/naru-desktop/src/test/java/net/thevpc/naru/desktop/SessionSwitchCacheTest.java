package net.thevpc.naru.desktop;

import net.thevpc.naru.api.agent.NaruWorkspaceBuilder;
import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.lang.reflect.Field;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Switching between two already-open sessions must show the cached panes of the target session,
 * not dispose and rebuild every widget and not raise the full-window loading overlay. The pane
 * references and a draft in the composer stay alive across the switch.
 */
class SessionSwitchCacheTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void selectingAnOpenSessionReusesItsCachedPanesWithoutAFullOverlay() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "the window needs a toolkit");
        MainWindow window = onEdtReturn(MainWindow::new);
        NPath dirA = NPath.ofTempFolder("naru-switch-a-" + System.nanoTime());
        NPath dirB = NPath.ofTempFolder("naru-switch-b-" + System.nanoTime());
        NaruSessionModel first = null;
        try {
            onEdt(() -> {
                window.setSize(1000, 700);
                window.setVisible(true);
                window.openProject(dirA);
            });
            first = awaitSession(window, null);
            Object viewA = awaitActiveView(window, null);
            Object inputA = awaitField(window, "input");
            Object composerA = invoke(inputA, "composer");
            Object transcriptA = awaitField(window, "transcript");
            assertNotNull(viewA);
            assertNotNull(inputA);

            onEdt(() -> window.openProject(dirB));
            NaruSessionModel second = awaitNewSession(window, first);
            selectSessionRow(window, second);
            Object viewB = awaitSessionView(window, second, viewA);
            Object inputB = awaitField(window, "input");
            assertNotNull(viewB);
            assertFalse(viewB == viewA, "the second session gets its own view");

            // type a draft into A's composer, then switch to B and back to A
            onEdt(() -> invoke(composerA, "setText", "draft kept for A"));
            selectSessionRow(window, first);
            Object viewAgain = awaitSessionView(window, first, viewA);
            assertSame(viewA, viewAgain, "returning to A restores the same cached view");
            assertSame(inputA, awaitField(window, "input"), "A's composer widget is not recreated");
            assertSame(transcriptA, awaitField(window, "transcript"), "A's transcript widget is not recreated");
            assertEquals("draft kept for A", onEdtReturn(() -> (String) invoke(composerA, "getText")));
            assertFalse(onEdtReturn(() -> {
                        Object p = getField(window, "loadingPanel");
                        return p instanceof javax.swing.JPanel panel && panel.isVisible();
                    }),
                    "switching to an already-booted session does not cover the window with a loading overlay");
            assertTrue(second != null, "both sessions booted");
        } finally {
            try {
                NaruSessionModel model = onEdtReturn(window::session);
                // tear down cached views before shutting the engines down, the window-close order
                onEdt(() -> invoke(window, "disposeAllSessionViews"));
                if (model != null) onEdt(model::shutdown);
                if (first != null) onEdt(first::shutdown);
            } catch (Exception ignored) {
            }
            onEdt(window::dispose);
        }
    }

    private static NaruSessionModel awaitSession(MainWindow window, NaruSessionModel notThis) throws Exception {
        long until = System.currentTimeMillis() + 180_000;
        NaruSessionModel found = null;
        while (System.currentTimeMillis() < until) {
            found = onEdtReturn(window::session);
            if (found != null && found != notThis && found.session() != null
                    && !found.isBooting()) {
                return found;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the session never booted");
    }

    /** Wait for the newly opened session to exist and finish booting, even if a catalog listing
     *  focused another row in the meantime. */
    private static NaruSessionModel awaitNewSession(MainWindow window, NaruSessionModel notThis)
            throws Exception {
        long until = System.currentTimeMillis() + 180_000;
        while (System.currentTimeMillis() < until) {
            Object sessions = getField(window, "sessions");
            if (sessions instanceof java.util.List<?> list) {
                for (Object entry : list) {
                    try {
                        Field modelField = entry.getClass().getDeclaredField("model");
                        modelField.setAccessible(true);
                        Object m = modelField.get(entry);
                        if (m instanceof NaruSessionModel model && model != notThis
                                && model.session() != null && !model.isBooting()) {
                            return model;
                        }
                    } catch (NoSuchFieldException ignored) {
                    }
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the second session never booted");
    }

    private static Object awaitActiveView(MainWindow window, Object notThis) throws Exception {
        long until = System.currentTimeMillis() + 15_000;
        Object view = null;
        while (System.currentTimeMillis() < until) {
            view = getField(window, "activeView");
            if (view != null && view != notThis) {
                return view;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("the active view never switched");
    }

    /** Wait until the window shows {@code model} and returns its active view. */
    private static Object awaitSessionView(MainWindow window, NaruSessionModel model, Object knownView)
            throws Exception {
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            if (getField(window, "session") == model) {
                Object view = getField(window, "activeView");
                if (view != null) {
                    return view;
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("session never became active");
    }

    private static Object awaitField(MainWindow window, String name) throws Exception {
        long until = System.currentTimeMillis() + 5000;
        Object value = null;
        while (System.currentTimeMillis() < until) {
            value = getField(window, name);
            if (value != null) {
                return value;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("field " + name + " stayed null");
    }

    private static void selectSessionRow(MainWindow window, NaruSessionModel model) throws Exception {
        Field listField = MainWindow.class.getDeclaredField("sessionList");
        listField.setAccessible(true);
        JList<?> list = (JList<?>) listField.get(window);
        int index = -1;
        for (int i = 0; i < list.getModel().getSize(); i++) {
            Object row = list.getModel().getElementAt(i);
            if (row == null) continue;
            try {
                Field modelField = row.getClass().getDeclaredField("model");
                modelField.setAccessible(true);
                if (modelField.get(row) == model) {
                    index = i;
                    break;
                }
            } catch (NoSuchFieldException ignored) {
            }
        }
        assertTrue(index >= 0, "the session row is in the list");
        int target = index;
        onEdt(() -> list.setSelectedIndex(target));
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static Object invoke(Object target, String name, Object... args) {
        try {
            for (java.lang.reflect.Method m : target.getClass().getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                    return m.invoke(target, args);
                }
            }
            throw new NoSuchMethodException(name);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void onEdt(Runnable body) throws Exception {
        SwingUtilities.invokeAndWait(body);
    }

    private static <T> T onEdtReturn(Callable<T> body) throws Exception {
        Object[] out = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                out[0] = body.call();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        @SuppressWarnings("unchecked")
        T value = (T) out[0];
        return value;
    }
}
