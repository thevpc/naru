package net.thevpc.naru.api.model;

import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

/**
 * Provider-owned registration parameter declarations: the default is empty, aliases fold onto
 * canonical keys, declared kinds normalize, and declared secrets mask without any name guessing.
 */
public class NaruModelParamDeclarationTest {

    private static final NaruModelParamDeclaration TOKEN = NaruModelParamDeclaration
            .of("apiToken", "Access token", "Token sent as a bearer credential",
                    NaruRegistrationFields.Kind.TEXT)
            .withAliases("token", "api_token")
            .withSecret(true)
            .withSuggestedValues("$API_TOKEN");

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    public void existingProvidersDeclareNothingByDefault() {
        Assertions.assertTrue(new NaruScriptedModelProvider().paramDeclarations().isEmpty());
        Assertions.assertFalse(NaruModelRegistration.isSecretParam("token"),
                "core never guesses a provider-owned name from the string alone");
    }

    @Test
    public void aDeclarationCarriesItsCanonicalKeyLabelKindAliasesAndSuggestions() {
        Assertions.assertEquals("apiToken", TOKEN.key());
        Assertions.assertEquals("Access token", TOKEN.label());
        Assertions.assertEquals("Token sent as a bearer credential", TOKEN.description());
        Assertions.assertEquals(NaruRegistrationFields.Kind.TEXT, TOKEN.kind());
        Assertions.assertTrue(TOKEN.isSecret());
        Assertions.assertEquals(List.of("token", "api_token"), TOKEN.aliases());
        Assertions.assertEquals(List.of("$API_TOKEN"), TOKEN.suggestedValues());
        Assertions.assertEquals("apiToken", TOKEN.canonicalize("API_TOKEN"));
        Assertions.assertNull(TOKEN.canonicalize("other"));
        Assertions.assertThrows(RuntimeException.class,
                () -> NaruModelParamDeclaration.of("  ", "missing key", NaruRegistrationFields.Kind.TEXT));
    }

    @Test
    public void aliasesFoldToTheirCanonicalKeyAndCanonicalSpellingWins() {
        NaruModelRegistration viaAlias = NaruModelRegistration.builder("p")
                .put("provider", NElement.ofString("stub"))
                .declarations(List.of(TOKEN))
                .put("api_token", NElement.ofString("sk-abcdef1234"))
                .build();
        Assertions.assertEquals(Set.of("apiToken"), viaAlias.extras().keySet());
        Assertions.assertEquals("sk-abcdef1234",
                viaAlias.extra("token").get().asStringValue().get(),
                "the alias reads the canonical value");
        Assertions.assertTrue(viaAlias.extra("api_token").isPresent());

        NaruModelRegistration canonicalFirst = NaruModelRegistration.builder("q")
                .put("provider", NElement.ofString("stub"))
                .declarations(List.of(TOKEN))
                .put("apiToken", NElement.ofString("canonical"))
                .put("token", NElement.ofString("alias"))
                .build();
        NaruModelRegistration aliasFirst = NaruModelRegistration.builder("r")
                .put("provider", NElement.ofString("stub"))
                .declarations(List.of(TOKEN))
                .put("token", NElement.ofString("alias"))
                .put("apiToken", NElement.ofString("canonical"))
                .build();
        Assertions.assertEquals("canonical", canonicalFirst.extra("apiToken").get().asStringValue().get());
        Assertions.assertEquals("canonical", aliasFirst.extra("apiToken").get().asStringValue().get(),
                "the canonical spelling wins whichever order the file spells them in");
    }

    @Test
    public void aDeclaredKindNormalizesTheStoredValue() {
        NaruModelParamDeclaration threads = NaruModelParamDeclaration.of("threads", "Threads",
                "Worker threads", NaruRegistrationFields.Kind.INT);
        NaruModelParamDeclaration enabled = NaruModelParamDeclaration.of("enabledFlag",
                "Switch", "A provider flag", NaruRegistrationFields.Kind.BOOL);
        NaruModelRegistration r = NaruModelRegistration.builder("p")
                .put("provider", NElement.ofString("stub"))
                .declarations(List.of(threads, enabled))
                .put("threads", NElement.ofString("8"))
                .put("enabledFlag", NElement.ofString("true"))
                .build();
        Assertions.assertEquals(8L, r.extra("threads").get().asLongValue().orElse(-1L));
        Assertions.assertEquals(Boolean.TRUE, r.extra("enabledFlag").get().asBooleanValue().orElse(null));
        Assertions.assertTrue(threads.accepts(NElement.ofString("8")));
        Assertions.assertFalse(threads.accepts(NElement.ofString("many")));
    }

    @Test
    public void declaredSecretLiteralsMaskEverywhereWhileReferencesStayVisible() {
        NaruModelRegistration literal = NaruModelRegistration.builder("work")
                .put("provider", NElement.ofString("stub"))
                .declarations(List.of(TOKEN))
                .put("token", NElement.ofString("sk-abcdef1234"))
                .build();
        Assertions.assertEquals("sk-***1234",
                literal.masked().extra("apiToken").get().asStringValue().get());
        Assertions.assertFalse(literal.toString().contains("sk-abcdef1234"),
                "toString must not leak a declared secret");
        Assertions.assertTrue(NaruModelRegistration.isSecretParam("token", List.of(TOKEN)));
        Assertions.assertTrue(NaruModelRegistration.isSecretLiteral("api_token",
                NElement.ofString("sk-abcdef1234"), List.of(TOKEN)));

        NaruModelRegistration reference = NaruModelRegistration.builder("work")
                .put("provider", NElement.ofString("stub"))
                .declarations(List.of(TOKEN))
                .put("token", NElement.ofString("$API_TOKEN"))
                .build();
        Assertions.assertEquals("$API_TOKEN",
                reference.masked().extra("apiToken").get().asStringValue().get());
        Assertions.assertFalse(NaruModelRegistration.isSecretLiteral("token",
                NElement.ofString("$API_TOKEN"), List.of(TOKEN)));
    }

    @Test
    public void attachingDeclarationsLaterCanonicalizesExistingExtras() {
        NaruModelRegistration raw = NaruModelRegistration.of("p", NElement.ofObjectBuilder()
                .set("provider", NElement.ofString("stub"))
                .set("token", NElement.ofString("sk-abcdef1234"))
                .build());
        NaruModelRegistration withDeclarations = raw.withDeclarations(List.of(TOKEN));
        Assertions.assertEquals(Set.of("apiToken"), withDeclarations.extras().keySet());
        Assertions.assertEquals("sk-***1234",
                withDeclarations.masked().extra("apiToken").get().asStringValue().get());
    }
}
