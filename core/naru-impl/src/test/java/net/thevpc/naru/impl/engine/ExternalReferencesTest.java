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
import java.util.Map;
import java.util.concurrent.TimeUnit;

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

    @Test
    void remoteGitReferenceIsCheckedOutAtRequestedRefAndInjected() throws Exception {
        Path temp = Files.createTempDirectory("naru-ref-git-");
        Path source = Files.createDirectories(temp.resolve("source"));
        git(source, "init", "-q");
        git(source, "config", "user.email", "test@example.invalid");
        git(source, "config", "user.name", "Test");
        Files.writeString(source.resolve("guide.md"), "version one\n");
        git(source, "add", "guide.md");
        git(source, "commit", "-q", "-m", "v1");
        git(source, "tag", "v1");
        Files.writeString(source.resolve("guide.md"), "version two\n");
        git(source, "commit", "-q", "-am", "v2");
        git(source, "tag", "v2");

        Path repo = Files.createDirectories(temp.resolve("repo"));
        NPath root = NPath.of(repo);
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(root);
        NaruSession session = ws.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        String url = source.toUri().toString();
        session.setSessionEnv("references", NElementReader.ofJson().read(
                "{\"docs\":{" + "\"url\":\"" + url + "\",\"ref\":\"v1\",\"description\":\"Remote guide\"}}"));
        NaruTask task = session.newTask(NaruTaskSpec.of());
        List<ExternalReferences.Reference> refs = ExternalReferences.discover(task);
        Assertions.assertEquals(1, refs.size());
        ExternalReferences.Reference ref = refs.get(0);
        Assertions.assertEquals("docs", ref.alias());
        Assertions.assertEquals("Remote guide", ref.description());
        Assertions.assertTrue(Files.isDirectory(ref.path().toFile().get().toPath().resolve(".git")),
                "checkout is a git working tree");
        Assertions.assertEquals("version one", Files.readString(
                ref.path().toFile().get().toPath().resolve("guide.md")).trim());
        NaruModelRequest request = task.context(NaruSource.PROJECT);
        String all = String.join("\n", request.messages().stream()
                .map(NaruMessage::getFilteredContent).filter(x -> x != null).toList());
        Assertions.assertTrue(all.contains("### EXTERNAL REFERENCES:"), all);
        Assertions.assertTrue(all.contains("docs: " + ref.path()), all);
        Assertions.assertTrue(all.contains("Remote guide"), all);
    }

    @Test
    void remoteGitReferenceDeniedByAccessPolicyIsNotCloned() throws Exception {
        Path temp = Files.createTempDirectory("naru-ref-git-deny-");
        Path repo = Files.createDirectories(temp.resolve("repo"));
        NPath root = NPath.of(repo);
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(root);
        NaruSession session = ws.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        session.setSessionEnv("references", NElementReader.ofJson().read(
                "{\"docs\":{\"url\":\"https://example.invalid/repo.git\",\"ref\":\"main\"}}"));
        session.accessPolicy().putRule(new NaruPermissionRule()
                .id("deny-remote-ref")
                .resourceType(NaruResourceType.URL)
                .patterns("**example.invalid**")
                .actions(NaruAction.FETCH)
                .effect(NaruAccessEffect.DENY));
        NaruTask task = session.newTask(NaruTaskSpec.of());
        Assertions.assertTrue(ExternalReferences.discover(task).isEmpty());
        Assertions.assertFalse(Files.exists(repo.resolve(".naru/local/references")));
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> cmd = new java.util.ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        Assertions.assertTrue(p.waitFor(30, TimeUnit.SECONDS), "git timed out: " + cmd);
        Assertions.assertEquals(0, p.exitValue(), "git failed: " + cmd + "\n" + out);
    }
}
