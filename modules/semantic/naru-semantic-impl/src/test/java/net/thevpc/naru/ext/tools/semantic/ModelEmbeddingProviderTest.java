package net.thevpc.naru.ext.tools.semantic;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruEmbeddingProtocol;
import net.thevpc.naru.api.model.NaruEmbeddingRequest;
import net.thevpc.naru.api.model.NaruEmbeddingResponse;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.semantic.spi.EmbeddingProvider;
import net.thevpc.naru.ext.tools.semantic.embed.EmbeddingProviders;
import net.thevpc.naru.ext.tools.semantic.memory.MemoryAddTool;
import net.thevpc.naru.ext.tools.semantic.memory.MemorySearchTool;
import net.thevpc.naru.ext.tools.semantic.memory.NaruMemoryStore;
import net.thevpc.naru.ext.tools.semantic.rag.RagIndex;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelEmbeddingProviderTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static float[] vec(String text) {
        String s = text == null ? "" : text.toLowerCase();
        return new float[]{
                s.contains("alpha") ? 1f : 0f,
                s.contains("beta") ? 1f : 0f,
                0.01f
        };
    }

    @Test
    void memoryAndRagUseConfiguredModelEmbeddingProtocol() throws Exception {
        String providerName = "embed-fake-" + System.nanoTime();
        AtomicInteger calls = new AtomicInteger();
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider(providerName) {
            @Override
            public NOptional<NaruEmbeddingProtocol> getEmbeddingProtocol(NaruModelConfig model, NaruModelContext context) {
                return NOptional.of((NaruEmbeddingRequest request, NaruModelContext ctx) -> {
                    calls.incrementAndGet();
                    double[][] out = new double[request.inputs().size()][];
                    for (int i = 0; i < out.length; i++) {
                        float[] v = vec(request.inputs().get(i));
                        out[i] = new double[]{v[0], v[1], v[2]};
                    }
                    return new NaruEmbeddingResponse(out, 3, model.model(), 0, 0);
                });
            }
        };
        NExtensions.of().registerInstance(NaruModelProvider.class, provider);

        Path dir = Files.createTempDirectory("naru-model-embed-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        NaruSession session = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        session.registry().registerModelProvider(provider);
        NaruTask task = session.newTask(NaruTaskSpec.of());
        task.setWorkingDir(NPath.of(dir));
        task.setTaskEnv(NaruMemoryStore.EMBEDDING_ENV, NElement.of(providerName + "/embed-1"));

        EmbeddingProvider ep = EmbeddingProviders.forTask(task);
        assertEquals("model:" + providerName + "/embed-1", ep.name());
        assertArrayEquals(new float[]{1f, 0f, 0.01f}, ep.embed("alpha"));
        assertEquals("model:" + providerName + "/embed-1", RagIndex.inMemoryForTask(task).embedder().name());

        Map<String, NElement> addArgs = new LinkedHashMap<>();
        addArgs.put("text", NElement.of("alpha release notes"));
        addArgs.put("source", NElement.of("docs/alpha.md"));
        String added = new MemoryAddTool().execute(new NaruToolCallContextImpl(addArgs, task));
        assertTrue(added.startsWith("STORED "), added);

        Map<String, NElement> betaArgs = new LinkedHashMap<>();
        betaArgs.put("text", NElement.of("beta unrelated note"));
        betaArgs.put("source", NElement.of("docs/beta.md"));
        assertTrue(new MemoryAddTool().execute(new NaruToolCallContextImpl(betaArgs, task)).startsWith("STORED "));

        Map<String, NElement> searchArgs = new LinkedHashMap<>();
        searchArgs.put("query", NElement.of("alpha"));
        searchArgs.put("top_k", NElement.of(1));
        String found = new MemorySearchTool().execute(new NaruToolCallContextImpl(searchArgs, task));
        assertTrue(found.contains("alpha release notes"), found);
        assertFalse(found.contains("beta unrelated note"), found);
        assertTrue(calls.get() >= 4, "model embedding protocol was called: " + calls.get());
    }

    @Test
    void unknownOrNonEmbeddingModelFailsLoudly() throws Exception {
        Path dir = Files.createTempDirectory("naru-model-embed-bad-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        NaruSession session = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask task = session.newTask(NaruTaskSpec.of());
        task.setTaskEnv(NaruMemoryStore.EMBEDDING_ENV, NElement.of("missing-provider/model"));
        IllegalStateException ex = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class, () -> EmbeddingProviders.forTask(task));
        assertTrue(ex.getMessage().contains("provider not found"), ex.getMessage());

        task.setTaskEnv(NaruMemoryStore.EMBEDDING_ENV, NElement.of("none"));
        assertEquals(null, EmbeddingProviders.forTask(task));
    }
}
