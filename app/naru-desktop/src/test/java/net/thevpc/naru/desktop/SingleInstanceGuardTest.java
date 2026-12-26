package net.thevpc.naru.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SingleInstanceGuardTest {

    @Test
    void aSecondGuardCannotAcquireTheSameLockUntilTheFirstReleasesIt(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("naru").resolve("desktop.lock");
        SingleInstanceGuard first = SingleInstanceGuard.tryAcquire(lock);
        assertNotNull(first);
        assertTrue(first.isHeld());
        assertTrue(Files.isRegularFile(lock), "the lock file is created under the requested path");

        SingleInstanceGuard second = SingleInstanceGuard.tryAcquire(lock);
        assertNull(second, "overlapping lock acquisition must report an existing instance");

        first.close();
        assertTrue(!first.isHeld());
        try (SingleInstanceGuard reacquired = SingleInstanceGuard.tryAcquire(lock)) {
            assertNotNull(reacquired, "releasing the guard permits the next instance");
            assertTrue(reacquired.isHeld());
        }
        // and a further cycle still works after close
        try (SingleInstanceGuard third = SingleInstanceGuard.tryAcquire(lock)) {
            assertNotNull(third);
        }
    }
}
