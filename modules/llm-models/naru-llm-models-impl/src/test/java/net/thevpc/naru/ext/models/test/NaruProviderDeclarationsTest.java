package net.thevpc.naru.ext.models.test;

import net.thevpc.naru.api.model.NaruModelParamDeclaration;
import net.thevpc.naru.api.model.NaruRegistrationFields;
import net.thevpc.naru.ext.models.custom.NaruCustomProvider;
import net.thevpc.naru.ext.models.gemini.NaruGeminiProvider;
import net.thevpc.naru.ext.models.openrouter.NaruOpenRouterProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Extension providers declare their own knobs so hosts do not infer them by name. */
class NaruProviderDeclarationsTest {

    @Test
    void customEndpointDeclaresCachingAndEmbeddingKnobs() {
        List<NaruModelParamDeclaration> declarations = new NaruCustomProvider().paramDeclarations();
        var byKey = declarations.stream().collect(Collectors.toMap(NaruModelParamDeclaration::key, d -> d));
        assertEquals(List.of("embedding", "cachingMode"), declarations.stream().map(NaruModelParamDeclaration::key).toList());
        assertEquals(NaruRegistrationFields.Kind.BOOL, byKey.get("embedding").kind());
        assertTrue(byKey.get("embedding").suggestedValues().containsAll(List.of("true", "false")));
        NaruModelParamDeclaration caching = byKey.get("cachingMode");
        assertEquals(NaruRegistrationFields.Kind.TEXT, caching.kind());
        assertTrue(caching.matches("cacheMode"));
        assertTrue(caching.suggestedValues().contains("AUTOMATIC_PREFIX"));
        assertTrue(caching.suggestedValues().contains("EXPLICIT_INLINE"));
    }

    @Test
    void openRouterDeclaresItsAttributionHeaders() {
        List<NaruModelParamDeclaration> declarations = new NaruOpenRouterProvider().paramDeclarations();
        var byKey = declarations.stream().collect(Collectors.toMap(NaruModelParamDeclaration::key, d -> d));
        assertEquals(List.of("httpReferer", "xTitle"), declarations.stream().map(NaruModelParamDeclaration::key).toList());
        assertTrue(byKey.get("httpReferer").matches("referer"));
        assertTrue(byKey.get("xTitle").matches("title"));
        assertEquals(NaruRegistrationFields.Kind.TEXT, byKey.get("xTitle").kind());
    }

    @Test
    void geminiDeclaresTheNativeCacheTtlKnob() {
        List<NaruModelParamDeclaration> declarations = new NaruGeminiProvider().paramDeclarations();
        assertEquals(1, declarations.size());
        assertEquals("cacheTtl", declarations.get(0).key());
        assertEquals(NaruRegistrationFields.Kind.TEXT, declarations.get(0).kind());
        assertTrue(!declarations.get(0).description().isBlank());
    }
}
