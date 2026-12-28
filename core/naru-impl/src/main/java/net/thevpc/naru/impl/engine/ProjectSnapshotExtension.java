package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.registry.NaruSessionExtension;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NLiteral;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Captures the project worktree alongside every committed session version and restores it
 * when that version is restored.
 *
 * <p>Snapshots live under {@code .naru/local/snapshots/<version-seq>/}. VCS metadata,
 * session state and build output directories are excluded. A snapshot that would exceed the
 * configured cap is not written at all rather than written partially, so a restore can never
 * delete files based on an incomplete tree.
 *
 * <p>Configuration (through the standard layered env):
 * {@code naru.snapshots.enabled} (default true), {@code naru.snapshots.maxFiles} (5000),
 * {@code naru.snapshots.maxBytes} (50 MiB).
 */
public class ProjectSnapshotExtension implements NaruSessionExtension {

    public static final String NAME = "project-snapshots";
    public static final String ENABLED_KEY = "naru.snapshots.enabled";
    public static final String MAX_FILES_KEY = "naru.snapshots.maxFiles";
    public static final String MAX_BYTES_KEY = "naru.snapshots.maxBytes";
    private static final int DEFAULT_MAX_FILES = 5_000;
    private static final long DEFAULT_MAX_BYTES = 50L * 1024L * 1024L;
    private static final String MARKER = ".snapshot-complete";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int order() {
        return 900;
    }

    @Override
    public void onVersionCommitted(NaruSession session, NaruVersionRef version,
                                   String reason, String label) {
        if (session == null || version == null || !enabled(session)) {
            return;
        }
        Path root = projectRoot(session);
        if (root == null) {
            return;
        }
        try {
            capture(root, version.seq(), maxFiles(session), maxBytes(session));
        } catch (Exception ignored) {
            // A snapshot is best-effort: the conversation version itself is already durable.
        }
    }

    @Override
    public void onVersionRestore(NaruSession session, NaruVersionRef version) {
        if (session == null || version == null || !enabled(session)) {
            return;
        }
        Path root = projectRoot(session);
        if (root == null) {
            return;
        }
        try {
            restore(root, version.seq());
        } catch (Exception ignored) {
            // A missing/incomplete snapshot is a no-op; a store-written version can predate this.
        }
    }

    boolean hasSnapshot(NaruSession session, long seq) {
        Path root = projectRoot(session);
        return root != null && Files.isRegularFile(snapshotDir(root, seq).resolve(MARKER));
    }

    private static boolean enabled(NaruSession session) {
        NElement value = NaruTaskConfig.find(session, ENABLED_KEY).orNull();
        if (value == null || value.isNull()) {
            return true;
        }
        return NLiteral.of(NaruTaskConfig.toText(value)).asBoolean().orElse(true);
    }

    private static int maxFiles(NaruSession session) {
        NElement value = NaruTaskConfig.find(session, MAX_FILES_KEY).orNull();
        int n = value == null ? DEFAULT_MAX_FILES : NLiteral.of(NaruTaskConfig.toText(value)).asInt().orElse(DEFAULT_MAX_FILES);
        return n > 0 ? n : DEFAULT_MAX_FILES;
    }

    private static long maxBytes(NaruSession session) {
        NElement value = NaruTaskConfig.find(session, MAX_BYTES_KEY).orNull();
        long n = value == null ? DEFAULT_MAX_BYTES : NLiteral.of(NaruTaskConfig.toText(value)).asLong().orElse(DEFAULT_MAX_BYTES);
        return n > 0 ? n : DEFAULT_MAX_BYTES;
    }

    private static Path projectRoot(NaruSession session) {
        try {
            NPath dir = session.sessionDir();
            if (dir == null) {
                return null;
            }
            return dir.toFile().get().toPath().toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Path snapshotsRoot(Path root) {
        return root.resolve(".naru").resolve("local").resolve("snapshots");
    }

    private static Path snapshotDir(Path root, long seq) {
        return snapshotsRoot(root).resolve(Long.toString(seq));
    }

    private static boolean excludedDir(Path dir, Path root) {
        if (dir.equals(root)) {
            return false;
        }
        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
        return switch (name) {
            case ".git", ".naru", ".hg", ".svn", ".idea", ".gradle",
                 "node_modules", "target", "build", "out", "dist", ".next", ".venv", "__pycache__" -> true;
            default -> false;
        };
    }

    private static void capture(Path root, long seq, int maxFiles, long maxBytes) throws IOException {
        Path finalDir = snapshotDir(root, seq);
        if (Files.isRegularFile(finalDir.resolve(MARKER))) {
            return;
        }
        Files.createDirectories(finalDir.getParent());
        Path temp = Files.createTempDirectory(finalDir.getParent(), ".tmp-" + seq + "-");
        AtomicLong count = new AtomicLong();
        AtomicLong bytes = new AtomicLong();
        AtomicBoolean tooLarge = new AtomicBoolean(false);
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (excludedDir(dir, root)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (!attrs.isRegularFile() || Files.isSymbolicLink(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    long size = attrs.size();
                    if (count.incrementAndGet() > maxFiles || bytes.addAndGet(size) > maxBytes) {
                        tooLarge.set(true);
                        return FileVisitResult.TERMINATE;
                    }
                    Path rel = root.relativize(file);
                    Path target = temp.resolve(rel.toString());
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES);
                    return FileVisitResult.CONTINUE;
                }
            });
            if (tooLarge.get()) {
                deleteTree(temp);
                return;
            }
            Files.writeString(temp.resolve(MARKER), Long.toString(seq));
            if (Files.exists(finalDir)) {
                deleteTree(finalDir);
            }
            try {
                Files.move(temp, finalDir, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, finalDir, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            deleteTree(temp);
            throw e;
        }
    }

    private static void restore(Path root, long seq) throws IOException {
        Path dir = snapshotDir(root, seq);
        if (!Files.isRegularFile(dir.resolve(MARKER))) {
            return;
        }
        Set<String> snapshotFiles = new HashSet<>();
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    Path rel = dir.relativize(file);
                    if (!rel.toString().equals(MARKER)) {
                        snapshotFiles.add(normalize(rel));
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        // Delete files created after the snapshot (ignored directories belong to tooling).
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                if (excludedDir(d, root)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && !Files.isSymbolicLink(file)) {
                    String rel = normalize(root.relativize(file));
                    if (!snapshotFiles.contains(rel)) {
                        try {
                            Files.deleteIfExists(file);
                        } catch (IOException ignored) {
                        }
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        // Copy every snapshotted file back, recreating deleted parents.
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile()) {
                    Path rel = dir.relativize(file);
                    if (!rel.toString().equals(MARKER)) {
                        Path target = root.resolve(rel.toString());
                        Files.createDirectories(target.getParent());
                        Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.COPY_ATTRIBUTES);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String normalize(Path rel) {
        return rel.toString().replace('\\', '/');
    }

    private static void deleteTree(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            Files.walkFileTree(path, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
    }
}
