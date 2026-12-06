package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.agent.NaruVisibility;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRegistration;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.naru.api.model.NaruThinkingConfig;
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
        if (session != null) {
            // each call opens a new session; a test that calls this twice must not
            // leave the first one's resident task running
            try {
                session.stop();
            } catch (Exception ignored) {
            }
        }
        session = agent.newSession()
                .sessionDir(folder)
                .interaction(new NaruStreamInteraction(o -> {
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
