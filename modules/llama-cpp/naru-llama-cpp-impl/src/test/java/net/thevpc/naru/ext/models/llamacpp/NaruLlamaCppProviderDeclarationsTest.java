package net.thevpc.naru.ext.models.llamacpp;

import net.thevpc.naru.api.model.NaruModelParamDeclaration;
import net.thevpc.naru.api.model.NaruModelRegistration;
import net.thevpc.naru.api.model.NaruRegistrationFields;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** llama.cpp declares its own knobs instead of making the core guess from names. */
class NaruLlamaCppProviderDeclarationsTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void theServerKnobsAreDeclaredByTheProviderNotByNameGuessing() {
        List<NaruModelParamDeclaration> declarations = new NaruLlamaCppProvider().paramDeclarations();
        Map<String, NaruModelParamDeclaration> byKey = declarations.stream()
                .collect(Collectors.toMap(NaruModelParamDeclaration::key, d -> d));
        assertTrue(byKey.keySet().containsAll(List.of("bin", "tmp", "chatPath", "probe", "tools")),
                "all llama.cpp knobs must be declared: " + byKey.keySet());
        assertEquals(List.of("bin", "tmp", "chatPath", "probe", "tools"),
                declarations.stream().map(NaruModelParamDeclaration::key).toList(),
                "declaration order is stable");

        NaruModelParamDeclaration bin = byKey.get("bin");
        assertEquals("Server binary", bin.label());
        assertEquals(NaruRegistrationFields.Kind.TEXT, bin.kind());
        assertTrue(bin.matches("binary"), "alias resolves to the canonical knob");
        assertFalse(bin.isSecret());
        assertFalse(bin.description().isBlank());

        NaruModelParamDeclaration tmp = byKey.get("tmp");
        assertEquals(NaruRegistrationFields.Kind.TEXT, tmp.kind());
        assertTrue(tmp.matches("tmpDir"));
        assertEquals(NaruRegistrationFields.Kind.BOOL, byKey.get("probe").kind());
        assertEquals(NaruRegistrationFields.Kind.BOOL, byKey.get("tools").kind());

        // core never declares bin/tmp: only the declaration gives them a key and shape
        assertFalse(NaruRegistrationFields.keys().contains("bin"));
        assertFalse(NaruRegistrationFields.keys().contains("tmp"));
    }

    @Test
    void aRegistrationFoldsTheDeclaredAliasIntoItsCanonicalName() {
        List<NaruModelParamDeclaration> declarations = new NaruLlamaCppProvider().paramDeclarations();
        NaruModelRegistration reg = NaruModelRegistration.builder("local")
                .put("provider", NElement.ofString("llamacpp"))
                .declarations(declarations)
                .put("binary", NElement.ofString("/opt/llama-server"))
                .put("tmpDir", NElement.ofString("/tmp/naru-llama"))
                .build();
        assertTrue(reg.extra("bin").isPresent());
        assertTrue(reg.extra("tmp").isPresent());
        assertEquals(java.util.Set.of("bin", "tmp"), reg.extras().keySet(),
                "no alias key survives the fold");
        assertNotNull(reg.extras().get("bin"));
    }
}
