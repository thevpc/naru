package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.agent.NaruSessionUsageListener;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruProviderRateLimitInfo;
import net.thevpc.naru.api.model.NaruRateLimitWindow;
import net.thevpc.naru.api.model.DefaultNaruProviderRateLimitInfo;
import net.thevpc.naru.api.model.DefaultNaruRateLimitBucket;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.time.NDuration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Covers the usage seam the metering extension hangs off. The core's whole obligation here
 * is to announce provider-reported numbers faithfully, to every listener, without letting an
 * observer's failure reach the call it is watching.
 */
public class NaruSessionUsageReportingTest {

    private static final NaruModelKey MODEL = new NaruModelKey("test", "m1");

    @BeforeAll
    public static void setUpWorkspace() {
        // NPath.ofTempFolder resolves through the shared workspace
        Nuts.require();    }

    private static NaruSessionImpl newSession() {
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(NPath.ofTempFolder("naru-usage-reporting"));
        // configureDefaults=false keeps SPI discovery and the network out of it
        return (NaruSessionImpl) agent.newSession()
                .sessionDir(agent.projectDirectory())
                .interaction(null)
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
    }

    /** Records every callback so a test can assert on the values, not just the count. */
    private static class Recorder implements NaruSessionUsageListener {
        final List<long[]> calls = new ArrayList<>();
        final List<NaruTask> tasks = new ArrayList<>();
        final List<NaruProviderRateLimitInfo> limits = new ArrayList<>();
        final List<Map<String, String>> labels = new ArrayList<>();

        @Override
        public void onModelCall(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                long cacheWriteTokens, long cacheReadTokens, Map<String, String> callLabels,
                                NDuration duration) {
            tasks.add(task);
            labels.add(callLabels);
            calls.add(new long[]{promptTokens, completionTokens, cacheWriteTokens, cacheReadTokens,
                    duration.toMillis()});
        }

        @Override
        public void onProviderRateLimits(NaruProviderRateLimitInfo info) {
            limits.add(info);
        }
    }

    @Test
    public void reportsAllTokenCountsIncludingCache() {
        NaruSessionImpl session = newSession();
        Recorder r = new Recorder();
        session.addUsageListener(r);

        session.reportModelCallUsage(null, MODEL, 1200, 80, 300, 900, Map.of(), NDuration.ofMillis(1500));

        Assertions.assertEquals(1, r.calls.size());
        long[] got = r.calls.get(0);
        Assertions.assertArrayEquals(new long[]{1200, 80, 300, 900, 1500}, got,
                "cache-write and cache-read counts must survive the trip, since a provider "
                        + "that reports them is the only way they are ever known");
    }

    /**
     * A provider with no cache accounting sends -1. That is information, not a number to
     * add, so it must arrive unchanged and let the consumer decide.
     */
    @Test
    public void passesUnreportedCacheCountsThroughAsMinusOne() {
        NaruSessionImpl session = newSession();
        Recorder r = new Recorder();
        session.addUsageListener(r);

        session.reportModelCallUsage(null, MODEL, 50, 5, -1, -1, Map.of(), NDuration.ofMillis(10));

        Assertions.assertArrayEquals(new long[]{50, 5, -1, -1, 10}, r.calls.get(0));
    }

    /**
     * The seam carries the task, not only the session: a metering observer needs to know
     * which task made the call to stamp task identity and user labels.
     */
    @Test
    public void deliversTheTaskThatMadeTheCall() {
        NaruSessionImpl session = newSession();
        Recorder r = new Recorder();
        session.addUsageListener(r);

        NaruTask task = (NaruTask) java.lang.reflect.Proxy.newProxyInstance(
                NaruTask.class.getClassLoader(),
                new Class<?>[]{NaruTask.class},
                (proxy, method, args) -> null);

        session.reportModelCallUsage(task, MODEL, 10, 1, 0, 0, Map.of(), NDuration.ofMillis(5));

        Assertions.assertSame(task, r.tasks.get(0),
                "the task that made the call must reach the listener unchanged");
    }

    /**
     * The reasoning breakdown travels beside the completion total through the new overload;
     * completion still includes it, and an unreported value arrives as -1. Existing listeners
     * that only implement the old signature are forwarded the old arguments unchanged.
     */
    @Test
    public void thinkingTokensReachTheNewCallbackAndOldListenersKeepWorking() {
        NaruSessionImpl session = newSession();
        Recorder old = new Recorder();
        List<Long> seenThinking = new ArrayList<>();
        NaruSessionUsageListener aware = new NaruSessionUsageListener() {
            @Override
            public void onModelCall(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                    long cacheWriteTokens, long cacheReadTokens, Map<String, String> labels,
                                    NDuration duration) {
                seenThinking.add(-2L);
            }

            @Override
            public void onModelCall(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                    long cacheWriteTokens, long cacheReadTokens, long thinkingTokens,
                                    Map<String, String> labels, NDuration duration) {
                seenThinking.add(thinkingTokens);
            }

            @Override
            public void onProviderRateLimits(NaruProviderRateLimitInfo info) {
            }
        };
        session.addUsageListener(old);
        session.addUsageListener(aware);

        session.reportModelCallUsage(null, MODEL, 50, 40, 0, 0, 30, Map.of(), NDuration.ofMillis(5));
        session.reportModelCallUsage(null, MODEL, 10, 5, -1, -1, Map.of(), NDuration.ofMillis(5));

        Assertions.assertArrayEquals(List.of(30L, -1L).toArray(), seenThinking.toArray(),
                "reported thinking arrives as-is and the old form passes the unreported sentinel");
        Assertions.assertEquals(2, old.calls.size(), "an old listener is still called for both");
        Assertions.assertArrayEquals(new long[]{50, 40, 0, 0, 5}, old.calls.get(0),
                "the old listener receives the same counts and no extra parameter");
    }

    /**
     * End to end through a task: a scripted response with thinking=30 reaches the listener as
     * 30, and a response that reports no thinking arrives as -1.
     */
    @Test
    public void aScriptedResponseForwardsItsThinkingTokensThroughTheTask() {
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(NPath.ofTempFolder("naru-usage-thinking-" + System.nanoTime()));
        NaruSessionImpl session = (NaruSessionImpl) agent.newSession()
                .sessionDir(agent.projectDirectory())
                .interaction(null)
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        session.registry().registerModelProvider(
                new net.thevpc.naru.api.model.NaruScriptedModelProvider("usage-scripted")
                        .whenResponse("with-thinking", req -> new net.thevpc.naru.api.model.NaruResponse(
                                net.thevpc.naru.api.model.NaruMessage.assistant("ok"), true)
                                .setPromptTokens(12).setEvalTokens(40)
                                .setCacheWriteTokens(-1).setCacheReadTokens(-1).setThinkingTokens(30))
                        .whenResponse("plain", req -> new net.thevpc.naru.api.model.NaruResponse(
                                net.thevpc.naru.api.model.NaruMessage.assistant("ok"), true)
                                .setPromptTokens(8).setEvalTokens(4)
                                .setCacheWriteTokens(-1).setCacheReadTokens(-1)));
        List<Long> thinking = new ArrayList<>();
        session.addUsageListener(new NaruSessionUsageListener() {
            @Override
            public void onModelCall(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                    long cacheWriteTokens, long cacheReadTokens, Map<String, String> labels,
                                    NDuration duration) {
                thinking.add(-2L);
            }

            @Override
            public void onModelCall(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                    long cacheWriteTokens, long cacheReadTokens, long thinkingTokens,
                                    Map<String, String> labels, NDuration duration) {
                thinking.add(thinkingTokens);
            }

            @Override
            public void onProviderRateLimits(NaruProviderRateLimitInfo info) {
            }
        });
        NaruTask task = session.newTask(net.thevpc.naru.api.task.NaruTaskSpec.of().statements("noop"));
        task.model(new net.thevpc.naru.api.model.NaruModelConfig(
                "usage-scripted", net.thevpc.naru.api.model.NaruScriptedModelProvider.DEFAULT_MODEL));

        task.chat(task.model(), new net.thevpc.naru.api.model.NaruModelRequest(
                List.of(net.thevpc.naru.api.model.NaruMessage.user("with-thinking")), new java.util.HashMap<>()));
        task.chat(task.model(), new net.thevpc.naru.api.model.NaruModelRequest(
                List.of(net.thevpc.naru.api.model.NaruMessage.user("plain")), new java.util.HashMap<>()));

        Assertions.assertEquals(List.of(30L, -1L), thinking,
                "NaruTaskImpl passes r.getThinkingTokens() through the session seam");
    }

    @Test
    public void everyRegisteredListenerIsNotified() {
        NaruSessionImpl session = newSession();
        Recorder a = new Recorder();
        Recorder b = new Recorder();
        session.addUsageListener(a);
        session.addUsageListener(b);

        session.reportModelCallUsage(null, MODEL, 10, 1, 0, 0, Map.of(), NDuration.ofMillis(5));

        Assertions.assertEquals(1, a.calls.size());
        Assertions.assertEquals(1, b.calls.size());
    }

    /**
     * Metering is a side channel. A listener that throws must not cost the user their
     * answer, and must not starve the listeners registered after it.
     */
    @Test
    public void aThrowingListenerDoesNotBreakTheCallOrTheOtherListeners() {
        NaruSessionImpl session = newSession();
        Recorder after = new Recorder();
        session.addUsageListener(new NaruSessionUsageListener() {
            @Override
            public void onModelCall(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                    long cacheWriteTokens, long cacheReadTokens, Map<String, String> callLabels,
                                    NDuration duration) {
                throw new IllegalStateException("listener is broken");
            }

            @Override
            public void onProviderRateLimits(NaruProviderRateLimitInfo info) {
                throw new IllegalStateException("listener is broken");
            }
        });
        session.addUsageListener(after);

        Assertions.assertDoesNotThrow(() ->
                        session.reportModelCallUsage(null, MODEL, 10, 1, 0, 0, Map.of(), NDuration.ofMillis(5)),
                "a broken observer must not propagate out of a model call");
        Assertions.assertEquals(1, after.calls.size(),
                "a broken listener must not swallow the notification for later ones");
    }

    @Test
    public void removedListenerStopsReceiving() {
        NaruSessionImpl session = newSession();
        Recorder r = new Recorder();
        session.addUsageListener(r);

        session.reportModelCallUsage(null, MODEL, 10, 1, 0, 0, Map.of(), NDuration.ofMillis(5));
        session.removeUsageListener(r);
        session.reportModelCallUsage(null, MODEL, 10, 1, 0, 0, Map.of(), NDuration.ofMillis(5));

        Assertions.assertEquals(1, r.calls.size());
    }

    @Test
    public void rateLimitsReachListenersAndNullIsIgnored() {
        NaruSessionImpl session = newSession();
        Recorder r = new Recorder();
        session.addUsageListener(r);

        session.reportProviderRateLimits(new DefaultNaruProviderRateLimitInfo(
                session.uuid(), null, "test", Instant.now(),
                List.of(new DefaultNaruRateLimitBucket(NaruRateLimitWindow.MINUTE, 100, 90, null)),
                List.of(), "corr-1", null, NElement.ofObjectBuilder().build()));
        session.reportProviderRateLimits(null);

        Assertions.assertEquals(1, r.limits.size());
        Assertions.assertEquals("corr-1", r.limits.get(0).correlationId().orElse(null));
    }

    /** A null listener is a no-op rather than a delayed NPE on the first model call. */
    @Test
    public void nullListenerIsIgnored() {
        NaruSessionImpl session = newSession();
        session.addUsageListener(null);
        Assertions.assertDoesNotThrow(() ->
                session.reportModelCallUsage(null, MODEL, 1, 1, 0, 0, Map.of(), NDuration.ofMillis(1)));
    }
}
