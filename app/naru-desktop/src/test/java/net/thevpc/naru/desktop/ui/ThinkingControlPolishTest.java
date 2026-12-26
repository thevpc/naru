package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRegistration;
import net.thevpc.naru.api.model.NaruThinkingConfig;
import net.thevpc.naru.api.model.NaruThinkingPolicy;
import net.thevpc.naru.api.model.NaruThinkingRank;
import net.thevpc.naru.api.model.NaruThinkingSetting;
import net.thevpc.naru.api.model.NaruThinkingSupport;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T12 polish on the desktop thinking control: grouped native choices, per-axis exactness beside
 * the control, per-model remembered budget/native input, and the source chip.
 */
class ThinkingControlPolishTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static final class Fixture {
        final NaruSession session;
        final NaruTask budgetTask;
        final NaruTask ladderTask;

        Fixture() {
            NPath dir = NPath.ofTempFolder("naru-thinking-polish-" + System.nanoTime());
            NaruWorkspace workspace = NaruWorkspace.of();
            workspace.projectDirectory(dir);
            session = workspace.newSession()
                    .sessionDir(dir)
                    .interaction(null)
                    .configureDefaults(false)
                    .sessionListener(null)
                    .directiveFilter(null)
                    .toolFilter(null)
                    .tagFilter(null)
                    .build();
            session.putRegistration(NaruModelRegistration.builder("modelA")
                    .provider("ollama").model("mA")
                    .thinkingCapability("none;depth=budget:0-32768:8192;reasoning=optional")
                    .build());
            session.putRegistration(NaruModelRegistration.builder("modelB")
                    .provider("ollama").model("mB")
                    .thinkingCapability("modes:adaptive,between_tools:adaptive;depth=ladder:low,high:high;reasoning=optional")
                    .thinkingDefault("high")
                    .build());
            budgetTask = session.newTask(NaruTaskSpec.of().statements("noop"));
            budgetTask.model(new NaruModelConfig("modelA", "mA"));
            ladderTask = session.newTask(NaruTaskSpec.of().statements("noop"));
            ladderTask.model(new NaruModelConfig("modelB", "mB"));
        }
    }

    @Test
    void nativeChoicesAreGroupedIntoModesAndLevels() throws Exception {
        Fixture f = new Fixture();
        ThinkingControl[] holder = new ThinkingControl[1];
        onEdt(() -> {
            holder[0] = new ThinkingControl();
            holder[0].setTask(f.ladderTask);
        });
        ThinkingControl control = holder[0];
        List<JComboBox> combos = onEdtReturn(() -> collect(control, JComboBox.class));
        assertEquals(2, combos.size(), "stop and native selectors");
        JComboBox natives = combos.get(1);
        List<String> items = onEdtReturn(() -> {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < natives.getItemCount(); i++) out.add(String.valueOf(natives.getItemAt(i)));
            return out;
        });
        int modesGroup = items.indexOf(ThinkingControl.NATIVE_MODES_GROUP);
        int levelsGroup = items.indexOf(ThinkingControl.NATIVE_LEVELS_GROUP);
        int modeItem = items.indexOf("native:mode=adaptive");
        int levelItem = items.indexOf("native:high");
        assertTrue(modesGroup >= 0, items.toString());
        assertTrue(levelsGroup > modesGroup, items.toString());
        assertTrue(modeItem > modesGroup && modeItem < levelsGroup, items.toString());
        assertTrue(levelItem > levelsGroup, items.toString());

        NaruThinkingSetting before = onEdtReturn(() -> NaruThinkingSupport.setting(f.ladderTask));
        onEdt(() -> natives.setSelectedItem(ThinkingControl.NATIVE_MODES_GROUP));
        assertEquals(before, onEdtReturn(() -> NaruThinkingSupport.setting(f.ladderTask)),
                "a group header is a label, not a setting");
    }

    @Test
    void exactnessIsShownBesideTheControlPerAxis() throws Exception {
        Fixture f = new Fixture();
        onEdt(() -> f.budgetTask.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH)));
        ThinkingControl[] holder = new ThinkingControl[1];
        onEdt(() -> {
            holder[0] = new ThinkingControl();
            holder[0].setTask(f.budgetTask);
        });
        JLabel exactness = onEdtReturn(() -> findByAccessibleName(holder[0], "Thinking exactness"));
        assertNotNull(exactness);
        String text = onEdtReturn(exactness::getText);
        assertTrue(text.contains("depth: approximate"), "the approximate depth axis is visible beside the control: " + text);
        assertFalse(text.contains("thinking:"), "an exact thinking axis is not noise: " + text);
    }

    @Test
    void typedBudgetAndNativeChoicesAreRememberedPerModel() throws Exception {
        Fixture f = new Fixture();
        ThinkingControl[] holder = new ThinkingControl[1];
        onEdt(() -> {
            holder[0] = new ThinkingControl();
            holder[0].setTask(f.budgetTask);
        });
        ThinkingControl control = holder[0];
        JTextField budget = onEdtReturn(() -> collect(control, JTextField.class).get(0));
        onEdt(() -> {
            budget.setText("2222");
            control.setTask(f.ladderTask);
        });
        assertEquals("", onEdtReturn(budget::getText), "the other model starts with its own budget text");
        onEdt(() -> control.setTask(f.budgetTask));
        assertEquals("2222", onEdtReturn(budget::getText),
                "switching back restores the typed budget for that model");
        assertEquals(NaruThinkingSetting.DEFAULT, NaruThinkingSupport.setting(f.budgetTask),
                "remembering text does not apply it without an action");

        List<JComboBox> combos = onEdtReturn(() -> collect(control, JComboBox.class));
        JComboBox natives = combos.get(1);
        onEdt(() -> control.setTask(f.ladderTask));
        onEdt(() -> natives.setSelectedItem("native:mode=adaptive"));
        assertEquals(NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.MODE, "adaptive"),
                NaruThinkingSupport.setting(f.ladderTask));
        onEdt(() -> control.setTask(f.budgetTask));
        onEdt(() -> control.setTask(f.ladderTask));
        assertEquals("native:mode=adaptive", onEdtReturn(() -> String.valueOf(natives.getSelectedItem())),
                "the remembered native choice comes back with its model");
    }

    @Test
    void sourceChipNamesTaskSessionAndModelDefault() throws Exception {
        Fixture f = new Fixture();
        ThinkingControl[] holder = new ThinkingControl[1];
        onEdt(() -> {
            holder[0] = new ThinkingControl();
            holder[0].setTask(f.ladderTask);
        });
        ThinkingControl control = holder[0];
        JLabel chip = onEdtReturn(() -> findByAccessiblePrefix(control, "Thinking source:"));
        assertNotNull(chip);
        assertEquals("model default", onEdtReturn(chip::getText));

        onEdt(() -> {
            f.ladderTask.thinking(NaruThinkingSetting.rank(NaruThinkingRank.LOW));
            control.refresh();
        });
        assertEquals("task", onEdtReturn(chip::getText));

        // a session default beats the model default when the task override is cleared
        onEdt(() -> {
            f.ladderTask.unsetTaskEnv(NaruThinkingConfig.THINKING_KEY);
            f.session.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH));
            control.refresh();
        });
        assertEquals("session", onEdtReturn(chip::getText));
    }

    private static JLabel findByAccessibleName(Container root, String name) {
        for (JLabel label : collect(root, JLabel.class)) {
            if (label.getAccessibleContext() != null
                    && name.equals(label.getAccessibleContext().getAccessibleName())) {
                return label;
            }
        }
        return null;
    }

    private static JLabel findByAccessiblePrefix(Container root, String prefix) {
        for (JLabel label : collect(root, JLabel.class)) {
            if (label.getAccessibleContext() != null
                    && String.valueOf(label.getAccessibleContext().getAccessibleName()).startsWith(prefix)) {
                return label;
            }
        }
        return null;
    }

    private static <T extends Component> List<T> collect(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof Container container) out.addAll(collect(container, type));
        }
        return out;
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
