package net.thevpc.naru.ext.tools.web;

import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class WebSearchResponseTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @Test
    public void parsesEscapedStringsAndNestedTopics() {
        String json = """
                {
                  "Heading": "NARU",
                  "AbstractText": "A \\"durable\\" agent\\nunit.",
                  "RelatedTopics": [
                    {"Text": "first", "FirstURL": "https://example.test/1"},
                    {"Name": "group", "Topics": [
                      {"Text": "nested topic", "FirstURL": "https://example.test/2"}
                    ]}
                  ]
                }
                """;

        String text = WebToolHelper.extractTextFromDDGResponse(json);

        assertTrue(text.startsWith("NARU\n"), text);
        assertTrue(text.contains("A \"durable\" agent\nunit."), text);
        assertTrue(text.contains("- first\n  https://example.test/1"), text);
        assertTrue(text.contains("- nested topic\n  https://example.test/2"), text);
    }

    @Test
    public void malformedJsonDegradesToAnEmptyAnswer() {
        assertEquals("", WebToolHelper.extractTextFromDDGResponse("{not json"));
        assertEquals("", WebToolHelper.extractTextFromDDGResponse(null));
        assertEquals("", WebToolHelper.extractTextFromDDGResponse("[]"));
    }
}
