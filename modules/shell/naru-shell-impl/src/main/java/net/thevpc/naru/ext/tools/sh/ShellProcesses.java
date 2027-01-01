package net.thevpc.naru.ext.tools.sh;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Process-tree helpers shared by the blocking and background shell tools. */
final class ShellProcesses {
    private ShellProcesses() {
    }

    /**
     * Terminates a process and all descendants, first politely and then forcibly if needed.
     * Waiting is bounded so cancelling a turn never blocks on a stubborn child.
     */
    static void terminateTree(Process process, long gracefulMillis) {
        if (process == null) return;
        List<ProcessHandle> tree = new ArrayList<>();
        try {
            process.toHandle().descendants().forEach(tree::add);
        } catch (RuntimeException ignored) {
        }
        tree.add(process.toHandle());
        for (ProcessHandle h : tree) {
            try {
                h.destroy();
            } catch (RuntimeException ignored) {
            }
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, gracefulMillis));
        while (System.nanoTime() < deadline && process.isAlive()) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        for (int i = tree.size() - 1; i >= 0; i--) {
            ProcessHandle h = tree.get(i);
            if (h.isAlive()) {
                try {
                    h.destroyForcibly();
                } catch (RuntimeException ignored) {
                }
            }
        }
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
