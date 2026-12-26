package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.agent.NaruWorkspaceBuilder;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The workspace environment editor: the new-key button must clear the fields so a key that is not
 * in the table can be added without overwriting (and mistaking for an edit of) an existing row.
 */
class WorkspaceEnvPaneTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void thePlusButtonClearsTheEditorAndAddsANewConfigKey() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "widgets need a graphics environment");
        NPath dir = NPath.ofTempFolder("naru-env-pane-" + System.nanoTime());
        NaruWorkspace workspace = NaruWorkspaceBuilder.of().projectDirectory(dir).build();
        WorkspaceEnvPane[] holder = new WorkspaceEnvPane[1];
        onEdt(() -> {
            holder[0] = new WorkspaceEnvPane(() -> workspace, () -> null);
            JFrame frame = new JFrame("naru-env-pane-test");
            frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
            frame.getContentPane().add(holder[0]);
            frame.setSize(700, 420);
            frame.setVisible(true);
            frame.validate();
        });
        WorkspaceEnvPane pane = holder[0];

        // seed the table with an existing key, select it so its fields are loaded
        onEdt(() -> {
            keyField(pane).setText("demo.old");
            setValue(pane, "1");
            buttonByTip(pane, "Save this entry").doClick();
        });
        assertTrue(dir.resolve(".naru/local/config/env.tson").isRegularFile(),
                "the private env file was written");
        onEdt(() -> table(pane).setRowSelectionInterval(0, 0));
        assertEquals("demo.old", onEdtReturn(() -> keyField(pane).getText()));

        // the plus clears the editor instead of leaving the selected row's key/value in place
        onEdt(() -> buttonByTip(pane, "Start a new config key").doClick());
        assertEquals("", onEdtReturn(() -> keyField(pane).getText()),
                "starting a new key clears the key field");
        assertEquals("", onEdtReturn(() -> valueText(pane)),
                "and the value field, so old row's value cannot be saved under the new key");

        onEdt(() -> {
            keyField(pane).setText("demo.new");
            setValue(pane, "hello");
            buttonByTip(pane, "Save this entry").doClick();
        });
        NOptional<NElement> added = workspace.env().get("demo.new");
        assertTrue(added != null && added.isPresent(), "the new key is in the env store");
        assertEquals("hello", NaruTaskConfig.toText(added.get()));
        NOptional<NElement> kept = workspace.env().get("demo.old");
        assertTrue(kept != null && kept.isPresent(), "the previously selected key is untouched");
        assertEquals("1", NaruTaskConfig.toText(kept.get()));
    }

    private static JButton buttonByTip(Container root, String fragment) {
        JButton b = first(root, JButton.class,
                x -> String.valueOf(x.getToolTipText()).contains(fragment));
        if (b == null) {
            throw new AssertionError("no button with tooltip containing " + fragment);
        }
        return b;
    }

    private static JTextField keyField(Container root) {
        return first(root, JTextField.class,
                x -> String.valueOf(x.getToolTipText()).contains("Setting key"));
    }

    private static JComboBox<?> valueBox(Container root) {
        return first(root, JComboBox.class,
                x -> String.valueOf(x.getToolTipText()).contains("Value"));
    }

    private static String valueText(Container root) {
        JComboBox<?> box = valueBox(root);
        Object item = box.getEditor() == null ? box.getSelectedItem() : box.getEditor().getItem();
        return item == null ? "" : String.valueOf(item);
    }

    private static void setValue(Container root, String value) {
        JComboBox<?> box = valueBox(root);
        box.getEditor().setItem(value);
    }

    private static JTable table(Container root) {
        return first(root, JTable.class, t -> true);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Component> T first(Container root, Class<T> type,
                                                 java.util.function.Predicate<T> match) {
        List<T> found = new ArrayList<>();
        collect(root, type, match, found);
        return found.isEmpty() ? null : (T) found.get(0);
    }

    private static <T extends Component> void collect(Container root, Class<T> type,
                                                      java.util.function.Predicate<T> match,
                                                      List<T> out) {
        for (Component c : root.getComponents()) {
            if (type.isInstance(c) && match.test(type.cast(c))) {
                out.add(type.cast(c));
            }
            if (c instanceof Container container) {
                collect(container, type, match, out);
            }
        }
    }

    private static void onEdt(Runnable body) throws Exception {
        SwingUtilities.invokeAndWait(body);
    }

    private static <T> T onEdtReturn(java.util.concurrent.Callable<T> body) throws Exception {
        Object[] box = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                box[0] = body.call();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        @SuppressWarnings("unchecked")
        T value = (T) box[0];
        return value;
    }
}
