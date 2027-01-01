package net.thevpc.naru.ext.tools.sh;

import net.thevpc.naru.api.agent.NaruSession;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Session-scoped background shell jobs. Each job owns a child process and a temporary log
 * file; output is read on demand as a bounded tail instead of accumulating in memory.
 */
final class ShellJobs {
    static final int MAX_OUTPUT_CHARS = 51_200;
    static final int DEFAULT_OUTPUT_CHARS = 8_000;

    private static final Map<NaruSession, SessionJobs> SESSIONS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(ShellJobs::closeAll, "naru-shell-jobs-shutdown"));
    }

    private ShellJobs() {
    }

    private static final class SessionJobs {
        final AtomicLong sequence = new AtomicLong();
        final ConcurrentHashMap<String, Job> jobs = new ConcurrentHashMap<>();
        volatile Path root;
        boolean closed;

        synchronized Path root() throws IOException {
            if (closed) throw new IOException("session shell jobs are closed");
            if (root == null) root = Files.createTempDirectory("naru-shell-jobs-");
            return root;
        }
    }

    static final class Job {
        final String id;
        final String command;
        final Path workingDir;
        final Path logFile;
        final Process process;
        final Instant startedAt = Instant.now();
        volatile boolean finished;
        volatile boolean killed;
        volatile Integer exitCode;
        volatile Instant finishedAt;

        Job(String id, String command, Path workingDir, Path logFile, Process process) {
            this.id = id;
            this.command = command;
            this.workingDir = workingDir;
            this.logFile = logFile;
            this.process = process;
        }

        long pid() {
            try {
                return process.pid();
            } catch (RuntimeException e) {
                return -1;
            }
        }

        boolean running() {
            refresh();
            return !finished;
        }

        String status() {
            refresh();
            if (!finished) return "running";
            return killed ? "killed" : "exited";
        }

        private void refresh() {
            if (finished) return;
            if (!process.isAlive()) {
                try {
                    exitCode = process.exitValue();
                } catch (RuntimeException ignored) {
                }
                finishedAt = Instant.now();
                finished = true;
            }
        }

        void await(long millis) {
            if (millis <= 0) return;
            try {
                if (process.waitFor(millis, TimeUnit.MILLISECONDS)) {
                    refresh();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        long outputBytes() {
            try {
                return Files.exists(logFile) ? Files.size(logFile) : 0L;
            } catch (IOException e) {
                return 0L;
            }
        }

        String outputTail(int maxChars) {
            int limit = Math.max(1, Math.min(MAX_OUTPUT_CHARS, maxChars));
            if (!Files.exists(logFile)) return "";
            try {
                long size = Files.size(logFile);
                if (size <= 0) return "";
                // UTF-8 uses at most four bytes per code point; reading the last 4*limit bytes
                // guarantees the decoded tail has at least limit characters when available.
                long skip = Math.max(0L, size - (long) limit * 4L);
                byte[] bytes;
                try (InputStream in = Files.newInputStream(logFile)) {
                    long remaining = skip;
                    while (remaining > 0) {
                        long n = in.skip(remaining);
                        if (n <= 0) break;
                        remaining -= n;
                    }
                    bytes = in.readAllBytes();
                }
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.length() > limit) {
                    int start = text.length() - limit;
                    // avoid starting in the middle of a surrogate pair
                    if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start++;
                    text = text.substring(start);
                }
                return text;
            } catch (IOException e) {
                return "";
            }
        }

        boolean kill() {
            refresh();
            if (finished) return false;
            killed = true;
            ShellProcesses.terminateTree(process, 1500);
            await(2000);
            refresh();
            if (!finished) {
                killed = true;
            }
            return true;
        }
    }

    static Job start(NaruSession session, String command, Path workingDir) throws IOException {
        SessionJobs sj = SESSIONS.computeIfAbsent(session, k -> new SessionJobs());
        Path root;
        synchronized (sj) {
            root = sj.root();
        }
        String id = "job-" + sj.sequence.incrementAndGet();
        Path log = root.resolve(id + ".log");
        ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c", command);
        pb.directory(workingDir.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(log.toFile());
        pb.redirectInput(ProcessBuilder.Redirect.PIPE);
        Process process = pb.start();
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
        }
        Job job = new Job(id, command, workingDir, log, process);
        sj.jobs.put(id, job);
        Thread.ofVirtual().name("naru-shell-job-" + id).start(() -> {
            try {
                int code = process.waitFor();
                job.exitCode = code;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ignored) {
            } finally {
                job.finishedAt = Instant.now();
                job.finished = true;
            }
        });
        return job;
    }

    static Job get(NaruSession session, String id) {
        SessionJobs sj = session == null ? null : SESSIONS.get(session);
        return sj == null || id == null ? null : sj.jobs.get(id);
    }

    static List<Job> list(NaruSession session) {
        SessionJobs sj = session == null ? null : SESSIONS.get(session);
        if (sj == null) return List.of();
        List<Job> out = new ArrayList<>(sj.jobs.values());
        out.sort(Comparator.comparing(j -> j.id));
        return out;
    }

    static void closeSession(NaruSession session) {
        if (session == null) return;
        SessionJobs sj = SESSIONS.remove(session);
        if (sj == null) return;
        synchronized (sj) {
            sj.closed = true;
        }
        for (Job job : sj.jobs.values()) {
            try {
                job.kill();
            } catch (RuntimeException ignored) {
            }
        }
        sj.jobs.clear();
        Path root = sj.root;
        if (root != null) deleteTree(root);
    }

    static void closeAll() {
        List<NaruSession> sessions;
        synchronized (SESSIONS) {
            sessions = new ArrayList<>(SESSIONS.keySet());
        }
        for (NaruSession session : sessions) {
            closeSession(session);
        }
    }

    private static void deleteTree(Path root) {
        try {
            if (!Files.exists(root)) return;
            try (var walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        } catch (IOException ignored) {
        }
    }
}
