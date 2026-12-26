package net.thevpc.naru.examples;

import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnEvent;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.examples.support.Examples;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;

import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Example 6 — backend turn handling with the durable {@code NaruSessionHandle}.
 *
 * <p>Shows ordered turn events, the original outcome returned for an idempotent retry, and a
 * normal next turn after the session has hibernated between requests.
 *
 * <p>Run: {@code mvn -q exec:java -Dexample=net.thevpc.naru.examples.Ex06BackendTurns}
 */
public class Ex06BackendTurns {

    private record DemoResult(NaruTurnResult result, String answer, int events, String eventTrace) {
    }

    public static void main(String[] args) throws Exception {
        NaruWorkspace ws = Examples.workspace("backend-turns");
        NaruScriptedModelProvider model = new NaruScriptedModelProvider()
                .when("2+2", "4")
                .otherwise(r -> NaruMessage.assistant("scripted answer"));
        NExtensions.of().registerInstance(NaruModelProvider.class, model);

        NaruInput keyed = NaruInput.of("what is 2+2?").idempotencyKey("request-42");
        DemoResult first = submit(ws, keyed);
        System.out.println("first turn  : status=" + first.result().status()
                + " answer=" + first.answer() + " events=" + first.events());

        // Same request lost in transit: same key returns the original outcome and appends nothing.
        DemoResult retry = submit(ws, keyed);
        System.out.println("retry       : status=" + retry.result().status()
                + " answer='" + retry.answer() + "' events=" + retry.events()
                + " (no model call, no duplicate history)");

        DemoResult next = submit(ws, NaruInput.of("another turn"));
        System.out.println("next turn   : status=" + next.result().status()
                + " answer=" + next.answer() + " events=" + next.events());
        System.out.println("event order : " + first.eventTrace());
        System.exit(0);
    }

    private static DemoResult submit(NaruWorkspace ws, NaruInput input) throws Exception {
        Capture capture = new Capture();
        CopyOnWriteArrayList<NaruTurnEvent> events = new CopyOnWriteArrayList<>();
        NaruTurn turn = ws.newSession()
                .id("backend-turns-demo")
                .interactive()
                .task(NaruTaskSpec.of().name("chat").model(Examples.modelKey()))
                .interaction(capture)
                .configureDefaults(false)
                .hibernateAfter(Duration.ZERO)
                .listener(events::add)
                .buildHandle()
                .submit(input);
        NaruTurnResult result = turn.result().get(30, TimeUnit.SECONDS);
        // Events are delivered on a virtual consumer thread; give the final batch a moment.
        Thread.sleep(100);
        StringBuilder trace = new StringBuilder();
        for (NaruTurnEvent e : events) {
            if (trace.length() > 0) trace.append(", ");
            trace.append(e.seq()).append('=').append(e.kind());
        }
        return new DemoResult(result, capture.answer(), events.size(), trace.toString());
    }

    private static final class Capture implements NaruInteraction {
        private final StringBuilder text = new StringBuilder();

        @Override
        public synchronized void write(NaruLogMode mode, NMsg message) {
            if (mode == NaruLogMode.MODEL_RESPONSE) text.append(NText.of(message).filteredText());
        }

        @Override
        public synchronized void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            if (mode == NaruLogMode.MODEL_RESPONSE) text.append(NText.of(fragment).filteredText());
        }

        synchronized String answer() {
            return text.toString().trim();
        }
    }
}
