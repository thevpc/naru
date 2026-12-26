package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRegistration;
import net.thevpc.naru.api.model.NaruThinkingPolicy;
import net.thevpc.naru.api.model.NaruThinkingRank;
import net.thevpc.naru.api.model.NaruThinkingSetting;
import net.thevpc.naru.api.model.NaruThinkingSupport;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The desktop thinking control surfaces a strict policy and keeps the stored setting when strict
 * refuses a value that would have to be coerced.
 */
class ThinkingControlPolicyTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void strictPolicyAppearsInTooltipAndRefusalLeavesTheStoredSettingAlone() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "widgets need a graphics environment");
        NPath dir = NPath.ofTempFolder("naru-thinking-ui-policy-" + System.nanoTime());
        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(dir);
        NaruSession session = workspace.newSession()
                .sessionDir(dir)
                .interaction(null)
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        session.putRegistration(NaruModelRegistration.builder("policy-ui")
                .provider("ollama").model("policy-m")
                .thinkingCapability("toggle;reasoning=optional;can-disable")
                .build());
        NaruTask task = session.newTask(NaruTaskSpec.of().statements("noop"));
        task.model(new NaruModelConfig("policy-ui", "policy-m"));
        NaruThinkingPolicy.set(task, NaruThinkingPolicy.STRICT);

        ThinkingControl[] holder = new ThinkingControl[1];
        onEdt(() -> {
            holder[0] = new ThinkingControl();
            holder[0].setTask(task);
        });
        ThinkingControl control = holder[0];
        String tip = onEdtReturn(control::getToolTipText);
        assertNotNull(tip);
        assertTrue(tip.contains("policy: strict"),
                "a strict policy is named in the control tooltip: " + tip);

        NaruThinkingSetting before = onEdtReturn(() -> NaruThinkingSupport.setting(task));
        onEdt(() -> {
            JComboBox<?> stops = first(control, JComboBox.class);
            assertNotNull(stops, "the stop selector exists");
            Object high = null;
            for (int i = 0; i < stops.getItemCount(); i++) {
                String item = String.valueOf(stops.getItemAt(i));
                if (item.startsWith("high")) {
                    high = stops.getItemAt(i);
                    break;
                }
            }
            assertNotNull(high, "the high stop is offered");
            stops.setSelectedItem(high);
        });
        String labels = onEdtReturn(() -> {
            List<JLabel> found = new ArrayList<>();
            collect(control, JLabel.class, found);
            List<String> text = new ArrayList<>();
            for (JLabel l : found) text.add(String.valueOf(l.getText()));
            return String.join(" | ", text);
        });
        assertTrue(labels.contains("only supports on/off") || labels.contains("on/off"),
                "the strict refusal is shown in the control status/warning: " + labels);
        assertEquals(before, onEdtReturn(() -> NaruThinkingSupport.setting(task)),
                "the refused setting was not stored");
        assertTrue(NaruThinkingSupport.setting(task).form() != NaruThinkingSetting.Form.RANK
                        || !NaruThinkingSupport.setting(task).rank().equals(NaruThinkingRank.HIGH),
                "the stored value is still not high");
    }

    private static <T extends Component> T first(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        collect(root, type, out);
        return out.isEmpty() ? null : out.get(0);
    }

    private static <T extends Component> void collect(Container root, Class<T> type, List<T> out) {
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) {
                out.add(type.cast(c));
            }
            if (c instanceof Container container) {
                collect(container, type, out);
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
