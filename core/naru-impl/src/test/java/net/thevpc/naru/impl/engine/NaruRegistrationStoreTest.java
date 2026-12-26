package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.model.NaruModelParamDeclaration;
import net.thevpc.naru.api.model.NaruModelRegistration;
import net.thevpc.naru.api.model.NaruRegistrationFields;
import net.thevpc.naru.api.model.NaruRegistrationOrigin;
import net.thevpc.naru.api.model.NaruRegistrationScope;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.core.NWorkspace;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NIllegalArgumentException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The two-file registration store: a literal credential lands in the private file,
 * everything else (including {@code $NAME} references) in the public one, and reads
 * always see the merged registration.
 */
public class NaruRegistrationStoreTest {

    private NPath dir;
    private NPath publicFile;
    private NPath privateFile;
    private NaruRegistrationStore store;

    @BeforeAll
    public static void setUpWorkspace() {
        Nuts.require();    }

    @BeforeEach
    public void setUp() {
        dir = NPath.ofTempFolder("naru-registrations-" + System.nanoTime());
        publicFile = dir.resolve(".naru/config/registrations.tson");
        privateFile = dir.resolve(".naru/local/config/registrations.tson");
        store = new NaruRegistrationStore(publicFile, privateFile);
    }

    private static NaruModelRegistration registration(String id, String apiKey) {
        return NaruModelRegistration.builder(id)
                .put("provider", NElement.ofString("gemini"))
                .put("apiKey", NElement.ofString(apiKey))
                .put("url", NElement.ofString("https://example.test/v1"))
.build();
    }

    @Test
    public void literalSecretIsStoredPrivateReferenceStaysPublic() {
        store.put(registration("personal", "sk-abcdef1234"));

        String pub = publicFile.readString();
        String priv = privateFile.readString();
        Assertions.assertTrue(pub.contains("gemini"));
        Assertions.assertTrue(pub.contains("https://example.test/v1"));
        Assertions.assertFalse(pub.contains("sk-abcdef1234"), "literal secret leaked into the public file");
        Assertions.assertTrue(priv.contains("sk-abcdef1234"));

        // a reference carries no secret: it belongs to the checked-in file
        store.put(registration("work", "$WORK_GEMINI_KEY"));
        pub = publicFile.readString();
        priv = privateFile.readString();
        Assertions.assertTrue(pub.contains("$WORK_GEMINI_KEY"));
        Assertions.assertFalse(priv.contains("WORK_GEMINI_KEY"));
    }

    @Test
    public void readsMergeTheTwoFiles() {
        store.put(registration("personal", "sk-abcdef1234"));
        store.put(registration("alpha", "$ALPHA_GEMINI_KEY"));

        // a fresh store proves the view comes from the files, not from memory
        NaruRegistrationStore fresh = new NaruRegistrationStore(publicFile, privateFile);
        NaruModelRegistration r = fresh.get("personal").get();
        Assertions.assertEquals("gemini", r.provider().get());
        Assertions.assertEquals("https://example.test/v1", r.url().get());
        Assertions.assertEquals("sk-abcdef1234", r.apiKey().get());

        // without the private file only the public half of the registration exists
        NaruRegistrationStore publicOnly = new NaruRegistrationStore(
                publicFile, dir.resolve("absent/registrations.tson"));
        NaruModelRegistration pubR = publicOnly.get("personal").get();
        Assertions.assertEquals("gemini", pubR.provider().get());
        Assertions.assertFalse(pubR.apiKey().isPresent());
        // a reference-based registration survives on its own
        Assertions.assertEquals("$ALPHA_GEMINI_KEY",
                publicOnly.get("alpha").get().apiKey().get());

        Assertions.assertFalse(fresh.get("nope").isPresent());
        Assertions.assertFalse(fresh.get(null).isPresent());
        Assertions.assertEquals(List.of("alpha", "personal"),
                new ArrayList<>(fresh.toMap().keySet()));
    }

    @Test
    public void handEditedFilesMergeFieldByField() {
        publicFile.parent().mkdirs();
        privateFile.parent().mkdirs();
        publicFile.writeString("{ personal : { provider : \"gemini\" , url : \"https://example.test/v1\" } }");
        privateFile.writeString("{ personal : { apiKey : \"sk-abcdef1234\" } }");

        NaruModelRegistration r = store.get("personal").get();
        Assertions.assertEquals("gemini", r.provider().get());
        Assertions.assertEquals("https://example.test/v1", r.url().get());
        Assertions.assertEquals("sk-abcdef1234", r.apiKey().get());
    }

    @Test
    public void brokenEntryFailsLoudly() {
        publicFile.parent().mkdirs();
        publicFile.writeString("{ broken : { url : \"https://example.test/v1\" } }");

        Assertions.assertThrows(NIllegalArgumentException.class, () -> store.get("broken"));
        Assertions.assertThrows(NIllegalArgumentException.class, () -> store.toMap());
    }

    @Test
    public void rePuttingRecomputesTheSplit() {
        store.put(registration("personal", "sk-abcdef1234"));

        // reference replaces literal: the secret must leave the private file
        store.put(store.get("personal").get().with(NaruRegistrationFields.API_KEY, "$GEMINI_KEY_A"));
        Assertions.assertFalse(privateFile.readString().contains("sk-abcdef1234"));
        Assertions.assertTrue(publicFile.readString().contains("$GEMINI_KEY_A"));

        // literal replaces reference: the new secret must leave the public file
        store.put(store.get("personal").get().with(NaruRegistrationFields.API_KEY, "sk-newKey9876"));
        Assertions.assertTrue(privateFile.readString().contains("sk-newKey9876"));
        Assertions.assertFalse(publicFile.readString().contains("sk-newKey9876"));
        Assertions.assertEquals("sk-newKey9876", store.get("personal").get().apiKey().get());
    }

    @Test
    public void removeDeletesFromBothFiles() {
        store.put(registration("personal", "sk-abcdef1234"));
        store.put(registration("work", "$WORK_GEMINI_KEY"));

        Assertions.assertTrue(store.remove("personal"));
        Assertions.assertFalse(store.remove("personal"));
        Assertions.assertFalse(store.get("personal").isPresent());
        Assertions.assertFalse(publicFile.readString().contains("personal"));
        Assertions.assertFalse(privateFile.readString().contains("personal"));

        // untouched registrations survive
        Assertions.assertEquals("$WORK_GEMINI_KEY", store.get("work").get().apiKey().get());
        Assertions.assertFalse(store.remove(null));
        Assertions.assertFalse(store.remove("  "));
    }

    @Test
    public void anAliasSpelledFieldKeepsItsCanonicalNameAndItsScope() {
        publicFile.parent().mkdirs();
        privateFile.parent().mkdirs();
        publicFile.writeString("{ a : { provider : \"gemini\" , host : \"https://example.test/v1\" } , "
                + "b : { provider : \"gemini\" , apiKey : \"$GEMINI_KEY_A\" } }");
        privateFile.writeString("{ a : { api_key : \"sk-abcdef1234\" } , "
                + "b : { api_key : \"sk-abcdef1234\" } }");

        NaruModelRegistration a = store.get("a").get();
        Assertions.assertEquals("https://example.test/v1", a.url().get());
        Assertions.assertEquals("sk-abcdef1234", a.apiKey().get());
        Assertions.assertFalse(a.extra("host").isPresent(), "an alias is never kept as a second name");
        Assertions.assertFalse(a.extra("api_key").isPresent());

        // the origin is keyed by the canonical names storedPairs() reports: an alias kept raw
        // would answer null
        // here, and NaruModelRegistrationRules.ownedParams would drop the field from the file it
        // rewrites — a silent loss of the user's own configuration on the next '/model update'
        NaruRegistrationOrigin oa = store.origin("a").get();
        Assertions.assertEquals(NaruRegistrationScope.PROJECT, oa.scopeOf("url"), "host spelled url");
        Assertions.assertEquals(NaruRegistrationScope.PROJECT, oa.scopeOf("apiKey"), "api_key spelled apiKey");
        NaruRegistrationOrigin ob = store.origin("b").get();
        Assertions.assertEquals(NaruRegistrationScope.PROJECT, ob.scopeOf("apiKey"));
        Assertions.assertNull(ob.scopeOf("url"), "a field no file declares has no scope");
    }

    @Test
    public void declaredSecretExtrasGoPrivateFoldAliasesAndMaskOnRead() {
        List<NaruModelParamDeclaration> declarations = List.of(NaruModelParamDeclaration
                .of("accessToken", "Access token", "Endpoint credential",
                        NaruRegistrationFields.Kind.TEXT)
                .withAliases("apiToken", "api_token")
                .withSecret(true));
        store.setDeclarationLookup(type -> "stub".equalsIgnoreCase(type) ? declarations : List.of());
        NaruModelRegistration reg = NaruModelRegistration.builder("local")
                .put("provider", NElement.ofString("stub"))
                .put("url", NElement.ofString("http://127.0.0.1:8080"))
                .put("apiToken", NElement.ofString("sk-abcdef1234"))
                .build();
        store.put(reg);

        String pub = publicFile.readString();
        String priv = privateFile.readString();
        Assertions.assertFalse(pub.contains("sk-abcdef1234"),
                "a declared secret literal must not enter the public file");
        Assertions.assertTrue(priv.contains("sk-abcdef1234"));
        Assertions.assertTrue(pub.contains("url"));
        Assertions.assertTrue(priv.contains("accessToken"), "the canonical key is written");
        Assertions.assertFalse(priv.contains("apiToken"), "the alias does not survive a write");

        NaruRegistrationStore fresh = new NaruRegistrationStore(publicFile, privateFile);
        fresh.setDeclarationLookup(type -> "stub".equalsIgnoreCase(type) ? declarations : List.of());
        NaruModelRegistration read = fresh.get("local").get();
        Assertions.assertEquals(List.of("accessToken"), List.copyOf(read.extras().keySet()));
        Assertions.assertEquals("sk-abcdef1234", read.extra("accessToken").get().asStringValue().get());
        Assertions.assertEquals("sk-***1234",
                read.masked().extra("accessToken").get().asStringValue().get());
        Assertions.assertFalse(read.toString().contains("sk-abcdef1234"));
        Assertions.assertEquals(NaruRegistrationScope.PROJECT,
                fresh.origin("local").get().scopeOf("accessToken"));

        // a hand-edited alias-spelled file folds to the canonical key and keeps its origin honest
        publicFile.writeString("{ alias : { provider : \"stub\" , api_token : \"$MY_TOKEN\" } }");
        NaruModelRegistration aliased = fresh.get("alias").get();
        Assertions.assertEquals("$MY_TOKEN", aliased.extra("accessToken").get().asStringValue().get());
        Assertions.assertEquals(java.util.Set.of("accessToken"), aliased.extras().keySet(),
                "no raw alias key survives the read");
        Assertions.assertEquals(NaruRegistrationScope.PROJECT,
                fresh.origin("alias").get().scopeOf("accessToken"));
    }

    @Test
    public void aCanonicalSpellingBeatsAnAliasWithinOneScope() {
        publicFile.parent().mkdirs();
        privateFile.parent().mkdirs();
        // one field named twice in one scope, once each way round: the winner is decided by the
        // spelling, never by which of the two files the store happened to read last
        publicFile.writeString("{ ref : { provider : \"gemini\" , apiKey : \"$GEMINI_KEY_A\" } , "
                + "lit : { provider : \"gemini\" , api_key : \"sk-fromPublicAlias\" } }");
        privateFile.writeString("{ ref : { api_key : \"sk-abcdef1234\" } , "
                + "lit : { apiKey : \"sk-abcdef1234\" } }");

        Assertions.assertEquals("$GEMINI_KEY_A", store.get("ref").get().apiKey().get());
        Assertions.assertEquals("sk-abcdef1234", store.get("lit").get().apiKey().get());
    }
}
