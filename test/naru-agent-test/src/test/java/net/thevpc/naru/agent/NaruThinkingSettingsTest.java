package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.agent.NaruVisibility;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRegistration;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.naru.api.model.NaruThinkingConfig;
import net.thevpc.naru.api.model.NaruThinkingExactness;
import net.thevpc.naru.api.model.NaruThinkingPolicy;
import net.thevpc.naru.api.model.NaruThinkingPresets;
import net.thevpc.naru.api.model.NaruThinkingRank;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingSetting;
import net.thevpc.naru.api.model.NaruThinkingSupport;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.spawn.NaruSpawnInherit;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code model.thinking=false}, from the directive that writes it to the field a
 * model actually reads.
 *
 * <p>Switching reasoning off is two separate claims, and only doing the first is how
 * "thinking is off" ends up not true:
 *
 * <ol>
 *   <li>the model is not asked to reason -- {@code think:false} on the wire;</li>
 *   <li>the model is not handed a tool for narrating reasoning through, because an
 *       offered tool is an instruction to call it.</li>
 * </ol>
 *
 * <p>The second is the one that is easy to miss and impossible to see in a response:
 * the reasoning comes back as {@code think} tool calls instead, at full length.
 */
public class NaruThinkingSettingsTest {

    private NaruWorkspace agent;
    private NPath folder;
    private NaruSession session;

    @BeforeAll
    public static void setUpWorkspace() {
        Nuts.require();    }

    @BeforeEach
    public void setUp() {
        folder = NPath.ofTempFolder("naru-thinking");
        agent = NaruWorkspace.of();
        agent.projectDirectory(folder);
    }

    @AfterEach
    public void tearDown() {
        if (session != null) {
            try {
                session.stop();
            } catch (Exception ignored) {
            }
        }
    }

    /**
 * Runs a script and hands back its task, with the session still alive.
     *
     * <p>The shape is the documented embedding one: a resident interactive task that
     * never terminates, plus the request task. It is needed because a session stops
     * itself when its last task ends, and a stopped session refuses every read these
     * assertions depend on -- {@code findTools()}, and the project env behind the
     * whole settings chain -- with "session is stopped". The resident task has to
     * answer input without ever replying, or it would be cancelled as a leak.
     */
    private NaruTask runScript(String... statements) {
        return runScriptCapturing(null, statements);
    }

    private NaruTask runScriptCapturing(List<String> output, String... statements) {
        if (session != null) {
            // each call opens a new session; a test that calls it twice must not
            // leave the first one's resident task running
            try {
                session.stop();
            } catch (Exception ignored) {
            }
        }
        session = agent.newSession()
                .sessionDir(folder)
                .interaction(new NaruStreamInteraction(o -> {
                    if (output != null) {
                        output.add(String.valueOf(o.message()));
                    }
                }, request -> {
                }))
                .interactive()
                .task(NaruTaskSpec.of().statements("/print 0").name("host"))
                .build();
        session.run();
        NaruTask task = session.run(
                NaruTaskSpec.of().statements(statements).resolveName());
        task.await();
        return task;
    }

    private static List<String> toolNames(NaruTask task) {
        return task.findTools().stream().map(NaruToolDefinition::getName).toList();
    }

    // ── the setting is readable, writable and tri-state ─────────────────────

    @Test
    public void thinkingIsOnWhenNothingSaysOtherwise() {
        NaruTask task = runScript("/print 1");
        assertTrue(NaruThinkingConfig.isEnabled(task),
                "an unset model.thinking must not read as off: that is how reasoning silently disappears");
        assertFalse(NaruThinkingConfig.find(task).isPresent(),
                "unset has to stay distinguishable from false, or the wire flag cannot default to the capability");
    }

    @Test
    public void theDirectiveWritesToThePrivateFileAndReadsBack() {
        NaruTask task = runScript("/settings model.thinking=false");

        assertTrue(folder.resolve(".naru/local/config/env.tson").isRegularFile(),
                () -> "expected the private config to be written, got: " + folder);
        assertFalse(NaruThinkingConfig.isEnabled(task));
        assertFalse(NaruThinkingConfig.find(task).orElse(true));
        // the stored value is an NElement, not a java Boolean, so the assertion has to
        // go through the element -- otherwise this would "pass" for the string "false"
        // just as easily as for the boolean
        NElement stored = task.session()
                .getProjectEnv(NaruThinkingConfig.THINKING_KEY, NaruVisibility.PRIVATE).orNull();
        assertNotNull(stored, "the private config should hold the setting");
        assertTrue(stored.isBoolean(),
                () -> "expected a boolean element, got " + stored.getClass() + ": " + stored);
        assertFalse(stored.asBooleanValue().orElse(true));
    }

    @Test
    public void aPublicWriteLandsInTheCheckedInFile() {
        runScript("/settings --public model.thinking=false");
        assertTrue(folder.resolve(".naru/config/env.tson").isRegularFile(),
                () -> "expected the checked-in config to be written, got: " + folder);
        assertFalse(folder.resolve(".naru/local/config/env.tson").isRegularFile(),
                "--public must not also write the private file");
    }

    /**
     * Private and public are the visibility axis of one store, not two scopes: a
     * private value shadows a public one for the same key, and removing the private
     * one uncovers the public one rather than leaving nothing.
     */
    @Test
    public void privateShadowsPublicAndUncoversItOnRemoval() {
        NaruTask task = runScript(
                "/settings --public model.thinking=false",
                "/settings model.thinking=true");
        assertTrue(NaruThinkingConfig.isEnabled(task),
                "the private value wins over the public one for the same key");

        NaruTask afterRemoval = runScript(
                "/settings --public model.thinking=false",
                "/settings model.thinking=true",
                "/settings model.thinking=null");
        assertFalse(NaruThinkingConfig.isEnabled(afterRemoval),
                "removing the private value should uncover the public one, not clear the key");
    }

    @Test
    public void removingTheKeyRestoresTheDefault() {
        NaruTask task = runScript(
                "/settings model.thinking=false",
                "/settings model.thinking=null");
        assertTrue(NaruThinkingConfig.isEnabled(task));
    }

    /**
     * {@code /set} owns the task and session env; {@code /settings} must not offer a
     * second spelling for them. Pinned because the overlap would be invisible: the
     * session write would work, just silently skipping the config files, and the two
     * commands would disagree about which store a value lives in.
     */
    @Test
    public void theDirectiveDoesNotClaimTheTaskOrSessionEnv() {
        NaruTask task = runScript("/settings model.thinking=false");
        NaruTaskConfig.Resolved resolved = NaruTaskConfig.resolve(task, NaruThinkingConfig.THINKING_KEY).get();
        assertEquals(NaruTaskConfig.SCOPE_CONFIG, resolved.scope(),
                "a /settings write belongs to the config store and nowhere else");
        assertEquals(NaruVisibility.PRIVATE, resolved.visibility());
        assertFalse(task.session().getSessionEnv(NaruThinkingConfig.THINKING_KEY).isPresent(),
                "/settings must not write the session env that /set owns");
        assertFalse(task.getTaskEnv(NaruThinkingConfig.THINKING_KEY, false).isPresent(),
                "/settings must not write the task env that /set owns");
    }

    @Test
    public void aValueThatIsNotABooleanIsNotGuessedAt() {
        // "maybe" must not read as false: a typo that switches reasoning off is
        // worse than one that leaves it alone and says so.
        NaruTask task = runScript("/settings model.thinking=maybe");
        assertTrue(NaruThinkingConfig.isEnabled(task));
        assertEquals("maybe", NaruTaskConfig.toText(
                        task.session().getProjectEnv("model.thinking").orNull()),
                "the literal the user typed is what should be stored");
    }

    // ── the neutral directive, precedence, persistence and events ───────────

    @Test
    public void theThinkingDirectiveSetsTheNeutralSetting() {
        NaruTask task = runScript("/thinking off");
        assertEquals(NaruThinkingSetting.OFF, NaruThinkingSupport.setting(task));
        assertEquals("off", NaruTaskConfig.toText(
                task.getTaskEnv(NaruThinkingConfig.THINKING_KEY, false).orNull()));
    }

    @Test
    public void taskOverrideBeatsSessionDefaultAndResetUncoversIt() {
        NaruTask task = runScript(
                "/thinking --session off",
                "/thinking high");
        assertEquals(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), NaruThinkingSupport.setting(task));
        assertEquals("task", NaruThinkingSupport.source(task));

        NaruTask afterReset = runScript(
                "/thinking --session off",
                "/thinking high",
                "/thinking --reset");
        assertEquals(NaruThinkingSetting.OFF, NaruThinkingSupport.setting(afterReset));
        assertEquals("session", NaruThinkingSupport.source(afterReset),
                "reset must fall back to the session default, not to the provider default");
    }

    @Test
    public void anInvalidDirectiveValueLeavesTheSettingAlone() {
        NaruTask task = runScript("/thinking -5");
        assertEquals(NaruThinkingSetting.DEFAULT, NaruThinkingSupport.setting(task),
                "a malformed value must be reported, not stored as a level or a budget");
    }

    @Test
    public void aRealChangePublishesOneEventAndANoOpPublishesNone() {
        List<NaruEvent> events = new java.util.ArrayList<>();
        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(NPath.ofTempFolder("naru-thinking-events"));
        session = workspace.newSession()
                .interaction(new NaruStreamInteraction(o -> {
                }, request -> {
                }))
                .interactive()
                .task(NaruTaskSpec.of().statements("/print 0").name("host"))
                .sessionListener(new net.thevpc.naru.api.agent.NaruSessionListener() {
                    @Override
                    public void onEventAppended(NaruEvent e) {
                        if (NaruEvent.THINKING_CHANGED.equals(e.name())) {
                            events.add(e);
                        }
                    }

                    @Override
                    public void sessionStarted(NaruSession s) {
                    }

                    @Override
                    public void sessionStopped(NaruSession s) {
                    }

                    @Override
                    public void onSessionReloaded(NaruSession s) {
                    }
                })
                .build();
        session.run();
        NaruTask task = session.run(NaruTaskSpec.of().statements(
                "/thinking off",
                "/thinking --session high").resolveName());
        task.await();
        assertEquals(2, events.size(), "one task change and one session change");

        long before = events.size();
        task.thinking(NaruThinkingSetting.OFF);
        assertEquals(before, events.size(), "setting the same value again must publish nothing");
    }

    @Test
    public void taskSettingSurvivesSaveAndRestore() {
        runScript("/print 1");
        NaruTask task = session.newTask(NaruTaskSpec.of()
                .statements("/print 1").name("thinking-persist"));
        long id = task.id();
        task.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH));
        session.save();
        session.restoreFromStore();
        NaruTask reloaded = session.findTask(id).get();
        assertEquals(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), NaruThinkingSupport.setting(reloaded));

        // absent means default, not a lost value
        NaruTask fresh = session.findTask(id).get();
        fresh.thinking(NaruThinkingSetting.DEFAULT);
        session.save();
        session.restoreFromStore();
        assertEquals(NaruThinkingSetting.DEFAULT,
                NaruThinkingSupport.setting(session.findTask(id).get()));
    }

    @Test
    public void sessionDefaultSurvivesSaveAndRestore() {
        NaruTask task = runScript("/print 1");
        task.session().thinking(NaruThinkingSetting.OFF);
        session.save();
        session.restoreFromStore();
        assertEquals(NaruThinkingSetting.OFF, session.thinkingSetting());
    }

    @Test
    public void spawnInheritAddAndRevoke() {
        runScript("/print 1");
        // the completed request task is no longer the session's live parent; the
        // resident interactive task is, and that is what a real /start inherits
        NaruTask parent = session.tasks().stream()
                .filter(t -> !t.isCompleted()).findFirst().orElseThrow(
                        () -> new AssertionError("no live task to spawn from"));
        parent.thinking(NaruThinkingSetting.OFF);

        NaruTask inherited = session.newTask(NaruTaskSpec.of()
                .parentId(parent.id())
                .inherit(NaruSpawnInherit.ENV));
        assertEquals("off", NaruTaskConfig.toText(
                inherited.getTaskEnv(NaruThinkingConfig.THINKING_KEY, false).orNull()));

        NaruTask overridden = session.newTask(NaruTaskSpec.of()
                .parentId(parent.id())
                .inherit(NaruSpawnInherit.ENV)
                .thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH).format()));
        assertEquals("high", NaruTaskConfig.toText(
                overridden.getTaskEnv(NaruThinkingConfig.THINKING_KEY, false).orNull()),
                "an explicit --thinking must beat an inherited env snapshot");

        NaruTask revoked = session.newTask(NaruTaskSpec.of()
                .parentId(parent.id())
                .inherit(NaruSpawnInherit.ENV)
                .thinking(NaruThinkingSetting.DEFAULT.format()));
        assertFalse(revoked.getTaskEnv(NaruThinkingConfig.THINKING_KEY, false).isPresent(),
                "--thinking=default revokes the inherited value");
    }

    // ── model registration default, central validation, lookup and switch ─────

    @Test
    public void registrationDefaultFillsTheMissingPrecedenceRow() {
        runScript("/print 1");
        session.putRegistration(NaruModelRegistration.builder("md")
                .provider("ollama").model("private-model")
                .thinkingCapability("toggle;reasoning=optional;thinks-by-default")
                .thinkingDefault("off")
                .build());
        NaruTask task = session.newTask(NaruTaskSpec.of()
                .statements("/print 1").name("model-default"));
        task.model(new NaruModelConfig("md", "private-model"));

        assertEquals(NaruThinkingSetting.OFF, NaruThinkingSupport.setting(task));
        assertEquals("model default", NaruThinkingSupport.source(task));

        // session is above model default in the documented chain
        session.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH));
        assertEquals(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), NaruThinkingSupport.setting(task));
        assertEquals("session", NaruThinkingSupport.source(task));
    }

    @Test
    public void aDeclaredCapabilityOnALocalRegistrationStillWins() {
        runScript("/print 1");
        session.putRegistration(NaruModelRegistration.builder("local-llama")
                .provider("llamacpp").model("local-model")
                .thinkingCapability("toggle;reasoning=optional;thinks-by-default;can-disable")
                .build());
        NaruModelConfig model = new NaruModelConfig("local-llama", "local-model");
        NaruThinkingSupport.Lookup lookup = NaruThinkingSupport.lookup(session, model, true);
        assertEquals("registration", lookup.source(),
                "the explicit registration declaration wins before any provider autodetect");
        assertTrue(lookup.cached());
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, lookup.capability().thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, lookup.capability().depthKind());
    }

    @Test
    public void anUnknownLevelIsAnInputErrorForTheProgrammaticSetterAndDirective() {
        runScript("/print 1");
        session.putRegistration(NaruModelRegistration.builder("lv")
                .provider("ollama").model("level-model")
                .thinkingCapability("none;depth=ladder:low,high:high;reasoning=optional")
                .build());
        NaruTask task = session.newTask(NaruTaskSpec.of()
                .statements("/print 1").name("level-model-task"));
        task.model(new NaruModelConfig("lv", "level-model"));

        NaruThinkingResolution programmatic = task.thinking(NaruThinkingSetting.nativeValue("turbo"));
        assertTrue(programmatic.hasError());
        assertTrue(programmatic.error().contains("low"));
        assertTrue(programmatic.error().contains("high"));
        assertEquals(NaruThinkingSetting.DEFAULT, NaruThinkingSupport.setting(task));

        task.invokeDirective("/thinking turbo");
        assertEquals(NaruThinkingSetting.DEFAULT, NaruThinkingSupport.setting(task),
                "the directive must use the same central validation");

        NaruThinkingResolution sessionResult = session.thinking(NaruThinkingSetting.nativeValue("turbo"));
        assertTrue(sessionResult.hasError(), "the session setter uses the same validation");
        assertEquals(NaruThinkingSetting.DEFAULT, session.thinkingSetting());

        assertEquals(NaruThinkingSetting.rank(NaruThinkingRank.HIGH),
                task.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH)).setting());
    }

    @Test
    public void modelSwitchWithACachedCapabilityPublishesAResolutionImmediately() {
        List<NaruEvent> events = new java.util.ArrayList<>();
        NaruTask task = runScriptWithThinkingEvents(events, "/print 1");
        session.putRegistration(NaruModelRegistration.builder("cached")
                .provider("ollama").model("cached-model")
                .thinkingCapability("none;depth=ladder:low,high:high;reasoning=optional")
                .build());
        // a value that will not fit the new model, stored without going through set()
        task.setTaskEnv(NaruThinkingConfig.THINKING_KEY, NElement.ofString("turbo"));
        events.clear();
        task.model(new NaruModelConfig("cached", "cached-model"));

        assertEquals(1, events.size(), "a cached capability needs no probe");
        assertEquals(NElement.ofString("default"),
                events.get(0).payload("new"));
        assertTrue(events.get(0).payload("warnings").toString().contains("turbo"));
    }

    @Test
    public void modelSwitchWithoutACachedCapabilityPublishesTwiceAndWarnsOnce() throws Exception {
        List<NaruEvent> events = new java.util.ArrayList<>();
        NaruTask task = runScriptWithThinkingEvents(events, "/print 1");
        task.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH));
        events.clear();
        task.model(new NaruModelConfig("openai", "unknown-model"));

        long deadline = System.currentTimeMillis() + 5000;
        while (events.size() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertEquals(2, events.size(), "the lightweight event then the probed resolution");
        assertEquals(Boolean.TRUE, events.get(0).payload("pending").asBooleanValue().orElse(null));
        assertNull(events.get(1).payload("pending"));
        long warningEvents = events.stream()
                .filter(e -> e.payload("warnings") != null
                        && e.payload("warnings").toString().contains("no thinking depth"))
                .count();
        assertEquals(1, warningEvents, "the same change must not warn twice");
    }

    @Test
    public void thinkingAndModelShowCarryThePresetDateAndWarnWhenStale() {
        List<String> output = new java.util.ArrayList<>();
        NaruTask task = runScriptCapturing(output, "/print 1");
        task.model(new NaruModelConfig("ollama", "qwen3:32b"));

        output.clear();
        task.invokeDirective("/thinking");
        String thinking = String.join("\n", output);
        assertTrue(thinking.contains("preset (as of 2026-12-06)"),
                "the (/thinking) output names the preset date: " + thinking);
        assertFalse(thinking.contains("days old"),
                "the current preset date does not warn at the default threshold: " + thinking);

        output.clear();
        task.invokeDirective("/model show");
        String modelShow = String.join("\n", output);
        assertTrue(modelShow.contains("preset (as of 2026-12-06)"),
                "/model show names the preset date: " + modelShow);

        task.setTaskEnv(NaruThinkingSupport.PRESET_MAX_AGE_DAYS_KEY, NElement.of(1));
        output.clear();
        task.invokeDirective("/thinking");
        String stale = String.join("\n", output);
        assertTrue(stale.contains("days old") && stale.contains("verify it against the provider"),
                "an old preset warns with its age and threshold: " + stale);

        task.setTaskEnv(NaruThinkingSupport.PRESET_MAX_AGE_DAYS_KEY, NElement.of(0));
        output.clear();
        task.invokeDirective("/thinking");
        assertFalse(String.join("\n", output).contains("days old"),
                "a zero threshold disables the stale warning");
    }

    @Test
    public void aConfiguredBudgetTableChangesResolutionIsShownInThinkingAndWarnsWhenInvalid() {
        List<String> output = new java.util.ArrayList<>();
        NaruTask task = runScriptCapturing(output, "/print 1");
        session.putRegistration(NaruModelRegistration.builder("budget-model")
                .provider("ollama").model("budget-m")
                .thinkingCapability("none;depth=budget:0-32768:8192;reasoning=optional")
                .build());
        task.model(new NaruModelConfig("budget-model", "budget-m"));

        task.setTaskEnv(net.thevpc.naru.api.model.NaruThinkingTuning.LEVEL_BUDGETS_KEY,
                NElement.ofString("high:2000"));
        NaruThinkingResolution custom = task.thinking(NaruThinkingSetting.rank(NaruThinkingRank.HIGH));
        assertFalse(custom.hasError(), String.valueOf(custom.error()));
        assertEquals(2000, custom.request().budget(), "the configured table changed the rank budget");
        assertTrue(custom.warnings().isEmpty(), custom.warnings().toString());
        output.clear();
        task.invokeDirective("/thinking");
        String customOut = String.join("\n", output);
        assertTrue(customOut.contains("budget     :") && customOut.contains("2000")
                        && customOut.contains("model.thinking.levelBudgets"),
                "/thinking shows the effective budget for a rank on a budget model: " + customOut);

        task.setTaskEnv(net.thevpc.naru.api.model.NaruThinkingTuning.LEVEL_BUDGETS_KEY,
                NElement.ofString("high:oops"));
        NaruThinkingResolution invalid = NaruThinkingSupport.resolution(task);
        assertEquals(16384, invalid.request().budget(),
                "a malformed table falls back to the documented default for that rank");
        assertTrue(invalid.warnings().stream().anyMatch(w -> w.contains("ignored 'high:oops'")),
                invalid.warnings().toString());
        output.clear();
        task.invokeDirective("/thinking");
        String invalidOut = String.join("\n", output);
        assertTrue(invalidOut.contains("ignored 'high:oops'"),
                "the invalid table warning is shown by /thinking: " + invalidOut);

        task.setTaskEnv(net.thevpc.naru.api.model.NaruThinkingTuning.LEVEL_BUDGETS_KEY,
                NElement.ofString("high:100000"));
        NaruThinkingResolution clamped = NaruThinkingSupport.resolution(task);
        assertEquals(32768, clamped.request().budget());
        assertEquals(NaruThinkingExactness.COERCED, clamped.depthExactness(),
                "a resolved budget clamped to the model range stays COERCED");
    }

    @Test
    public void aMalformedPresetFileIsWarnedByThinkingAndModelShowWithoutBreakingLookups() throws Exception {
        List<String> output = new java.util.ArrayList<>();
        NaruTask task = runScriptCapturing(output, "/print 1");
        task.model(new NaruModelConfig("ollama", "qwen3:32b"));
        String oldUserDir = System.getProperty("user.dir");
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("naru-bad-presets");
        java.nio.file.Path config = dir.resolve(".naru/config/thinking-presets.tson");
        java.nio.file.Files.createDirectories(config.getParent());
        java.nio.file.Files.writeString(config, "{ broken tson");
        System.setProperty("user.dir", dir.toString());
        NaruThinkingPresets.reloadUserPresets();
        try {
            output.clear();
            task.invokeDirective("/thinking");
            String thinking = String.join("\n", output);
            assertTrue(thinking.contains("preset file") && thinking.contains("thinking-presets.tson"),
                    "/thinking reports the broken preset file: " + thinking);
            assertEquals(1, countOccurrences(thinking, "preset file"),
                    "the file problem is printed once, not repeated per field: " + thinking);

            output.clear();
            task.invokeDirective("/model show");
            String modelShow = String.join("\n", output);
            assertTrue(modelShow.contains("preset file") && modelShow.contains("thinking-presets.tson"),
                    "/model show reports the broken preset file: " + modelShow);
            assertNotNull(NaruThinkingPresets.forModel("anthropic", "claude-sonnet-5-5"),
                    "built-in presets still answer while the user file is broken");
        } finally {
            System.setProperty("user.dir", oldUserDir);
            NaruThinkingPresets.reloadUserPresets();
        }
    }

    private static int countOccurrences(String text, String needle) {
        int n = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            n++;
        }
        return n;
    }

    @Test
    public void policyFollowsTaskSessionGlobalAndLenientPrecedence() {
        NaruTask task = runScript("/print 1");
        try {
            assertEquals(NaruThinkingPolicy.LENIENT, NaruThinkingPolicy.from(task));
            assertEquals("default", NaruThinkingPolicy.source(task));

            NaruThinkingPolicy.setGlobal(session.agent(), NaruThinkingPolicy.STRICT);
            assertEquals(NaruThinkingPolicy.STRICT, NaruThinkingPolicy.from(task));
            assertEquals("agent", NaruThinkingPolicy.source(task));

            NaruThinkingPolicy.setSession(session, NaruThinkingPolicy.LENIENT);
            assertEquals(NaruThinkingPolicy.LENIENT, NaruThinkingPolicy.from(task),
                    "a session policy overrides the global one");
            assertEquals("session", NaruThinkingPolicy.source(task));

            NaruThinkingPolicy.set(task, NaruThinkingPolicy.STRICT);
            assertEquals(NaruThinkingPolicy.STRICT, NaruThinkingPolicy.from(task),
                    "a task policy overrides the session one");
            assertEquals("task", NaruThinkingPolicy.source(task));

            NaruThinkingPolicy.set(task, null);
            assertEquals(NaruThinkingPolicy.LENIENT, NaruThinkingPolicy.from(task),
                    "clearing the task falls back to the session policy");
            NaruThinkingPolicy.setSession(session, null);
            assertEquals(NaruThinkingPolicy.STRICT, NaruThinkingPolicy.from(task),
                    "clearing the session falls back to the global policy");
            NaruThinkingPolicy.setGlobal(session.agent(), null);
            assertEquals(NaruThinkingPolicy.LENIENT, NaruThinkingPolicy.from(task),
                    "clearing everything falls back to lenient");
            assertEquals("default", NaruThinkingPolicy.source(task));
        } finally {
            NaruThinkingPolicy.set(task, null);
            NaruThinkingPolicy.setSession(session, null);
            NaruThinkingPolicy.setGlobal(session.agent(), null);
        }
    }

    @Test
    public void sessionAndGlobalPolicyDirectivesAndStrictRefusalLeaveTheStoredValueAlone() throws Exception {
        List<String> output = new java.util.ArrayList<>();
        NaruTask task = runScriptCapturing(output, "/print 1");
        session.putRegistration(NaruModelRegistration.builder("policy-model")
                .provider("ollama").model("policy-m")
                .thinkingCapability("toggle;reasoning=optional;can-disable")
                .build());
        task.model(new NaruModelConfig("policy-model", "policy-m"));
        try {
            output.clear();
            task.invokeDirective("/thinking --session --policy=strict");
            assertEquals(NaruThinkingPolicy.STRICT, NaruThinkingPolicy.from(task));
            assertEquals("session", NaruThinkingPolicy.source(task));
            assertTrue(String.join("\n", output).contains("Session thinking policy set to 'strict'"),
                    String.join("\n", output));

            NaruThinkingSetting before = NaruThinkingSupport.setting(task);
            output.clear();
            task.invokeDirective("/thinking high");
            assertEquals(NaruThinkingPolicy.STRICT, NaruThinkingPolicy.from(task));
            assertEquals(before, NaruThinkingSupport.setting(task),
                    "a strict refusal must not store the unsupported value");
            String refusal = String.join("\n", output);
            assertTrue(refusal.contains("only supports on/off") || refusal.contains("on/off"),
                    "the strict refusal is reported: " + refusal);

            output.clear();
            task.invokeDirective("/thinking --global --policy=lenient");
            assertEquals(NaruThinkingPolicy.STRICT, NaruThinkingPolicy.from(task),
                    "the session policy still overrides the newly written global policy");
            assertEquals("session", NaruThinkingPolicy.source(task));
            assertTrue(String.join("\n", output).contains("Global thinking policy set to 'lenient'"),
                    String.join("\n", output));
            NaruThinkingPolicy.setSession(session, null);
            assertEquals(NaruThinkingPolicy.LENIENT, NaruThinkingPolicy.from(task),
                    "with the session override cleared the global policy applies");
            assertEquals("agent", NaruThinkingPolicy.source(task));
        } finally {
            NaruThinkingPolicy.set(task, null);
            NaruThinkingPolicy.setSession(session, null);
            if (session != null && session.agent() != null) {
                NaruThinkingPolicy.setGlobal(session.agent(), null);
            }
        }
    }

    @Test
    public void uiLookupAndResolverSeeTheSameCapabilityAfterAModelSwitch() {
        runScript("/print 1");
        session.putRegistration(NaruModelRegistration.builder("same")
                .provider("ollama").model("same-model")
                .thinkingCapability("none;depth=ladder:low,high:high;reasoning=optional")
                .build());
        NaruTask task = session.newTask(NaruTaskSpec.of()
                .statements("/print 1").name("same-capability"));
        task.model(new NaruModelConfig("same", "same-model"));

        NaruThinkingCapability viaSupport = NaruThinkingSupport.capability(task);
        NaruThinkingCapability viaLookup = NaruThinkingSupport.lookup(
                session, task.model(), false).capability();
        assertEquals(viaSupport, viaLookup);
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, viaSupport.depthKind());
    }

    @Test
    public void aCachedCapabilityPublishesOnceWithoutCallingTheProbe() {
        List<NaruEvent> events = new java.util.ArrayList<>();
        NaruTask task = runScriptWithThinkingEvents(events, "/print 1");
        NaruThinkingCapability capability = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(false).canDisable(true)
                .ladder("high", "low", "high")
                .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
        StubCachedProvider provider = new StubCachedProvider("stub-cached", capability, true);
        session.registry().registerModelProvider(provider);
        task.setTaskEnv(NaruThinkingConfig.THINKING_KEY, NElement.ofString("turbo"));
        events.clear();
        task.model(new NaruModelConfig("stub-cached", "cached-model"));

        assertEquals(1, events.size(), "a cached capability publishes one resolved event");
        assertEquals(0, provider.protocolCalls.get(), "no probe is made when the capability is cached");
        NaruEvent event = events.get(0);
        assertEquals("model-changed", event.payload("reason").asStringValue().orElse(null));
        NaruThinkingSupport.Lookup lookup = NaruThinkingSupport.lookup(session, task.model(), false);
        assertTrue(lookup.cached());
        assertEquals(event.payload("capability").asStringValue().orElse(null),
                lookup.capability().thinkingKind().name());
        assertEquals(event.payload("reasoning").asStringValue().orElse(null),
                lookup.capability().reasoning().name());
        assertEquals(event.payload("thinksByDefault").asBooleanValue().orElse(null),
                lookup.capability().thinksByDefault());
        assertEquals(1, events.size(), "no second event follows for the same resolution");
    }

    @Test
    public void aProbeCapabilityPublishesAnEventTheNextLookupAndResolverUse() throws Exception {
        List<NaruEvent> events = new java.util.ArrayList<>();
        NaruTask task = runScriptWithThinkingEvents(events, "/print 1");
        NaruThinkingCapability probed = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true).canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
        StubCachedProvider provider = new StubCachedProvider("stub-probed", probed, false);
        session.registry().registerModelProvider(provider);
        task.setTaskEnv(NaruThinkingConfig.THINKING_KEY, NElement.ofString("high"));
        events.clear();
        task.model(new NaruModelConfig("stub-probed", "probed-model"));

        long deadline = System.currentTimeMillis() + 5000;
        while (events.size() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertEquals(2, events.size(), "the pending event then the probed resolution");
        assertEquals(Boolean.TRUE, events.get(0).payload("pending").asBooleanValue().orElse(null));
        NaruEvent resolved = events.stream()
                .filter(e -> "model-changed-probed".equals(e.payload("reason").asStringValue().orElse(null)))
                .findFirst().orElse(null);
        assertNotNull(resolved, "the probe result event is present: " + events);
        assertEquals(1, provider.protocolCalls.get(), "one probe for the uncached model");

        NaruThinkingSupport.Lookup next = NaruThinkingSupport.lookup(session, task.model(), false);
        assertTrue(next.cached(), "the provider cached the probed capability, so the next lookup uses it");
        assertEquals(resolved.payload("capability").asStringValue().orElse(null),
                next.capability().thinkingKind().name());
        assertEquals(resolved.payload("reasoning").asStringValue().orElse(null),
                next.capability().reasoning().name());
        assertEquals(resolved.payload("thinksByDefault").asBooleanValue().orElse(null),
                next.capability().thinksByDefault());

        NaruThinkingResolution after = NaruThinkingSupport.resolution(task);
        assertEquals(resolved.payload("effective").asStringValue().orElse(null),
                after.request().format(), "the event and the next resolver call agree on the request");
        assertEquals(1, provider.protocolCalls.get(), "the next lookup did not probe again");
        NaruThinkingSupport.lookup(session, task.model(), true);
        assertEquals(1, provider.protocolCalls.get(), "even an allowed probe stops at the cached capability");
        long warningEvents = events.stream()
                .filter(e -> e.payload("warnings") != null
                        && e.payload("warnings").toString().contains("only supports on/off"))
                .count();
        assertEquals(1, warningEvents, "the warning is announced once across the two events");
    }

    private static final class StubCachedProvider implements net.thevpc.naru.api.model.NaruModelProvider {
        final String name;
        final NaruThinkingCapability capability;
        final java.util.Map<String, net.thevpc.naru.api.model.NaruModelCapabilities> cache =
                new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicInteger protocolCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        final net.thevpc.naru.api.model.NaruModelCapabilities capabilities;
        final net.thevpc.naru.api.model.NaruModelProtocol protocol;

        StubCachedProvider(String name, NaruThinkingCapability capability, boolean cached) {
            this.name = name;
            this.capability = capability;
            this.capabilities = new net.thevpc.naru.api.model.NaruModelCapabilities() {
                @Override public long contextLength() { return 8192; }
                @Override public boolean isVision() { return false; }
                @Override public boolean isTools() { return false; }
                @Override public boolean isEmbedding() { return false; }
                @Override public boolean isTextOnly() { return !capability.isThinking(); }
                @Override public java.util.Set<String> keys() { return java.util.Set.of(); }
                @Override public NaruThinkingCapability thinkingCapability() { return capability; }
                @Override public NElement toElement() { return NElement.ofObjectBuilder().build(); }
            };
            this.protocol = new net.thevpc.naru.api.model.NaruModelProtocol() {
                @Override public net.thevpc.naru.api.model.NaruResponse chat(
                        net.thevpc.naru.api.model.NaruModelRequest request,
                        net.thevpc.naru.api.model.NaruModelContext context) {
                    return null;
                }
                @Override public net.thevpc.naru.api.model.NaruModelCapabilities getCapabilities() {
                    return capabilities;
                }
                @Override public String providerName() { return name; }
            };
            if (cached) {
                cache.put("cached-model", capabilities);
            }
        }

        @Override public net.thevpc.nuts.util.NOptional<net.thevpc.naru.api.model.NaruModelProtocol> getProtocol(
                NaruModelConfig model, net.thevpc.naru.api.model.NaruModelContext context) {
            protocolCalls.incrementAndGet();
            cache.putIfAbsent(model.model(), capabilities);
            return net.thevpc.nuts.util.NOptional.of(protocol);
        }

        @Override public net.thevpc.nuts.util.NOptional<net.thevpc.naru.api.model.NaruModelCapabilities> cachedCapabilities(
                String model, net.thevpc.naru.api.model.NaruModelContext context) {
            net.thevpc.naru.api.model.NaruModelCapabilities c = model == null ? null : cache.get(model);
            return c == null ? net.thevpc.nuts.util.NOptional.ofNamedEmpty("not cached")
                    : net.thevpc.nuts.util.NOptional.of(c);
        }

        @Override public String name() { return name; }
        @Override public net.thevpc.nuts.util.NOptional<String> apiKey(
                net.thevpc.naru.api.model.NaruModelContext context) {
            return net.thevpc.nuts.util.NOptional.ofEmpty();
        }
        @Override public List<String> findModelIds(net.thevpc.naru.api.model.NaruModelContext context) {
            return List.of("cached-model", "probed-model");
        }
        @Override public void setParam(String name, String value) { }
        @Override public net.thevpc.nuts.util.NOptional<String> getParam(String name) {
            return net.thevpc.nuts.util.NOptional.ofEmpty();
        }
        @Override public java.util.Set<String> getParamNames() { return java.util.Set.of(); }
        @Override public boolean isEnabled() { return true; }
        @Override public void setEnabled(boolean enabled) { }
    }

    private NaruTask runScriptWithThinkingEvents(List<NaruEvent> events, String... statements) {
        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(NPath.ofTempFolder("naru-thinking-switch"));
        session = workspace.newSession()
                .sessionDir(folder)
                .interaction(new NaruStreamInteraction(o -> {
                }, request -> {
                }))
                .interactive()
                .task(NaruTaskSpec.of().statements("/print 0").name("host"))
                .sessionListener(new net.thevpc.naru.api.agent.NaruSessionListener() {
                    @Override
                    public void onEventAppended(NaruEvent e) {
                        if (NaruEvent.THINKING_CHANGED.equals(e.name())) {
                            events.add(e);
                        }
                    }

                    @Override
                    public void sessionStarted(NaruSession s) {
                    }

                    @Override
                    public void sessionStopped(NaruSession s) {
                    }

                    @Override
                    public void onSessionReloaded(NaruSession s) {
                    }
                })
                .build();
        session.run();
        NaruTask task = session.run(NaruTaskSpec.of().statements(statements).resolveName());
        task.await();
        return task;
    }

    // ── the think tool follows the setting ──────────────────────────────────

    @Test
    public void turningThinkingOffRemovesTheThinkTool() {
        NaruTask task = runScript("/settings model.thinking=false");
        assertFalse(toolNames(task).contains("think"),
                () -> "the think tool is an instruction to narrate reasoning; it must go too: " + toolNames(task));
    }

    /**
     * The other half -- {@code think:false} actually reaching the request body -- is
     * {@code NaruOllamaThinkSettingWireTest}, which lives in the ollama package
     * because {@code preprocessRequest} is protected.
     */
    @Test
    public void theSettingIsRecordedWhereAProtocolCanReadIt() {
        NaruTask task = runScript("/settings model.thinking=false");
        assertFalse(NaruThinkingConfig.find(task).orElse(true),
                "a protocol resolves this on every request, so it has to survive as a setting "
                        + "and not only as a side effect on the tool list");
    }
}
