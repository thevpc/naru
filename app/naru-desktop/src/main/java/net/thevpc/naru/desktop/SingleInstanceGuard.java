package net.thevpc.naru.desktop;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Process-wide single-instance guard for the desktop app. Uses an OS advisory file lock so the
 * lock is released automatically even if the process crashes, and works without a display or a
 * third-party library.
 */
public final class SingleInstanceGuard implements AutoCloseable {

    private final Path lockFile;
    private final FileChannel channel;
    private final FileLock lock;
    private volatile boolean held = true;

    private SingleInstanceGuard(Path lockFile, FileChannel channel, FileLock lock) {
        this.lockFile = lockFile;
        this.channel = channel;
        this.lock = lock;
    }

    /** The default lock under the user's NARU home; tests pass their own explicit path. */
    public static Path defaultLockFile() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            home = System.getProperty("java.io.tmpdir", ".");
        }
        return Path.of(home).resolve(".naru").resolve("desktop.lock");
    }

    /**
     * Try to acquire the single-instance lock.
     *
     * @return the held guard, or null when another process (or another guard in this JVM) already
     *         holds it
     */
    public static SingleInstanceGuard tryAcquire(Path lockFile) throws IOException {
        Path parent = lockFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException ex) {
            lock = null;
        } catch (IOException | RuntimeException ex) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // report the original failure
            }
            throw ex;
        }
        if (lock == null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // nothing was locked
            }
            return null;
        }
        try {
            // best-effort owner hint for a human inspecting the lock file; not used for ownership
            channel.truncate(0);
            channel.write(java.nio.ByteBuffer.wrap(
                    (ProcessHandle.current().pid() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (IOException ignored) {
            // the lock itself is what matters
        }
        return new SingleInstanceGuard(lockFile, channel, lock);
    }

    public Path lockFile() {
        return lockFile;
    }

    public boolean isHeld() {
        return held && lock.isValid();
    }

    @Override
    public void close() {
        if (!held) {
            return;
        }
        held = false;
        try {
            if (lock.isValid()) {
                lock.release();
            }
        } catch (IOException ignored) {
            // closing the channel below releases the OS lock as well
        }
        try {
            channel.close();
        } catch (IOException ignored) {
            // nothing left to release
        }
    }
}
