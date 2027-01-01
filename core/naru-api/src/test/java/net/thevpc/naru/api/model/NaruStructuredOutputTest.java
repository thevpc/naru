package net.thevpc.naru.api.model;

import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruStructuredOutputTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    public record Step(String title, boolean done, List<String> tags) {
    }

    public record Plan(String name, Step first, Map<String, Integer> counts) {
    }

    public static class Pojo {
        private String label;
        private int value;
    }

    @Test
    void parsesFencedNestedRecordsListsAndMaps() {
        String text = """
                Here is the result:
                ```json
                {"name":"roadmap","first":{"title":"\\"quoted\\" step","done":true,"tags":["a","b"]},
                 "counts":{"x":2,"y":3}}
                ```
                """;
        Plan p = NaruStructuredOutput.parse(text, Plan.class);
        assertEquals("roadmap", p.name());
        assertNotNull(p.first());
        assertEquals("\"quoted\" step", p.first().title());
        assertTrue(p.first().done());
        assertEquals(List.of("a", "b"), p.first().tags());
        assertEquals(Map.of("x", 2, "y", 3), p.counts());
    }

    @Test
    void parsesPojoWithSnakeCaseAliasesAndSchema() {
        Pojo p = NaruStructuredOutput.parse("{\"label\":\"ok\",\"value\":7}", Pojo.class);
        assertEquals("ok", p.label);
        assertEquals(7, p.value);
        NElement schema = NaruStructuredOutput.schema(Plan.class);
        String txt = NaruStructuredOutput.schemaText(Plan.class);
        assertTrue(txt.contains("\"properties\""), txt);
        assertTrue(txt.contains("\"first\""), txt);
        assertTrue(schema.asObject().isPresent());
    }

    @Test
    void asksProviderWithSchemaAndParsesReply() {
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider()
                .when("make a plan", "{\"name\":\"demo\",\"first\":{\"title\":\"one\",\"done\":false,\"tags\":[]},\"counts\":{}}");
        Plan p = NaruStructuredOutput.ask(provider,
                new NaruModelConfig(provider.name(), NaruScriptedModelProvider.DEFAULT_MODEL),
                NaruModelContext.standalone(),
                "make a plan", Plan.class);
        assertEquals("demo", p.name());
        assertEquals("one", p.first().title());
        assertTrue(NaruStructuredOutput.instructions(Plan.class).contains("JSON"));
    }
}
