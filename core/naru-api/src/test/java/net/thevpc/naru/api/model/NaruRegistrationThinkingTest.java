package net.thevpc.naru.api.model;

import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NaruRegistrationThinkingTest {

    @Test
    void capabilityAndDefaultAreFirstClassRegistrationFields() {
        NaruModelRegistration reg = NaruModelRegistration.builder("local")
                .provider("ollama")
                .model("gpt-oss:20b")
                .thinkingCapability("toggle;depth=ladder:low,medium,high:medium")
                .thinkingDefault("medium")
                .build();

        assertEquals("toggle;depth=ladder:low,medium,high:medium",
                reg.thinkingCapability().orElse(null));
        assertEquals("medium", reg.thinkingDefault().orElse(null));
        NElement stored = reg.toElement();
        NaruModelRegistration back = NaruModelRegistration.of("local", stored);
        assertEquals(reg, back);
        assertEquals(reg.thinkingCapability().orElse(null),
                back.thinkingCapability().orElse(null));
        assertEquals(reg.thinkingDefault().orElse(null), back.thinkingDefault().orElse(null));
    }

    @Test
    void aTypedDeclarationRejectsAnUnknownShape() {
        assertThrows(RuntimeException.class, () -> NaruThinkingCapability.parse("sometimes"));
        assertThrows(RuntimeException.class,
                () -> NaruThinkingCapability.builder().ladder("high", "12", "high").build());
    }
}
