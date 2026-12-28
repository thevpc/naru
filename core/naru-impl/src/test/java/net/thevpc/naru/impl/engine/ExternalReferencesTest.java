package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSource;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class ExternalReferencesTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void localReferenceIsResolvedDescribedAndInjectedAsSystemContext() throws Exception {
        Path temp = Files.createTempDirectory("naru-refs-");
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Path docs = Files.createDirectories(temp.resolve("docs"));
        Files.writeString(docs.resolve("auth.md"), "auth");
        NPath root = NPath.of(repo);
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(root);
        NaruSession session = ws.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        session.setSessionEnv("references", NElementReader.ofJson().read(
                "{\"docs\":{\"path\":\"../docs\",\"description\":\"Product docs\"}}"));
        NaruTask task = session.newTask(NaruTaskSpec.of());
        NaruModelRequest request = task.context(NaruSource.PROJECT);
        String all = String.join("\n", request.messages().stream()
                .map(NaruMessage::getFilteredContent).filter(x -> x != null).toList());
        Assertions.assertTrue(all.contains("### EXTERNAL REFERENCES:"), all);
        Assertions.assertTrue(all.contains("docs: " + docs.toAbsolutePath().normalize()), all);
        Assertions.assertTrue(all.contains("Product docs"), all);
    }

    @Test
    void referenceDeniedByAccessPolicyIsNotAdvertised() throws Exception {
        Path temp = Files.createTempDirectory("naru-refs-deny-");
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Path secret = Files.createDirectories(temp.resolve("secret"));
        Files.writeString(secret.resolve("x.txt"), "secret");
        NPath root = NPath.of(repo);
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(root);
        NaruSession session = ws.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        session.setSessionEnv("references", NElementReader.ofJson().read(
                "{\"secret\":{\"path\":\"../secret\"}}"));
        session.accessPolicy().putRule(new NaruPermissionRule()
                .id("deny-secret")
                .resourceType(NaruResourceType.DIR)
                .patterns("**secret**")
                .actions(NaruAction.READ)
                .effect(NaruAccessEffect.DENY));
        NaruTask task = session.newTask(NaruTaskSpec.of());
        NaruModelRequest request = task.context(NaruSource.PROJECT);
        String all = String.join("\n", request.messages().stream()
                .map(NaruMessage::getFilteredContent).filter(x -> x != null).toList());
        Assertions.assertFalse(all.contains("secret:"), all);
    }
}
