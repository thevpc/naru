package net.thevpc.naru.examples;

import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionHandle;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.naru.api.store.NaruStoreConfig;
import net.thevpc.naru.examples.support.Examples;
import net.thevpc.naru.impl.store.NaruFileSessionStore;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;

import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Example 5 — an application-owned session store.
 *
 * <p>A host is not tied to the default {@code .naru} folder: it can pass its own
 * {@link NaruSessionStore} through {@code newSession().store(...)}. This example subclasses the
 * file-store adapter under an application-chosen root and counts writes, showing the store
 * boundary an embedding application owns. A JDBC or custom backend implements the same SPI
 * directly.
 *
 * <p>Run: {@code mvn -q exec:java -Dexample=net.thevpc.naru.examples.Ex05ApplicationStore}
 */
public class Ex05ApplicationStore {

    /** The application chooses the storage root and can observe its store's traffic. */
    static final class ApplicationStore extends NaruFileSessionStore {
        final AtomicInteger historyWrites = new AtomicInteger();

        ApplicationStore(NaruStoreConfig config) {
            super(config);
        }

        @Override
        public net.thevpc.naru.api.store.NaruHistorySave saveHistory(String uuid,
                NaruSessionScope scope, long taskId, java.util.List<net.thevpc.naru.api.model.NaruMessage> messages) {
            historyWrites.incrementAndGet();
            return super.saveHistory(uuid, scope, taskId, messages);
        }
    }

    public static void main(String[] args) throws Exception {
        NaruWorkspace ws = Examples.workspace("application-store");
        NExtensions.of().registerInstance(NaruModelProvider.class, new NaruScriptedModelProvider());

        NPath storeRoot = ws.projectDirectory().resolve("app-data/store");
        ApplicationStore store = new ApplicationStore(
                new NaruStoreConfig(ws.projectDirectory(), storeRoot, NaruSessionScope.PRIVATE));

        Capture capture = new Capture();
        NaruSessionHandle handle = ws.newSession()
                .id("app-owned-store-demo")
                .store(store)
                .interactive()
                .task(net.thevpc.naru.api.task.NaruTaskSpec.of().name("chat").model(Examples.modelKey()))
                .interaction(capture)
                .configureDefaults(false)
                .hibernateAfter(Duration.ZERO)
                .buildHandle();

        NaruTurnResult result = handle.submit(NaruInput.of("hello from an application store"))
                .result().get(30, TimeUnit.SECONDS);
        System.out.println("turn status : " + result.status());
        System.out.println("answer      : " + capture.answer());
        System.out.println("history saves: " + store.historyWrites.get());

        NPath expected = storeRoot.resolve("local/sessions/app-owned-store-demo/session.tson");
        System.out.println("store file  : " + expected + " (exists=" + Files.isRegularFile(
                java.nio.file.Path.of(expected.toString())) + ")");
        System.exit(0);
    }

    static final class Capture implements NaruInteraction {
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
